// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Crust and bank use the same aligned color, relief, normal and heat maps. A bare crust board has no current field.
layout(binding=6) uniform sampler2DArray u_magmaField;
layout(binding=8) uniform sampler2DArray u_fullSizeColor;
layout(binding=9) uniform sampler2DArray u_fullSizeData;
#define u_magmaCoverage u_magmaParams.z
#define u_magmaLayers (vec4(u_magmaParams.w) * vec4(1.0, 3.0, 3.0, 3.0) + vec4(0.0, 0.0, 1.0, 2.0))
const float u_normalMaps = 1.0;
// CRUST_MATERIAL

// One triplanar evaluation per fragment, shared by the bank and crust slots on all slopes.
Volcanic crust;
vec4 solidSlots, bankSlots, crustCoverage, patches;
float bankHeat;
vec3 heat = vec3(0.0);

void prepareCrust(vec3 n, vec3 V) {
    vec3 p = world / u_boardScale.z;
    MagmaProjection projection = magmaProjectionFor(p);
    bool mixed = surface.w < 0.0;
    int palette = int(-1.0 - surface.w);
    ivec4 family = mixed ? (ivec4(palette) >> ivec4(6, 10, 14, 18)) & 15 : ivec4(int(round(tint.a)));
    solidSlots = vec4(greaterThanEqual(family, ivec4(u_magmaParams.x)));
    if (!any(greaterThan(solidSlots, vec4(0.0)))) { return; }

    bankSlots = vec4(equal(family, ivec4(u_magmaParams.y)));
    crustCoverage = mixed ? tint : vec4(1.0, 0.0, 0.0, 0.0);
    float shore = -.4;
    if (u_magmaFieldMap.x > 0.0 && any(greaterThan(bankSlots, vec4(0.0)))) {
        shore = magmaShore(magmaField(world.xy));
        crustCoverage = mix(crustCoverage, bankSlots, 1.0 - smoothstep(0.0, MAGMA_MARGIN, -shore));
    }
    bankHeat = magmaBankHeat(shore);
    crustCoverage /= max(dot(crustCoverage, vec4(1.0)), .00001);
    if (dot(crustCoverage, solidSlots) > 0.0) {
        crust = magmaSurface(projection, n, V, vec3(0.0), 1.0, vec4(0.0));
    }
    if (mixed) {
        // Match coverPatch. All four families see the same continuous contact field on the top and its walls.
        vec2 contact = (p.xy + p.z * vec2(.47, .29)) / 21.0;
        float strength = mix(1.5, 2.4, 1.0 - smoothstep(.35, .85, n.z));
        for (int i = 0; i < 4; i++) {
            if (crustCoverage[i] <= 0.0) { patches[i] = 0.0; continue; }
            vec2 uv = contact + float(family[i]) * vec2(.17, .31);
            patches[i] = (.5 + (textureLod(u_surfaceNoise, rainNoiseAt(uv), 0.0).r - .5) * .8) * strength;
        }
    }
}

vec3 crustFinish() { return vec3(crust.surface.b, crust.surface.g, 0.0); }
