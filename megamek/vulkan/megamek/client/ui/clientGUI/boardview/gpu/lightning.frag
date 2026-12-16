// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) noperspective in vec2 local;
layout(location=1) flat in vec4 shape;
layout(location=0) out vec4 outColor;
void main() {
    float cap = max(max(-local.x, local.x - shape.x), 0.0);
    float d = length(vec2(cap, local.y)) / shape.y;
    float core = exp2(-1.6 * d * d);
    float air = exp2(-.58 * d);
    // Limit the energy of overlapping caps on foreshortened segments.
    float weight = clamp(shape.x / (shape.y * 2.0 + cap * 2.0), .08, 1.0);
    vec3 color;
    if (shape.w < 0.0) {
        color = vec3(1.0, .66, .29) * core + vec3(.62, .18, .045) * air;
    } else {
        vec3 corona = mix(vec3(.28, .11, .74), vec3(.08, .33, .95), shape.w);
        vec3 center = mix(vec3(.34, .43, 1.0), vec3(.88, .96, 1.0), shape.w);
        color = center * core * 1.5 + corona * (air + .18 * exp2(-d * .20)) * weight;
    }
    float radius = shape.w < 0.0 ? 5.0 : 22.0;
    outColor = vec4(color * shape.z * (1.0 - smoothstep(.56 * radius, radius, d)), 1.0);
}
