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
layout(location=11) out vec3 stripe;
layout(location=12) flat out vec4 transition;
layout(std430, binding=14) readonly buffer UnitMaterials { vec4 u_unitMaterials[]; };

vec2 patternUV(vec3 rest, vec3 n, vec2 settings, vec2 size) {
    // Same dominant rest-normal projection and pixel-space rotation as unit-material.vert.
    vec2 uv = n.x > n.y && n.x > n.z ? vec2(rest.y, 1.0 - 2.0 * rest.z)
            : n.y > n.z ? vec2(rest.x, 1.0 - 2.0 * rest.z) : vec2(rest.x, -rest.y);
    float angle = radians(settings.y);
    float c = cos(angle), s = sin(angle);
    return 0.5 + (mat2(c, s, -s, c) * (uv * size)) * (0.5 * settings.x) / size;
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
    if (basisX.w > 0.0 || basisZ.w < 0.0) { clip.z = -2.0; }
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
    objectID = uint(max(0.0, basisZ.w));
    transition = vec4(0.0);
    if (!marker && basisX.w != 3.0) {
        vec4 table = u_unitMaterials[0];
        float index = abs(basisZ.w) - table.z;
        if (index >= 0.0 && index < table.w) { transition = u_unitMaterials[int(table.y + index)]; }
    }
    bool cap = shape.w >= 0.0 && (marker ? abs(normal.z) : normal.z) > 0.5;
    token = vec3(shape.w < 0.0 ? -2.0 : cap ? shape.w : -1.0, max(0.0, basisX.w), basisY.w);
    paint = vec3(1.0);
    stripe = vec3(-1.0);
    layers = ivec2(-1, 0);
    damage = vec3(0.0);
    // Positive modes 1..4 are tokens. Thermal rigs start at 5 and use the same rest coordinates as paint.
    bool thermal = basisX.w >= 5.0;
    bool wall = shape.w >= 0.0 && abs(normal.z) < 0.5;
    if ((basisX.w < 0.0 && (shape.w < 0.0 || wall)) || thermal) {
        int code = thermal ? 0 : int(-1.0 - basisX.w);
        int joint = 1 + (thermal ? int(basisX.w) - 5 : code >> 6) * 6;
        int kind = code & 3;
        layers = ivec2(wall ? -1 : int(color.a), (code >> 2) & 15);
        token = vec3(-2.0, 0.0, 0.0);
        vec4 overlay = u_unitMaterials[joint + 5];
        if (wall) {
            texCoord = vec2(0.85, 0.0);
            if (kind != 0) { pigment = vec3(1.0); }
        }
        if (thermal || kind == 2 || (kind == 1 && overlay.x >= 0.0)) {
            vec4 projection = u_unitMaterials[joint + 1];
            vec3 n = normal;
            if (!wall) {
                vec4 a = u_unitMaterials[joint + 2], b = u_unitMaterials[joint + 3], c = u_unitMaterials[joint + 4];
                mat3 rest = transpose(mat3(a.xyz, b.xyz, c.xyz));
                relative = (rest * position + vec3(a.w, b.w, c.w)) * projection.xyz;
                n = mat3(cross(rest[1], rest[2]), cross(rest[2], rest[0]), cross(rest[0], rest[1])) * normal;
            }
            if (thermal) {
                token.yz = vec2(2.0, basisY.w);
            } else {
                stripe = vec3(0.5 + relative.xy * vec2(0.5, -0.5), overlay.x);
                if (kind == 2) {
                    vec2 size = u_unitMaterials[int(u_unitMaterials[0].x + projection.w)].xy;
                    vec2 settings = unpackHalf2x16(floatBitsToUint(basisY.w));
                    relative.xy = patternUV(relative, abs(n), settings, size);
                    token.x = -3.0 - projection.w;
                }
            }
        }
        if (!thermal && kind != 2) {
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
            damage.z = wall ? overlay.y : layers.y == 1 ? 1.0 : step(.000025, dot(glass, glass));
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
