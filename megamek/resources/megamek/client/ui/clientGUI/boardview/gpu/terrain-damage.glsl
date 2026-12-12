// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Authored luminance and transparency survive into the material; the source is not reduced to a soot silhouette.
void groundDamage(vec2 p, mat2 groundGradient, vec3 face, float grass, float exposed,
      inout vec3 albedo, inout vec3 normal, inout float cavity, inout Finish finish) {
    // A scar patch's draw takes its own image (scar-material.glsl); the receiver's own draw the ground's.
    vec4 scar = (u_surfaceScar > .5 ? surfaceScarMask : groundDamageAt(v_cloudPosition.xy, groundGradient * u_metre)) * exposed;
    float coverage = scar.r;
    // Keep the receiving material's grain at its own scale instead of covering it with a flat grey image.
    if (coverage <= 0.0) return;
    vec3 substrate = albedo;
    // Use the same unwrapped gradients captured before the terrain and coverage branches for the exposed soil.
    if (grass > .5) {
        substrate = materialTexel(u_sculptLayers.w, p / u_sculptTiles.w, groundGradient / u_sculptTiles.w).rgb;
    }
    // The authored broad char/debris pattern darkens that material; alpha supplies the irregular fade.
    scarMaterial(scar, face, substrate, u_normalMaps, albedo, normal, cavity, finish.roughness);
    // Churned soil and char keep none of the receiver's metallic, scattering or glow.
    coverFinish(finish, coverage);
}
