// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
const int bladeKind = COVER_KIND;
layout(location=0) in vec4 bladePoint;
layout(location=1) in ivec2 coverTile;
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 v_coverData;
layout(location=3) out vec3 pigment;
layout(location=4) flat out vec3 v_coverRoot; // xy in metres and the positive meadow level at the root
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;

layout(binding=11) uniform sampler2DArray u_surfaceNoise;
layout(set=1, binding=0) uniform sampler2D u_groundCover;
layout(set=1, binding=1) uniform usampler2D u_groundOwner;
layout(set=1, binding=2) uniform sampler2D u_groundHeight;

#define rainNoiseAt(uv) vec3(uv, 0.0)
#define u_projViewTrans u_view
#define u_coverShare u_coverParams.xy
#define u_detailScale u_coverParams.z
#define u_coverHexWidth u_boardScale.x
#define u_levelHeight u_boardScale.y
#define u_metre u_boardScale.z
#define u_worldMetre u_boardScale.z
#define CROP_HEX_METRES (u_coverHexWidth / u_metre)
#define CROP_KEEP u_cropKeep
#define CROP_FADE u_cropFade

// Match linear filtering even when the depth format supports nearest filtering only.
float groundHeight(vec2 uv) {
    vec2 size = vec2(textureSize(u_groundHeight, 0));
    vec2 p = uv * size - .5, f = fract(p);
    vec4 z = textureGather(u_groundHeight, (floor(p) + 1.0) / size).wzxy;
    float depth = mix(mix(z.x, z.y, f.x), mix(z.z, z.w, f.x), f.y);
    return u_groundLevels.x - depth * u_groundLevels.y;
}

// COVER_BLADES

void main() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    vec4 color;
    if (!grassBlade(bladePoint, world, direction, color)) { return; }
    vec2 uv = (v_coverRoot.xy * u_worldMetre - u_groundMap.xy) * u_groundMap.z;
    objectID = textureLod(u_groundOwner, uv, 0.0).r;
    if (objectID == 0u) { return; }
    pigment = color.rgb;
    vec4 p = vec4(world, 1.0);
    lightPosition = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    gl_Position = u_view * p;
    gl_Position.y = -gl_Position.y;
}
