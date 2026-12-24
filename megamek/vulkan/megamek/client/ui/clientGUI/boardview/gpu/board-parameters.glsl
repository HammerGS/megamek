// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(std140, binding=5) uniform Board {
#ifdef ICE_PASS
    vec4 u_iceMap; // Material coverage and freeboard, shared by the land and lake pipelines.
#else
    vec4 u_magmaFieldMap;
#endif
    vec4 u_magmaParams; // Molten repeat scale and emission, then crust repeat scale and array index.
    vec4 u_retention[3];
    vec4 u_lightGrid; // cell counts XY, cells per world unit, vector offset into u_surfaceData
    vec4 u_terrain[64];
    vec4 u_boardScale;
    vec4 u_waterExposureMap;
    vec3 u_skyVisibilityOrigin;
    float u_skyVisibilityStrength;
    vec4 u_skyVisibilityScale;
    vec4 u_seaWind; // Eased bearing XY, strength and storm gain.
    vec2 u_waterGust; // Scaled cosine and sine of the short-wave turn.
    vec2 u_prevailingDirection;
    vec2 u_waterDrift; // Integrated visual wind, continuous through changes of strength and bearing.
#ifdef SOIL_PASS
    float u_vegetationPhase; // The first word of padding before the std140 illumination vectors.
#elif defined(WATER_PASS)
    float u_groundPhase;
    float u_wakeEnabled;
#endif
    vec4 u_illumination[2];
    vec3 u_wind;
    float boardWetness;
    vec4 u_shadowCrop; // Light clip XY offset, scale, near weight.
    vec4 u_shadowBlend; // Focus in scaled light space and inner/outer radii.
    mat4 u_cloudProjection; // Zero for a clear or tactical sky.
    vec4 u_sprayPath[5]; // Pairs of XY displacements at half-second intervals.
    float boardNormals;
    float u_parallax;
    float u_reliefLayers;
    float boardFilters; // Bit 0 filters specular highlights. Bit 1 softens shadows with caster distance.
    float u_fallTime; // Accumulated seconds at standard gravity for currents, falls, spray and foam.
    float u_transmission; // Direct light through static coloured volumes.
    float u_reflectionRange; // World units, zero under tactical masks.
    float u_transportMix; // Interpolation between the two fixed-time slices. Negative for still basins.
    float u_wavePixels; // Projected hex width at unit clip W, zero for tactical and weightless views.
    float u_waterEffects;
    float u_bladePixels; // Hex pixels at unit clip W, zero when the ground carries the full sward.
    float u_daylight;
    vec4 u_aoDepth; // Far, near - far, pivot and reversed perspective scale.
    vec4 u_aoFootprint; // ZW give the constant and distance-scaled world footprint per pixel.
    float u_reflectionTop; // Highest opaque surface that can intersect a rising reflection ray.
    float u_searchlightCount;
    float u_gridShade;
    int u_lightFrame; // Offset to the visibility bits and moving light bins, zero if both are absent.
    mat4 u_reflectionView; // Extended opaque projection for off-screen water reflections.
    vec4 u_searchlights[3 * MAX_SEARCHLIGHTS];
    vec4 u_lightning; // Low end of the return stroke, exposed power.
    float u_environmentGain; // A negative gain uses the analytic sky.
    float u_detailTime; // Mesh transitions can outrun the scene clock during fast zooms.
#if defined(COVER_PASS) || defined(SOIL_PASS)
    vec4 u_coverLight[3];
    vec4 u_coverParams;
    vec2 u_groundLevels;
    vec2 u_cropKeep;
    vec2 u_cropFade;
    float u_soilSlot;
    float u_directionalSky;
    vec4 u_land[16];
    float u_mantleSlot;
    float u_gravelSlot;
    vec2 u_aridGravel; // sediment slot and family, shared by the floor and wall projections
    vec4 u_groundFamilies;
    float u_volcanoFamily;
    float u_desertCap;
    float u_desertSlot; // Dry earth and hardpan occupy the padding before u_cliffLayers.
    float u_hardpanSlot;
    vec4 u_cliffLayers[14]; // Ground, mantle, debris, exposed rock per natural family.
    vec4 u_floorLayers[12]; // Same coordinates and finish as u_terrain, indexed by ground family.
    vec4 u_fungalCrust;
    vec4 u_fungalRock;
    vec4 u_tundraLayers[4]; // Dry heath, fungal mat, mineral crust, wet sedge.
    vec4 u_mudMaterial;
    vec4 u_beachMaterial;
    float u_beachDirectory; // Vector offset to the per-hex shore ranges in u_surfaceData.
    float u_rootDirectory;  // Matching ranges for trees in meadows, negative when absent.
    float u_wallDirectory;  // Base segments of structures and courts, negative when absent.
#endif
};
#ifdef SOIL_PASS
// The board can switch between these pipelines when weather or tuning changes.
layout(constant_id=3) const bool dryLight = false;
layout(constant_id=4) const bool metalMaps = true;
layout(constant_id=5) const int altitudeLayers = 0;
const bool hasFloors = (altitudeLayers & 1) != 0;
const bool hasFungus = (altitudeLayers & 2) != 0;
const bool broadGrain = (altitudeLayers & 4) != 0;
#else
const bool dryLight = false;
#endif
#define u_filters (dryLight ? 0.0 : boardFilters)
#define u_normalMaps (dryLight ? 1.0 : boardNormals)
#define u_wetness (dryLight ? 0.0 : boardWetness)
#define u_specularAA float(int(u_filters) & 1)

// The six low bits are the main material slot, followed by four packed family IDs.
ivec4 terrainFamilies(int palette) {
    return (ivec4(palette) >> ivec4(6, 10, 14, 18)) & 15;
}

#if defined(COVER_PASS) || defined(SOIL_PASS)

// Profiled terrain has negative W (main slot) and negative X. Its YZ carry distances, never a mask layer.
// Restore the single-material fast path or the three secondary slots before rasterization.
vec4 terrainMaterial(vec4 m, float scale) {
    if (m.w >= 0.0 || m.x >= 0.0) { return m; }
    if (scale < 0.0) {
        // A natural wall encodes families instead of slots. The planting map needs their ground layers.
        int palette = int(-1.0 - m.w);
        ivec4 ids = terrainFamilies(palette);
        int mainSlot = (palette & ~63) | int(u_cliffLayers[ids.x].x);
#ifdef COVER_PASS
        return vec4(u_cliffLayers[ids.y].x, u_cliffLayers[ids.z].x, u_cliffLayers[ids.w].x, -1 - mainSlot);
#else
        // The color pass resolves each family into layers per fragment.
        return vec4(0.0, 0.0, 0.0, -1 - mainSlot);
#endif
    }
    if (m.x == -1.0) {
        vec4 entry = u_terrain[int(-1.0 - m.w)];
        return vec4(-1.0 - entry.z, entry.w, 0.0, entry.x);
    }
    int slots = int(-2.0 - m.x);
    return vec4(slots & 63, (slots >> 6) & 63, slots >> 12, m.w);
}
#endif
#ifdef COVER_PASS
#define u_light u_coverLight
#endif
