// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
vec2 patternUV(vec3 rest, vec3 n, vec2 settings, vec2 size) {
    vec2 uv = n.x > n.y && n.x > n.z ? vec2(rest.y, 1.0 - 2.0 * rest.z)
            : n.y > n.z ? vec2(rest.x, 1.0 - 2.0 * rest.z) : vec2(rest.x, -rest.y);
    float angle = radians(settings.y);
    float c = cos(angle), s = sin(angle);
    return 0.5 + (mat2(c, s, -s, c) * (uv * size)) * (0.5 * settings.x) / size;
}
