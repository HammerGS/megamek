// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
#ifndef SHADOW_PASS
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 shape;
#endif
layout(location=14) in vec4 origin;
layout(location=15) in vec4 basisX;
layout(location=13) in vec4 basisY;
layout(location=12) in vec4 basisZ;

#ifndef SHADOW_PASS
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec3 pigment;
layout(location=4) out vec3 relative;
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;
layout(location=7) flat out vec3 token; // token layer, -1 plain, -2 rig, -3-layer pattern. Then mode and heat.

layout(location=8) flat out ivec2 layers;
layout(location=9) out vec3 damage;
layout(location=10) flat out vec3 paint;
layout(std430, binding=14) readonly buffer UnitMaterials { vec4 u_unitMaterials[]; };

vec2 patternUV(float degrees, vec2 paint) {
    // shape.xyz is the EID rest position. Reconstruct unit-material.vert's three projections.
    vec2 uv = shape.w == -3.0 ? vec2(shape.y, 1.0 - 2.0 * shape.z)
            : shape.w == -2.0 ? vec2(shape.x, 1.0 - 2.0 * shape.z) : vec2(shape.x, -shape.y);
    float angle = radians(degrees);
    float c = cos(angle), s = sin(angle);
    vec2 aspect = vec2(paint.y, 1.0);
    return 0.5 + (mat2(c, s, -s, c) * (uv * aspect)) * (0.5 * paint.x) / aspect;
}

#endif
invariant gl_Position;
void main() {
    vec3 x = basisX.xyz, y = basisY.xyz, z = basisZ.xyz;
    vec3 placed = origin.xyz + mat3(x, y, z) * position;
    vec4 p = vec4(placed, 1.0);
    vec3 light = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
#ifdef SHADOW_PASS
    // Sensor glyphs and tactical icons have no physical shadow.
    vec4 clip = vec4(light, 1.0);
    if (basisX.w > 0.0) { clip.z = -2.0; }
#else
    world = placed;
    // Cofactors handle nonuniform scaling and tipped tokens. Shading orients the visible side.
    direction = mat3(cross(y, z), cross(z, x), cross(x, y)) * normal;
    texCoord = uv;
    pigment = color.rgb;
    // Markers of a given kind share a mesh. The presented scene supplies the color per instance.
    bool marker = basisX.w == 4.0;
    if (marker) {
        pigment = toLinear(unpackUnorm4x8(uint(basisY.w)).bgr);
    }
    relative = shape.xyz;
    objectID = uint(basisZ.w);
    bool cap = shape.w >= 0.0 && (marker ? abs(normal.z) : normal.z) > 0.5;
    token = vec3(shape.w < 0.0 ? -2.0 : cap ? shape.w : -1.0, basisX.w, basisY.w);
    paint = vec3(1.0);
    layers = ivec2(-1, 0);
    damage = vec3(0.0);
    if (basisX.w < 0.0) {
        // VulkanUnitParts packs the joint, damage layer and paint type into the negative mode.
        int code = int(-1.0 - basisX.w);
        int joint = (code >> 6) * 2;
        int kind = code & 3;
        layers = ivec2(int(color.a), (code >> 2) & 15);
        token = vec3(-2.0, 0.0, 0.0);
        if (kind == 2) {
            vec2 pattern = u_unitMaterials[joint + 1].xy;
            vec2 settings = unpackHalf2x16(floatBitsToUint(basisY.w));
            relative.xy = patternUV(settings.y, vec2(settings.x, pattern.y));
            token.x = -3.0 - pattern.x;
        } else {
            vec3 rgb = toLinear(unpackUnorm4x8(uint(basisY.w)).bgr);
            if (kind == 0) { pigment *= rgb; }
            else { paint = rgb; }
        }
        // Painted plates and lamps use the unpainted vertex color too.
        if (kind == 1 || kind == 2) { token.y = -1.0; }
        if (kind == 3) { token.y = -2.0; }
        if (layers.y > 0) {
            vec4 t = u_unitMaterials[joint];
            vec3 n = abs(normal);
            vec2 local = n.x > n.y && n.x > n.z ? position.yz : n.y > n.z ? position.xz : position.xy;
            damage.xy = mat2(t.x, t.y, -t.y, t.x) * (local * .04) + t.zw;
            vec3 glass = color.rgb - toLinear(vec3(.21, .67, .73));
            damage.z = step(.000025, dot(glass, glass));
        }
    }
    lightPosition = light;
    vec4 clip = u_view * p;
#endif
    clip.y = -clip.y;
#ifdef SHADOW_PASS
    clip.z = (clip.z + clip.w) * 0.5;
#else
    if (basisX.w == 1.0) {
        // Walls and underside have their own vertices. Collapse those triangles for the flat icon.
        clip.z = cap ? mix(clip.w, clip.z, ICON_DEPTH) : -clip.w;
    }
#endif
    gl_Position = clip;
}
