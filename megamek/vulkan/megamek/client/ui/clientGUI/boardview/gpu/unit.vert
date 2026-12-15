// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
#ifndef SHADOW_PASS
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 shape;
#endif
layout(location=14) in vec4 origin;
layout(location=15) in vec4 basisX;
layout(location=13) in vec4 basisY;
layout(location=12) in vec4 basisZ;

#ifndef SHADOW_PASS
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec3 pigment;
layout(location=4) out vec3 relative;
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;
layout(location=7) flat out vec3 token; // token layer, -1 plain, -2 rig, -3-layer pattern. Then mode and heat.

vec2 patternUV(float degrees, vec2 paint) {
    // shape.xyz is the EID rest position. Reconstruct unit-material.vert's three projections.
    vec2 uv = shape.w == -3.0 ? vec2(shape.y, 1.0 - 2.0 * shape.z)
            : shape.w == -2.0 ? vec2(shape.x, 1.0 - 2.0 * shape.z) : vec2(shape.x, -shape.y);
    float angle = radians(degrees);
    float c = cos(angle), s = sin(angle);
    vec2 aspect = vec2(paint.y, 1.0);
    return 0.5 + (mat2(c, s, -s, c) * (uv * aspect)) * (0.5 * paint.x) / aspect;
}

#endif
invariant gl_Position;
void main() {
    vec3 x = basisX.xyz, y = basisY.xyz, z = basisZ.xyz;
    vec3 placed = origin.xyz + mat3(x, y, z) * position;
    vec4 p = vec4(placed, 1.0);
    vec3 light = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
#ifdef SHADOW_PASS
    // Sensor glyphs and tactical icons have no physical shadow.
    vec4 clip = vec4(light, 1.0);
    if (basisX.w > 0.0) { clip.z = -2.0; }
#else
    world = placed;
    // Cofactors handle nonuniform scaling and tipped tokens. Shading orients the visible side.
    direction = mat3(cross(y, z), cross(z, x), cross(x, y)) * normal;
    texCoord = uv;
    pigment = color.rgb;
    // Markers of a given kind share a mesh. The presented scene supplies the color per instance.
    bool marker = basisX.w == 4.0;
    if (marker) {
        pigment = toLinear(unpackUnorm4x8(uint(basisY.w)).bgr);
    } else if (shape.w < 0.0 && basisX.w == 0.0 && basisY.w != 16777215.0) {
        pigment *= toLinear(unpackUnorm4x8(uint(basisY.w)).bgr);
    }
    relative = shape.xyz;
    objectID = uint(basisZ.w);
    bool cap = shape.w >= 0.0 && (marker ? abs(normal.z) : normal.z) > 0.5;
    token = vec3(shape.w < 0.0 ? -2.0 : cap ? shape.w : -1.0, basisX.w, basisY.w);
    if (shape.w <= -4.0 && basisX.w == 0.0) {
        // An opaque model's own UVs and finish maps. Thermal mode still needs the rest position above.
        token = vec3(-4.0 - shape.w, -1.0, 0.0);
    } else if (basisX.w < 0.0) {
        // A negative mode packs the layer and rotation. The tint slot carries density and image aspect.
        int pattern = int(-1.0 - basisX.w);
        relative.xy = patternUV(float(pattern % 360), unpackHalf2x16(floatBitsToUint(basisY.w)));
        token = vec3(-3.0 - float(pattern / 360), 0.0, 0.0);
    }
    lightPosition = light;
    vec4 clip = u_view * p;
#endif
    clip.y = -clip.y;
#ifdef SHADOW_PASS
    clip.z = (clip.z + clip.w) * 0.5;
#else
    if (basisX.w == 1.0) {
        // Walls and underside have their own vertices. Collapse those triangles for the flat icon.
        clip.z = cap ? mix(clip.w, clip.z, ICON_DEPTH) : -clip.w;
    }
#endif
    gl_Position = clip;
}
