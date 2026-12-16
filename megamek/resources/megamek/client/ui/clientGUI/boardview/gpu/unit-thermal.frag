#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// False-color sensor presentation, independent of paint and sunlight. Only the wireframe unit pass uses it.
layout(location = 0) out vec4 fragColor;
in vec3 v_thermalPosition;
uniform vec3 u_thermal; // captured heat intensity, bottom, inverse height
uniform vec4 u_thermalShape; // horizontal center and inverse half-extents; zero scale for formations
uniform vec4 u_cameraPosition;
#ifdef normalFlag
in vec3 v_normal;
#endif
#ifdef diffuseTextureFlag
in vec2 v_diffuseUV;
uniform sampler2D u_diffuseTexture;
#endif
#ifdef diffuseColorFlag
uniform vec4 u_diffuseColor;
#endif
#ifdef colorFlag
in vec4 v_color;
#endif
#ifdef blendedFlag
in float v_opacity;
#ifdef alphaTestFlag
in float v_alphaTest;
#endif
#endif

// UNIT_THERMAL

void main() {
    #ifdef normalFlag
        vec3 normal = normalize(v_normal);
    #else
        vec3 normal = normalize(cross(dFdx(v_thermalPosition), dFdy(v_thermalPosition)));
    #endif

    // Preserve the ordinary shader's silhouette, including sprite cutouts and translucent model parts.
    float alpha = 1.0;
    #ifdef blendedFlag
        alpha = v_opacity;
        #ifdef diffuseTextureFlag
            alpha *= texture(u_diffuseTexture, v_diffuseUV).a;
        #endif
        #ifdef diffuseColorFlag
            alpha *= u_diffuseColor.a;
        #endif
        #ifdef colorFlag
            alpha *= v_color.a;
        #endif
        #ifdef alphaTestFlag
            if (alpha <= v_alphaTest) { discard; }
        #endif
    #endif

    vec2 radial = (v_thermalPosition.xy - u_thermalShape.xy) * u_thermalShape.zw;
    float height = u_thermal.z == 0.0 ? -1.0 : clamp((v_thermalPosition.z - u_thermal.y) * u_thermal.z, 0.0, 1.0);
    float facing = abs(dot(normal, normalize(u_cameraPosition.xyz - v_thermalPosition)));
    fragColor = vec4(thermalColor(u_thermal.x, vec3(radial, height), facing), alpha);
}
