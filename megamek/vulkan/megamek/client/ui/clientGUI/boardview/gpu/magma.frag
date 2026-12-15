// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=11) in float rise;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
layout(constant_id=0) const bool blendStreams = false;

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
const vec3 u_magmaCrustLayers = vec3(1.0, 3.0, 4.0);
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
    vec2 current = magmaCurrent(field);
    float shore = magmaShore(field);
    float bank;
    // Keep the projection attached to the raft as it rises. Only the geometry moves through the light.
    vec3 position = world / u_boardScale.z - vec3(0.0, 0.0, rise);
    vec4 sheet = surface.x == 1.0 ? vec4(texCoord, tint.rg) : vec4(0.0);
    if (surface.x != 1.0) shore = min(shore, tint.r);
    float coverage;
    Volcanic material = magmaFlowSurface(position, face, V, current, sheet, shore, bank, coverage);
    material = magmaChill(material, shore);
    float variance = specularVariance(material.normal);
    vec3 N = shadingNormal(material.normal, geometric, V);
    float rough = boardRoughness(clamp(material.surface.g, MIN_ROUGHNESS, 1.0), variance);
    vec3 skin = boardSurface(material.albedo, N, geometric, V, rough, 0.0, material.surface.b, 0.0);
    vec3 radiance = skin + magmaRadiance(material, bank, 1.0);
    if (!blendStreams) radiance = mix(skin, radiance, coverage);
    outColor = vec4(toDisplay(exposed(radiance)), blendStreams ? coverage : 1.0);
    outID = objectID;
}
