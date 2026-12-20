// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Smooth, non-periodic coordinate warping breaks the mirrored grid with one texture lookup.
vec2 damageHash(vec2 cell) {
    vec2 p = fract(cell * vec2(0.3183099, 0.3678794));
    p += dot(p, p.yx + vec2(17.17, 37.73));
    return fract(vec2(p.x * p.y, (p.x + p.y) * (p.y + 0.19)));
}

vec2 damageUV(vec2 uv) {
    vec2 cell = floor(uv * 0.5);
    vec2 f = fract(uv * 0.5);
    f = f * f * (3.0 - 2.0 * f);
    vec2 warp = mix(mix(damageHash(cell), damageHash(cell + vec2(1, 0)), f.x),
                    mix(damageHash(cell + vec2(0, 1)), damageHash(cell + vec2(1, 1)), f.x), f.y);
    return uv + (warp - 0.5) * 1.5;
}

vec3 paintedPlate(vec3 paint, vec3 plate, vec3 mean, vec3 vertex, float exposedMetal) {
    // Opaque paint keeps the plate's shading relative to its mean. Only chipped areas show bare metal.
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    float tone = dot(plate, luma) / max(dot(mean, luma), 1e-4);
    return mix(paint * tone, plate * vertex, smoothstep(.2, .84, exposedMetal));
}
