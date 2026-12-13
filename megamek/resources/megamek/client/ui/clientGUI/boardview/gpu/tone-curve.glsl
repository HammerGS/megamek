// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Keep midtones and the authored palette unchanged below the knee. Roll highlights toward white per channel.
const float KNEE = 0.6;
vec3 shoulder(vec3 c) {
    c = max(c, vec3(0.0));
    if (all(lessThanEqual(c, vec3(KNEE)))) return c;
    return min(c, vec3(KNEE)) + (1.0 - KNEE) * (1.0 - exp(-max(c - KNEE, vec3(0.0)) / (1.0 - KNEE)));
}

// Undo the shoulder in linear space. A quantized white sample must still return a finite radiance.
vec3 inverseShoulder(vec3 target) {
    if (all(lessThanEqual(target, vec3(KNEE)))) return target;
    vec3 above = vec3(KNEE) - (1.0 - KNEE) * log(max((1.0 - target) / (1.0 - KNEE), vec3(1e-7)));
    return mix(target, above, step(vec3(KNEE), target));
}
