// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(binding=6) uniform sampler2DArray u_field;
layout(set=1, binding=0) uniform sampler2D convection;
layout(std430, binding=14) readonly buffer MoltenContacts { vec4 pulses[]; };
layout(location=11) out vec4 motion; // Height, exposed heat and horizontal push in metres.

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
    motion = vec4(0.0);
    float pixels = u_wavePixels / max(abs((u_view * p).w), 1.0);
    float amount = smoothstep(38.0, 108.0, pixels);
    if (amount <= 0.0 || (patchData.x < 0.0 && patchData.y < 0.0)) return 0.0;
    if (patchData.x > 0.0) {
        amount *= 1.0 - contact.r;
        if (amount <= 0.0) return 0.0;
        if (patchData.y < 0.0) {
            motion.x = -.68 * amount;
            return motion.x * u_boardScale.z;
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
    int slot = int(patchData.w);
    int index = int(pulses[slot / 4][slot % 4]);
    while (index > 0) {
        vec4 area = pulses[index];
        vec4 force = pulses[index + 1];
        vec2 d = (p.xy - area.xy) * area.z;
        float r2 = dot(d, d);
        float t = max(0.0, 1.0 - r2);
        float weight = t * t;
        // Compact smooth support. The annulus peaks at r² = 1/3 and lags the strike.
        lift += weight * (force.x + 6.75 * r2 * force.y);
        motion.y += force.z * weight;
        motion.zw += force.w * weight * d;
        index = int(area.w);
    }
    motion.x = clamp(lift, 0.0, LAVA_LIFT);
    motion *= amount;
    return motion.x * u_boardScale.z;
}
