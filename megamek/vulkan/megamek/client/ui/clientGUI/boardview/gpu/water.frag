// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

layout(set=0,binding=6) uniform sampler2DArray u_field;
layout(set=0,binding=7) uniform sampler2DArray u_detail;
layout(set=0,binding=8) uniform sampler2DArray u_ocean;
layout(set=1,binding=0) uniform sampler2D u_scene;
layout(set=1,binding=1) uniform sampler2D u_depth;
#define specularAntialiasingFlag
#define WATER_PASS
MODEL_LIGHTING

// Only water uses these bindings for contacts. The first 32 bytes describe a field
// that can persist long after the last hull has cleared the surface.
layout(set=0,binding=12) uniform sampler2DArray u_waterWake;
layout(set=0,binding=13) uniform sampler2DArray u_waterCut;
struct WaterCut { vec4 tile; vec4 wind; vec4 flow; };
layout(std430,set=0,binding=14) readonly buffer Contacts {
    vec4 wakeMap;
    float cutCount;
    WaterCut cuts[];
};

// Return foam, churn and shelter. At contact, use the actual submerged cross-section
// in place of this frame's footprint. All lookups have explicit levels.
vec4 waterContact(vec2 point) {
    vec4 wake = textureLod(u_waterWake, vec3(point * wakeMap.xy + wakeMap.zw, 0.0), 0.0);
    float line = smoothstep(.15, .5, wake.a);
    if (wake.a > 0.0) {
        for (int i = 0; i < int(cutCount); i++) {
            vec4 tile = cuts[i].tile;
            vec2 at = (point - tile.xy) * tile.z;
            if (min(at.x, at.y) <= 0.0 || max(at.x, at.y) >= 1.0) continue;
            vec2 cell = vec2(i % 4, i / 4);
            // One texel per tile at mip 7. Empty geometry keeps the analytic footprint.
            if (textureLod(u_waterCut, vec3((cell + .5) * .25, 0.0), 7.0).r == 0.0) break;
            vec3 uv = vec3((cell + at) * .25, 0.0);
            vec4 wind = cuts[i].wind, flow = cuts[i].flow;
            float nearBody = textureLod(u_waterCut, uv, wind.w).r;
            vec2 outward = normalize(at - .5 + 1e-5);
            float facing = dot(outward, flow.xy), ahead = max(-facing, 0.0);
            float shed = max(facing, 1.0 - abs(facing)) * flow.w;
            float windward = max(-dot(outward, wind.xy), 0.0);
            float surf = max(max(ahead * ahead * flow.z, shed), windward * sqrt(windward) * wind.z);
            float reach = smoothstep(0.0, .35, nearBody);
            wake.rg = max(wake.rg * (1.0 - smoothstep(.05, .35, nearBody)), vec2(surf, shed) * reach);
            line = smoothstep(.03, .3, textureLod(u_waterCut, uv, tile.w).r);
            break;
        }
    }
    return vec4(wake.r, wake.g, wake.b, line);
}

// Project the refracted ray to the bed. Bound the screen-space search at grazing angles.
// A bridge or bank in front of the local water plane must never be drawn into the pool.
vec2 refractedPixel(vec3 ray, float levels, vec2 planeSlope) {
    vec2 here = gl_FragCoord.xy;
    vec2 size = vec2(textureSize(u_depth, 0));
    float travel = min(levels, 1.0) * WATER_LEVEL / max(.35, -ray.z);
    vec4 clip = u_view * vec4(world + ray * travel, 1.0);
    if (clip.w <= 0.0) return here;
    vec2 offset = (.5 + vec2(.5, -.5) * clip.xy / clip.w) * size - gl_FragCoord.xy;
    vec2 sampleAt = gl_FragCoord.xy + offset * inversesqrt(1.0 + dot(offset, offset) / (WATER_RADIUS * WATER_RADIUS));
    if (any(lessThan(sampleAt, vec2(0.0))) || any(greaterThanEqual(sampleAt, size))) return here;
    // A bilinear color sample can see four different objects. Reject the whole footprint if any
    // contributor is sky or could be above the water plane. Include the plane slope across one texel.
    vec4 z = textureGather(u_depth, sampleAt / size);
    float plane = gl_FragCoord.z + min(0.0, dot(planeSlope, sampleAt - here)) - abs(planeSlope.x) - abs(planeSlope.y);
    return all(lessThan(z, vec4(plane))) && all(greaterThan(z, vec4(0.0))) ? sampleAt : here;
}

