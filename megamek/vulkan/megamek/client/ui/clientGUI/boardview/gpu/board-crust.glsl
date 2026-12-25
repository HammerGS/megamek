// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Crust and bank use the same aligned color, relief, normal and heat maps. A bare crust board has no current field.
layout(binding=6) uniform sampler2DArray u_magmaField;
layout(binding=8) uniform sampler2DArray u_fullSizeColor;
layout(binding=9) uniform sampler2DArray u_fullSizeData;
#define u_magmaCoverage u_magmaParams.z
#define u_magmaLayers (vec4(u_magmaParams.w) * vec4(1.0, 3.0, 3.0, 3.0) + vec4(0.0, 0.0, 1.0, 2.0))
#define u_magmaCrustLayers u_magmaLayers
// CRUST_MATERIAL

// One triplanar evaluation per fragment, shared by the bank and crust slots on all slopes.
Volcanic crust;
vec4 solidSlots, bankSlots, crustCoverage;
float bankHeat;
vec3 heat = vec3(0.0);

void crustFamilies(ivec4 family) {
    solidSlots = vec4(greaterThanEqual(family, ivec4(u_magmaParams.x)));
    bankSlots = vec4(equal(family, ivec4(u_magmaParams.y)));
}

void prepareCrust(vec3 n, vec3 V) {
    vec3 p = world / u_boardScale.z;
    MagmaProjection projection = magmaProjectionFor(p);
    bool mixed = surface.w < 0.0;
    int palette = int(-1.0 - surface.w);
    ivec4 family = mixed ? terrainFamilies(palette) : ivec4(int(round(tint.a)));
    crustFamilies(family);
    if (!any(greaterThan(solidSlots, vec4(0.0)))) { return; }

    // A helper pixel outside the triangle can extrapolate a negative bank weight. Do not let it
    // cancel a positive crust slot and skip the normal needed by the adjacent specular derivative.
    crustCoverage = mixed ? max(tint, vec4(0.0)) : vec4(1.0, 0.0, 0.0, 0.0);
    float shore = -.4;
    if (u_magmaFieldMap.x > 0.0 && any(greaterThan(bankSlots, vec4(0.0)))) {
        shore = magmaShore(magmaField(world.xy));
        // Cold rock runs farther across some patches of ground. Break up both
        // the vertex-painted band and the inner rim, preserving all other ratios.
        float apron = .47 * biomeNoise(p.xy / 7.4) + .32 * biomeNoise(p.xy / 2.7)
              + .21 * biomeNoise(p.xy / .52);
        float shelf = smoothstep(.29, .70, apron);
        float extent = MAGMA_MARGIN * mix(.16, 1.47, shelf);
        crustCoverage *= 1.0 + bankSlots * mix(-.89, .78, shelf);
        crustCoverage = mix(crustCoverage, bankSlots, 1.0 - smoothstep(0.0, extent, -shore));
    }
    bankHeat = magmaBankHeat(shore);
    crustCoverage /= max(dot(crustCoverage, vec4(1.0)), .00001);
    if (dot(crustCoverage, solidSlots) > 0.0) {
        crust = magmaSurface(projection, n, V, vec3(0.0), 1.0, vec4(0.0));
        crust = magmaRind(crust, projection, n, shore);
    }
}

vec3 crustFinish() { return vec3(crust.surface.b, crust.surface.g, 0.0); }
