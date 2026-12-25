// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef SOIL_PASS
float bedDepth = 0.0, caustic = 0.0, waterBounce = 0.0, terrainCavity = 1.0;
#endif
#ifdef CRUST_PASS
float volcanic = 0.0;
#elif defined(MAGMA_PASS)
float bankLighting = 0.0;
#endif

// The switch is uniform across the draw. Take derivatives before cutouts and keep the final
// roughness separate for surfaces with late wear or wetness and impostors with baked variance.
float specularVariance(vec3 normal) {
    if (u_specularAA < .5) { return 0.0; }
    return normalVariance(dFdx(normal), dFdy(normal));
}

float boardRoughness(float roughness, float variance) {
    return u_specularAA > .5 ? antialiasedRoughness(roughness, variance) : roughness;
}

vec3 exposed(vec3 radiance) {
    return shoulder(radiance * u_illumination[1].w);
}

// Sample once per receiver. The broad shadow also reaches the ground bounce and water column,
// while geometry visibility affects only the direct lobe.
vec3 sunlightAt(vec3 position) {
    return u_illumination[0].rgb * cloudTransmission(position);
}

float contactVisibility = 1.0;
vec3 groundReflectance = GROUND_ALBEDO;
float skyOcclusion = 1.0;

#if !defined(CRYSTAL_PASS) && (defined(ROAD_PASS) || defined(THIN_LIGHTING))
#define PORTAL_LIGHTING
layout(location=8) in float portalDepth;
float shelter = 0.0, aperture = 0.0;

// Portal depth is linear in model units along the road. Recover the world step along that
// coordinate even on sloping decks and vertical lining. Take derivatives before cutout tests.
void portalDaylight(vec3 wx, vec3 wy) {
    vec2 gradient = vec2(dFdx(portalDepth), dFdy(portalDepth));
    if (portalDepth <= -32.0) { return; }
    shelter = smoothstep(-32.0, -14.0, portalDepth);
    aperture = 1.0 - smoothstep(-27.0, 22.0, portalDepth);
    if (aperture <= 0.0 || u_illumination[0].w <= 0.0) { return; }

    // A high cliff can shade the whole approach. Probe the road outside the arch one metre above
    // the pavement, following the tunnel's grade only as far as its lip. Use the broad map at all zooms.
    vec3 across = wy * gradient.x - wx * gradient.y;
    vec3 along = cross(across, cross(wx, wy)) / max(dot(across, across), 1e-18);
    vec3 offset = along * (-24.0 - portalDepth);
    offset.z = u_boardScale.z - along.z * max(0.0, portalDepth - 3.0);
    vec3 probe = lightPosition + vec3(dot(u_light[0].xyz, offset), dot(u_light[1].xyz, offset),
          dot(u_light[2].xyz, offset));
    vec4 depths = textureGather(u_shadow, probe.xy * vec2(.5, -.5) + .5);
    float fade = max(u_boardScale.z * length(u_light[2].xyz), 1.5 / float(textureSize(u_shadow, 0).x));
    float access = dot(smoothstep(-2.0 * fade, 0.0, depths - (.5 * probe.z + .5)), vec4(.25));
    aperture *= mix(1.0, access, u_illumination[0].w);
}
#endif

#ifdef RECEIVE_TRANSMISSION
layout(set=1, binding=1) uniform sampler2D lightFilter;
#endif

vec3 directLight(vec3 sunlight, float incidence) {
    if (u_illumination[0].w <= 0.0) { return sunlight; }
#ifdef RECEIVE_TRANSMISSION
    if (u_transmission > .5
#ifdef CRYSTAL_PASS
          && !ruby()
#endif
    ) {
        vec2 uv = lightPosition.xy * vec2(.5, -.5) + .5;
        sunlight *= textureLod(lightFilter, uv, 0.0).rgb;
    }
#endif
    float visible = min(contactVisibility, visibility(max(incidence, 0.0)));
    return sunlight * mix(1.0, visible, u_illumination[0].w);
}

vec3 groundBounce(vec3 sunlight, vec3 light) {
    return groundReflectance * (u_illumination[1].rgb + sunlight * max(light.z, 0.0));
}

// When relief blocks the sky, substitute a shaded wall reflecting ambient light. Ground bounce below
// the horizon is unchanged. Evaluate the diffuse and reflected directions separately on glossy surfaces.
vec3 shelteredSky(vec3 position, vec3 direction, vec3 ground, vec3 open) {
    float visible = skyVisibility(position, direction);
    vec3 hidden = mix(ground, groundReflectance * u_illumination[1].rgb, .5 + .5 * direction.z);
    return mix(min(open, hidden), open, visible);
}

