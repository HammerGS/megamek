// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
const float HEX_METRES = 30.0; // BoardRelief.metres, at any board scale.
const float WATER_COLUMN_METRES = 24.0; // Four levels in field.g, six metres per level.
// The current field and the signed history channels both use byte 128 for exact zero.
vec2 waterSigned(vec2 encoded) { return (encoded * 255.0 - 128.0) / 127.0; }

// Visual bottom drag: a shallow film carries slower, smaller ripples. Use the continuous optical column rather
// than the hex's depth label, so the motion eases over shelves and bars without another tile boundary.
vec2 waterSurfaceCurrent(vec4 field) {
    float depth = field.g * 4.0;
    return waterSigned(field.ba) * mix(.2, 1.0, smoothstep(.02, .45, depth));
}

// The curl of a signed stream function turns the water around each travelling core.
// Both transport and the rendered current use the same radius and smooth speed limit.
// At most 30% of the local speed: a passing eddy cannot send a jet back upriver.
const float WATER_PROBE_METRES = 1.15; // metres
vec2 waterSwirl(vec2 difference) {
    return vec2(-difference.y, difference.x) * (.90 * inversesqrt(1.0 + 9.0 * dot(difference, difference)));
}

// Spread reflected sunlight gradually as a channel steepens. Blend GGX alpha from the
// level-water footprint so the highlight has no sharp cutoff where a slope meets a pool.
float waterSlopeRoughness(float tilt, float base) {
    float levelShare = max(0.0, 1.0 - tilt / .30);
    return sqrt(mix(.70 * .70, base * base, levelShare * levelShare));
}

// One blend for wave suppression, current detail and shore response. Use the whole ordinary current's range
// (0.10 hex widths/s), so a river mouth uses the field's full spatial fade instead of switching near its still end.
// Still water's current comes back from the field a hair off zero (its byte through the filter): the floor makes its
// share exactly zero, so "flowing > 0.0" holds only where water runs.
float waterFlowShare(vec2 current) { return smoothstep(.001, .10, length(current)); }

// A wall holds a deep column right up to the edge. Subtract the depth that a
// sloping beach could have gained over the same distance from shore.
float riverWall(float depth, float shore) {
    // The depth filter spans both sides of the bank. A rocky edge can retain
    // only a quarter level in that field. Keep the strongest wash at the contact.
    return smoothstep(.105, .25, depth - 7.0 * max(0.0, shore)) * (1.0 - smoothstep(.0, .088, abs(shore)));
}
