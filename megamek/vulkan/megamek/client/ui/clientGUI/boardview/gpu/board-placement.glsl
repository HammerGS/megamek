// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A static instance override can borrow the wind and scatter lanes. The other instances
// retain their compact upright transform, including the mirrored horizontal axis.
#define INSTANCE_AFFINE
bool fullPose(vec4 record) { return record.x < -16777216.0; }

float structureInk(vec4 record) {
    return fullPose(record) ? -float(floatBitsToUint(record.x) - 0xcc000000u) : record.x;
}

mat3 linearPose(vec4 place, vec4 turn, vec4 extra, vec4 record) {
    return mat3(place.w, turn.xyz, extra, record.z);
}

vec3 boardPoint(vec4 place, vec4 turn, vec4 extra, vec4 record, vec3 p) {
    if (fullPose(record)) { return linearPose(place, turn, extra, record) * p + place.xyz; }
    return placePoint(place, turn, p);
}

vec3 boardNormal(vec4 place, vec4 turn, vec4 extra, vec4 record, vec3 n) {
    if (fullPose(record)) { return transpose(inverse(linearPose(place, turn, extra, record))) * n; }
    return placeTurn(turn, n / placeScale(place, turn));
}
