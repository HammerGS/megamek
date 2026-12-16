// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
// DAMAGE_PROJECTION
layout(push_constant) uniform Pose {
    mat4 mvp;
    vec4 x, y, z;
    vec4 artwork;
};
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=0) out vec3 direction;
layout(location=1) out vec2 texCoord;
layout(location=2) out vec3 pigment;
layout(location=3) flat out vec2 layerOpacity;

void main() {
    gl_Position = mvp * vec4(position, 1.0);
    gl_Position.y = -gl_Position.y;
    direction = mat3(cross(y.xyz, z.xyz), cross(z.xyz, x.xyz), cross(x.xyz, y.xyz)) * normal;
    texCoord = uv * artwork.xy;
    pigment = color.rgb;
    layerOpacity = vec2(color.a > 0.5 ? artwork.z : -1.0, artwork.w);
    if (color.a < 0.0 && artwork.z >= 0.0) {
        texCoord = unitDamageProjection(position, normal, vec4(x.w, y.w, uv));
        layerOpacity.x = -2.0;
    }
}
