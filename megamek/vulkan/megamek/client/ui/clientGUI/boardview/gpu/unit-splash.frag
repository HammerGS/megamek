#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#define VK_BOARD
#define UNIT_SPLASH
// SPLASH_LIGHTING
layout(location=0) in vec2 uv;
layout(location=1) in vec2 effect;
layout(location=2) in vec4 tint;
layout(location=0) out vec4 fragColor;
layout(push_constant) uniform Light { layout(offset=64) vec3 sun; };

void main() {
    float seed = tint.r, age = tint.g;
    float opacity;
    float brightness;
    float stain;
    if (effect.x > 2.5) {
        // The small ballistic streaks need no noise samples.
        vec2 delta = vec2(uv.x, uv.y * 2.0 - 1.0);
        opacity = 1.0 - smoothstep(.13, 1.0, dot(delta, delta));
        brightness = 1.55;
        stain = .48;
    } else {
        bool sheet = effect.x < .5;
        bool mist = effect.x > 1.5;
        vec2 p = uv * (sheet ? vec2(1.9, 3.8) : vec2(2.2)) + vec2(seed * 39.0, seed * 11.0 - age * 1.7);
        float fold = effectNoise(p);
        float torn = effectNoise(p * 3.7 + fold);
        float grain = effectNoise(p * 12.3);
        float density = .49 * fold + .32 * torn + .19 * grain;
        if (sheet) {
            // Thin transparent windows between the thicker folds of the rising sheet.
            float side = abs(uv.x + .52 * (fold - .5)) + .36 * uv.y;
            float edge = 1.0 - smoothstep(.34, 1.02, side + .62 * (.5 - torn));
            opacity = edge * smoothstep(.0, .11, uv.y) * (1.0 - smoothstep(.65, 1.0, uv.y))
                  * smoothstep(.14, .54, density - age * .15);
        } else {
            float extent = 1.0 - smoothstep(.02, .99, dot(uv, uv) + .76 * (.5 - density));
            opacity = extent * smoothstep(.22, .66, density);
        }
        brightness = (.48 + 1.06 * density + .41 * grain) * (mist ? .78 : 1.0);
        stain = mist ? .14 : .52;
    }
    vec3 froth = waterFroth(waterPalette(round(tint.b * 3.0)), stain);
    fragColor = vec4(shoulder(froth * sun * brightness), effect.y * opacity);
}
