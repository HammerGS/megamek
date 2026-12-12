#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
in vec3 a_position;
in vec2 a_texCoord0;
out vec2 v_uv;

#ifdef VERTEX_SUN_VISIBILITY
uniform sampler2D u_depth;
uniform vec4 u_sunGlare;
out float v_sunVisibility;
// SUN_VISIBILITY
#endif

#ifdef VERTEX_BACKDROP
// ATMOSPHERE_GRADE
out vec3 v_backdrop;
#endif

void main() {
    v_uv = a_texCoord0;
    gl_Position = vec4(a_position, 1.0);
    #ifdef VERTEX_SUN_VISIBILITY
        v_sunVisibility = u_sunGlare.z > 0.0 ? sunVisibility() : 0.0;
    #endif
    #ifdef VERTEX_BACKDROP
        v_backdrop = u_backdropExposure > 0.0 ? backdropAt(a_texCoord0.y) : vec3(0.0);
    #endif
}
