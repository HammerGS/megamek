#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Camera-facing puffs, droplets and mist launched by the dedicated spray vertex path.
#ifdef VK_BOARD
layout(location=0) in vec3 world;
layout(location=1) in vec2 v_diffuseUV;
layout(location=2) flat in vec4 v_color;
layout(location=3) flat in float palette;
layout(location=4) flat in float against;
layout(location=6) in vec3 lightPosition;
layout(binding=7) uniform sampler2DArray u_surfaceNoise;
layout(input_attachment_index=0, set=1, binding=0) uniform subpassInput sceneDepth;
#define WATER_DETAIL 0.0
// SPRAY_LIGHTING
#else
// water-uniforms
// water-lighting-functions
#endif

void main() {
#ifdef VK_BOARD
    waterCoast = 0.0;
    vec4 mixture = waterPalette(palette);
    vec3 scatter = waterScatter(mixture);
    vec3 froth = mix(toLinear(vec3(.94, .97, 1.0)), scatter / max(max(scatter.r, scatter.g), scatter.b),
          mix(.3, .08, mixture.x)) * mix(vec3(1.0), toLinear(vec3(.4, 1.0, .12)), mixture.w);
    vec3 sky = u_illumination[1].rgb;
    vec3 sunlight = sunlightAt(world);
    float incidence = max(0.0, -normalize(u_light[2].xyz).z);
    vec3 sun = directLight(sunlight, incidence);
    vec3 whiteLight = sky + max(sun, sunlight * .4) * incidence;
    vec3 mistLight = whiteLight * 1.15 + sun * (against * against * .5);
    vec3 dx = dFdx(world / u_boardScale.x), dy = dFdy(world / u_boardScale.x);
    float pixels = inversesqrt(max(1e-10, max(dot(dx, dx), dot(dy, dy))));
    float effects = 1.0, detail = clamp((pixels - 28.0) / 60.0, 0.0, 1.0);
#else
    vec4 mixture = waterPalette(u_waterMaterial.x);
    waterCoast = 0.0; // spray rises from running water
    vec3 froth = waterFroth(mixture, waterTint(mixture));
    WaterLighting illumination = waterLighting();
    float effects = u_waterEffects, detail = u_rainDetail * effects;
#endif
    float alpha;
    // Spray where a fall lands (GpuWaterfall): dense white puffs bursting up, bright droplets flung out in arcs
    // and mist billowing away, each particle a camera-facing quad that the vertex shader launched. Its colour
    // carries age, size seed, whether it is in the air and its kind.
    float age = v_color.r;
    float mist = step(0.75, v_color.a), droplet = step(0.25, v_color.a) - mist;
    vec2 corner = v_diffuseUV * 2.0 - 1.0;
    float ragged = texture(u_surfaceNoise, vec3(v_diffuseUV * mix(0.45, 0.3, mist) + v_color.g * 7.31 + age * 0.15, WATER_DETAIL)).b;
    float grain = texture(u_surfaceNoise, vec3(v_diffuseUV * 1.3 + v_color.g * 3.7 - age * 0.3, WATER_DETAIL)).b;
    // Puffs and mist are ragged and soft; a droplet is a small, crisp streak along its flight.
    float radius = length(corner);
    float soft = 1.0 - smoothstep(mix(0.15, 0.0, mist), 1.0, radius + (ragged - 0.5) * 0.9);
    soft *= 1.0 - smoothstep(.72, 1.0, radius);
    float bead = (1.0 - smoothstep(0.1, 1.0, radius)) * (0.45 + 0.55 * smoothstep(-1.0, 0.6, corner.y));
    float shape = mix(soft, bead, droplet);
    // Puffs burst out dense and thin as they scatter; droplets stay bright until they drop back; mist swells and
    // fades away.
    float fade = smoothstep(0.0, 0.06, age) * (1.0 - smoothstep(mix(mix(0.55, 0.8, droplet), 0.3, mist), 1.0, age))
          * v_color.b;
    float density = mix(mix(.76 * mix(.48, 1.0, grain), .97, droplet), .21, mist);
    alpha = shape * fade * density * mix(0.6, 1.0, detail) * effects;
    // Spray scatters sunlight forward: it glows when seen against the sun.
#ifndef VK_BOARD
    vec3 mistLight = illumination.whiteLight * 1.15;
#if defined(lightingFlag) && numDirectionalLights > 0
    float against = max(dot(normalize(viewDirection()), -u_dirLights[0].direction), 0.0);
    mistLight += illumination.sunlight * (against * against * 0.5);
#endif
#endif
    vec3 color = froth * mistLight * mix(mix(1.1, 1.25, droplet), 1.0, mist);
#ifdef VK_BOARD
    // Fade into the actual receiving pool or rock in metres. A hard depth cut
    // across a camera-facing puff otherwise draws a horizontal step in the mist.
    float z = subpassLoad(sceneDepth).r;
    float gap = (gl_FragCoord.z - z) / length(waterDepthGradient(z));
    float softness = mix(mix(.50, .06, droplet), 1.6, mist) * u_boardScale.z;
    alpha *= smoothstep(0.0, softness, gap);
    fragColor = vec4(exposed(color) * alpha, alpha);
#else
    waterOutput(vec4(color * alpha, alpha));
#endif
}