// The material's metallic share reflects the environment instead of contributing to the matte lobe.
// Each lamp carries five horizontal visibility samples from the posed fixture to the terrain and buildings.
vec3 searchlights(vec3 N, vec3 V, vec3 diffuse, vec3 f0, float rough, vec3 compensation) {
    vec3 light = vec3(0.0);
    for (int i = 0; i < int(u_searchlightCount); ++i) {
        vec4 source = u_searchlights[3*i];
        vec3 delta = world - source.xyz;
        float d2 = dot(delta, delta);
        if (d2 >= source.w * source.w || d2 < .0001) { continue; }
        vec4 beam = u_searchlights[3*i+1];
        float distanceToLamp = sqrt(d2);
        vec3 ray = delta / distanceToLamp;
        float cone = dot(ray, beam.xyz);
        if (cone <= .25 || dot(N, ray) >= 0.0) { continue; }
        float lateral = dot(ray.xy, vec2(-beam.y, beam.x)) / cone;
        float lane = clamp(2.0 + lateral / .16, 0.0, 4.0);
        int j = min(3, int(lane));
        vec4 stops = u_searchlights[3*i+2];
        float limit = mix(vec4(beam.w, stops.xyz)[j], stops[j], lane - float(j));
        float visible = 1.0 - smoothstep(limit, limit + 2.0 * u_boardScale.z, length(delta.xy));
        float reach = distanceToLamp / source.w;
        // A narrow reflector lobe and weaker broad spill both originate at the lens.
        // The spill reaches nearby ground below the main beam, without a hard cone edge.
        float core = exp2(68.0 * (cone - 1.0));
        float spill = .065 * cone * cone * smoothstep(.25, .7, cone);
        float energy = visible * (core + spill) * (1.0 - smoothstep(.7, 1.0, reach));
        vec3 matte = diffuseReflectance(N, -ray, V, rough, f0) * diffuse;
        vec3 sheen = surfaceReflectance(N, -ray, V, rough, f0) * compensation;
        light += vec3(1.0, .92, .65) * (matte + sheen) * (energy / (.4 + 25.0 * reach * reach));
    }
    return light;
}

