// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The water pipeline already uses the portable limit of sixteen sampled images. The six filtered HDR
// tiles share one compact read-only buffer, including the same interpolation gutters as the light atlas.
#define importedEnvironmentFlag
layout(std430, binding=20) readonly buffer Panorama {
    vec4 u_radiance[];
};

vec4 environmentTable(vec2 pixel) {
    const int stride = 3 * 130;
    ivec2 cell = ivec2(pixel);
    int k = (cell.y - 130) * stride + cell.x;
    vec2 t = fract(pixel);
    return mix(mix(u_radiance[k], u_radiance[k + 1], t.x),
          mix(u_radiance[k + stride], u_radiance[k + stride + 1], t.x), t.y);
}