// Decode the RGBA8 snapshot before applying absorption. Bound saturated channels at the white code's
// lower edge so the inverse shoulder cannot amplify quantization into bright streaks under the surface.
vec3 incident(vec2 pixel) {
    vec3 display = textureLod(u_scene, pixel / vec2(textureSize(u_scene, 0)), 0.0).rgb;
    return inverseShoulder(toLinear(min(display, vec3(254.51 / 255.0)))) / u_illumination[1].w;
}

// Surface coordinates and explicit gradients in hex widths, including when a current restarts a phase.
vec4 oceanBand(int band, vec2 position, vec2 dx, vec2 dy) {
    float scale = WATER_WIDTH / (u_metre * WAVE_PATCHES[band]);
    return textureGrad(u_ocean, vec3(position * scale, band), dx * scale, dy * scale);
}

void main() {
    bool fall = surface.x == 1.0;
    bool cut = surface.x == 2.0;
    vec3 V = towardEye(world);
    vec3 L = normalize(-u_light[2].xyz);
    vec3 N = normalize(direction);
    vec2 p = world.xy / WATER_WIDTH;
    // Capture gradients together before rejecting coverage or choosing the surface program.
    vec3 wxWorld = dFdx(world), wyWorld = dFdy(world);
    vec3 face = visibleFace(wxWorld, wyWorld, V);
    float variance = specularVariance(N);
    vec2 planeSlope = vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z));
    vec2 dx = dFdx(p), dy = dFdy(p);
    float height = tint.z * (120.0 * WATER_LEVEL / WATER_WIDTH);
    float drop = fall ? clamp(tint.x, 0.0, 1.0) : 0.0;
    vec2 sheet = vec2(texCoord.x, drop * height);
    vec2 sheetDx = dFdx(sheet), sheetDy = dFdy(sheet);

    // Evaluate the current's derivatives before choosing the sheet or pool. The masks keep
    // sheets and board sections out of the turbulence and bank lookups.
    bool pool = !fall && !cut;
    vec2 uv = (world.xy * surface.y - surface.zw) / vec2(textureSize(u_field, 0).xy);
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    float shore = (field.r * 2.0 - 1.0) * .4;
    float depth = field.g * 4.0;
    vec2 current = waterSurfaceCurrent(field);
    float flowing = waterFlowShare(current);
    float running = pool ? flowing * smoothstep(0.0, .04, depth) : 0.0;
    float tilt = length(N.xy);
    float descent = running * smoothstep(.025, .28, tilt);
    vec4 wake = vec4(0.0);
    if (pool && u_wakeEnabled > 0.0) { wake = waterContact(world.xy); }
    float agitation = pool ? max(tint.z, .48 * wake.g) : 0.0;
    float detail = rainRippleDetail(dx, dy);
    vec4 broad = textureLod(u_surfaceNoise, rainNoiseAt(p * .008 + .29), 0.0);
    // A coherent crosswind bends short crests over tens of metres. Keep the bending fixed in world
    // space as the wind turns, and filter the actual footprint before any divergent branches.
    vec3 turbulence = textureLod(u_surfaceNoise, rainNoiseAt(p * .035), 0.0).rgb;
    vec2 bend = (turbulence.gb - .5) * .12;
    vec2 bendDx = dFdx(bend), bendDy = dFdy(bend);
    LiquidFlow flow = liquidFlow(u_levelClock, 2.4, broad.g);
    vec2 wx = CROSSING * dx, wy = CROSSING * dy;
    vec2 drift = u_waterWind.z > 0.0 ? vec2(sin(u_levelClock * .47), cos(u_levelClock * .31)) * .025 : vec2(0.0);
    vec2 a = liquidFlowUv(p, current, flow, 0, vec2(0.0), 0.0);
    vec2 b = liquidFlowUv(p, current, flow, 1, vec2(0.0), 0.0);
    float preserve = mix(1.0, liquidFlowVariance(flow), flowing);
    vec4 small = riverSample(CROSSING * a * 3.8 + drift, wx * 3.8, wy * 3.8);
    if (flowing > 0.0) {
        vec4 second = riverSample(CROSSING * b * 3.8 + drift, wx * 3.8, wy * 3.8);
        small = mix(small, second, flow.weight.y) * preserve;
    }
    small.rg = small.rg * CROSSING;
    vec2 fieldPerHex = vec2(WATER_WIDTH * surface.y) / vec2(textureSize(u_field, 0).xy);
    RiverDetail river = riverDetail(p + bend, current, flow, flowing, running, descent, shore, fwidth(shore),
          agitation, broad, small, uv, fieldPerHex);

    if (cut && !gl_FrontFacing) discard;
    waterCoast = fall ? 0.0 : 1.0 - flowing;
    waterOpen = fall ? 0.0 : waterOffshore(world.xy);
    vec4 palette = waterPalette(tint.w);
    vec3 sunlight = sunlightAt(world);
    vec3 sun = directLight(sunlight, dot(face, L));
    vec3 sky = u_illumination[1].rgb;
    vec3 light = sky + sun * max(L.z, 0.0);
    vec3 color;
    if (cut) {
        // A board-edge section shows the column below its surface, without surface glints.
        vec3 kept = waterTransmission(palette, tint.y);
        float alpha = 1.0 - (1.0 - WATER_MAX_OPACITY) * max(max(kept.r, kept.g), kept.b);
        vec3 scatter = waterScatter(palette) * light * kept;
        // The opaque snapshot stores untinted rock. A ray through the cut can hit a bed much
        // deeper than the entry point, or leave the board entirely and return no bed light.
        float z = texelFetch(u_depth, ivec2(gl_FragCoord.xy), 0).r;
        vec3 bed = vec3(0.0);
        if (z > 0.0) {
            // Solve (clip.z - t * step.z) / (clip.w - t * step.w) = z along the eye ray.
            // gl_FragCoord.w is 1 / clip.w in both perspective and orthographic views.
            vec4 ray = u_view * vec4(V, 0.0);
            float travel = (gl_FragCoord.z - z) / (gl_FragCoord.w * (ray.z - z * ray.w));
            float submerged = max(0.0, tint.y + V.z * travel / WATER_LEVEL);
            waterCoast = 0.0;
            bed = incident(gl_FragCoord.xy) * waterBedTint(palette, submerged);
        }
        color = mix(bed, scatter, alpha);
    } else {
        if (dot(N, face) < 0.0) N = -N;
        float edge = 1.0;
        float foam;
        float rough;
        float froth = 1.0;
        float aerated = 0.0;
        float crest = 0.0;
        float rainCrest = 0.0;
        if (fall) {
            // Crest speed 1.5 m/s. Flight time stretches the ribbons towards the foot of the fall.
            float fallen = sheet.y;
            float speed = sqrt(2.25 + 2.0 * WATER_GRAVITY * fallen);
            sheet.y = 2.0 * sheet.y / (speed + 1.5) - u_levelClock;
            sheetDx.y /= speed;
            sheetDy.y /= speed;
            // Sample broad streams in world space. The sheet's repeating UVs carry only the fine strands,
            // which filter away as the camera pulls back. Both move with the water's time of flight.
            // Project along both horizontal axes so scrolling the clock never pulls a stream sideways.
            vec3 uv = vec3(p * 1.48, sheet.y * .16);
            vec3 ux = vec3(dx * 1.48, sheetDx.y * .16), uy = vec3(dy * 1.48, sheetDy.y * .16);
            float weight = N.y * N.y / max(.01, dot(N.xy, N.xy));
            vec3 streams = mix(textureGrad(u_detail, vec3(uv.yz, 0.0), ux.yz, uy.yz).rgb,
                  textureGrad(u_detail, vec3(uv.xz, 0.0), ux.xz, uy.xz).rgb, weight);
            vec2 strands = vec2(1.0, .14);
            float narrow = textureGrad(u_detail, vec3(sheet * strands + streams.xy * .16, 0.0),
                  sheetDx * strands, sheetDy * strands).b;
            vec2 tumble = vec2(.47, 1.65);
            float billow = textureGrad(u_detail, vec3(sheet * tumble + streams.xy * .24, 0.0),
                  sheetDx * tumble, sheetDy * tumble).b;
            float bubbles = mix(mix(streams.b, narrow, .35), billow, smoothstep(.42, .98, drop));
            float air = max(.9 * pow(drop, 1.3), 1.0 - exp(-fallen * .14));
            float threshold = mix(.74, .17, air);
            // Keep the landing covered. The refraction buffer still contains the bed here.
            edge = smoothstep(.05, .9, tint.y + (billow - .5) * .5);
            foam = max(smoothstep(.8, 1.0, drop) * .82, smoothstep(threshold, threshold + .39, bubbles));
            froth = mix(.51, 1.6, bubbles);
            rough = mix(.16, .45, air);
            depth = mix(depth, .18 + .15 * streams.b, smoothstep(.0, .08, drop));
        } else {
            edge = smoothstep(0.0, .02, shore);
            vec4 fetch = waterFetch(world.xy);
            vec3 energy = waterWaveEnergy(world.xy, field, fetch);
            float openWater = smoothstep(0.0, 4.0, dot(fetch, vec4(1.0)));
            // Wind patches fade into the stationary calm ripple pattern as the swell settles.
            // Reuse the bend lookup in calm air, including after a zero-gravity reset.
            float gust = turbulence.r;
            if (u_waterWind.z > CALM_BREEZE) {
                float moving = textureLod(u_surfaceNoise, rainNoiseAt(p * .035 - u_waterDrift * .006), 0.0).r;
                gust = mix(gust, moving, smoothstep(CALM_BREEZE, 2.0 * CALM_BREEZE, u_waterWind.z));
            }
            vec3 lit = waveLighting(field, energy, openWater, flowing, smoothstep(.975, .995, N.z), shore, gust);
            float shelter = 1.0 - .85 * wake.b;
            lit.yz *= shelter;
            energy.yz *= shelter;
            // Reconstruct the rest point from the long band's horizontal displacement. The physical board,
            // depth and picking stay on the canonical surface, including at waterfall lips and board cuts.
            vec2 offset = vec2(0.0);
            vec4 swell = vec4(0.0);
            float compression = 0.0;
            if (energy.x > 0.0) {
                float scale = WATER_WIDTH / (u_metre * WAVE_PATCHES.x);
                vec4 shape = textureGrad(u_ocean, vec3(p * scale, 3.0), dx * scale, dy * scale);
                offset = shape.xy * (energy.x * u_metre / WATER_WIDTH);
                compression = shape.w * energy.x;
                swell = oceanBand(0, p - offset, dx, dy);
            }
            vec2 shortA = a - offset + bend;
            vec2 shortDx = dx + bendDx, shortDy = dy + bendDy;
            vec4 chop = vec4(0.0), ripple = vec4(0.0);
            if (lit.y > 0.0 || lit.z > 0.0) {
                chop = oceanBand(1, shortA, shortDx, shortDy);
                ripple = oceanBand(2, shortA, shortDx, shortDy);
                if (flowing > 0.0) {
                    vec2 shortB = b - offset + bend;
                    chop = mix(chop, oceanBand(1, shortB, shortDx, shortDy), flow.weight.y);
                    ripple = mix(ripple, oceanBand(2, shortB, shortDx, shortDy), flow.weight.y);
                    chop.xyz *= preserve;
                    ripple.xyz *= preserve / mix(1.0, u_seaWind.w, flowing);
                }
            }
            vec2 slope, large;
            float elevation, caps;
            waveSlopes(swell, chop, ripple, energy, lit, flowing, slope, large, elevation, caps);
            crest = max(smoothstep(-.1, 1.0, elevation / (.25 + 1.6 * u_waterWind.z)),
                  smoothstep(.15, .55, compression));
            float channel = running * smoothstep(.0, .055, shore);
            large += river.rapid.rg * (.61 * running);
            slope += riverSlope(river, small.rg, running, descent, channel, agitation, detail, u_waterWind.z);
            if (u_wetness > 0.0) {
                vec3 rings = rainRippleField(p, detail);
                slope += rings.xy;
                rainCrest = rings.z;
            }
            vec3 broadNormal = normalize(N - vec3(large, 0.0));
            N = normalize(mix(N, vec3(0.0, 0.0, 1.0), .62 * descent * river.milk) - vec3(slope * edge, 0.0));
            light += sun * (.8 * (max(dot(broadNormal, L), 0.0) - max(L.z, 0.0)));
            light *= clamp(1.0 - dot(large, normalize(L.xy + vec2(0.0, .001))) * 1.1, .6, 1.4);

            float churn = mix(.55, 1.0, detail);
            float wash = foamCoverage(depth, shore);
            float boil = 1.0 - smoothstep(.35, 2.4, tint.x + small.b * .45);
            float landing = smoothstep(.27, .98, boil + small.b * .65) * boil;
            float whitecap = 0.0;
            if (caps > 0.0) {
                float lace = riverSample(CROSSING * p * 2.3 + .53, wx * 2.3, wy * 2.3).b;
                float limit = 1.0 - .65 * caps;
                whitecap = smoothstep(limit, limit + mix(.8, .12, detail), .5 + mix(small.b, lace, .6))
                      * smoothstep(0.0, .35, caps) * churn;
            }
            if (wake.r > 0.0 || wake.a > 0.0) {
                // The field carries energy. Only patches of the stretched, aerated surface break white.
                // Use the same moving slopes and lace as the rapids so the foam tears apart with the current.
                float ribbons = .82 * river.rapid.b + .64 * small.b + .24 * small.a;
                float bubbles = .94 * river.capillary.x + .47 * river.capillary.y;
                float breaking = smoothstep(.24, .47, .32 * wake.r + ribbons + bubbles);
                float trail = wake.r * mix(.32, .035 + .90 * breaking, detail);
                float contact = wake.a * clamp(.26 + .68 * wake.r + .56 * ribbons, .04, .93);
                whitecap = max(whitecap, max(trail, contact));
            }
            foam = max(max(river.rapids, river.drift), max(landing, whitecap)) * churn * wash;
            froth = mix(.78 + .34 * (small.b + .5), 1.25 + small.b, boil);
            aerated = max(agitation * mix(.10, .35, river.rapids) + channel * (.023 + .13 * river.milk),
                  boil * boil * .5) * churn * wash;
            vec2 footprint = (abs(dx) + abs(dy)) * (OCEAN_SIZE * WATER_WIDTH / (u_metre * WAVE_PATCHES.z));
            rough = clamp(.16 + .04 * u_waterWind.z + .06 * log2(1.0 + max(footprint.x, footprint.y)), .16, .45);
            rough = waterSlopeRoughness(tilt, max(rough, .22 * running));
        }
        N = shadingNormal(N, face, V);
        rough = max(rough, boardRoughness(.16, variance));
        const vec3 f0 = vec3(.02037);
        float fresnel = specularAlbedo(max(dot(N, V), 0.0), rough, f0).r;
        vec3 reflected = reflect(-V, N);
        vec3 ground = groundBounce(sunlight, L);
        vec3 reflection = environmentRadiance(reflected, rough, ground, sky);
        if (u_cloudEnabled > .5 && reflected.z > .02) {
            float coverage = reflectedClouds(world, reflected, rough, wxWorld, wyWorld);
            // Isotropic scattering from sky, ground and the unoccluded source. Match the analytic
            // environment's upper-hemisphere fraction without shading the cloud by its own shadow.
            vec3 source = u_illumination[0].rgb;
            vec3 cloud = .5 * (sky + groundBounce(source, L)) + .25 * source;
            reflection += coverage * (.5 + .5 * reflected.z) * (cloud - .9 * sky);
        }
        reflection = shelteredSky(world, reflected, ground, reflection);
        float glint = pointReflectance(N, L, V, rough, f0).r;
        if (orthographicView()) {
            // A level orthographic lake can reflect the sun across the whole screen.
            float knee = .225 * max(L.z, 0.0);
            if (glint > knee) glint = knee + knee * (glint - knee) / glint;
        }
        vec2 pixel = fall ? gl_FragCoord.xy : refractedPixel(refract(-V, N, .7502), depth * edge, planeSlope);
        vec3 bed = incident(pixel);
        vec3 white = toLinear(vec3(.94, .97, 1.0)) * light;
        vec3 column;
        if (fall) {
            vec3 scatter = mix(waterShallows(palette), waterScatter(palette), smoothstep(.1, 1.6, depth));
            column = mix(scatter * light, bed, waterTransmission(palette, depth));
        } else {
            vec3 body;
            float opacity;
            vec3 kept = waterTransmission(palette, depth);
            waterBody(palette, depth, kept, waterScatter(palette), light, broad.r, crest, river.milk,
                  small.b, running, body, opacity);
            float behind = max(dot(normalize(-V.xy + 1e-5), normalize(L.xy + 1e-5)), 0.0);
            body += waterShallows(palette) * (sun * (.15 + .85 * behind * behind) * .6 + light * .25)
                  * crest * max(opacity, .35);
            // From directly above, alternating crests and troughs remain visible even with little reflection.
            body *= 1.0 + clamp(rainCrest, -1.0, 1.0) * .35;
            body = mix(body, white * .85, aerated);
            opacity = mix(opacity, .85, aerated);
            // The refraction snapshot also contains rocks and objects with no bank profile.
            // Apply the column tint once, across the entire visible bed.
            waterCoast = 0.0;
            vec3 transmission = waterBedTint(palette, depth);
            column = body + bed * transmission * (1.0 - opacity);
        }
        vec3 water = mix(column, reflection, fresnel) + sun * glint * float(dot(face, L) > 0.0);
        color = mix(bed, mix(water, white * froth, foam), edge);
    }
    levelDissolve();
    outColor = vec4(toDisplay(exposed(color)), 1.0);
    outID = objectID;
}
