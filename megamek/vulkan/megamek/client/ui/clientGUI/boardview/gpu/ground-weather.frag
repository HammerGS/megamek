// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
layout(push_constant) uniform Camera { mat4 pixelToWorld; };
layout(input_attachment_index=0, binding=0) uniform subpassInput depthImage;
layout(binding=1) uniform sampler2D u_layerNoise;
layout(location=0) flat in vec4 layer[8];
layout(location=0) out vec4 outColor;

#define u_groundBoard layer[0]
#define u_fog layer[1].xyz
#define u_haze layer[1].w
#define u_fogVariation layer[2].xyz
#define u_groundHollow layer[2].w
#define u_fogColor layer[3].xyz
#define u_maxOpacity layer[3].w
#define u_fogOffset layer[4].xy
#define u_sandOffset layer[4].zw
#define u_sand vec4(layer[5].x, layer[1].y, layer[5].zw)
#define u_space layer[5].y
#define u_sandWind layer[6]
#define u_noiseScale (.5 * u_sandWind.w)
#define u_sandLight layer[7].xyz
#define u_sandMaxOpacity layer[7].w
vec3 u_boundsMin, u_boundsMax;

// WEATHER

vec3 pointAt(float depth) {
    vec4 p = pixelToWorld * vec4(gl_FragCoord.xy, depth, 1.0);
    return p.xyz / p.w;
}

void main() {
    float depth = subpassLoad(depthImage).r;
    vec3 endpoint = pointAt(depth);
    // Use native reversed depth for positions. Only the plinth test needs the far-plane flag.
    bool plinth = groundBaseSide(endpoint, depth == 0.0 ? 1.0 : 0.0, u_fog.z);
    vec3 origin = pointAt(1.0);
    vec3 direction = normalize(pointAt(0.0) - origin);
    vec2 hex = u_groundBoard.zw;
    u_boundsMin = vec3(-hex.x, -(u_groundBoard.y + 1.0) * hex.y, u_fog.z);
    u_boundsMax = vec3((u_groundBoard.x + 1.0) * hex.x * .75, hex.y, u_sand.z + 3.0 * u_sand.y);
    vec4 sand = vec4(0, 0, 0, 1);
    if (u_sand.x > 0.0) sand = sandColumn(origin, direction, groundSegment(origin, endpoint, direction));
    if (plinth || (u_space > .5 && depth == 0.0)) discard;
    float fog = 0.0;
    if (u_fog.x + u_haze > 0.0) {
        u_boundsMax.z = u_fog.z + max((u_fog.y + u_fogVariation.x) * 3.0, u_haze > 0.0 ? u_fog.y * 6.0 : 0.0);
        vec2 segment = groundSegment(origin, endpoint, direction);
        if (segment.y > segment.x) fog = fogOpacity(origin, direction, segment);
    }
    // Sand lies under the fog. The loaded sRGB attachment blends this premultiplied layer in linear light.
    float alpha = 1.0 - sand.a * (1.0 - fog);
    if (alpha <= 0.0) discard;
    vec3 light = mix(sand.rgb, u_fogColor, fog);
    outColor = vec4(shoulder(light / alpha) * alpha, alpha);
}
