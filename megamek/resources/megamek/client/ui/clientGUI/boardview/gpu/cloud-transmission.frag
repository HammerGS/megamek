#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
in vec2 v_uv;
uniform vec4 u_cloudBounds;
uniform sampler2D u_cloudNoise;
uniform vec4 u_cloudWeather; // coverage, stratus fraction, extinction per world unit, world-to-noise scale
uniform float u_shadowStrength; // cover-dependent opacity cap, without changing cloud density or openings
uniform vec2 u_cloudLayer; // base, thickness
uniform vec3 u_cloudOffset; // integrated horizontal advection and slow evolution, in noise cells
uniform vec3 u_sunDirection;

// CLOUD_INTEGRATION

void main() {
    fragColor = cloudTransmissionAt(v_uv);
}
