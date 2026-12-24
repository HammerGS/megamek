// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Shared storage for materials, tree visibility, lights and the sparse ground damage directory.
layout(std430, binding=14) readonly buffer GroundChanges {
    vec4 u_shocks[4];
    vec3 u_groundDamageGrid;
    float u_activeShocks;
    vec2 u_groundDamageSize;
    vec2 u_groundScorch;
    int u_surfaceData[];
};
