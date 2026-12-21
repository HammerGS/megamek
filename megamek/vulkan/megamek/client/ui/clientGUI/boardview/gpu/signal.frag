#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// FEED_COMMON

layout(binding=0) uniform sampler2D page;
layout(location=0) in vec4 ink;
layout(location=1) in vec2 uv;
layout(location=0) out vec4 color;

// UiSignalFeed's reception block follows the sprite viewport and mode.
layout(push_constant) uniform Signal {
    layout(offset=16) vec4 region;
    vec2 size;
    vec2 scan;
    vec4 tint;
    vec4 line;
    vec3 interruption;
    float boot;
    vec2 staticLevel;
    float tick;
    float snowFrame;
    float bar;
    float voice;
    float roughness;
    float flicker;
};

void main() {
    vec2 span = region.zw - region.xy;
    vec2 local = (uv - region.xy) / span;
    vec2 pixel = local * size;
    float loss = 1.0 - boot;
    float snow = 1.0 - smoothstep(.1, .8, boot);
    vec3 rgb;
    float alpha = 1.0;

    // Full static needs no portrait reads. Clean channels need only one.
    if (snow < 1.0) {
        vec2 at = local;
        if (loss > 0.0) {
            at.y = fract(at.y + .8 * loss * loss);
            at.x += (hash(vec2(floor(pixel.y / 3.0), snowFrame)) - .5) * .12 * loss * loss;
        }
        bool band = pixel.y >= interruption.x && pixel.y < interruption.y;
        if (band) { at.x += interruption.z / size.x; }

        // Sample inside this portrait even when the adjacent atlas cell contains another face.
        vec2 inset = .5 * min(abs(span), 1.0 / vec2(textureSize(page, 0)));
        vec2 lo = min(region.xy, region.zw) + inset;
        vec2 hi = max(region.xy, region.zw) - inset;
        vec2 here = region.xy + span * at;
        vec4 art = textureLod(page, clamp(here, lo, hi), 0.0);
        float split = (roughness * 1.5 + loss * 6.0) / size.x;
        if (split > 0.0) {
            vec2 shift = vec2(split * span.x, 0.0);
            art.r = textureLod(page, clamp(here + shift, lo, hi), 0.0).r;
            art.b = textureLod(page, clamp(here - shift, lo, hi), 0.0).b;
        }
        if (at.x < 0.0 || at.x > 1.0) { art = vec4(0.0, 0.0, 0.0, band ? 1.0 : 0.0); }
        alpha = max(art.a, snow);
        rgb = mix(art.rgb, tint.rgb, tint.a);
        if (loss > 0.0) {
            float luma = dot(art.rgb, vec3(.299, .587, .114));
            rgb = mix(rgb, tint.rgb * (.25 + luma * 1.5), loss * .7);
            rgb *= .15 + .85 * smoothstep(0.0, .06, at.y);
        }
        rgb *= 1.0 + voice * .18;
        if (bar >= 0.0) {
            float drift = local.y - bar;
            rgb += tint.rgb * exp(-drift * drift * 250.0) * (.05 + .1 * roughness);
        }
        rgb *= 1.0 - scan.y * step(scan.x - 1.0, mod(pixel.y, scan.x));
        if (staticLevel.x > 0.0) {
            vec2 cell = floor(pixel / vec2(6.0, 2.0));
            float fleck = step(1.0 - staticLevel.x, hash(cell + tick * vec2(1.0, .37)));
            rgb = mix(rgb, mix(tint.rgb, vec3(1.0), .5), fleck * staticLevel.y);
        }
        if (abs(pixel.y - interruption.x) < 1.0) { rgb = mix(rgb, line.rgb, line.a); }
    } else {
        rgb = vec3(0.0);
    }
    if (snow > 0.0) {
        float grain = hash(floor(pixel * .5) + snowFrame * vec2(1.7, .61));
        rgb = mix(rgb, grain * mix(vec3(1.0), tint.rgb + .3, .4), snow);
    }
    float radius = length((local - .5) * vec2(1.0, .85));
    rgb *= 1.0 - smoothstep(.35, .75, radius) * (.35 + .15 * roughness);
    alpha *= flicker * ink.a;
    color = vec4(toLinear(rgb * ink.rgb) * alpha, alpha);
}
