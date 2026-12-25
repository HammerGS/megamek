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
// MENU_NOISE

vec4 hotAir(vec2 v_texCoords) {
    float heat = 0.0;
    for (int k = 0; k < 7; k++) {
        float below = textureLod(u_mask, v_texCoords + u_rise * float(k), 0.0).g;
        heat = max(heat, below * (1.0 - float(k) / 7.0));
    }
    heat *= textureLod(u_mask, v_texCoords, 0.0).b * u_strength;
    if (heat < 0.01) {
        return vec4(0.0);
    }
    vec2 wobble = vec2(noise(v_texCoords * vec2(46.0, 24.0) + vec2(0.0, u_time * 1.9)),
          noise(v_texCoords * vec2(40.0, 20.0) + vec2(5.2, u_time * 1.6))) - 0.5;
    vec4 art = textureLod(u_texture, v_texCoords + wobble * u_shift * heat, 0.0);
    return vec4(art.rgb, smoothstep(0.0, 0.3, heat));
}

float since(float phase, float period) {
    return fract(u_time / period + phase) * period;
}
vec3 burst(float s, float size, float core, float churn) {
    if (s < 0.0 || s > 1.8) {
        return vec3(0.0);
    }
    float grow = 1.0 - exp(-s * 14.0);
    float edge = 1.0 - size * grow * (1.0 - smoothstep(0.2, 1.5, s));
    float front = smoothstep(edge - 0.12, edge + 0.04, core + churn * (0.12 + 0.3 * grow));
    float heat = exp(-s * 3.2) * (0.55 + 0.45 * core);
    vec3 colour = mix(vec3(0.55, 0.1, 0.02), vec3(1.0, 0.5, 0.12), smoothstep(0.06, 0.4, heat));
    colour = mix(colour, vec3(1.0, 0.93, 0.75), smoothstep(0.45, 0.85, heat));
    return colour * front * exp(-s * 2.0) * size;
}
vec3 explosion(float phase, float core, float churn) {
    float period = 3.8 + 3.5 * fract(phase * 7.31);
    float cycles = u_time / period + phase * 13.0;
    vec3 light = vec3(0.0);
    for (int j = 0; j < 2; j++) {
        float cycle = floor(cycles) - float(j);
        float h = hash(vec2(cycle, phase * 17.0));
        if (h < 0.25) {
            continue;
        }
        float s = (cycles - cycle - fract(h * 7.13) * 0.65) * period;
        light += burst(s, 0.55 + 0.45 * fract(h * 3.91), core, churn);
    }
    return light;
}
vec3 battleLight(vec2 v_texCoords, vec4 mask) {
    vec3 light = vec3(0.0);
    if (mask.r > 0.004) {
        float flicker = 0.55 + 0.45 * noise(v_texCoords * vec2(14.0, 9.0)
              + vec2(u_time * 0.6, -u_time * 1.4));
        light += vec3(1.0, 0.62, 0.28) * mask.r * flicker * 0.12;
        vec4 blast = textureLod(u_blasts, v_texCoords, 0.0);
        if (blast.g > 0.02) {
            float churn = noise(v_texCoords * vec2(64.0, 36.0) + vec2(u_time * 1.1, -u_time * 2.3))
                  - 0.5;
            light += explosion(blast.g, blast.r, churn) * mask.r * 0.75;
        }
    }
    vec2 p = v_texCoords * u_size;
    for (int i = 0; i < BEAMS; i++) {
        if (i >= u_count) {
            break;
        }
        vec2 a = beamEnds(i).xy * u_size;
        vec2 ab = beamEnds(i).zw * u_size - a;
        float len = max(length(ab), 1.0);
        float along = clamp(dot(p - a, ab) / (len * len), 0.0, 1.0);
        float d = length(p - a - ab * along);
        if (d > u_width * 8.0 && length(p - a) > u_width * 10.0) {
            continue;
        }
        float phase = beamColour(i).a;
        float s = since(phase, 4.5 + 4.0 * fract(phase * 5.3));
        float flash = exp(-s * 4.5);
        float delta = (along - s * 2.4) * len / (u_width * 7.0);
        float bolt = exp(-delta * delta) * (1.0 - step(0.6, s));
        float shimmer = 0.05 + 0.05 * noise(vec2(along * len / (u_width * 3.0) - u_time * 5.0,
              float(i) * 3.7));
        float halo = exp(-d / u_width);
        float core = exp(-d * d / (u_width * u_width * 0.12));
        float muzzle = exp(-length(p - a) / (u_width * 2.5)) * flash;
        float amount = halo * (shimmer + flash * 0.3 + bolt * 0.55) + core * (flash * 0.45 + bolt * 0.9)
              + muzzle * 0.7;
        light += beamColour(i).rgb * amount;
    }
    light *= mask.b * u_strength;
    return min(light, vec3(1.0));
}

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
