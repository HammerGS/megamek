// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The ocean's spectrum at one instant (GpuOcean), for every cascade side by side. Each wave of the initial spectrum
// turns at the frequency deep water gives its length, so long swells outrun short chop. Water packs
// height + i*displacementX, then displacementY; lava retains slopeX + i*slopeY, then displacementX + i*displacementY.
// The same inverse transform handles both.
vec2 multiply(vec2 a, vec2 b) {
    return vec2(a.x * b.x - a.y * b.y, a.x * b.y + a.y * b.x);
}

vec4 oceanSpectrum(vec4 initial, vec2 k, float gravity, float loopFrequency, float time, bool water) {
    float magnitude = max(length(k), 1e-6);
    float phase = floor(sqrt(gravity * magnitude) / loopFrequency) * loopFrequency * time;
    // h0(k) turns clockwise, so its crests travel along k: the wind's direction, not against it.
    vec2 turn = vec2(cos(phase), sin(phase));
    vec2 height = multiply(initial.xy, vec2(turn.x, -turn.y)) + multiply(initial.zw, turn);
    vec2 rotated = vec2(-height.y, height.x);
    // Water's horizontal displacement is i*k/|k|*h: surface points gather toward each crest, sharpening it and
    // broadening the trough between. Lava keeps its original sense; its folds are not wind waves.
    vec2 shiftX = rotated * (k.x / magnitude), shiftY = rotated * (k.y / magnitude);
    // a + ib packs two fields whose spectra are Hermitian: after the transform, a is the real part and b the imaginary.
    if (water) {
        return vec4(height.x - shiftX.y, height.y + shiftX.x, shiftY);
    } else {
        vec2 slopeX = rotated * k.x, slopeY = rotated * k.y;
        return vec4(slopeX.x - slopeY.y, slopeX.y + slopeY.x, -shiftX.x + shiftY.y, -shiftX.y - shiftY.x);
    }
}
