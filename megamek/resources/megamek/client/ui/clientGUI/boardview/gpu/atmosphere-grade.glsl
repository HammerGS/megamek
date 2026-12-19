// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// COLOR_SPACE
// TONE_CURVE

// A whiteout across the whole view, with a round glare around the fireball.
vec3 flashGlare(vec2 uv, vec4 flash, vec3 centre) {
    vec2 offset = (uv - centre.xy) * vec2(centre.z, 1.0);
    return flash.rgb * (.4 + 3.0 * exp(-dot(offset, offset) * flash.a));
}

#ifndef VK_BOARD
// BACKDROP_COLOR
uniform float u_exposure;
uniform float u_lightning;
uniform vec3 u_tint;
uniform float u_saturation;
uniform float u_nightVision; // rod vision's share in dim light (nightVision): none by day, most at full night
// User display adjustments. Zero offsets also keep isolated previews neutral without additional bindings.
uniform vec3 u_whiteBalanceShift;
uniform vec2 u_colorAdjust; // Saturation - 1, contrast - 1.

// The authored UI palette includes its historical gamma-2.2 EV/shoulder response. Map that display target
// into the current scene's linear domain, undoing only our final shoulder so it is applied exactly once later.
// This never transforms scene samples: surfaces, particles, weather and their alpha stay scene-linear.
vec3 backdropRadiance(vec3 authored, float exposure) {
    return inverseShoulder(toLinear(backdropColor(authored, exposure)));
}

uniform vec3 u_backdropSky;
uniform vec3 u_backdropHorizon;
uniform float u_backdropExposure; // Positive: UI-authored backdrop with user EV only. Zero: incident lighting sky.

// The UI's backdrop at a height on screen (0 bottom, 1 top), as scene radiance. It depends on that height alone: the
// board's composite takes it per vertex of its rows (atmosphere.vert, VERTEX_BACKDROP), not per pixel.
vec3 backdropAt(float height) {
    vec3 authored = backdropGradient(u_backdropHorizon, u_backdropSky, height);
    return backdropRadiance(authored, u_backdropExposure * (1.0 + u_lightning))
          / max(u_exposure * (1.0 + u_lightning), 1e-8);
}
#endif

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

#ifndef VK_BOARD
vec3 gradeScene(vec3 linear, float coverage) {
    linear *= u_exposure * (1.0 + u_lightning);
    // Sky colors already carry the time/cover palette; grade in proportion to scene coverage.
    vec3 graded = linear * u_tint;
    float luminance = dot(graded, vec3(0.2126, 0.7152, 0.0722));
    linear = mix(linear, mix(vec3(luminance), graded, u_saturation), coverage);
    return nightVision(linear, u_nightVision * coverage);
}
#endif

vec3 displayScene(vec3 linear) {
    // Apply to the complete image, including sky, weather and emissive heat, after the scenario's night grade.
    linear += linear * u_whiteBalanceShift;
    float luminance = dot(linear, vec3(0.2126, 0.7152, 0.0722));
    linear += (linear - vec3(luminance)) * u_colorAdjust.x;
    vec3 color = toDisplay(shoulder(linear));
    color = clamp(color + (color - 0.5) * u_colorAdjust.y, 0.0, 1.0);
    return color;
}
