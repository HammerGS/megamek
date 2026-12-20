#version 450
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec2 v_uv;
layout(location=1) in vec2 v_effect;
// Kind: 0 smoke, 1 blue jet flame, 1.25 missile exhaust, 2+ turbulent fire (integer seed plus age).
// LIGHT_MODEL
// PARTICLE_APPEARANCE

void main() {
    if (v_effect.x < 0.5) {
        fragColor = smokeParticle();
    } else if (v_effect.x > 1.5) {
        fragColor = fireParticle();
    } else {
        fragColor = jetParticle();
    }
}
