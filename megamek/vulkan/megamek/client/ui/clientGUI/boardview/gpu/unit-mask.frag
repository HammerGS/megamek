// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=5) flat in uint objectID;
layout(location=7) flat in vec3 token;
layout(location=0) out uint owner;

void main() {
    // A marker keeps its tile ID for picking. Only the visibility mask needs its literal colour.
    owner = token.y == 4.0 ? 0x80000000u | uint(token.z) : objectID;
}
