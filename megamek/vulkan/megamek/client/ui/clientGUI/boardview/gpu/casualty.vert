// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The vertices retain the original material and rest coordinates even after a cut.
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 shape;
layout(location=14) in vec4 origin;
layout(location=15) in vec4 basisX;
layout(location=13) in vec4 basisY;
layout(location=12) in vec4 basisZ;
layout(std430, binding=14) readonly buffer UnitMaterials { vec4 u_unitMaterials[]; };

layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec3 pigment;
layout(location=4) out vec3 relative;
layout(location=5) flat out float opacity;
layout(location=6) out vec3 lightPosition;
layout(location=7) flat out vec3 token;
layout(location=8) flat out ivec2 layers;
layout(location=9) out vec3 damage;
layout(location=10) flat out vec3 paint;
layout(location=11) out vec3 stripe;

void main() {
    vec3 x = basisX.xyz, y = basisY.xyz, z = basisZ.xyz;
    world = origin.xyz + mat3(x, y, z) * position;
    vec4 p = vec4(world, 1.0);
    direction = mat3(cross(y, z), cross(z, x), cross(x, y)) * normal;
    lightPosition = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    gl_Position = u_view * p;
    gl_Position.y = -gl_Position.y;
    opacity = origin.w;
    texCoord = uv;
    pigment = color.rgb;
    relative = shape.xyz;
    layers = ivec2(int(color.a), 0);
    damage = vec3(0.0);
    paint = vec3(1.0);
    stripe = vec3(-1.0);

    // Same layer numbering and display modes as unit.frag. A burnt fragment has its own damage projection.
    token = vec3(shape.w, basisX.w, basisY.w);
    if (basisX.w == 2.0) { return; }
    if (shape.w == -1.0 && u_unitMaterials[0].x > 0.0) {
        layers.y = 1;
        damage = vec3(unitDamageProjection(position, normal, vec4(unpackHalf2x16(floatBitsToUint(basisZ.w)), uv)), 1.0);
    } else if (shape.w < -2.0) {
        float layer = -3.0 - shape.w;
        vec2 size = u_unitMaterials[int(u_unitMaterials[0].x + layer)].xy;
        relative.xy = patternUV(relative, abs(normal), unpackHalf2x16(floatBitsToUint(basisY.w)), size);
        token.y = -1.0;
    }
}
