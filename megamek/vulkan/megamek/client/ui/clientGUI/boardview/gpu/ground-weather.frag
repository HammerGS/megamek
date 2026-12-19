// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
#define VK_BOARD
// DEPTH_CUES
layout(std430, binding=3) readonly buffer Focus { float distanceFromPivot; };
layout(location=15) in vec2 edge;
layout(input_attachment_index=0, binding=0) uniform subpassInput depthImage;
layout(binding=1) uniform sampler2D u_layerNoise;
layout(binding=2) uniform sampler2D u_depth;
layout(set=1, binding=0) uniform sampler2D u_geometryShadow;
layout(location=0) flat in vec4 layer[15];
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
#define u_noiseScale (.5 / u_groundBoard.z)
#define u_sandLight layer[7].xyz
#define u_sandMaxOpacity layer[7].w
vec3 u_boundsMin, u_boundsMax;
#define cloudVolumeFlag
#define u_cloudProjection mat4(vec4(layer[8].x, 0, 0, 0), vec4(0, layer[8].y, 0, 0), \
    vec4(layer[8].zw, layer[9].x, 0), vec4(layer[9].yzw, 1))
#define u_sunColor layer[12].rgb
#define u_rays layer[12].w
#define u_sunDirection normalize(-lightDepth.xyz)
#define u_shadowStrength layer[13].x
#define u_sunGlare layer[14]
#define u_glareColor (u_sunColor / max(1e-8, max(max(u_sunColor.r, u_sunColor.g), u_sunColor.b)))
#define v_uv (edge * .5 + .5)

// WEATHER

float sunlight(vec3 position) {
    float light = cloudTransmission(position);
    if (u_shadowStrength <= 0.0 || light <= 0.0) return light;
    vec4 p = vec4(position, 1.0);
    vec3 clip = vec3(dot(layer[10], p), dot(layer[11], p), dot(lightDepth, p));
    if (any(greaterThanEqual(abs(clip), vec3(1.0)))) return light;
    // The wide map has ordinary depth and an inverted Y axis. Use the same one-world-unit
    // bias toward the sun as the OpenGL air column, independent of the board's extent.
    vec3 uv = clip * vec3(.5, -.5, .5) + .5;
    float reference = uv.z - .5 * length(lightDepth.xyz);
    float visible = step(reference, textureLod(u_geometryShadow, uv.xy, 0.0).r);
    return light * mix(1.0, visible, u_shadowStrength);
}

vec3 pointAt(float depth) {
    vec4 p = pixelToWorld * vec4(gl_FragCoord.xy, depth, 1.0);
    return p.xyz / p.w;
}

vec4 weather(float depth) {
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
    if (plinth || (u_space > .5 && depth == 0.0)) return vec4(0.0);
    float fog = 0.0;
    if (u_fog.x + u_haze > 0.0) {
        u_boundsMax.z = u_fog.z + max((u_fog.y + u_fogVariation.x) * 3.0, u_haze > 0.0 ? u_fog.y * 6.0 : 0.0);
        vec2 segment = groundSegment(origin, endpoint, direction);
        if (segment.y > segment.x) fog = fogOpacity(origin, direction, segment);
    }
    // Sand lies under the fog. The loaded sRGB attachment blends this premultiplied layer in linear light.
    float alpha = 1.0 - sand.a * (1.0 - fog);
    vec3 light = mix(sand.rgb, u_fogColor, fog);
    if (u_rays > 0.0 && depth > 0.0 && alpha < u_maxOpacity) {
        u_boundsMax.z = layer[13].w;
        sunShafts(origin, direction, groundSegment(origin, endpoint, direction), light, alpha);
    }
    if (alpha <= 0.0) return vec4(0.0);
    return vec4(shoulder(light / alpha) * alpha, alpha);
}

void main() {
    float depth = subpassLoad(depthImage).r;
    vec4 color = vec4(0.0);
    if (haze.a > 0.0 && depth > 0.0) {
        float behind = pivotDistance(depth) - distanceFromPivot;
        float alpha = haze.a * (1.0 - exp(-max(behind, 0.0) * lens.x));
        color = vec4(shoulder(haze.rgb) * alpha, alpha);
    }
    if (lens.z > 0.0) {
        vec4 air = weather(depth);
        color = air + (1.0 - air.a) * color;
    }
    if (u_sunGlare.z > 0.0) color.rgb += shoulder(sunGlare());
    if (lens.w > 0.0) {
        // Approximate the display-space vignette in linear light within the same blend.
        float gain = pow(vignetteGain(edge, lens.w), 2.2);
        color = vec4(color.rgb * gain, 1.0 - (1.0 - color.a) * gain);
    }
    if (color.a <= 0.0 && u_sunGlare.z <= 0.0) discard;
    outColor = color;
}
