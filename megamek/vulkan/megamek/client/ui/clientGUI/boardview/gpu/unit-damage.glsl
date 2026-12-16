// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Project damage from the dominant face in the original part's coordinates, including on a detached casualty.
vec2 unitDamageProjection(vec3 position, vec3 normal, vec4 transform) {
    vec3 n = abs(normal);
    vec2 local = n.x > n.y && n.x > n.z ? position.yz : n.y > n.z ? position.xz : position.xy;
    return mat2(transform.x, transform.y, -transform.y, transform.x) * (local * .04) + transform.zw;
}
