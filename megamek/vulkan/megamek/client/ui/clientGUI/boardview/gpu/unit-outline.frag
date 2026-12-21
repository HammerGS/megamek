// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define BOARD_HEX_ONLY
layout(std430, set=0, binding=0) readonly buffer Units { uint colors[]; };
layout(set=0, binding=1) uniform sampler2D sceneDepth;
layout(set=0, binding=2) uniform usampler2D owners;
layout(set=0, binding=3) uniform sampler2D unitDepth;
layout(set=0, binding=4) uniform sampler2D plumes;
layout(set=0, binding=5) uniform sampler2D opaqueDepth;
layout(push_constant) uniform Outline {
    mat4 pixelToWorld;
    vec4 board;  // hex size (signed), level, first unit ID
    vec4 effect; // pixel step, world bias, intensity, number of IDs
    vec4 clip;   // near, far, perspective, columns in the 32-pixel tile map
    vec4 water;  // board dimensions, first open-water word, whether this frame has plume opacity
};
layout(location=0) out vec4 outColor;

// OUTLINE_COMMON

float distanceAt(float depth) {
    return clip.z == 0.0 ? mix(clip.y, clip.x, depth)
          : clip.x * clip.y / mix(clip.x, clip.y, depth);
}

vec3 worldAt(ivec2 pixel, float depth) {
    vec4 p = pixelToWorld * vec4(vec2(pixel) + 0.5, depth, 1.0);
    return p.xyz / p.w;
}

const ivec2 directions[8] = ivec2[](ivec2(-1,0), ivec2(1,0), ivec2(0,-1), ivec2(0,1),
      ivec2(-1,-1), ivec2(1,-1), ivec2(-1,1), ivec2(1,1));

bool behindSmoke(ivec2 p, float unit, ivec2 last) {
    ivec2 size = textureSize(plumes, 0);
    if (size == last + 1) return texelFetch(plumes, p, 0).r >= 0.5;
    // A lower-resolution ray may have missed a thin limb and instead hit a smoky background.
    ivec2 source = ivec2((vec2(p) + 0.5) * vec2(size) / vec2(last + 1));
    if (texelFetch(plumes, source, 0).r < 0.5) return false;
    ivec2 centre = ivec2((vec2(source) + 0.5) * vec2(last + 1) / vec2(size));
    float tolerance = max(effect.y, 2.0 * length(worldAt(centre, unit) - worldAt(p, unit)));
    return abs(distanceAt(texelFetch(sceneDepth, centre, 0).r) - distanceAt(unit)) <= tolerance;
}

uint hidden(ivec2 p, float unit, ivec2 last) {
    if (unit <= 0.0) return 0u;
    float scene = texelFetch(sceneDepth, p, 0).r;
    bool smoke = water.w > 0.0 && behindSmoke(p, unit, last);
    if (!smoke) {
        if (scene <= unit) return 0u;
        float distance = distanceAt(unit), gap = distance - distanceAt(scene);
        if (gap <= effect.y) return 0u;
        // A steep face may differ slightly between the two rasterizations. Reject its own depth span.
        for (int i = 0; i < 4; ++i) {
            float next = texelFetch(unitDepth, clamp(p + directions[i], ivec2(0), last), 0).r;
            if (next > 0.0 && abs(distanceAt(next) - distance) >= gap) return 0u;
        }
    }
    uint owner = texelFetch(owners, p, 0).r;
    if ((owner & 0x80000000u) != 0u) return owner;
    uint id = owner - uint(board.w);
    if (id >= uint(effect.w)) return 0u;
    uint color = colors[2u * id];
    if (smoke) return color;
    vec3 surface = worldAt(p, scene);
    vec2 hex = boardHex(surface.xy / board.xy);
    // In an oblique view the ray to a submerged foot may enter the same pool several hexes away.
    // Only reject water at the wading unit's plane. A dry bank or a higher wall still hides it.
    float lift = abs(surface.z - uintBitsToFloat(colors[2u * id + 1u]));
    if (water.z > 0.0 && lift < 0.5 * board.z
          && all(greaterThanEqual(hex, vec2(0))) && all(lessThan(hex, water.xy))) {
        int cell = int(hex.x) * int(water.y) + int(hex.y);
        if ((colors[int(water.z) + cell / 32] & (1u << (cell % 32))) != 0u) {
            if (lift <= effect.y) return 0u;
            // A wave can rise well above the pool's rest plane. Check for a solid obstruction
            // before water was drawn. Normalized coordinates also cover an upscaled scene.
            float opaque = textureLod(opaqueDepth, (vec2(p) + 0.5) / vec2(last + 1), 0.0).r;
            if (distanceAt(unit) - distanceAt(opaque) <= effect.y) return 0u;
        }
    }
    // Relief and grass in the supporting hex must not outline the unit's own feet.
    float top = (float(color >> 24) - 128.0) * 0.25 * board.z;
    if (surface.z <= top && hex == boardHex(worldAt(p, unit).xy / board.xy)) return 0u;
    return color;
}

uint sampleAt(ivec2 p, ivec2 last) {
    if (any(lessThan(p, ivec2(0))) || any(greaterThan(p, last))) return 0u;
    return hidden(p, texelFetch(unitDepth, p, 0).r, last);
}

void main() {
    ivec2 p = ivec2(gl_FragCoord.xy), last = textureSize(unitDepth, 0) - 1;
    int tile = (p.y / 32) * int(clip.w) + p.x / 32;
    if ((colors[2 * int(effect.w) + tile / 32] & (1u << (tile % 32))) == 0u) discard;
    float unit = texelFetch(unitDepth, p, 0).r;
    uint color = hidden(p, unit, last);
    if (unit > 0.0 && color == 0u) discard; // Never repaint the visible part of a unit.
    bool edge = color == 0u;
    int radius = int(effect.x);
    for (int i = 0; i < 8; ++i) {
        uint nearColor = sampleAt(p + directions[i] * radius, last);
        if (nearColor == 0u) edge = true;
        else if (color == 0u) { color = nearColor; break; }
    }
    if (color != 0u) {
        float alpha = effect.z * (edge ? 1.0 : 0.24);
        outColor = vec4(toLinear(unpackUnorm4x8(color).bgr) * alpha, alpha);
        return;
    }
    for (int i = 0; i < 8; ++i) {
        if (sampleAt(p + directions[i] * (2 * radius), last) != 0u) {
            float alpha = effect.z * 0.65;
            outColor = vec4(vec3(0.025, 0.055, 0.07) * alpha, alpha);
            return;
        }
    }
    discard;
}
