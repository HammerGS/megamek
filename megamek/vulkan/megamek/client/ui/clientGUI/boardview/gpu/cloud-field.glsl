// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(local_size_x=8, local_size_y=8) in;
layout(binding=0) uniform sampler2D u_cloudNoise;
layout(binding=1, rgba8) uniform writeonly image2D field;
layout(push_constant) uniform Layer {
    vec4 u_cloudBounds;
    vec4 u_cloudWeather;
    vec2 u_cloudLayer;
    float u_shadowStrength;
    vec3 u_cloudOffset;
    vec3 u_sunDirection;
};
// CLOUD_INTEGRATION

void main() {
    ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
    vec2 uv = (vec2(pixel) + .5) / vec2(imageSize(field));
    imageStore(field, pixel, cloudTransmissionAt(uv));
}
