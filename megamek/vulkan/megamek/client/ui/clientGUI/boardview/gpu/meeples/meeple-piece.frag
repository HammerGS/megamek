// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#include "color-space.glsl"
#include "light-model.glsl"
#include "tone-curve.glsl"

layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec3 relative;
layout(location=4) in vec2 patternUV;
layout(location=0) out vec4 outColor;
uniform sampler2D u_art;
uniform sampler2D u_pattern;
uniform sampler2D u_marker;
uniform vec4 u_style;
uniform vec3 u_wall;
uniform vec3 u_underside;
uniform vec3 u_eye;
uniform vec3 u_sun;
uniform vec3 u_direct;
uniform vec3 u_ambient;
uniform float u_exposure;

void main() {
    // The contour defines the cap's coverage. Its image is already painted, only the cut edges take camo.
    vec2 du = dFdx(texCoord), dv = dFdy(texCoord);
    vec2 pu = dFdx(patternUV), pv = dFdy(patternUV);
    vec2 stripe = 0.5 + relative.xy * vec2(0.5, -0.5);
    vec2 su = dFdx(stripe), sv = dFdy(stripe);
    vec3 pigment;
    if (direction.z > 0.5) {
        pigment = toLinear(textureGrad(u_art, texCoord, du, dv).rgb);
    } else if (direction.z < -0.5) {
        pigment = u_underside;
    } else {
        pigment = u_wall;
        if (u_style.x > 0.5) {
            vec2 mirrored = 1.0 - abs(mod(patternUV, 2.0) - 1.0);
            pigment = toLinear(textureGrad(u_pattern, mirrored, pu, pv).rgb);
        }
        if (u_style.y > 0.5) {
            vec4 mark = textureGrad(u_marker, clamp(stripe, 0.0, 1.0), su, sv);
            pigment = mix(pigment, toLinear(mark.rgb), mark.a);
        }
    }
    vec3 view = normalize(u_eye - world);
    vec3 n = normalize(direction);
    if (dot(n, view) < 0.0) { n = -n; }
    vec3 sky = hemisphere(u_ambient, u_direct * max(-u_sun.z, 0.0), GROUND_ALBEDO, n.z);
    vec3 diffuse = materialReflectance(pigment) * 0.96;
    vec3 reflection = pointReflectance(n, -u_sun, view, 0.85, vec3(0.04));
    vec3 lit = sky * (diffuse + 0.04) + u_direct * (diffuse * max(0.0, dot(n, -u_sun)) + reflection);
    vec3 linear = shoulder(lit * u_exposure);

    // Same rising edge and masked ghost as deployed board units, without sorting translucent faces.
    if (u_style.w < 1.0) {
        vec3 cell = floor(vec3(relative.xy * 0.5, relative.z) * 28.0);
        float noise = fract(sin(dot(cell, vec3(12.9898, 78.233, 37.719))) * 43758.5453) - 0.5;
        float past = u_style.w * 1.25 - 0.1 - relative.z + noise * 0.12;
        if (past < 0.0) { discard; }
        linear = mix(linear, vec3(0.45, 1.6, 1.9), 1.0 - smoothstep(0.0, 0.09, past));
    }
    if (u_style.z < 1.0) {
        float threshold = fract(52.982 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
        if (threshold >= u_style.z) { discard; }
    }
    outColor = vec4(toDisplay(linear), 1.0);
}
