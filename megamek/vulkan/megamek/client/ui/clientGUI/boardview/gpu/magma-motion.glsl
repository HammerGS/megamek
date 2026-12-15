// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(binding=6) uniform sampler2DArray u_field;
layout(set=1, binding=0) uniform sampler2D convection;
layout(location=11) out float rise;

// The FFT already holds the horizontal spreading of the melt in metres. Divergence
// recovers the broad upwellings without a second transform or a screen-space pass.
float upwelling(vec2 p) {
    vec2 dx = vec2(1.6 / WAVE_METRES, 0.0);
    vec2 dy = dx.yx;
    float spread = textureLod(convection, p + dx, 0.0).z - textureLod(convection, p - dx, 0.0).z
                 + textureLod(convection, p + dy, 0.0).w - textureLod(convection, p - dy, 0.0).w;
    return .46 * spread;
}

float waveLift(vec4 p, vec4 patchData, vec4 contact) {
    rise = 0.0;
    float pixels = u_wavePixels / max(abs((u_view * p).w), 1.0);
    float amount = smoothstep(38.0, 108.0, pixels);
    if (amount <= 0.0 || (patchData.x < 0.0 && patchData.y < 0.0)) return 0.0;
    if (patchData.x > 0.0) {
        amount *= 1.0 - contact.r;
        if (amount <= 0.0) return 0.0;
        if (patchData.y < 0.0) {
            rise = -.68 * amount;
            return rise * u_boardScale.z;
        }
    }
    vec2 uv = p.xy * u_magmaFieldMap.xy + u_magmaFieldMap.zw;
    float bank = textureLod(u_field, vec3(uv, 0.0), 0.0).r;
    amount *= smoothstep(.514, .643, bank);
    if (amount <= 0.0) return 0.0;
    vec3 crust = liquidHistory(uv).rgb;
    float bulge = upwelling(p.xy / (u_boardScale.z * WAVE_METRES));
    // Compression carries a raised fold downstream. Strain opens a lower, hotter seam.
    // A trough may settle to the original waterline. Going lower exposes the shallow bed at the sill.
    float lift = clamp(.21 + .66 * bulge * (1.0 - .41 * crust.r) + .22 * crust.g - .14 * crust.b, 0.0, .55);
    rise = min(lift * amount, LAVA_LIFT);
    return rise * u_boardScale.z;
}
