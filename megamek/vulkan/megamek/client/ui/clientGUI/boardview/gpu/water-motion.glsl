// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(binding=6) uniform sampler2DArray u_field;
layout(binding=8) uniform sampler2DArray u_ocean;

// Follow only wavelengths the triangulation can carry. The short ripples stay in the normal map.
// Use the projected size at the shared vertex, independent of the chunk and its mesh LOD.
float waveLift(vec4 p, vec4 patchData, vec4 contact) {
    float pixels = u_wavePixels / max(abs((u_view * p).w), 1.0);
    // In calm air, keep the subpixel ripples in shading so submerged outlines stay covered.
    float visible = smoothstep(40.0, 90.0, pixels) * smoothstep(CALM_BREEZE, .22, u_waterWind.z);
    // A board cut follows its pool at the top. Its foot and the waterfall sheets stay anchored.
    if (visible <= 0.0 || patchData.x > 0.0 || (patchData.x < 0.0 && contact.g > .0001)) return 0.0;
    vec2 uv = (p.xy * patchData.y - patchData.zw) / vec2(textureSize(u_field, 0).xy);
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    vec4 fetch = waterFetch(p.xy);
    vec3 energy = waterWaveEnergy(p.xy, field, fetch);
    // A steep wall reflects the last short waves. Keep the response out of dry cuts, falls and slopes.
    float bank = (field.r * 2.0 - 1.0) * SHORE_RANGE;
    float wall = riverWall(field.g * 4.0, bank) * smoothstep(1.0, 12.0, dot(fetch, vec4(1.0)));
    if (energy.y <= 0.0 && energy.x <= 0.0 && wall <= 0.0) return 0.0;
    float spacing = max(3.5, 5.5 * pow(64.0 / pixels, .6));
    vec2 mip = max(vec2(0.0), log2(spacing * OCEAN_SIZE / WAVE_PATCHES.xy));
    vec2 metres = p.xy / u_metre;
    float swell = textureLod(u_ocean, vec3(metres / WAVE_PATCHES.x, 3.0), mip.x).b;
    float chop = textureLod(u_ocean, vec3(metres / WAVE_PATCHES.y, 1.0), mip.y).b;
    // Shoaling limits the trough before the shallow bed can break through it.
    float limit = min(WAVE_LIMIT, max(.01, .40 * field.g * 4.0 * u_levelHeight / u_metre));
    float height = swell * energy.x + chop * energy.y;
    if (wall > 0.0) {
        vec2 timing = coastTiming(p.xy / u_boardScale.x);
        height += wall * coastReach(timing) * (1.35 * coastSurge(timing.x + 14.0 * bank) - .45);
    }
    float ratio = height / limit;
    return height * inversesqrt(1.0 + ratio * ratio) * (u_metre * visible);
}
