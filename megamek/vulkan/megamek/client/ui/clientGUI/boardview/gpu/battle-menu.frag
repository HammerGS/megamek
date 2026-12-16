// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

// LIGHT_MODEL
// BEAM_COUNT
layout(set=0, binding=0) uniform sampler2D u_texture;
layout(set=1, binding=0) uniform sampler2D u_mask;
layout(set=2, binding=0) uniform sampler2D u_blasts;
layout(push_constant) uniform Battle {
    float u_time;
    float u_strength;
    int u_count;
    uvec4 beams[BEAMS];
};
layout(location=0) out vec4 color;
vec2 u_size;
float u_width;
const vec2 u_rise = vec2(0.0, 0.018);
vec2 u_shift;

vec4 beamEnds(int i) {
    return vec4(unpackUnorm2x16(beams[i].x), unpackUnorm2x16(beams[i].y));
}

vec4 beamColour(int i) {
    return vec4(unpackUnorm2x16(beams[i].z), unpackUnorm2x16(beams[i].w));
}

// The menu textures have no mip chain. Avoid implicit derivatives inside the fire mask.
#define texture2D(page, uv) textureLod(page, uv, 0.0)
// BATTLE_EFFECTS

void main() {
    u_size = vec2(textureSize(u_texture, 0));
    u_width = max(1.5, u_size.x * 0.0022);
    u_shift = vec2(3.5, 2.5) / u_size;
    vec2 uv = gl_FragCoord.xy / u_size;
    vec4 haze = hotAir(uv);
    vec3 art = mix(texture(u_texture, uv).rgb, haze.rgb, haze.a);
    art += battleLight(uv, texture(u_mask, uv));
    color = vec4(toLinear(min(art, vec3(1.0))), 1.0);
}
