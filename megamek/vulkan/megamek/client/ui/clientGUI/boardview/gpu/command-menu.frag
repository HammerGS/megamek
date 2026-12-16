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
#define texture2D(page, uv) textureLod(page, uv, 0.0)
// COMMAND_EFFECTS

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
