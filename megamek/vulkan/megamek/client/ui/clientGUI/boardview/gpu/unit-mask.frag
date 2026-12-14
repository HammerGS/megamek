// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=5) flat in uint objectID;
layout(location=7) flat in vec3 token;
layout(location=0) out uint owner;

void main() {
    // Map symbols share the draw batch, but a tile ID must never become an outlined unit.
    if (token.y == 4.0) discard;
    owner = objectID;
}
