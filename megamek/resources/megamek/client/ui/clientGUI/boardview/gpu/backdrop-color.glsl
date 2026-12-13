// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The authored UI palette has a gamma-2.2 exposure response independent of lighting adaptation.
vec3 backdropColor(vec3 authored, float exposure) {
    return pow(shoulder(pow(max(authored, vec3(0.0)), vec3(2.2)) * exposure), vec3(1.0 / 2.2));
}

vec3 backdropGradient(vec3 horizon, vec3 sky, float height) {
    return mix(horizon, sky, smoothstep(0.0, 1.0, height));
}
