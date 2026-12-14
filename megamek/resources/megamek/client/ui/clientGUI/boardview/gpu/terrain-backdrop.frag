#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Low-atmosphere sky cells keep their continuous native sky artwork. SPACE has no rendered plane.
in vec3 v_cloudPosition;
uniform float u_backdropHexWidth;
uniform vec2 u_waterDrift;
uniform vec3 u_backdropLight;
layout(location = 0) out vec4 fragColor;

// BACKDROP_CLOUDS

void main() {
    vec2 board = v_cloudPosition.xy / max(u_backdropHexWidth, 0.001);
    float footprint = max(length(dFdx(board)), length(dFdy(board)));
    fragColor = vec4(backdropClouds(board, footprint, u_backdropLight), 1.0);
}
