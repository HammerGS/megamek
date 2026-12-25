// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Analytic split-sum lighting with optional directional sky reflections.

#ifdef importedEnvironmentFlag
vec3 imageEnvironment(vec3 direction, float roughness) {
    float longitude = dot(direction.xy, direction.xy) > 1e-12 ? atan(direction.y, direction.x) : 0.0;
    vec2 uv = vec2(longitude / (2.0 * PI) + .5,
          acos(clamp(direction.z, -1.0, 1.0)) / PI);
    float level = clamp(roughness, 0.0, 1.0) * 5.0, low = floor(level), high = min(5.0, low + 1.0);
    vec2 a = vec2(mod(low, 3.0) * 130.0, 130.0 + floor(low / 3.0) * 66.0);
    vec2 b = vec2(mod(high, 3.0) * 130.0, 130.0 + floor(high / 3.0) * 66.0);
    // Pixel coordinates include the half-pixel interpolation across each tile's seam and pole gutters.
    vec2 pixel = .5 + uv * vec2(128.0, 64.0);
    vec3 first = environmentTable(a + pixel).rgb;
    if (low != level) first = mix(first, environmentTable(b + pixel).rgb, fract(level));
    return first * u_environmentGain;
}
#endif

vec2 integratedBrdf(float nv, float roughness) {
    // Karis 2014 analytic fit for the split sum.
    vec4 r = clamp(roughness, MIN_ROUGHNESS, 1.0) * vec4(-1.0, -.0275, -.572, .022) + vec4(1.0, .0425, 1.04, -.04);
    float a = min(r.x * r.x, pow(2.0, -9.28 * clamp(nv, 0.0, 1.0))) * r.x + r.y;
    return vec2(-1.04, 1.04) * a + r.zw;
}

vec3 specularAlbedo(float nv, float roughness, vec3 f0) {
    vec2 brdf = integratedBrdf(nv, roughness);
    return clamp(f0 * brdf.x + brdf.y, 0.0, 1.0);
}

// Single-scattering GGX loses the light that bounces more than once between microfacets: 1 - E of white light, most
// at rough grazing views. That light leaves as more of the same lobe, coloured by f0 (Fdez-Aguera 2019), so rough
// metals, which have no diffuse layer to take it, no longer darken.
vec3 specularMultiscatter(float nv, float roughness, vec3 f0) {
    vec2 brdf = integratedBrdf(nv, roughness);
    float white = max(1e-4, brdf.x + brdf.y);
    return 1.0 + f0 * ((1.0 - white) / white);
}

vec3 averageSpecularAlbedo(float roughness, vec3 f0) {
    return f0 + (1.0 - f0) / 21.0;
}

// A reciprocal matte layer spends exactly the energy left by GGX. For white reflectance its hemispherical
// integral plus the specular lobe is one; no extra grazing-angle light is created by adding Lambert to Fresnel.
vec3 diffuseReflectance(vec3 normal, vec3 light, vec3 view, float roughness, vec3 f0) {
    float nl = max(0.0, dot(normal, light)), nv = max(0.0, dot(normal, view));
    if (nl <= 0.0 || nv <= 0.0) return vec3(0.0);
    vec3 outgoing = 1.0 - specularAlbedo(nv, roughness, f0);
    vec3 incoming = 1.0 - specularAlbedo(nl, roughness, f0);
    return outgoing * incoming / max(vec3(.0001), 1.0 - averageSpecularAlbedo(roughness, f0)) * nl;
}

// Radiance of a GGX-filtered analytic sky/ground environment. N=V=R is the usual split-sum approximation.
vec3 environmentRadiance(vec3 direction, float roughness, vec3 ground, vec3 fallbackSky) {
#ifdef importedEnvironmentFlag
    if (u_environmentGain >= 0.0) return imageEnvironment(direction, roughness);
#endif
    fallbackSky *= .9; // Level with the prefiltered sky's mean over a board's lit ground.
    return mix(ground, fallbackSky, clamp(direction.z * .5 + .5, 0.0, 1.0));
}

vec3 environmentSpecular(vec3 normal, vec3 view, float roughness, vec3 f0, vec3 ground, vec3 fallbackSky) {
    if (dot(normal, view) <= 0.0) return vec3(0.0);
    roughness = clamp(roughness, MIN_ROUGHNESS, 1.0);
    return environmentRadiance(reflect(-view, normal), roughness, ground, fallbackSky)
          * specularAlbedo(max(0.0, dot(normal, view)), roughness, f0);
}
