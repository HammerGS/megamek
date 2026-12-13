// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=1) uniform texture2DArray dataMap;
layout(binding=6) uniform sampler2DArray u_magmaField;
layout(binding=16) uniform sampler groundFilter;
layout(set=1,binding=0) uniform sampler2D u_magmaOcean;
#define u_fullSizeColor sampler2DArray(albedoMap, groundFilter)
#define u_fullSizeData sampler2DArray(dataMap, groundFilter)
#define u_magmaTime u_levelClock
#define u_magmaCoverage u_magmaParams.x
#define u_magmaEmissionScale u_magmaParams.y
const vec4 u_magmaLayers = vec4(0.0, 0.0, 1.0, 2.0);
const float u_normalMaps = 1.0;
#define magmaEmissionMapFlag
#define specularAntialiasingFlag
#define MAGMA_PASS
MODEL_LIGHTING

void main() {
    vec3 V = towardEye(world);
    vec3 geometric = visibleFace(dFdx(world), dFdy(world), V);
    vec3 face = normalize(direction);
    if (dot(face, geometric) < 0.0) { face = -face; }
    vec4 field = magmaField(world.xy);
    vec2 current = (field.ba * 255.0 - 128.0) / 127.0;
    float shore = magmaShore(field);
    float bank = smoothstep(-.01, .08, shore);
    vec3 position = world / u_boardScale.z;
    vec4 waves = textureLod(u_magmaOcean, position.xy / WAVE_METRES, 0.0);
    position.xy -= waves.zw * .30 * bank;
    Volcanic material = magmaSurface(position, face, V, magmaDrift(face, current, bank, waves), bank, waves);
    material = magmaChill(material, shore);
    float variance = normalVariance(dFdx(material.normal), dFdy(material.normal));
    vec3 N = shadingNormal(material.normal, geometric, V);
    float rough = antialiasedRoughness(clamp(material.surface.g, MIN_ROUGHNESS, 1.0), variance);
    vec3 skin = boardSurface(material.albedo, N, geometric, V, rough, 0.0, material.surface.b, 0.0);
    outColor = vec4(toDisplay(exposed(skin + magmaRadiance(material, bank, 1.0))), 1.0);
    outID = objectID;
}
