// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
// UNIT_ARTWORK
layout(binding=12) uniform sampler2DArray artwork;
layout(location=0) in vec3 direction;
layout(location=1) in vec2 texCoord;
layout(location=2) in vec3 pigment;
layout(location=3) flat in vec2 layerOpacity;
layout(location=0) out vec4 outColor;

void main() {
    if (!gl_FrontFacing) { discard; }
    vec3 color = pigment;
    if (layerOpacity.x >= 0.0) {
        vec2 size = vec2(textureSize(artwork, 0).xy);
        color *= texture(artwork, vec3(texCoord / size, layerOpacity.x)).rgb;
    } else if (layerOpacity.x == -2.0 && u_unitMaterials[0].x > 0.0) {
        vec4 wreck = mirroredArtwork(damageUV(texCoord), float(textureSize(u_paint, 0).z - 1));
        color = mix(color, wreck.rgb, wreck.a);
    }
    float light = .25 + .54 * max(0.0, dot(normalize(direction), normalize(vec3(.4, -.3, 1.0))));
    outColor = vec4(color * light * layerOpacity.y, layerOpacity.y);
}
