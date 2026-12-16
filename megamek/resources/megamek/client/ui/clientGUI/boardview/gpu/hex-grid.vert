#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One hexagon per tile (GpuHexGrid): the grid, or the Tactical View's ground layer with its style and arc codes.
// BOARD_HEX
#ifdef VK_BOARD
layout(location=0) in vec3 a_position;
layout(location=1) in vec2 a_corner;
layout(std430, set=0, binding=0) readonly buffer Cells { uvec4 cells[]; };
const int u_ground = 1;
#define GRID(n) layout(location=n)
#else
#define GRID(n)
in vec3 a_position;
in vec3 a_hex;
in vec4 a_style;
in vec4 a_overlay;
uniform mat4 u_projTrans;
uniform vec3 u_hexSize;
uniform int u_ground;
uniform vec2 u_planes;     // the ground layer's land plane, and the hex scale (one world unit of the art)
// OVERLAY_CONTRAST
#endif
GRID(0) out vec2 v_board;
GRID(1) out vec2 v_local;
GRID(2) flat out ivec3 v_style;
GRID(3) flat out vec4 v_overlay;
GRID(4) flat out float v_level;
GRID(5) flat out float v_ink;
GRID(6) flat out float v_space;
void main() {
#ifdef VK_BOARD
    uvec4 cell = cells[gl_InstanceIndex];
    vec3 a_hex = vec3(gl_InstanceIndex / rows, gl_InstanceIndex % rows, int(cell.z) >> 8);
    vec4 a_style = vec4(cell.xy, cell.z & 15u, (cell.z >> 4) & 1u);
    vec4 a_overlay = unpackUnorm4x8(cell.w) * 255.0;
    v_ink = 0.0;
    v_local = a_corner;
#else
    v_ink = u_ground == 0 && u_contrastEnabled > 0.0 ? overlayInk(a_hex.xy) : 0.0;
    v_local = a_position.xy * BOARD_HEX;
#endif
    // Captured hex elevations also keep the overhead grid aligned with perspective projection.
    vec3 center = vec3(a_hex.x * .75 + .5, -(a_hex.y + mod(a_hex.x, 2.0) * .5 + .5), a_hex.z);
    vec3 position = (center + a_position) * u_hexSize;
    v_style = ivec3(a_style.xyz + .5);
    v_space = a_style.w;
    if (v_space > .5) v_ink = .7;
    if (u_ground == 1) {
        // A liquid's marks lie a hair under its surface (BoardGeometry.waterZ), so a deck over it covers them; every
        // other mark lies on the plane above the board.
        bool liquid = (v_style.z & 8) != 0;
        position.z = liquid ? a_hex.z * u_hexSize.z - u_planes.y * 1.05 : u_planes.x;
    }
    v_board = position.xy / u_hexSize.x;
    v_overlay = a_overlay;
    v_level = a_hex.z;
    gl_Position = u_projTrans * vec4(position, 1.0);
#ifdef VK_BOARD
    gl_Position.y = -gl_Position.y;
#endif
}
