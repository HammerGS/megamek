// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 v_normal;
layout(location=2) in vec2 v_diffuseUV;
layout(location=3) in vec4 v_color;
layout(location=4) flat in float u_iceMode;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
layout(constant_id=0) const bool blendIce = false;

layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=1) uniform texture2DArray dataMap;
layout(binding=16) uniform sampler groundFilter;
#define u_fullSizeColor sampler2DArray(albedoMap, groundFilter)
#define u_fullSizeData sampler2DArray(dataMap, groundFilter)
#define specularAntialiasingFlag
MODEL_LIGHTING

#define iceFlag
#define u_iceMetre u_boardScale.z
#define u_iceLevel u_boardScale.y
#define u_iceNormals boardNormals
#define u_iceCoverage u_iceMap.x
#define u_iceWaterline u_iceMap.y
#define u_iceBoard u_biomeBoard
const float ICE_COLOR = 0.0, ICE_NORMAL = 0.0, ICE_SURFACE = 1.0, ICE_FLOES = 2.0;
vec4 fragColor = vec4(0.0);

vec3 viewDirection() { return -towardEye(world); }
vec3 icePosition() { return world; }
#define v_cloudPosition icePosition()

vec3 sun, ground;
vec3 L;
float incidence;
void iceLight(vec3 geometric) {
    L = normalize(-u_light[2].xyz);
    incidence = dot(geometric, L);
    if (u_filters >= 2.0 && incidence > 0.0) { receiverGradient = receiverPlane(geometric, L); }
    vec3 sunlight = sunlightAt(world);
    ground = groundBounce(sunlight, L);
    sun = directLight(sunlight, incidence);
}

// Reserve specular energy before combining scattered light with the scene visible through the ice.
void iceOptics(vec3 normal, vec3 geometric, float roughness, vec3 f0, out vec3 lit, out vec3 reflection, out vec3 sheen,
      out float fresnel) {
    vec3 view = towardEye(world);
#ifdef ICE_COAT
    iceLight(geometric);
#endif
    normal = shadingNormal(normal, geometric, view);
    roughness = boardRoughness(roughness, surfaceVariance);
    vec3 open = environmentRadiance(normal, 1.0, ground, u_illumination[1].rgb);
    lit = shelteredSky(world, normal, ground, open) + sun * max(0.0, dot(normal, L));
    if (localLights()) lit += lavaIrradiance(world, normal);
    vec3 albedo = specularAlbedo(max(0.0, dot(view, normal)), roughness, f0);
    fresnel = albedo.r;
    vec3 reflected = reflect(-view, normal);
    reflection = albedo * (roughness > .5 ? open : shelteredSky(world, reflected, ground,
          environmentRadiance(reflected, roughness, ground, u_illumination[1].rgb)));
    sheen = sun * float(incidence > 0.0) * surfaceReflectance(normal, L, view, roughness, f0);
}

ICE_SURFACE_MODEL

void main() {
    vec3 wx = dFdx(world), wy = dFdy(world);
    vec3 normal = normalize(v_normal);
    surfaceVariance = specularVariance(normal);
    vec3 radiance;
#ifdef ICE_COAT
    // Only the floating sheet can shade this water. A second glaze on its bed bleeds through it.
    if (v_diffuseUV.x < 0.0) discard;
    vec3 border = iceBorder(world.xy / u_iceMetre, world.z, u_iceMode > 3.5, u_iceMode > 4.5);
    radiance = iceFinish(vec3(0.0), wx, wy, border, true, u_iceMode == 1.0);
#else
    vec2 dx = dFdx(v_diffuseUV), dy = dFdy(v_diffuseUV);
    if (u_iceMode > 5.5 && !gl_FrontFacing) discard;
    iceLight(visibleFace(wx, wy, towardEye(world)));
    if (u_iceMode > 5.5) {
        radiance = iceCascade(wx, wy, dx, dy);
    } else {
        radiance = iceFinish(vec3(0.0), wx, wy, vec3(0.0), true, false);
    }
#endif
    float opacity = fragColor.a;
    if (opacity < .001 || (!blendIce && opacity < .35)) discard;
    outColor = vec4(toDisplay(exposed(radiance / opacity)), blendIce ? opacity : 1.0);
    outID = objectID;
}
