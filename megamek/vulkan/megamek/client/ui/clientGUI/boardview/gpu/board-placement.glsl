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

#ifdef VK_BOARD
// windRecord tags only affected crowns. The tilted vertical axis is enough to reconstruct
// the rotation about the foot because even four overlapping fronts lean less than pi/2.
mat3 crownRotation(vec4 record, inout vec4 waves, out vec2 lean) {
    vec2 x = unpackHalf2x16(floatBitsToUint(waves.z));
    vec2 y = unpackHalf2x16(floatBitsToUint(waves.w));
    lean = vec2(x.x, y.x);
    waves.zw = vec2(x.y, y.y);
    vec2 tilt = vec2(record.x - 4.0, record.w);
    float z = sqrt(max(0.0, 1.0 - dot(tilt, tilt)));
    vec2 crossTerm = tilt / (1.0 + z);
    return mat3(vec2(1.0, 0.0) - crossTerm * tilt.x, -tilt.x,
                vec2(0.0, 1.0) - crossTerm * tilt.y, -tilt.y, tilt, z);
}
#endif