// Both lobes use the same roughness after normal variance filtering. Material occlusion affects indirect light.
#ifdef COVER_PASS
vec3 boardBlade(vec3 base, vec3 N, vec3 face, vec3 V, float rough, float film, float tip) {
    const float metal = 0.0;
    float occlusion = mix(.80, 1.0, clamp(tip, 0.0, 1.0));
#else
vec3 boardSurface(vec3 base, vec3 N, vec3 face, vec3 V, float rough, float metal, float occlusion, float film) {
#endif
    vec3 L = normalize(-u_light[2].xyz);
#ifdef THIN_LIGHTING
    float transmission = max(0.0, -metal);
    metal = max(0.0, metal);
#endif
    vec3 f0 = mix(vec3(mix(.04, .02037, film)), base, metal);
    vec3 diffuse = base * (1.0 - metal);
#ifdef CRYSTAL_PASS
    // Partition non-reflected light between the front, back, suspended inclusions and clear internal paths.
    if (ruby()) { f0 = vec3(.0758); diffuse *= .34; }
#endif
    float nv = max(0.0, dot(N, V));
    vec3 compensation = specularMultiscatter(nv, rough, f0);
    vec3 sunlight = sunlightAt(world);
    vec3 ground = groundBounce(sunlight, L);
    vec3 sky = u_illumination[1].rgb;
    vec3 openSky = environmentRadiance(N, 1.0, ground, sky);
    vec3 incoming = shelteredSky(world, N, ground, openSky);
#ifdef COVER_PASS
    incoming = mix(incoming, ground, .15);
#endif
    vec3 specular = specularAlbedo(nv, rough, f0);
    vec3 ambient = incoming * (1.0 - specular) * diffuse;
    // Match the analytic sky on dry terrain. Water films and metal still reflect the view-dependent sky.
    vec3 radiance = openSky;
#if defined(SOIL_PASS) || defined(COVER_PASS)
    if (u_directionalSky > .5 || u_environmentGain >= 0.0 || film > .01 || metal > .01)
#endif
    {
        vec3 reflected = reflect(-V, N);
        radiance = shelteredSky(world, reflected, ground, environmentRadiance(reflected, rough, ground, sky));
    }
    vec3 reflection = nv > 0.0 ? radiance * specular * compensation : vec3(0.0);
    // Smooth normals own the matte response, including where a submerged bank crosses the light horizon.
    // The actual triangle still sets the shadow bias and blocks reflections from its reverse side.
    float incidence = dot(face, L);
#if !defined(COVER_PASS)
    // Thin cards have a canopy or fabric normal independent of their triangle plane.
    if (u_filters >= 2.0 && incidence > 0.0
#ifdef THIN_LIGHTING
          && transmission <= 0.0 && !canopyCard()
#endif
    ) { receiverGradient = receiverPlane(face, L); }
#endif
    vec3 matte = diffuseReflectance(N, L, V, rough, f0) * diffuse;
    vec3 sheen = surfaceReflectance(N, L, V, rough, f0) * compensation * float(incidence > 0.0);
#ifdef CRUST_PASS
    reflection *= 1.0 - volcanic;
    sheen *= 1.0 - volcanic;
#endif
#ifdef MAGMA_PASS
    // The stationary rim continues the rough bank into the melt. Only that fraction
    // picks up the local light of its neighbours. Keep the hot interior self-lit.
    if (bankLighting <= 0.0) return ambient * occlusion + directLight(sunlight, incidence) * matte;
    reflection = vec3(0.0);
    sheen = vec3(0.0);
#endif
#ifdef COVER_PASS
    // Light transmitted through the leaf sees the reverse normal and reverse view.
    matte = .85 * matte + .15 * diffuseReflectance(-N, L, -V, rough, f0) * diffuse;
    vec3 indirect = ambient * occlusion + reflection * tip;
#else
    float diffuseAO = min(occlusion, skyOcclusion);
    vec3 indirect = ambient * diffuseAO + reflection * occlusion;
#endif
#ifdef THIN_LIGHTING
    if (canopyCard()) {
        // Only the sky is occluded by the rest of the crown. Direct light already sees its shadow.
        vec3 through = min(diffuse * transmission, max(1.0 - diffuse, vec3(0.0)));
        float skyAccess = .85 + .15 * N.z;
        indirect = skyAccess * (ambient + ground * (1.0 - specular) * through) * diffuseAO + reflection * occlusion;
        matte = incidence > 0.0 ? matte : through * diffuseReflectance(-N, L, -V, rough, f0);
        incidence = abs(incidence);
    } else if (transmission > 0.0 && scatteringModel()) {
        // Normalized wrap lighting, as in surface-shading.glsl. Only the diffuse lobe wraps.
        float wrapped = max(0.0, (dot(N, L) + transmission) / (1.0 + transmission));
        matte = mix(matte * float(incidence > 0.0), diffuse * (1.0 - specular) * wrapped, transmission);
        incidence = abs(incidence);
    } else if (transmission > 0.0) {
        // The weave scatters part of the light from the opposite side. Share the same shadow lookup.
        matte = mix(matte, diffuse * max(0.0, -dot(N, L)), transmission);
        incidence = abs(incidence);
    }
#endif
#ifdef CRYSTAL_PASS
    if (ruby()) {
        vec3 through = min(base * .10, max(vec3(0.0), 1.0 - base));
        indirect += ground * (1.0 - specular) * through * occlusion;
        if (incidence < 0.0) { matte = through * diffuseReflectance(-N, L, -V, rough, f0); }
        incidence = abs(incidence);
    }
#endif
    vec3 sun = directLight(sunlight, incidence);
    indirect += searchlights(N, V, diffuse, f0, rough, compensation);
    if (u_lightning.w > 0.0) {
        // The broad channel catches specular ridges on wet stone and metal as well as the diffuse ground.
        vec3 delta = (u_lightning.xyz - world) / u_boardScale.x;
        float d2 = dot(delta, delta);
        vec3 ray = delta * inversesqrt(max(d2, .00001));
        float spread = max(rough, .33);
        vec3 reflected = diffuseReflectance(N, ray, V, spread, f0) * diffuse
                       + surfaceReflectance(N, ray, V, spread, f0) * compensation;
        float pulse = u_lightning.w / max(.0001, u_illumination[1].w);
        indirect += vec3(.47, .68, 1.0) * reflected * (pulse / (.5 + d2));
    }
#ifdef LOCAL_LIGHTS
    if (localLights()) {
        vec3 glint;
        vec3 local = lavaIrradiance(world, N, V, rough, f0, glint);
        indirect += local * diffuse * (1.0 - specular) + glint * compensation;
    }
#endif
#ifdef PORTAL_LIGHTING
    // Trade direct sun for diffuse light from the aperture, leaving ambient alone deep inside.
    if (shelter > 0.0) {
        indirect += sunlight * diffuse * (.79 * max(L.z, 0.0) * aperture * shelter);
        sun *= 1.0 - shelter * (1.0 - .045 * aperture);
    }
#endif
#ifdef SOIL_PASS
    sun *= clamp(abs(dot(N, L)) + 2.0 * terrainCavity * terrainCavity - 1.0, 0.0, 1.0);
    if (bedDepth > 0.0) {
        // A bank shadows direct light on the bed. Scattered daylight comes from the water column,
        // so applying the same shadow to it would outline the bed triangles through the water.
        vec3 scattered = sky * occlusion + (sunlight + sun * caustic) * max(L.z, 0.0);
        return submergedLight(indirect + sun * (1.0 + caustic) * (matte + sheen), base, scattered, bedDepth);
    }
    indirect += sunlight * diffuse * vec3(.73, .95, 1.0) * (waterBounce * occlusion);
    sun *= 1.0 + caustic;
#endif
#ifdef MAGMA_PASS
    indirect = mix(ambient * occlusion, indirect, bankLighting);
#endif
    return indirect + sun * (matte + sheen);
}
