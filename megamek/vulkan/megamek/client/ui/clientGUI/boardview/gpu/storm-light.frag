// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(input_attachment_index=0, binding=1) uniform subpassInput depthImage;
layout(binding=2) uniform sampler2D u_color;
layout(push_constant) uniform Storm {
    mat4 pixelToWorld;
    vec3 impact;
    float span;
    float sheet;
    float age;
    float discharge;
    float grounded;
    vec2 origin;
    float seed;
};
layout(location=0) out vec4 outColor;
// LIGHT_MODEL

void main() {
    float depth = subpassLoad(depthImage).r;
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    vec4 p = pixelToWorld * vec4(gl_FragCoord.xy, depth, 1);
    vec3 world = p.xyz / p.w;
    vec3 cold = vec3(.44, .64, 1.0);
    vec3 light = inverseShoulder(toLinear(scene.rgb));
    // A broad, cool intracloud flash lifts sky and distant shadows. Preserve material contrast.
    vec2 size = vec2(textureSize(u_color, 0));
    vec2 offset = (gl_FragCoord.xy - origin * size) / size.y;
    float halo = exp2(-dot(offset, offset) * 8.0);
    float veil = .012 + .072 * halo;
    if (depth == 0.0) {
        // Light behind turbulent cloud edges breaks through in patches ahead of the ground stroke.
        vec2 cell = offset * vec2(4.5, 8.0) + seed;
        float column = .54 * effectNoise(cell) + .28 * effectNoise(cell * 2.1)
                     + .13 * effectNoise(cell * 4.3) + .05 * effectNoise(cell * 9.1);
        veil += (.12 + .95 * halo) * (1.05 - column);
    }
    light += sheet * cold * (veil + 1.24 * light);
    if (grounded > .5 && depth > 0.0) {
        vec3 r = (world - impact) / span;
        float d2 = dot(r, r);
        float flood = sheet / (.065 + 5.0 * d2);
        light += flood * cold * (.012 + light * .21);
        // Ionized air above the contact and the fast falloff of the ground corona.
        float plasma = discharge * .0012 / (d2 + .00008);
        float afterglow = max(0.0, sheet - discharge) * exp(-d2 * 1500.0);
        if (age > 0.0 && d2 < .025) {
            // A gust of backlit spray spreads over the receiver and dies away in the cooling air.
            vec2 gust = r.xy * (68.0 / (1.0 + 3.5 * age)) + seed;
            float mist = effectNoise(gust) * .64 + effectNoise(gust * 2.7) * .36;
            float front = (sqrt(d2) - .12 * sqrt(age)) / (.011 + .028 * age);
            light += cold * sheet * mist * mist * exp(-front * front) * 1.2;
        }
        light += plasma * vec3(.54, .67, 1.0) + afterglow * vec3(1.4, .54, .14);
    }
    outColor = vec4(shoulder(light), scene.a);
}
