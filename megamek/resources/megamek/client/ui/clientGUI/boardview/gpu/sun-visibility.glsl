// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
float sunDepth(vec2 uv) {
    #ifdef VK_BOARD
        return float(textureLod(u_depth, uv, 0.0).r == 0.0);
    #elif defined(VERTEX_SUN_VISIBILITY)
        return textureLod(u_depth, uv, 0.0).r;
    #else
        return texture(u_depth, uv).r;
    #endif
}

// Every vertex sees the same source footprint, so interpolation preserves partial occlusion.
// Clamped depth at the viewport border also suppresses offscreen glow behind edge geometry.
float sunVisibility() {
    vec2 footprint = vec2(0.008 / u_sunGlare.w, 0.008);
    float visible = step(1.0, sunDepth(u_sunGlare.xy)) * 0.4;
    visible += step(1.0, sunDepth(u_sunGlare.xy + vec2(footprint.x, 0.0))) * 0.15;
    visible += step(1.0, sunDepth(u_sunGlare.xy - vec2(footprint.x, 0.0))) * 0.15;
    visible += step(1.0, sunDepth(u_sunGlare.xy + vec2(0.0, footprint.y))) * 0.15;
    visible += step(1.0, sunDepth(u_sunGlare.xy - vec2(0.0, footprint.y))) * 0.15;
    return visible;
}
