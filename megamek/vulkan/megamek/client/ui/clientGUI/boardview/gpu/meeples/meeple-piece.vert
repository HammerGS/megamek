// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec3 relative;
layout(location=4) out vec2 patternUV;
uniform mat4 u_view;
uniform mat4 u_model;
uniform vec4 u_bounds;
uniform float u_height;
uniform vec4 u_patternRotation;

void main() {
    vec4 placed = u_model * vec4(position, 1.0);
    world = placed.xyz;
    direction = normalize(mat3(u_model) * normal);
    texCoord = uv;
    // Paint follows the token as it turns. The projection uses the board's dominant rest normal.
    relative = vec3((position.xy - u_bounds.xy) * u_bounds.zw, position.z / u_height);
    vec2 wall = vec2(abs(normal.x) > abs(normal.y) ? relative.y : relative.x, 1.0 - 2.0 * relative.z);
    patternUV = 0.5 + mat2(u_patternRotation.xy, u_patternRotation.zw) * wall;
    gl_Position = u_view * placed;
    gl_Position.y = -gl_Position.y;
    gl_Position.z = 0.5 * (gl_Position.w - gl_Position.z);
}
