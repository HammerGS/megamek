#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Half-resolution GTAO (Jimenez et al., 2016) and short contact shadows from the opaque depth pre-pass.
// R and B hold sky and direct-light visibility. G carries the receiver's depth for bilateral upsampling.
layout(local_size_x = 8, local_size_y = 8) in;
layout(binding = 0) uniform sampler2D sceneDepth;
layout(binding = 1, rgba16f) uniform writeonly image2D result;
layout(push_constant) uniform Occlusion {
    vec4 projection; // far, near - far, orthographic pivot depth, perspective near / (far - near)
    vec4 dimensions; // positive projection scales, world radius, maximum radius in scene pixels
    vec4 contact;    // direction toward the light in view space (Y down), march length
    vec4 footprint;  // occluder thickness, reserved, pixel base and slope
};

const int STEPS = 4;
const int CONTACT_STEPS = 8;
const float HALF_PI = 1.57079633;
const float BAYER[16] = float[16](0., 8., 2., 10., 12., 4., 14., 6., 3., 11., 1., 9., 15., 7., 13., 5.);

ivec2 extent, centre;
bool perspective;
float receiver;
vec2 pixel, ray;
vec3 view;

// Native reversed depth. Rebase before reconstructing orthographic differences to retain precision at the pivot.
float linearDepth(float z) {
    return perspective ? projection.w * projection.x / (z + projection.w)
                       : fma(projection.y, z, projection.x - projection.z);
}

// Reverse occluderDepth in mesh.frag before any horizon or contact calculations.
float cameraDepth(ivec2 at) {
    float z = texelFetch(sceneDepth, at, 0).r;
    return z > 0.0 ? intBitsToFloat(floatBitsToInt(z) + 4) : 0.0;
}

// Out-of-frame samples have the same zero depth as clear sky.
float depthAt(ivec2 at) {
    if (any(greaterThanEqual(uvec2(at), uvec2(extent)))) { return 0.0; }
    return cameraDepth(at);
}

// Work relative to the receiver. Perspective rays diverge with distance, orthographic rays stay parallel.
vec3 displacement(ivec2 offset, float distanceToEye) {
    float dz = distanceToEye - receiver;
    return vec3(vec2(offset) * pixel * (perspective ? distanceToEye : 1.0) + ray * dz, -dz);
}

// Prefer the neighbour on this surface. A repeated edge texel would give a zero tangent.
vec3 tangentAt(ivec2 axis) {
    float a = depthAt(centre - axis);
    float b = depthAt(centre + axis);
    if (a == 0.0 && b == 0.0) { return vec3(vec2(axis), 0.0); }
    float left = linearDepth(a);
    float right = linearDepth(b);
    if (b == 0.0 || (a > 0.0 && abs(left - receiver) < abs(right - receiver))) {
        return -displacement(-axis, left);
    }
    return displacement(axis, right);
}

float horizon(ivec2 offset, float lowest, float inverseRadius) {
    float z = depthAt(centre + offset);
    if (z == 0.0) { return lowest; }
    vec3 delta = displacement(offset, linearDepth(z));
    float squared = dot(delta, delta);
    float invGap = inversesqrt(max(squared, 1e-12));
    float cosine = dot(delta, view) * invGap;
    // Fade each blocker back to the receiver's tangent over the outer 60 percent of the radius.
    float weight = clamp((1.0 - squared * invGap * inverseRadius) / .6, 0.0, 1.0);
    return mix(lowest, cosine, weight);
}

vec2 visibleArc(vec2 direction, vec3 normal, float pixels, float inverseRadius, float jitter) {
    vec3 tangent = vec3(direction, 0.0);
    tangent -= view * dot(tangent, view);
    tangent *= inversesqrt(max(dot(tangent, tangent), 1e-12));
    // Components of the normal projected into the slice. The two initial horizons are cos(n +/- pi/2).
    vec2 projected = vec2(dot(normal, view), dot(normal, tangent));
    float magnitude = length(projected);
    vec2 unitNormal = clamp(projected / max(magnitude, 1e-6), -1.0, 1.0);
    float n = (unitNormal.y < 0.0 ? -1.0 : 1.0) * acos(unitNormal.x);
    vec2 lowest = vec2(-unitNormal.y, unitNormal.y);
    vec2 edges = lowest;
    ivec2 previous = ivec2(0);
    for (int i = 0; i < STEPS; i++) {
        float t = (float(i) + jitter) / float(STEPS);
        ivec2 offset = ivec2(round(direction * mix(1.5, pixels, t * t)));
        if (all(equal(offset, previous))) { continue; }
        previous = offset;
        edges = max(edges, vec2(horizon(offset, lowest.x, inverseRadius),
                                horizon(-offset, lowest.y, inverseRadius)));
    }
    vec2 angles = vec2(-1.0, 1.0) * acos(clamp(edges.yx, -1.0, 1.0));
    angles = n + clamp(angles - n, -HALF_PI, HALF_PI);
    vec2 arc = cos(2.0 * angles - n);
    float visible = magnitude * .25 * (2.0 * unitNormal.x + 2.0 * (angles.x + angles.y) * unitNormal.y - arc.x - arc.y);
    // Normalize against this slice's unoccluded arc so a steep, bare plane stays bright at every sample angle.
    return vec2(visible, projected.x + n * projected.y);
}

