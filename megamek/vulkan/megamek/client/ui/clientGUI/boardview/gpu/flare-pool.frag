// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Illumination rounds' pools of light over the finished opaque scene (VulkanStarShells). The scene's depth finds the
// surface under each pixel; flare-light.frag's own arithmetic, baked in below, how much the flares light its hex. The
// scene's colour is brightened as the OpenGL board blends it: times (1 + light), plus a faint even lift.
#version 450
layout(std430, set=0, binding=0) readonly buffer Flares { float flares[]; };
layout(input_attachment_index=0, set=0, binding=1) uniform subpassInput u_depth;
layout(set=0, binding=2) uniform sampler2D u_color;
layout(push_constant) uniform Pool {
    mat4 u_inverseView;
    vec2 u_hexSize;
    float u_flareCount, u_lift;
    vec4 u_light;
};
layout(location=0) out vec4 outColor;

// COLOR_SPACE

// GpuStarShells.lightHexes, lightCenters and lightStrengths, six floats a flare.
vec3 flareHex(int index) { return vec3(flares[index * 6], flares[index * 6 + 1], flares[index * 6 + 2]); }
vec2 flareCenter(int index) { return vec2(flares[index * 6 + 3], flares[index * 6 + 4]); }
float flareStrength(int index) { return flares[index * 6 + 5]; }

// FLARE_LIGHT

void main() {
    float depth = subpassLoad(u_depth).r;
    // Zero is the reversed-depth clear value: the sky.
    if (depth <= 0.0) { discard; }
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(u_color, 0));
    vec4 surface = u_inverseView * vec4(uv * vec2(2.0, -2.0) + vec2(-1.0, 1.0), depth, 1.0);
    vec2 p = surface.xy / surface.w;
    ivec2 cell = hexAt(p);
    float light = 0.0;
    for (int index = 0; index < int(u_flareCount); index++) {
        light = max(light, flareLight(p, cell, index));
    }
    // The pass loads the original attachment. Leave unlit pixels in their exact encoded form.
    if (light <= 0.0) { discard; }
    vec4 scene = texelFetch(u_color, ivec2(gl_FragCoord.xy), 0);
    outColor = vec4(toLinear(scene.rgb) * (1.0 + u_light.rgb * light) + u_light.rgb * u_lift * light, scene.a);
}
