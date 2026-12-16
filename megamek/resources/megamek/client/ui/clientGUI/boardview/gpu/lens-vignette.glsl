// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Display-space gain, with the center at (0, 0) and each edge at +/-1.
float vignetteGain(vec2 edge, float strength) {
    return 1.0 - 0.045 * dot(edge, edge) * strength;
}
