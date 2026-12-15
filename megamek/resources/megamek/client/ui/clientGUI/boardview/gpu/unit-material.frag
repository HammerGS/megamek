// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Inserted before libGDX's main; linear texture samples blend with linear diffuse before lighting and emission.
uniform sampler2D u_markerTexture;
uniform float u_markerEnabled;
in vec3 v_paintPosition;
#ifdef modelSurfaceFlag
uniform sampler2D u_paintPlate;
uniform float u_paintPlateEnabled;
#endif
uniform sampler2D u_damageTexture;
uniform float u_damageEnabled;
uniform float u_damageOpacity;
// How much of the unit shows (GpuUnitShader.Shown): 1 but while it fades out.
uniform float u_unitOpacity;
// The deployment's materialize (GpuUnitShader.Shown#materialize): x its progress, 1 when whole; y and z the unit's
// lowest and highest board height; w the size of the noise's cells.
uniform vec4 u_materialize;
in vec3 v_unitWorld;
in vec2 v_damageUV;
in float v_damageMask;

float materializeHash(vec3 cell) {
    return fract(sin(dot(cell, vec3(12.9898, 78.233, 37.719))) * 43758.5453);
}

// Builds the unit up from its feet: what lies above a ragged rising edge is not there yet, and the edge glows the
// hologram's cyan, so the placement's ghost seems to turn solid.
vec3 unitMaterialize(vec3 colour) {
    if (u_materialize.x >= 1.0) {
        return colour;
    }
    float height = (v_unitWorld.z - u_materialize.y) / max(u_materialize.z - u_materialize.y, 1e-3);
    float ragged = materializeHash(floor(v_unitWorld / u_materialize.w)) - 0.5;
    float past = u_materialize.x * 1.25 - 0.1 - height + ragged * 0.12;
    if (past < 0.0) {
        discard;
    }
    float edge = 1.0 - smoothstep(0.0, 0.09, past);
    return mix(colour, vec3(0.45, 1.6, 1.9), edge);
}

vec3 unitOverlays(vec3 diffuse) {
#ifdef modelSurfaceFlag
    if (u_paintPlateEnabled > 0.5) {
        vec3 plate = texture(u_paintPlate, v_modelUV + modelShift).rgb;
        vec3 mean = textureLod(u_paintPlate, vec2(0.5), 16.0).rgb;
        float exposedMetal = 0.0;
        #ifdef lightingFlag
            if (u_modelSurface.w > .5) {
                exposedMetal = texture(u_modelSurfaceMap, v_modelUV + modelShift).b * u_modelSurface.y;
            }
        #endif
        vec3 vertex = vec3(1.0);
        #ifdef colorFlag
            vertex = v_color.rgb;
        #endif
        diffuse = paintedPlate(diffuse, plate, mean, vertex, exposedMetal);
    }
#endif
    if (u_markerEnabled > 0.5) {
        vec4 marker = texture(u_markerTexture, v_paintPosition.xy);
        diffuse = mix(diffuse, marker.rgb, marker.a);
    }
    if (u_damageEnabled > 0.5 && (u_damageEnabled > 1.5 || v_damageMask > 0.5)) {
        vec4 damage = texture(u_damageTexture, damageUV(v_damageUV));
        diffuse = mix(diffuse, damage.rgb, damage.a * u_damageOpacity);
    }
    return diffuse;
}
