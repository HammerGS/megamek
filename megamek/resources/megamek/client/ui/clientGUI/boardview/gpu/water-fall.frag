#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Falling curtains and their rounded crests; the crest shares the pool material.
// water-uniforms
// water-lighting-functions
// biome-water-functions
// water-pool-functions
// water-sheet-functions
#ifdef authoredWaterFlag
uniform vec4 u_diffuseUVTransform;
#endif

void main() {
    // Capture before coverage rejection, shared by geometric facing and the reflected cloud-plane footprint.
    waterPositionDx = dFdx(v_cloudPosition);
    waterPositionDy = dFdy(v_cloudPosition);
    vec3 geometric = visibleFace(waterPositionDx, waterPositionDy, -viewDirection());
    vec3 surfaceNormal = normalize(v_normal);
    surfaceVariance = normalVariance(dFdx(surfaceNormal), dFdy(surfaceNormal));
    vec4 habitat, mixture;
    waterHabitat(habitat, mixture);
    vec3 tint = waterTint(mixture);
    bool procedural = u_waterMaterial.y > 0.5;
    vec2 uv = v_diffuseUV;
#ifdef authoredWaterFlag
    // Authored colour still scrolls in world height. Only the simulated flow reads flight time.
    uv.y -= u_diffuseUVTransform.y;
    vec2 artwork = vec2(uv.x * 5.0, u_diffuseUVTransform.y + v_cloudPosition.z / (17.32 * u_metre));
    vec3 authored = procedural ? vec3(0.0) : texture(u_diffuseTexture, artwork).rgb;
#else
    vec3 authored = vec3(0.0);
#endif
    WaterLighting illumination = waterLighting(false);
    float palette = u_waterMaterial.x, effects = u_waterEffects;
    vec3 view = -viewDirection();
    waterCoast = 0.0; // falling water is running water
    vec3 scatter = waterScatter(mixture), froth = waterFroth(mixture, tint);
    float drop = v_color.r;    // 0 where the sheet leaves the pool, 1 where it lands
    FallingWater stream = fallingWater(u_surfaceNoise, WATER_DETAIL, uv, dFdx(uv), dFdy(uv), v_color.rgb);
    float aerate = stream.air;
    float white = stream.white * mix(.35, 1.0, effects);
    float sheetRoughness = mix(.16, .45, aerate);
    // Preserve the geometric lip and volume-scattering normal; only the shared optical reflection frame is repaired.
    vec3 reflectionNormal = shadingNormal(surfaceNormal, geometric, view);
    sheetRoughness = antialiasedRoughness(sheetRoughness, surfaceVariance);
    // The crest's pool completes the illumination with the local lights, and mirrors them for the sheet too.
    vec3 sheetGlint;
    vec4 pool = waterPool(true, geometric, habitat, mixture, tint, authored, illumination, reflectionNormal,
          sheetRoughness, sheetGlint);
    float sheetFresnel = specularAlbedo(max(0.0, dot(reflectionNormal, view)), sheetRoughness, vec3(.02037)).r;
    vec3 sheetReflection = waterEnvironmentReflection(reflectionNormal, view, sheetRoughness, illumination);
    // Clear water pouring over the crest shows the pool's blue, lit through and mirroring the sky.
    vec3 glassPigment = procedural ? mix(waterShallows(palette), scatter, 0.35) * 1.1 : authored * tint;
    vec3 glass = materialReflectance(glassPigment * (.65 + .55 * stream.volume))
          * illumination.light * (1.0 - sheetFresnel) + sheetReflection;
    vec3 fallLight = illumination.whiteLight;
    // Only water still smooth mirrors a light: bubbles scatter the glint away as the sheet aerates.
    float glassy = (1.0 - aerate) * (1.0 - aerate);
#if defined(lightingFlag) && numDirectionalLights > 0
    vec3 sun = -u_dirLights[0].direction;
    float facingSun = dot(surfaceNormal, sun);
    // White water scatters light through its thickness: faces turned to the sun glow, and light passing through
    // lifts the shaded side. The glassy crest mirrors the sun in a bright line.
    fallLight = max(illumination.whiteLight, illumination.ambient + illumination.sunlight * (0.3 * max(sun.z, 0.0)
          + 0.7 * max(facingSun, 0.0) + 0.3 * max(-facingSun, 0.0)));
    glass += illumination.sunlight * float(dot(geometric, sun) > 0.0)
          * waterDirectReflection(reflectionNormal, sun, view, sheetRoughness) * glassy;
#endif
    glass += sheetGlint * glassy;
    // Between the streaks the water itself turns milky and opaque as bubbles fill it.
    glass = mix(glass, froth * fallLight * 0.8, aerate * 0.5);
    vec3 sheet = mix(glass, froth * fallLight * stream.light, white);
    float cover = mix(.54, .96, white) * stream.cover;
    cover *= 1.0 - smoothstep(.95, 1.0, drop) * .72;
    // Still level where it leaves the pool it keeps the pool's look; once it curves over, the fall's own.
    float lipping = procedural && drop < 0.5 ? smoothstep(0.88, 0.995, surfaceNormal.z) : 0.0;
    waterOutput(mix(vec4(sheet * cover, cover), pool, lipping));
}
