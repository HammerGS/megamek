// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Use the surface depth to find each lit hex. Overlapping flares contribute their brightest value.
#version 450
layout(std430, set=0, binding=0) readonly buffer Flares { float flares[]; };
layout(input_attachment_index=0, set=0, binding=1) uniform subpassInput u_depth;
layout(set=0, binding=2) uniform sampler2D u_color;
layout(push_constant) uniform Pool {
    mat4 u_inverseView;
    vec2 u_hexSize;
    float u_flareCount, u_lift;
    vec4 u_light;
};
layout(location=0) out vec4 outColor;

// COLOR_SPACE

// GpuStarShells.lightHexes, lightCenters and lightStrengths, six floats a flare.
vec3 flareHex(int index) { return vec3(flares[index * 6], flares[index * 6 + 1], flares[index * 6 + 2]); }
vec2 flareCenter(int index) { return vec2(flares[index * 6 + 3], flares[index * 6 + 4]); }
float flareStrength(int index) { return flares[index * 6 + 5]; }

vec2 hexCenter(ivec2 hex) {
    return vec2(float(hex.x) * u_hexSize.x * 0.75 + u_hexSize.x * 0.5,
          -(float(hex.y) * u_hexSize.y + float(hex.x & 1) * u_hexSize.y * 0.5 + u_hexSize.y * 0.5));
}

// The hex a point lies in: the nearest hex centre, as the cells of a hex grid are exactly its centres' nearest regions.
ivec2 hexAt(vec2 p) {
    ivec2 guess = ivec2(int(floor(p.x / (u_hexSize.x * 0.75))), int(floor(-p.y / u_hexSize.y)));
    ivec2 best = guess;
    float nearest = 1e30;
    for (int dx = -1; dx <= 1; dx++) {
        for (int dy = -1; dy <= 1; dy++) {
            ivec2 candidate = guess + ivec2(dx, dy);
            vec2 offset = p - hexCenter(candidate);
            float distance = dot(offset, offset);
            if (distance < nearest) {
                nearest = distance;
                best = candidate;
            }
        }
    }
    return best;
}

// Odd columns sit half a hex lower (HexTile.centerY), so these are "odd-q" offset coordinates.
ivec3 cube(ivec2 hex) {
    int z = hex.y - (hex.x - (hex.x & 1)) / 2;
    return ivec3(hex.x, -hex.x - z, z);
}

int hexDistance(ivec2 a, ivec2 b) {
    ivec3 d = abs(cube(a) - cube(b));
    return max(d.x, max(d.y, d.z));
}

// How much one flare lights the surface at p, 0 to 1.
float flareLight(vec2 p, ivec2 cell, int index) {
    ivec2 flare = ivec2(flareHex(index).xy);
    int radius = int(flareHex(index).z);
    int distance = hexDistance(cell, flare);
    float light = 0.0;
    if (distance <= radius) {
        light = 1.0;
    } else if (distance == radius + 1) {
        // Just outside: fade with the distance from the edge shared with the nearest lit neighbour.
        vec2 center = hexCenter(cell);
        float fromEdge = 1e30;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                ivec2 neighbour = cell + ivec2(dx, dy);
                if (hexDistance(neighbour, cell) != 1 || hexDistance(neighbour, flare) > radius) continue;
                vec2 other = hexCenter(neighbour);
                vec2 toward = normalize(other - center);
                fromEdge = min(fromEdge, dot((center + other) * 0.5 - p, toward));
            }
        }
        light = 1.0 - smoothstep(0.0, u_hexSize.x * 0.2, max(fromEdge, 0.0));
    }
    if (light <= 0.0) return 0.0;
    float reach = u_hexSize.y * (float(radius) + 0.5);
    float toward = 1.0 - 0.2 * clamp(length(p - flareCenter(index)) / reach, 0.0, 1.0);
    return light * toward * flareStrength(index);
}

void main() {
    float depth = subpassLoad(u_depth).r;
    // Zero is the reversed-depth clear value: the sky.
    if (depth <= 0.0) { discard; }
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    vec4 surface = u_inverseView * vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), depth, 1.0);
    vec2 p = surface.xy / surface.w;
    ivec2 cell = hexAt(p);
    float light = 0.0;
    for (int index = 0; index < int(u_flareCount); index++) {
        light = max(light, flareLight(p, cell, index));
    }
    // The pass loads the original attachment. Leave unlit pixels in their exact encoded form.
    if (light <= 0.0) { discard; }
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    outColor = vec4(toLinear(scene.rgb) * (1.0 + u_light.rgb * light) + u_light.rgb * u_lift * light, scene.a);
}
