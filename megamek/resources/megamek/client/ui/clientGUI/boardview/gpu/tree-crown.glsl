// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Vary the balance of warm and cool foliage using the placement's fixed rotation. The same rotation
// reaches all three meshes and the distant atlas, independent of camera, wind and draw order.
vec3 crownPigment(vec2 turn) {
    float warmth = turn.y;
    float value = .15 * turn.x * turn.y;
    return vec3(1.0 + value) + vec3(.19, .06, -.12) * warmth;
}

// Ease the bend in above the roots. The distant baked frame follows this curve at the crown centre.
float trunkBend(float heightMetres) {
    return heightMetres / (1.0 + heightMetres);
}

// The foliage generators put the stem at V >= .978 and the tip at .020. Snow damps the fast flutter.
float branchTip(float v, bool snow) {
    return smoothstep(.022, .98, 1.0 - v) * (snow ? .4 : 1.0);
}

// Rest-space waves travel across a crown. Bark and the base of each card follow the same continuous
// displacement. Only the loose ends flutter independently. The shear tilts the shading normal with the stem.
vec3 crownOffset(vec3 local, vec2 lean, vec4 waves, float tip, out vec2 shear) {
    vec3 q = local * waves.w;
    float bend = trunkBend(max(q.z, 0.0));
    float radius2 = dot(q.xy, q.xy);
    float branch = radius2 / (1.0 + radius2);
    vec2 pulse = sin(waves.xy + vec2(dot(q, vec3(.37, .53, -.42)), dot(q, vec3(-1.31, .79, .94))));
    vec2 along = lean * (waves.z * inversesqrt(max(dot(lean, lean), 1e-12)));
    vec2 across = vec2(-along.y, along.x);
    float twist = .005 * branch * pulse.x;
    float flutter = .004 * tip * pulse.y;
    vec2 flex = across * twist + along * flutter;
    // d(h * bend)/dh = bend * (2 - bend). Approximate the finer waves by their local tilt.
    shear = lean * (bend * (2.0 - bend)) + flex;
    return max(local.z, 0.0) * vec3(lean * bend + flex, waves.z * (.4 * twist + flutter));
}
