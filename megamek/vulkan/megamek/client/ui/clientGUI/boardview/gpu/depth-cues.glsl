// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(push_constant) uniform Camera {
    mat4 pixelToWorld;
    vec4 projection; // far, near - far, pivot depth, perspective scale (zero in orthographic views)
    vec4 haze;       // exposed depth haze and its strength
    vec4 lens;       // inverse depth span, focus blend, scattering enabled, vignette enabled
};

// Linearize native reversed depth without subtracting a small value from one in flight.
float pivotDistance(float depth) {
    return (projection.w > 0.0 ? projection.w * projection.x / (depth + projection.w)
                               : projection.x + projection.y * depth) - projection.z;
}
