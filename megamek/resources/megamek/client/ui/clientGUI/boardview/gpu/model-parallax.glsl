// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Use the original UV gradients throughout the march. Height is white at the surface.
float modelDepth(vec3 uv, vec2 ux, vec2 uy) {
#ifdef VK_BOARD
#ifdef THIN_LIGHTING
    if (clampedUV()) { return 1.0 - textureGrad(sampler2DArray(albedoMap, edgeFilter), uv, ux, uy).a; }
#endif
    return 1.0 - textureGrad(u_albedo, uv, ux, uy).a;
#else
    return 1.0 - textureGrad(u_modelHeight, uv.xy, ux, uy).r;
#endif
}

// Godot StandardMaterial3D relief, from maximum layers at grazing angles to minimum head-on.
// Retain the previous sample for the intersection so the final step needs no extra texture read.
vec2 modelParallax(vec3 uv, vec4 relief, vec3 view, vec3 tangent, vec3 bitangent, vec3 normal, vec2 ux, vec2 uy) {
    vec3 v = normalize(vec3(dot(view, tangent), dot(view, bitangent), dot(view, normal)));
    vec2 reach = v.xy * relief.xy;
    if (dot(reach, reach) <= .25 * max(dot(ux, ux), dot(uy, uy))) return vec2(0.0);
    float depth = modelDepth(uv, ux, uy);
    if (relief.w < 1.0) return -reach * depth;
    float layers = mix(relief.w, relief.z, abs(v.z));
    vec2 delta = reach / layers;
    vec2 shift = vec2(0.0);
    float current = 0.0, before = 0.0;
    for (int layer = 0; layer < 128 && current < depth; layer++) {
        before = depth - current;
        shift -= delta;
        depth = modelDepth(vec3(uv.xy + shift, uv.z), ux, uy);
        current += 1.0 / layers;
    }
    float after = depth - current;
    return after - before < -1e-6 ? mix(shift, shift + delta, after / (after - before)) : shift;
}
