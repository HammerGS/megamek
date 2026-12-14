// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The metal word on a crystal carries the first plane vector and the five-bit count minus one.
vec4 rubyPlane(int face) {
    int at = 4 * ((int(surface.y) >> 5) + face);
    return intBitsToFloat(ivec4(u_surfaceData[at], u_surfaceData[at + 1], u_surfaceData[at + 2], u_surfaceData[at + 3]));
}

// Invert the rotation and the signed instance scale separately. Preserve world length along the local ray.
mat3 crystalVolume() {
    vec2 x = crystalFrame.xy / abs(crystalFrame.z);
    vec2 y = vec2(-crystalFrame.y, crystalFrame.x) / crystalFrame.z;
    return mat3(x.x, y.x, 0.0, x.y, y.y, 0.0, 0.0, 0.0, 1.0 / crystalFrame.w);
}
