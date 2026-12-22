// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Solid crust and cooled banks: occluding relief, stable plates and deep red fissures.
// Retain the solid fissures' existing emission; the thermal calibration applies to liquid only.
const vec3 MAGMA_CRACK_RADIANCE = vec3(.25, .022, .0015);
float magmaRepeatMetres() { return 12.0; }
vec2 magmaRelief(vec2 uv, vec2 dx, vec2 dy, vec4 surface, vec2 parallax) {
    // Measure the relief ray in screen pixels with the projection's full Jacobian. A grazing, anisotropic
    // footprint must not lose its resolved direction merely because its other direction is strongly minified.
    float layers = 12.0;
    // The derivative matrix's Frobenius norm bounds its largest stretch. Beyond this cheap bound the ray
    // spans at least six screen pixels, so it certainly needs the full budget; skip inversion on close crust.
    if (dot(parallax, parallax) < 36.0 * (dot(dx, dx) + dot(dy, dy))) {
        float determinant = abs(dx.x * dy.y - dx.y * dy.x);
        vec2 projected = vec2(parallax.x * dy.y - parallax.y * dy.x, dx.x * parallax.y - dx.y * parallax.x);
        float pixels = length(projected) / max(determinant, 1e-12);
        // Below half a pixel, a single height offset carries the complete aligned material. Where relief is
        // visible, march no farther than half a screen pixel per layer, up to the existing twelve-layer budget.
        if (pixels <= .5) return uv - parallax * (surface.r - .5);
        layers = clamp(ceil(pixels * 2.0), 2.0, 12.0);
    }
    vec2 stride = parallax / layers;
    uv += parallax * .5;
    float layer = 1.0;
    float previous = 1.0 - magmaTexel(MAGMA_SURFACE, uv, dx, dy).r;
    for (int step = 0; step < 12; step++) {
        uv -= stride;
        layer -= 1.0 / layers;
        float gap = layer - magmaTexel(MAGMA_SURFACE, uv, dx, dy).r;
        if (gap <= 0.0) {
            uv += stride * (-gap / max(previous - gap, .0001));
            break;
        }
        previous = gap;
    }
    return uv;
}

void plateGrain(inout Volcanic crust, vec2 uv, vec2 dx, vec2 dy) {
    // Finer weathering on the cooled surface follows each plate's projection.
    // Fade as the pores become too small to resolve and leave the hot cracks open.
    float footprint = max(length(dx), length(dy));
    float detail = 1.56 * smoothstep(.25, .48, crust.surface.r) * (1.0 - smoothstep(.0012, .009, footprint));
    if (detail > 0.0) {
        const mat2 crossed = mat2(.8, .6, -.6, .8);
        mat2 jacobian = crossed * 10.14;
        vec2 point = jacobian * uv + .16;
        vec2 du = jacobian * dx, dv = jacobian * dy;
        vec4 grit = magmaTexel(MAGMA_SURFACE, point, du, dv);
        float scatter = .96 * (grit.b - .745) + 2.9 * (grit.r - .533);
        crust.albedo *= 1.0 + detail * clamp(scatter + .15, -.56, .87);
        if (u_normalMaps > .5) {
            vec2 rough = (magmaTexel(MAGMA_NORMAL, point, du, dv).xy - .5) * crossed;
            crust.normal.xy += detail * rough;
        }
    }
}

Volcanic magmaLayer(vec2 uv, vec2 dx, vec2 dy, vec3 eye, vec3 skin) {
    return magmaSample(uv, dx, dy, eye, true);
}

mat3 magmaDomain(inout vec3 position) {
    // Bend the 12 m plate field within a few repeats, rather than translating a recognisable grid almost rigidly.
    // The bounded off-diagonal derivatives sum to less than one per row: the domain cannot fold over itself.
    // Keep its exact Jacobian so colour, parallax and normal relief still describe the same surface.
    vec3 phase = position.yzx * vec3(1.73, 1.57, 1.91) + position.zxy * .47 + vec3(.1, 1.3, 2.7);
    vec3 slope = .32 * cos(phase);
    position += .32 * sin(phase);
    return mat3(vec3(1.0, .47 * slope.y, 1.91 * slope.z),
          vec3(1.73 * slope.x, 1.0, .47 * slope.z), vec3(.47 * slope.x, 1.57 * slope.y, 1.0));
}

vec3 magmaHeatColor(float heat) {
    return mix(vec3(.55, .006, .0002), vec3(.95, .24, .004), heat * heat * heat);
}

vec3 magmaRadiance(Volcanic material, float bank, float strength) {
    return magmaEmission(material.heat * mix(.72, 1.0, bank), strength);
}

Volcanic magmaView(PatchView p, vec2 dx, vec2 dy, vec3 eye, vec3 skin) {
    eye.xy = p.turn * eye.xy;
    skin.xy = p.turn * skin.xy;
    Volcanic material = magmaLayer(p.uv.xy, p.turn * dx, p.turn * dy, eye, skin);
    // Rotate height gradients back into the common tangent plane before mixing the three views.
    material.normal.xy = transpose(p.turn) * material.normal.xy * (12.0 / magmaRepeatMetres())
          / max(material.normal.z, .15);
    material.normal.z = 0.0;
    return material;
}

Volcanic magmaPatch(vec2 uv, vec2 dx, vec2 dy, vec3 eye, vec3 skin) {
    // Vary the cooled plates without moving the projected fissures between frames.
    GroundPatch cells = groundPatch(vec3(uv, 0.0));
    Volcanic a = magmaView(cells.a, dx, dy, eye, skin);
    Volcanic b = magmaView(cells.b, dx, dy, eye, skin);
    Volcanic c = magmaView(cells.c, dx, dy, eye, skin);
    // At a patch boundary, the highest rock occludes a fissure underneath it.
    vec3 w = cells.weight * exp2(8.0 * (vec3(a.surface.r, b.surface.r, c.surface.r) - .5));
    w /= dot(w, vec3(1.0));
    return magmaMix(magmaMix(a, b, w.y / max(w.x + w.y, 1e-8)), c, w.z);
}
