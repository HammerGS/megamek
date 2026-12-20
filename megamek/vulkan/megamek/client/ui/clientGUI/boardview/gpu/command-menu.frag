// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450

// LIGHT_MODEL
layout(set=0, binding=0) uniform sampler2D u_texture;
layout(push_constant) uniform Overlay {
    vec2 size;
    float u_time;
    float u_strength;
    vec4 options;
};
layout(location=0) out vec4 color;

#define u_progress u_strength
#define u_rows size.y
#define u_tint options.rgb
#define u_origin options.xy
#define u_cells (size / options.w)
// MENU_NOISE

vec4 shafts(vec2 v_texCoords) {
    const int samples = 48;
    vec2 uv = v_texCoords;
    vec2 march = (uv - u_origin) * (0.85 / float(samples));
    vec2 p = uv;
    float light = 0.0;
    float decay = 1.0;
    for (int i = 0; i < samples; i++) {
        p -= march;
        float haze = 0.5 + 0.5 * noise(p * 7.0 + vec2(u_time * 0.04, -u_time * 0.025));
        light += textureLod(u_texture, p, 0.0).r * haze * decay;
        decay *= 0.965;
    }
    light /= float(samples);
    vec4 here = textureLod(u_texture, uv, 0.0);
    float outside = 1.0 - smoothstep(0.05, 0.6, here.r);
    return vec4(1.0, 0.86, 0.62, clamp(light * outside * here.b * 1.6 * u_strength, 0.0, 0.3));
}

float hexDistance(vec2 p) {
    p = abs(p);
    return max(dot(p, vec2(0.8660254, 0.5)), p.y);
}
vec4 contacts(vec2 v_texCoords) {
    vec4 mask = textureLod(u_texture, v_texCoords, 0.0);
    if (mask.g < 0.02) {
        return vec4(0.0);
    }
    float roll = fract(v_texCoords.y * 3.0 - u_time * 0.08 + mask.a);
    float scan = (1.0 - smoothstep(0.0, 0.012, abs(roll - 0.5))) * 0.14
          + smoothstep(0.3, 0.5, roll) * step(roll, 0.5) * 0.03;
    vec2 cellUv = v_texCoords * u_cells;
    vec2 cell = floor(cellUv);
    float seed = hash(cell);
    float blip = 0.0;
    if (seed > 0.86) {
        vec2 spot = vec2(hash(cell + 17.0), hash(cell + 31.0)) * 0.16 + 0.42;
        float phase = fract(u_time / (3.0 + 3.0 * seed) + seed * 7.0);
        float d = hexDistance(cellUv - cell - spot);
        float contact = (1.0 - smoothstep(0.0, 0.5, phase)) * (1.0 - smoothstep(0.1, 0.145, d));
        float reach = 0.09 + 0.24 * smoothstep(0.0, 0.7, phase);
        float ripple = (1.0 - smoothstep(0.0, 0.035, abs(d - reach))) * (1.0 - smoothstep(0.1, 0.7, phase));
        blip = contact * 0.9 + ripple * 0.5;
    }
    return vec4(0.6, 1.0, 0.94, clamp(mask.g * (scan + blip) * u_strength, 0.0, 0.7));
}

vec4 projectArt(vec2 v_texCoords) {
    float p = u_progress;
    float settle = 1.0 - p;
    float open = smoothstep(0.0, 0.3, p);
    float gap = open - abs(v_texCoords.y - 0.5) * 2.0;
    if (gap < -0.004) {
        return vec4(0.0);
    }
    float frame = floor(u_time * 24.0);
    float row = floor(v_texCoords.y * u_rows / 3.0);
    float tear = step(0.93, hash(vec2(floor(v_texCoords.y * 18.0), frame)));
    float shift = (hash(vec2(row, frame)) - 0.5) * 0.012
          + tear * (hash(vec2(frame, row * 0.1)) - 0.5) * 0.08;
    vec2 uv = v_texCoords + vec2(shift * settle * settle, 0.0);
    float split = 0.008 * settle;
    vec3 art = vec3(textureLod(u_texture, uv + vec2(split, 0.0), 0.0).r, textureLod(u_texture, uv, 0.0).g,
          textureLod(u_texture, uv - vec2(split, 0.0), 0.0).b);
    float tinted = pow(settle, 1.5);
    vec3 holo = u_tint * (0.25 + dot(art, vec3(0.3, 0.59, 0.11)) * 1.5);
    vec3 colour = mix(art, holo, tinted * 0.85);
    float lines = 0.5 + 0.5 * sin(v_texCoords.y * u_rows * 1.4);
    colour *= 1.0 - 0.4 * tinted * lines;
    float rim = 1.0 - smoothstep(0.0, 0.006, abs(gap));
    colour += u_tint * rim * (1.0 - smoothstep(0.25, 0.4, p)) * 1.5;
    colour += u_tint * 0.12 * settle * noise(v_texCoords * vec2(4.0, 40.0) + vec2(0.0, u_time * 3.0));
    float flicker = mix(0.55 + 0.45 * step(0.2, hash(vec2(frame, 3.0))), 1.0, smoothstep(0.35, 0.8, p));
    float alpha = smoothstep(-0.004, 0.0, gap) * flicker * mix(0.75, 1.0, smoothstep(0.3, 0.9, p));
    return vec4(colour, clamp(alpha, 0.0, 1.0));
}

void main() {
    vec2 uv = gl_FragCoord.xy / size;
    // A zero cell size selects the reveal. Additive light leaves the underlying alpha unchanged.
    if (options.w == 0.0) {
        vec4 art = projectArt(uv);
        color = vec4(toLinear(art.rgb) * art.a, art.a);
    } else {
        vec4 screen = contacts(uv);
        vec3 glow = toLinear(screen.rgb) * screen.a;
        if (u_origin.x >= 0.0) {
            vec4 light = shafts(uv);
            glow += toLinear(light.rgb) * light.a;
        }
        color = vec4(glow, 0.0);
    }
}