float contactVisibility(vec3 normal, float pixelSize, float jitter) {
    float incidence = dot(normal, contact.xyz);
    if (incidence <= .1 || contact.w < pixelSize || footprint.x <= pixelSize) { return 1.0; }
    // Contact rays fill the shadow map's short bias gap. Eight samples over the full two metres
    // jumped across entire branches when zoomed in. Limit each interval to one half-resolution
    // texel, and let the light-space map resolve casters beyond this neighbourhood.
    vec3 start = normal * (1.65 * pixelSize);
    float reach = min(contact.w, 2.0 * float(CONTACT_STEPS) * pixelSize);
    float thickness = min(footprint.x, float(CONTACT_STEPS) * pixelSize);
    vec3 stepToLight = contact.xyz * (reach / float(CONTACT_STEPS));
    float obscured = 0.0;
    jitter = mix(.5, jitter, .34);
    vec2 origin = vec2(centre) + .5;
    vec2 scale = 1.0 / pixel;
    for (int i = 0; i < CONTACT_STEPS; i++) {
        vec3 offset = start + stepToLight * (float(i) + jitter);
        float distanceToEye = receiver - offset.z;
        float w = perspective ? distanceToEye : 1.0;
        if (w <= -projection.y * projection.w) { break; } // crossed the perspective near plane
        vec2 at = origin + (offset.xy + ray * offset.z) * scale / w;
        if (any(lessThan(at, vec2(0.0))) || any(greaterThanEqual(at, vec2(extent)))) { break; }
        float z = cameraDepth(ivec2(at));
        float behind = distanceToEye - linearDepth(z);
        if (z > 0.0 && behind > pixelSize && behind < thickness) {
            // Fade the thickness and distance limits instead of switching a whole tap on or off.
            float hit = (1.0 - smoothstep(.25, 1.0, behind / thickness))
                  * (1.0 - smoothstep(.4, 1.0, (float(i) + jitter) / float(CONTACT_STEPS)));
            obscured = max(obscured, hit);
            if (obscured == 1.0) { break; }
        }
    }
    return 1.0 - obscured * smoothstep(.1, .35, incidence);
}

void main() {
    ivec2 dst = ivec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(dst, imageSize(result)))) { return; }
    extent = textureSize(sceneDepth, 0);
    centre = min(2 * dst, extent - 1);
    perspective = projection.w > 0.0;
    float depth = cameraDepth(centre);
    receiver = linearDepth(depth);
    float stored = clamp(receiver, -60000.0, 60000.0);
    float pixelSize = max(footprint.z + footprint.w * receiver, 1e-7);
    float pixels = min(dimensions.z / pixelSize, dimensions.w);
    if (depth == 0.0 || (pixels <= 2.0 && (contact.w < pixelSize || footprint.x <= pixelSize))) {
        imageStore(result, dst, vec4(1.0, stored, 1.0, 0.0));
        return;
    }
    // Pixel coordinates and the supplied light both point down in Y. View-space Z points toward the eye.
    pixel = 2.0 / (vec2(extent) * dimensions.xy);
    ray = perspective ? (vec2(centre) + .5 - .5 * vec2(extent)) * pixel : vec2(0.0);
    view = perspective ? normalize(vec3(-ray, 1.0)) : vec3(0.0, 0.0, 1.0);
    vec3 normal = cross(tangentAt(ivec2(1, 0)), tangentAt(ivec2(0, 1)));
    float length2 = dot(normal, normal);
    normal = length2 > 1e-20 ? normal * inversesqrt(length2) : view;
    if (dot(normal, view) < 0.0) { normal = -normal; }

    ivec2 cell = dst & 3;
    float phase = BAYER[cell.y * 4 + cell.x];
    float visibility = 1.0;
    if (pixels > 2.0) {
        float angle = phase * (HALF_PI / 16.0);
        vec2 direction = vec2(cos(angle), sin(angle));
        float jitter = (BAYER[cell.x * 4 + cell.y] + .5) / 16.0;
        float inverseRadius = 1.0 / (pixels * pixelSize);
        vec2 arc = visibleArc(direction, normal, pixels, inverseRadius, jitter);
        arc += visibleArc(vec2(-direction.y, direction.x), normal, pixels, inverseRadius, jitter);
        visibility = clamp(arc.x / max(arc.y, 1e-6), 0.0, 1.0);
    }
    float direct = contactVisibility(normal, pixelSize, (phase + .5) / 16.0);
    imageStore(result, dst, vec4(visibility, stored, direct, 0.0));
}
