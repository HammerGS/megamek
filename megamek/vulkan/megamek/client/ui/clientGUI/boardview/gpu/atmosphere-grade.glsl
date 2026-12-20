// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// COLOR_SPACE
// TONE_CURVE

// A whiteout across the whole view, with a round glare around the fireball.
vec3 flashGlare(vec2 uv, vec4 flash, vec3 centre) {
    vec2 offset = (uv - centre.xy) * vec2(centre.z, 1.0);
    return flash.rgb * (.4 + 3.0 * exp(-dot(offset, offset) * flash.a));
}

// Night vision (the Purkinje shift): in dim light the eye's rods take over, which see no colour and favour blue-green.
// The night stays as bright as the light model makes it, for a readable board: a dim exposed pixel turns toward a cool
// blue-grey at its own luminance, while one with any bright channel (fires, lamps, flashes, coloured emitters) keeps
// the cones' colour.
vec3 nightVision(vec3 linear, float share) {
    linear = max(linear, vec3(0.0));
    float luminance = dot(linear, vec3(0.2126, 0.7152, 0.0722));
    share *= 1.0 - smoothstep(.05, .25, max(linear.r, max(linear.g, linear.b)));
    if (share <= 0.0) return linear;
    vec3 shifted = mix(linear, dot(linear, vec3(.04, .46, .50)) * vec3(.72, .90, 1.2), share);
    return shifted * (luminance / max(dot(shifted, vec3(0.2126, 0.7152, 0.0722)), 1e-6));
}

vec3 displayScene(vec3 linear) {
    // Apply to the complete image, including sky, weather and emissive heat, after the scenario's night grade.
    linear += linear * u_whiteBalanceShift;
    float luminance = dot(linear, vec3(0.2126, 0.7152, 0.0722));
    linear += (linear - vec3(luminance)) * u_colorAdjust.x;
    vec3 color = toDisplay(shoulder(linear));
    color = clamp(color + (color - 0.5) * u_colorAdjust.y, 0.0, 1.0);
    return color;
}
