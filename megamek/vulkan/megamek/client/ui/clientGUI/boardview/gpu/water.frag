// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=11) in vec4 currentShape;
layout(location=12) in float restHeight;
layout(location=14) in float windLee;
layout(location=15) flat in vec4 rowBearing;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
layout(constant_id=0) const bool blendStreams = false;

layout(set=0,binding=6) uniform sampler2DArray u_field;
layout(set=0,binding=7) uniform sampler2DArray u_detail;
layout(set=0,binding=8) uniform sampler2DArray u_ocean;
#define specularAntialiasingFlag
#define WATER_PASS
MODEL_LIGHTING

// Only water uses these bindings for contacts. The first 32 bytes describe a field
// that can persist long after the last hull has cleared the surface.
layout(set=0,binding=12) uniform sampler2DArray u_waterWake;
layout(set=0,binding=13) uniform sampler2DArray u_waterCut;

// The last contact records describe recent falls. Resolve them on the displaced water
// itself, so foam follows waves, lighting and the shoreline without a projected decal.
float impactRings(vec3 point, vec4 small, vec2 noise, inout vec2 slope) {
    float foam = 0.0;
    for (int i = int(cutCount); i < int(cutCount + splashCount); i++) {
        vec4 source = cuts[i].tile; // XYZ at the waterline, radius in metres
        vec4 flow = cuts[i].flow; // current displacement, energy, body scale
        vec2 d = (point.xy - source.xy - flow.xy) / u_metre;
        if (abs(point.z - source.z) > .45 * WATER_LEVEL || dot(d, d) > (source.w + 4.0) * (source.w + 4.0)) continue;
        vec4 shape = cuts[i].wind; // long axis, front width, age in seconds
        d = entryRay(d, shape);
        float distance = length(d);
        vec2 outward = d / max(.08, distance);
        float ripple = .68 * small.b + .39 * small.a + .64 * noise.x;
        float crest = (distance - source.w + .54 * ripple + .29 * dot(outward, small.rg)) / shape.z;
        float wave = 1.0 - smoothstep(.0, 1.85, abs(crest));
        float echo = 1.0 - smoothstep(.0, 1.33, abs(crest + 2.8));
        float froth = 1.0 - smoothstep(1.1, 3.8, distance / flow.w - shape.w);
        float air = froth * (1.0 - smoothstep(.54, 2.45, shape.w));
        slope += flow.z * (outward * (.09 * (crest + .13) * wave + .08 * (crest + 2.8) * echo)
              + .66 * air * small.rg);
        float bubbles = smoothstep(-.28, .17, ripple + .69 * noise.y - .12 * shape.w);
        float front = 1.0 - smoothstep(.16, 1.42, abs(crest + .36));
        float side = 1.0 - abs(dot(outward, shape.xy));
        float lace = mix(.41, 1.0, side) * front + .30 * echo;
        foam = max(foam, flow.z * max(lace, air) * (.12 + 1.03 * bubbles));
    }
    return min(foam, 1.0);
}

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
            if (textureLod(u_waterCut, vec3((cell + .5) * .25, 0.0), 7.0).r == 0.0) continue;
            vec3 uv = vec3((cell + at) * .25, 0.0);
            vec4 wind = cuts[i].wind, flow = cuts[i].flow;
            float nearBody = textureLod(u_waterCut, uv, wind.w).r;
            vec2 outward = normalize(at - .5 + 1e-5);
            if (largeHull(i)) {
                if (nearBody <= .001) continue;
                // Orient breakers by the local hull normal, even inside a recess or alongside a flat deck.
                float stepUv = exp2(wind.w) / float(textureSize(u_waterCut, 0).x);
                vec2 gradient = vec2(textureLod(u_waterCut, uv + vec3(stepUv, 0, 0), wind.w).r,
                                     textureLod(u_waterCut, uv + vec3(0, stepUv, 0), wind.w).r) - nearBody;
                if (dot(gradient, gradient) > .0001) outward = -normalize(gradient);
            }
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

// WATER_REFLECTION

// Coordinates and gradients are in hex widths. Displacement (layer 3) shares the swell patch.
vec4 oceanBand(int band, vec2 position, vec2 dx, vec2 dy) {
    float scale = WATER_WIDTH / (u_metre * WAVE_PATCHES[band == 3 ? 0 : band]);
    vec3 uv = vec3(position * scale, band);
    vec2 sx = dx * scale, sy = dy * scale;
    // The sum bounds the squared footprint in any direction. Use mip zero only when it
    // fits within one texel, keeping gradient filtering across zoom and current changes.
    if (dot(sx, sx) + dot(sy, sy) <= 1.0 / (OCEAN_SIZE * OCEAN_SIZE)) {
        return textureLod(u_ocean, uv, 0.0);
    }
    return textureGrad(u_ocean, uv, sx, sy);
}

// Map screen-space distance derivatives back onto the water plane.
vec2 waterGradient(vec2 slope, vec2 dx, vec2 dy) {
    return vec2(dy.y * slope.x - dx.y * slope.y, dx.x * slope.y - dy.x * slope.x);
}

vec2 waterOutward(vec2 slope, vec2 dx, vec2 dy) {
    vec2 gradient = waterGradient(slope, dx, dy);
    return gradient * sign(dx.x * dy.y - dx.y * dy.x) * inversesqrt(max(1e-18, dot(gradient, gradient)));
}

// This projection is linear. Project its gradients only where a jet lands.
vec2 impactProjection(vec2 p, float arrival) {
    return vec2(dot(p, vec2(1.63, -.79)), arrival * .69) + .24 * p;
}

void main() {
    bool fall = surface.x > 0.0;
    bool cut = surface.x < 0.0;
    bool effects = u_waterEffects > 0.0;
    vec3 V = towardEye(world);
    vec3 L = normalize(-u_light[2].xyz);
    vec3 N = normalize(direction);
    vec2 p = world.xy / WATER_WIDTH;
    float grid = terrainGrid(p);
    // Capture gradients together before rejecting coverage or choosing the surface program.
    vec3 wxWorld = dFdx(world), wyWorld = dFdy(world);
    vec3 face = visibleFace(wxWorld, wyWorld, V);
    float variance = specularVariance(N);
    vec2 planeSlope = vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z));
    vec2 dx = dFdx(p), dy = dFdy(p);
    vec2 sheetDx = dFdx(texCoord), sheetDy = dFdy(texCoord);
    vec2 gapSlope = vec2(dFdx(tint.x), dFdy(tint.x));
    float arrival = waterImpactTime(texCoord.y, tint.x);
    vec2 arrivalSlope = vec2(dFdx(arrival), dFdy(arrival));

    // The first strip of the fall is still horizontal river. Keep its waves, refraction
    // and foam, and only pay for both paths while water is turning over the rock.
    FallingWater stream;
    float spill = 0.0;
    if (fall) {
        stream = fallingWater(u_detail, 0.0, texCoord, sheetDx, sheetDy, tint.rgb);
        spill = stream.spill;
    }
    vec2 uv = (world.xy * surface.y - surface.zw) / vec2(textureSize(u_field, 0).xy);
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    float shore = (field.r * 2.0 - 1.0) * SHORE_RANGE;
    vec2 shoreSlope = vec2(dFdx(shore), dFdy(shore));
    vec2 delay = shelfOffset(field);
    vec2 delayDx = dFdx(delay), delayDy = dFdy(delay);
    float depth = field.g * 4.0;
    // At a bank the vertical column can be ankle-deep while the eye sees gravel across
    // the river. Keep that bed submerged. Leave the physical depth for current and waves.
    float optical = depth;
    float sight = depth;
    float wetBank = 0.0;
    float lip = fall ? 1.0 - smoothstep(0.0, .25, texCoord.y) : 1.0;
    // Looking uphill from the receiving pool, the bed can be above the eye and still
    // several metres below the flow. Only the approach to a free fall stays horizontal.
    float incidence = fall ? V.z : clamp(dot(V, N), 0.0, 1.0);
    float beyond = 0.0;
    if (!cut && lip > 0.0) {
        float z = texelFetch(u_depth, ivec2(gl_FragCoord.xy), 0).r;
        sight = z > 0.0 ? submergedDepth(V, gl_FragCoord.z, z, incidence) : depth + 2.0;
        // A grazing ray through a sloping pool can leave it above the bed and hit
        // distant terrain or sky. Keep nearby submerged detail, then scatter the rest.
        beyond = smoothstep(max(.03, depth * .6), depth + .3, sight) * smoothstep(.08, .48, length(N.xy));
        beyond = max(beyond, smoothstep(.5, 1.65, sight - depth));
        wetBank = lip * smoothstep(.04, .46, sight) * (1.0 - smoothstep(0.0, .08, shore));
        optical = mix(depth, max(depth, min(sight, 1.25)), wetBank);
        if (fall) {
            // The opaque snapshot has no river in it. Fill gaps above the sill with the
            // upstream surface until the cliff itself is visible between the streams.
            float behind = wetBank * (1.0 - stream.cover);
            spill *= 1.0 - behind;
            stream.cover += behind;
        }
    }
    bool pool = !cut && spill < 1.0;
    vec2 current = effects ? waterSurfaceCurrent(field) : vec2(0.0);
    // A steep runnel between rock and bank can be narrower than a field texel.
    // Recover the surface slip lost to the stationary taps on either side, in
    // the direction of the local fall. Keep the faster jets and eddies intact.
    if (effects && pool && !fall) {
        float slip = smoothstep(.19, .62, length(N.xy)) * smoothstep(.0, .12, depth)
              * smoothstep(-.004, .012, shore) * (1.0 - smoothstep(.013, .13, length(current)));
        current += .116 * slip * N.xy;
    }
    vec4 carried = vec4(0.0);
    if (effects && pool && u_transportMix >= 0.0 && (dot(current, current) > .002 * .002 || (!fall && field.r < .90))) {
        carried = liquidHistory(uv);
        carried.ba = waterSigned(carried.ba);
        current += currentShape.zw * length(current);
    }
    float paletteIndex = round(tint.w);
    vec4 palette = waterPalette(fall ? surface.x - 1.0 : paletteIndex);
    vec4 habitat = vec4(0.0);
    if (!fall && waterHexes.x > 0) {
        // The crest can cross the elevation threshold. Compare connected pools at their undisturbed heights.
        float top = restHeight + (cut ? tint.y * WATER_LEVEL : 0.0);
        vec4 fringe, connected;
        terrainCoverage(vec3(world.xy, top) / u_metre, 14.0, (top + WATER_WIDTH / BOARD_HEX.x) / WATER_LEVEL,
              habitat, fringe, connected);
        if (dot(connected, vec4(1.0)) > .5) palette = connected;
    }
    float flowing = waterFlowShare(current);
    float wetShore = waterWetShore(habitat, depth, palette);
    float running = pool ? flowing * smoothstep(0.0, .04, depth) * (1.0 - wetShore) : 0.0;
    // The curved sheet normal would also trigger the river's sloping-bed rapids on the flat approach.
    float tilt = fall ? 0.0 : length(N.xy);
    float steepBank = riverWall(depth, shore);
    float wall = steepBank * running;
    float descent = running * smoothstep(.025, .28, tilt);
    vec4 wake = vec4(0.0);
    if (effects && pool && u_wakeEnabled > 0.0 && wakeMap.x > 0.0) { wake = waterContact(world.xy); }
    float quench = fall ? 0.0 : clamp(4.0 * (tint.w - paletteIndex), 0.0, 1.0);
    float agitation = pool && effects ? max(fall ? tint.w : tint.z, .48 * wake.g) : 0.0;
    float detail = effects ? rainRippleDetail(dx, dy) : 0.0;
    vec4 broad = textureLod(u_surfaceNoise, rainNoiseAt(p * .008 + .29), 0.0);
    // A coherent crosswind bends short crests over tens of metres. Keep the bending fixed in world
    // space as the wind turns, and filter the actual footprint before any divergent branches.
    vec3 turbulence = textureLod(u_surfaceNoise, rainNoiseAt(p * .035), 0.0).rgb;
    vec2 bend = (turbulence.gb - .5) * (.12 + .22 * running);
    vec2 bendDx = dFdx(bend), bendDy = dFdy(bend);
    LiquidFlow flow = liquidFlow(u_fallTime, FLOW_CYCLE, broad.g);
    vec2 wx = CROSSING * dx, wy = CROSSING * dy;
    vec2 drift = u_waterWind.z > 0.0 ? vec2(sin(u_levelClock * .47), cos(u_levelClock * .31)) * .025 : vec2(0.0);
    vec2 a = liquidFlowUv(p, current, flow, 0, vec2(0.0), 0.0);
    vec2 b = liquidFlowUv(p, current, flow, 1, vec2(0.0), 0.0);
    float preserve = mix(1.0, liquidFlowVariance(flow), flowing);
    vec2 shear = running * .39 * bend;
    vec2 grainX = 3.8 * (wx + CROSSING * dFdx(shear)), grainY = 3.8 * (wy + CROSSING * dFdy(shear));
    vec4 small = riverSample(CROSSING * (a + shear) * 3.8 + drift, grainX, grainY);
    if (flowing > 0.0) {
        vec4 second = riverSample(CROSSING * (b + shear) * 3.8 + drift, grainX, grainY);
        small = mix(small, second, flow.weight.y) * preserve;
    }
    small.rg = small.rg * CROSSING;
    vec2 fieldPerHex = vec2(WATER_WIDTH * surface.y) / vec2(textureSize(u_field, 0).xy);
    float shorePixel = abs(shoreSlope.x) + abs(shoreSlope.y);
    RiverDetail river = riverDetail(p + bend, current, flow, running, descent, wall, shore, shorePixel,
          agitation, broad, small, uv, fieldPerHex);

    if (cut && !gl_FrontFacing) discard;
    waterCoast = (1.0 - spill) * (1.0 - flowing);
    waterOpen = spill < 1.0 ? waterOffshore(world.xy) : 0.0;
    vec3 sunlight = sunlightAt(world);
    vec3 sun = directLight(sunlight, dot(face, L));
    vec3 sky = u_illumination[1].rgb;
    vec3 light = sky + sun * max(L.z, 0.0);
    float coverage = 1.0;
    vec3 color;
    if (cut) {
        // A board-edge section shows the column below its surface, without surface glints.
        if (localLights()) light += lavaIrradiance(world, vec3(0.0, 0.0, 1.0));
        vec3 kept = waterTransmission(palette, tint.y);
        float alpha = 1.0 - (1.0 - WATER_MAX_OPACITY) * max(max(kept.r, kept.g), kept.b);
        vec3 scatter = waterScatter(palette) * light * kept;
        // The opaque snapshot stores untinted rock. A ray through the cut can hit a bed much
        // deeper than the entry point, or leave the board entirely and return no bed light.
        float z = texelFetch(u_depth, ivec2(gl_FragCoord.xy), 0).r;
        vec3 bed = vec3(0.0);
        if (z > 0.0) {
            float submerged = max(0.0, tint.y + submergedDepth(V, z));
            waterCoast = 0.0;
            bed = incident(gl_FragCoord.xy) * waterBedTint(palette, submerged);
        }
        color = mix(bed, scatter, alpha);
    } else {
        if (dot(N, face) < 0.0) N = -N;
        float edge = pool ? max(max(wetBank, wall), smoothstep(0.0, .02, shore)) : 1.0;
        float foam = 0.0;
        float rough = .16;
        float froth = 1.0;
        float aerated = 0.0, plume = 0.0;
        float swash = 0.0;
        float impactLight = 0.0;
        float crest = 0.0;
        float rainCrest = 0.0;
        vec3 baseNormal = N;
        vec3 sheetLight = light;
        if (pool && effects) {
            if (fall) N = vec3(0.0, 0.0, 1.0);
            if (wall > 0.0 && !fall) {
                // A receding crest reveals the shallow strip of wall behind the surface.
                // The thin draining film changes opacity independently of wave height.
                float wet = sight * WATER_LEVEL / u_metre;
                edge *= 1.0 - smoothstep(0.0, .075, river.drawdown - wet);
            }
            vec4 fetch = waterFetch(world.xy);
            vec3 fetchEnergy = waterFetchEnergy(fetch);
            vec3 energy = waterFieldEnergy(field) * fetchEnergy;
            float openWater = smoothstep(0.0, 4.0, dot(fetch, vec4(1.0)));
            // Wind patches fade into the stationary calm ripple pattern as the swell settles.
            // Reuse the bend lookup in calm air, including after a zero-gravity reset.
            float gust = turbulence.r;
            if (u_waterWind.z > CALM_BREEZE) {
                float moving = textureLod(u_surfaceNoise, rainNoiseAt(p * .035 - u_waterDrift * .006), 0.0).r;
                gust = mix(gust, moving, smoothstep(CALM_BREEZE, 2.0 * CALM_BREEZE, u_waterWind.z));
            }
            float level = smoothstep(.975, .995, N.z);
            vec3 lit = waveLighting(field, energy, openWater, flowing, level, shore, gust);
            vec3 exposed = exposedBands(windLee);
            exposed.yz *= 1.0 - .85 * wake.b;
            lit *= exposed;
            energy *= exposed;
            float localWind = u_waterWind.z * exposed.z;
            // The mesh carries vertical motion. Reconstruct horizontal compression in the surface
            // so the water cannot pull sideways off a bank or a board cut.
            vec2 offset = vec2(0.0);
            vec4 swell = vec4(0.0);
            float compression = 0.0;
            if (energy.x > 0.0) {
                vec4 shape = oceanBand(3, p - delay, dx - delayDx, dy - delayDy);
                offset = shape.xy * (energy.x * u_metre / WATER_WIDTH);
                compression = shape.w * energy.x;
                swell = oceanBand(0, p - delay - offset, dx - delayDx, dy - delayDy);
            }
            // Sample the windrows while both the swell and the short-wave warp are available.
            float rows = smoothstep(WINDROW_START, .95, localWind) * fetchEnergy.y * waterCoast;
            float ribbon = 0.0;
            if (rows > 0.0) {
                vec2 at = p - .032 * u_waterDrift - .6 * offset + .49 * bend + .021 * small.rg;
                vec2 rowDx = dx + .49 * bendDx, rowDy = dy + .49 * bendDy;
                const float c = cos(WINDROW_STEP), s = sin(WINDROW_STEP);
                const mat2 turn = mat2(c, s, -s, c);
                vec2 scale = vec2(.19, 1.72);
                float first = foamThread(rowBearing.xy, scale, at, rowDx, rowDy).b;
                float next = rowBearing.w > 0.0 ? foamThread(turn * rowBearing.xy, scale, at, rowDx, rowDy).b : 0.0;
                ribbon = dot(vec2(first, next), rowBearing.zw) + .22 * (gust - .5);
            }
            vec2 shortA = a - offset + bend;
            vec2 shortDx = dx + bendDx, shortDy = dy + bendDy;
            vec4 chop = vec4(0.0), ripple = vec4(0.0);
            if (lit.y > 0.0 || lit.z > 0.0) {
                chop = oceanBand(1, shortA - delay, shortDx - delayDx, shortDy - delayDy);
                ripple = oceanBand(2, shortA, shortDx, shortDy);
                if (flowing > 0.0) {
                    vec2 shortB = b - offset + bend;
                    chop = mix(chop, oceanBand(1, shortB - delay, shortDx - delayDx, shortDy - delayDy), flow.weight.y);
                    ripple = mix(ripple, oceanBand(2, shortB, shortDx, shortDy), flow.weight.y);
                    chop.xyz *= preserve;
                    ripple.xyz *= preserve / mix(1.0, u_seaWind.w, flowing);
                }
            }
            // Current tears a long train of wind crests into short ripples. Exposed
            // stretches catch more wind than a lee eddy or the shelter of a bank.
            float lee = smoothstep(.22, .78, .58 * turbulence.g + .42 * broad.b);
            ripple.xyz *= 1.0 - running * (.45 + .34 * lee);
            vec2 slope, large;
            float elevation, caps;
            waveSlopes(swell, chop, ripple, energy, lit, flowing, slope, large, elevation, caps);
            // Transform the normal by the same warp as the moving surface. A
            // compressed crest steepens on the shallow side of a headland.
            vec2 change = vec2(dot(large, delayDx), dot(large, delayDy));
            float area = dx.x * dy.y - dy.x * dx.y;
            vec2 bendSlope = waterGradient(change, dx, dy) * (area / max(1e-18, area * area));
            // Bound compression at the silhouette, where derivatives can straddle a dry cell.
            bendSlope *= inversesqrt(1.0 + 5.0 * dot(bendSlope, bendSlope));
            slope -= bendSlope;
            large -= bendSlope;
            slope += currentShape.xy + pressure.xy;
            large += currentShape.xy + pressure.xy;
            float calmed = waterSlopeScale(habitat, wetShore);
            slope *= calmed;
            large *= calmed;
            crest = max(smoothstep(-.1, 1.0, elevation / (.25 + 1.6 * u_waterWind.z)),
                  smoothstep(.15, .55, compression));
            float channel = max(wall, running * smoothstep(.0, .055, shore));
            // Bottom drag slows advection on a shoal. A small standing crest still breaks
            // the surface above the pebbles, especially at the leading face of a pier.
            float thin = (1.0 - smoothstep(.065, .30, depth)) * smoothstep(.0, .03, depth);
            float riffle = thin * smoothstep(.0, .013, shore)
                  * max(smoothstep(.025, .22, carried.r), smoothstep(.002, .025, carried.a));
            // Lift pins the crest to the bed while bubbles continue downriver. Require both
            // so a banked turn stays smooth and the downstream foam loses its raised lip.
            float standing = smoothstep(.13, .51, carried.a + .19 * river.rapid.b) * smoothstep(.13, .61, carried.r);
            riffle = max(riffle, standing);
            large += river.rapid.rg * (.61 * running + .31 * riffle);
            large += river.capillary * (.26 * running * (1.0 - lee));
            slope += riverSlope(river, small.rg, running + .54 * riffle, descent, channel + .32 * riffle,
                  agitation, detail, localWind);
            // Shorten the windward face of current-borne ripples. Leave their travel,
            // the foam backtrace and the underlying stream direction alone.
            float resistance = smoothstep(0.0, .085, -dot(current, u_waterWind.xy))
                  * smoothstep(.22, .93, localWind) * fetchEnergy.z * level;
            float windward = max(0.0, dot(slope, u_waterWind.xy));
            vec2 steepening = u_waterWind.xy * (.60 * resistance * windward);
            slope += steepening;
            large += steepening;
            float surf = 0.0;
            // Keep the short wash alive through the last translucent centimetres.
            // Farther out only exposed shelves have room to carry the incoming set.
            float incoming = max(fetchEnergy.x, fetchEnergy.y * smoothstep(.0, .45, u_waterWind.z));
            float distance = max(0.0, shore * HEX_METRES);
            float metresDeep = field.g * WATER_COLUMN_METRES;
            float bankWash = (1.0 - smoothstep(.0, 1.75, distance)) * (1.0 - steepBank)
                  * smoothstep(.025, .21, u_waterWind.z);
            if (!fall && u_wavePixels > 0.0 && level > .001 && distance < 7.0
                  && (bankWash > .001 || incoming * (1.0 - flowing) > .001)) {
                vec4 bank = coastBank(u_field, uv, fieldPerHex / HEX_METRES, field);
                float exposure = level * mix(bank.z * sqrt(incoming) * (1.0 - flowing), 1.0, bankWash);
                vec2 seaward = bank.xy / max(length(bank.xy), .45);
                exposure *= (1.0 - wetShore) * exposed.y
                      * coastBacking(u_field, uv, fieldPerHex / HEX_METRES, seaward, distance);
                if (exposure > .001) {
                    float pixel = max(length(dx), length(dy)) * HEX_METRES;
                    ShoreWave wave = shoreWave(u_detail, p, seaward, distance, pixel, fetchEnergy.x, metresDeep);
                    surf = wave.foam * exposure;
                    float shoal = exposure * (1.0 - smoothstep(2.0, 7.0, distance));
                    swash = shoal * (.34 + .66 * wave.sheet) * smoothstep(.05, .7, u_waterWind.z);
                    float shoaling = 1.0 - smoothstep(.0, 2.4, metresDeep);
                    vec2 roll = seaward * ((.25 + .15 * shoaling) * wave.slope * shoal);
                    slope = slope * (1.0 - .61 * shoal) - roll;
                    large = large * (1.0 - .61 * shoal) - roll;
                    float retreat = shoal * (.45 - wave.sheet) * .016;
                    edge = max(max(wetBank, wall), smoothstep(retreat, .02 + retreat, shore));
                }
            }
            // Add both signed slopes before shading. Where crests cross they can
            // cancel as well as reinforce. The reflected front also carries foam.
            float rebound = 0.0;
            float wallSplash = 0.0, foamLoad = 0.0;
            float reflectedHeight = windReflection(distance, metresDeep) * exposed.y;
            if (!fall && (reflectedHeight > .001 || steepBank > .01) && level > .001
                  && u_waterWind.z > CALM_BREEZE && u_wavePixels > 0.0) {
                CoastSet reflected = coastSet(p, -coastLead(distance, metresDeep));
                vec2 seaward = waterOutward(shoreSlope, dx, dy);
                float facing = max(0.0, -dot(seaward, u_waterWind.xy));
                vec2 echo = coastEcho(reflected);
                float strength = reflectedHeight * level * openWater * (.21 + .79 * facing);
                vec2 returned = seaward * (.69 * strength * echo.y);
                slope += returned;
                large += returned;
                rebound = echo.x * strength;
                float run = coastRun(reflected, COAST_HIT);
                float leap = coastLeap(seaward, reflected);
                float reach = coastReach() * (.45 + run + 1.24 * leap);
                wallSplash = steepBank * smoothstep(.13, .70, localWind) * level
                      * (1.0 - smoothstep(.0, reach + .19, distance)) * (.62 + .38 * leap);
                foamLoad = .32 * run + .28 * leap;
            }
            float boil = 0.0, landing = 0.0, submergedAir = 0.0;
            if (!fall && tint.x < 3.0) {
                // The impact lattice stores distance to the closest landing in radii. Recover its
                // outward direction on the water plane, independent of camera azimuth and zoom.
                vec2 outward = waterOutward(gapSlope, dx, dy);
                float volume = waterBoil(texCoord.x, texCoord.y, tint.y, tint.x);
                // Move the broad upwelling outwards. Fine bubbles tear away on the local current.
                vec2 impactUv = impactProjection(p, arrival);
                vec2 impactDx = impactProjection(dx, arrivalSlope.x);
                vec2 impactDy = impactProjection(dy, arrivalSlope.y);
                vec4 roll = riverSample(impactUv, impactDx, impactDy);
                vec2 eddy = .12 * roll.rg + .043 * small.gr;
                vec4 spray = riverSample(CROSSING * a * 9.2 + eddy, wx * 9.2, wy * 9.2);
                if (flowing > 0.0) {
                    vec4 second = riverSample(CROSSING * b * 9.2 + eddy, wx * 9.2, wy * 9.2);
                    spray = mix(spray, second, flow.weight.y) * preserve;
                }
                float veil = .65 * roll.b + .48 * small.b + .42 * river.rapid.b;
                float lace = .58 * spray.b + .27 * spray.a + .26 * small.g + dot(river.capillary, vec2(.61, .39));
                float radius = tint.x + .50 * veil;
                float apron = volume * (1.0 - smoothstep(.45, 3.0, tint.x));
                boil = apron * (1.0 - smoothstep(.58, 2.1, radius));
                float shoulder = smoothstep(.06, .76, radius) * (1.0 - smoothstep(.85, 1.95, radius));
                // Water plunges below the lip, then turns up at the shoulder.
                // Resolve the long crest with the same travel time as the mesh.
                float phase = plungePhase(arrival, texCoord.x);
                float breaker = -sin(phase + 1.4 * roll.g + 1.15 * small.r + .76 * spray.b);
                vec2 roller = outward * (.13 * shoulder + .16 * breaker) + .48 * roll.rg;
                slope += roller * apron * detail;
                large += roller * (.46 * apron);
                float torn = smoothstep(.21, .48, .51 * apron + veil + lace + .13 * breaker);
                landing = max(boil * smoothstep(-.46, .13, lace + .28 * boil),
                      torn * smoothstep(.0, .34, apron)) * mix(.83, 1.0, detail);
                // Fine air follows the submerged jet. Sample a deeper layer with
                // view parallax and a delayed rise through a deeper pool. A portion
                // reaches the surface behind each roller and peels away as foam.
                float column = smoothstep(.0, .68, depth);
                float rise = .24 + .59 * column;
                vec2 under = impactUv - .64 * current * rise - V.xy * (.055 * column);
                vec4 cloud = riverSample(under * 1.38 + eddy + vec2(.0, .38 * rise),
                      impactDx * 1.38, impactDy * 1.38);
                float returnFlow = .5 + .5 * cos(phase + 9.5 * rise + 3.4 * cloud.r);
                float bubbles = .59 * cloud.b + .42 * cloud.a + .26 * veil;
                float band = smoothstep(.12, .86, radius) * (1.0 - smoothstep(1.05, 2.72, radius));
                float lift = smoothstep(.05, .41, bubbles + .19 * returnFlow + .16 * shoulder);
                plume = apron * column * (.26 + .74 * lift) * (1.0 - smoothstep(.55, 2.68, radius));
                float fringe = max(0.0, cos(phase + 1.8 * roll.b + spray.g));
                float escape = band * apron * (.2 + .8 * lift) * (.37 + .63 * fringe);
                landing = max(landing, escape * smoothstep(-.23, .16, lace + .23 * spray.a));
                submergedAir = apron * clamp(.19 + .44 * veil + .14 * shoulder + .23 * lace, .0, .54);
                // Bubbles close to the falls catch the same diffuse light as the suspended spray.
                impactLight = .78 * apron;
            }
            if (quench > .002) {
                // Heat roils even a sheltered pool. Carry the ragged fringe away with the local current.
                vec2 boilUv = CROSSING * p * 7.6 + vec2(.29, -.67) * u_fallTime + .16 * small.gr;
                vec4 vapor = riverSample(boilUv, wx * 7.6, wy * 7.6);
                float lace = vapor.b + .52 * small.b + .33 * small.r + .28 * vapor.a
                      + dot(river.capillary, vec2(.59, .44));
                float apron = smoothstep(-.06, .31, quench + .42 * lace - .04) * smoothstep(.003, .23, quench);
                float froth = apron * smoothstep(-.08, .34, lace + .20 * quench);
                vec2 roll = (.61 * vapor.rg + .36 * small.gr) * quench;
                slope += roll * detail;
                large += roll * .41;
                landing = max(landing, froth);
                submergedAir = max(submergedAir, .29 * froth);
                boil = max(boil, .56 * apron * quench);
            }
            if (u_wetness > 0.0) {
                vec3 rings = rainRippleField(p, detail);
                slope += rings.xy;
                rainCrest = rings.z;
            }
            float burst = 0.0;
            if (!fall && u_wakeEnabled > 0.0 && splashCount > 0.0) {
                burst = impactRings(world, small, river.capillary, slope);
            }
            vec3 broadNormal = normalize(N - vec3(large, 0.0));
            N = normalize(mix(N, vec3(0.0, 0.0, 1.0), .23 * descent * river.milk) - vec3(slope * edge, 0.0));
            light += sun * (.8 * (max(dot(broadNormal, L), 0.0) - max(L.z, 0.0)));
            light *= clamp(1.0 - dot(large, normalize(L.xy + vec2(0.0, .001))) * 1.1, .6, 1.4);

            float churn = mix(.55, 1.0, detail);
            float wash = max(wall, foamCoverage(optical, shore));
            // Even over a visible bed, air caught at a pier or in a rock's wake breaks the surface.
            wash = max(wash, .68 * smoothstep(.04, .42, carried.r) * smoothstep(.0, .04, depth)
                  * smoothstep(.0, .01, shore));
            float whitecap = burst;
            if (caps > 0.0) {
                float lace = riverSample(CROSSING * p * 2.3 + .53, wx * 2.3, wy * 2.3).b;
                float limit = 1.0 - .65 * caps;
                whitecap = max(whitecap, smoothstep(limit, limit + mix(.8, .12, detail), .5 + mix(small.b, lace, .6))
                      * smoothstep(0.0, .35, caps) * churn);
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
            // Break up the transported foam with the same moving capillaries that distort the reflection.
            float strands = .52 * river.rapid.b + .45 * small.b + .20 * small.a
                  + dot(river.capillary, vec2(.57, .37));
            // Only exposed water accumulates windrows. Leave the rapids and falls
            // to transport their own foam, even when the wind blows upstream.
            float fleck = ribbon + .48 * strands + .07 * caps;
            whitecap = max(whitecap, .51 * rows * smoothstep(.24, .51, fleck));
            // A reflected crest leaves short, torn streaks even where the bulk current runs parallel
            // to a quay. Break them into the existing foam, just behind the rising contact line.
            surf = max(surf, wallSplash * smoothstep(.15, .53, strands + foamLoad + .17 * river.rapid.g));
            surf = max(surf, 2.7 * rebound * smoothstep(.10, .48, strands + .23 * river.rapid.g));
            surf = max(surf, smoothstep(.012, .11, pressure.z) * smoothstep(.05, .35, strands + .17 * small.g));
            // Break the residual foam into threads even after the last sheet drains away.
            float residue = (1.0 - flowing) * smoothstep(.035, .39, carried.r);
            surf = max(surf, .79 * residue * smoothstep(.03, .32, strands + .28 * carried.r));
            // The chop envelope survives when individual capillary waves are smaller than a pixel.
            // Let short opposing waves tear the moving crest into flecks of spray.
            float crestLoad = ripple.z + .38 * chop.z * fetchEnergy.y;
            float breaking = resistance * smoothstep(.02, .135, windward) * smoothstep(.0, .069, crestLoad);
            whitecap = max(whitecap, breaking * smoothstep(.042, .26, strands + .14 * river.capillary.y));
            float carriedFoam = smoothstep(.08, .52, carried.r) * smoothstep(.24, .54, strands + .43 * carried.r);
            // Air concentrates on the turning rim. The clear core and torn outer edge
            // travel with the eddy, including after the bank is out of reach.
            float circulation = abs(carried.b);
            float rim = smoothstep(.05, .25, circulation) * (1.0 - smoothstep(.33, .84, circulation))
                  * smoothstep(.04, .22, length(currentShape.zw));
            float strandsAtRim = smoothstep(.08, .41, strands + .19 * carried.r + .12 * rim);
            carriedFoam = max(carriedFoam, .85 * rim * strandsAtRim);
            wash = max(wash, .61 * max(riffle, thin * rim));
            float flecks = smoothstep(.115, .39, strands + .13 * carried.r + .06 * riffle + .19 * river.capillary.y);
            carriedFoam = max(carriedFoam, .78 * riffle * flecks);
            // The arriving jet folds over the rising face. Let the flat runout show through
            // the moving lace, even when a strong jump aerates the full width of the river.
            float rising = smoothstep(-.004, .021, dot(currentShape.xy, current));
            carriedFoam = max(carriedFoam, standing * smoothstep(-.035, .24, strands + .20 * rising));
            // Break at the actual raised lip of a travelling wave. Its back drains
            // before the next crest, leaving darker, translucent water in the trough.
            float lift = (world.z - restHeight) / u_metre;
            float curl = descent * smoothstep(.02, .39, lift) * (.56 + .44 * rising);
            whitecap = max(whitecap, curl * smoothstep(-.24, .15, strands + .19 * river.capillary.x));
            whitecap = max(whitecap, .87 * carriedFoam);
            foam = max(max(river.rapids, river.drift), max(landing, whitecap)) * churn * wash;
            foam = max(foam, min(1.0, surf * churn));
            foam *= 1.0 - wetShore * .94;
            froth = mix(.78 + .34 * (small.b + .5), 1.25 + small.b, boil);
            froth *= 1.0 + descent * clamp(.57 * lift, -.24, .26);
            aerated = max(agitation * mix(.10, .35, river.rapids) + channel * (.023 + .13 * river.milk),
                  boil * boil * .5) * churn * wash;
            aerated = max(aerated, max(.10 * carried.r + .025 * riffle, submergedAir) * wash);
            aerated = max(aerated, (.17 + .15 * rising) * standing * wash);
            aerated = max(aerated, descent * river.milk * .26 * wash + .17 * curl);
            vec2 footprint = (abs(dx) + abs(dy)) * (OCEAN_SIZE * WATER_WIDTH / (u_metre * WAVE_PATCHES.z));
            rough = clamp(.16 + .04 * localWind + .06 * log2(1.0 + max(footprint.x, footprint.y)), .16, .45);
            rough = waterSlopeRoughness(tilt, max(rough, .22 * running));
            // Clear tongues retain sharp highlights between the broad lobes of the breakers.
            rough = mix(rough, .17 + .14 * river.milk + .12 * foam, descent * detail);
            rough = mix(rough, .52, submergedAir);
        }
        vec3 poolNormal = N;
        float poolRoughness = rough;
        vec3 sheetNormal = N;
        float sheetRoughness = rough;
        if (fall) {
            sheetNormal = fallNormal(baseNormal, stream.ripple);
            sheetRoughness = mix(.16, .45, stream.air);
            N = normalize(mix(N, sheetNormal, spill));
            edge = stream.cover * mix(edge, 1.0, spill);
            foam = mix(foam, stream.white * mix(.35, 1.0, u_waterEffects), spill);
            froth = mix(froth, stream.light, spill);
            rough = mix(rough, sheetRoughness, spill);
            light = mix(light, sheetLight, spill);
        }
        N = shadingNormal(N, face, V);
        rough = max(rough, boardRoughness(.16, variance));
        const vec3 f0 = vec3(.02037);
        vec3 localGlint = vec3(0.0);
        if (localLights()) {
            // Walk the cell once for the pool and the falling sheet. Only the sun needs the orthographic glare cap.
            vec3 sheetGlint;
            vec3 ambient = lavaLighting(world, vec3(0.0, 0.0, 1.0), V, f0, fall ? 2 : 1,
                  fall ? shadingNormal(poolNormal, face, V) : N, fall ? poolRoughness : rough, localGlint,
                  shadingNormal(sheetNormal, face, V), sheetRoughness, sheetGlint);
            if (fall) localGlint = mix(localGlint, sheetGlint, spill);
            light += ambient;
            sky += ambient;
        }
        float fresnel = specularAlbedo(max(dot(N, V), 0.0), rough, f0).r;
        vec3 reflected = reflect(-V, N);
        vec3 ground = groundBounce(sunlight, L);
        vec3 reflection = environmentRadiance(reflected, rough, ground, sky);
        if (effects && u_cloudEnabled > .5 && reflected.z > .02) {
            float coverage = reflectedClouds(world, reflected, rough, wxWorld, wyWorld);
            // Isotropic scattering from sky, ground and the unoccluded source. Match the analytic
            // environment's upper-hemisphere fraction without shading the cloud by its own shadow.
            vec3 source = u_illumination[0].rgb;
            vec3 cloud = .5 * (sky + groundBounce(source, L)) + .25 * source;
            reflection += coverage * (.5 + .5 * reflected.z) * (cloud - .9 * sky);
        }
        reflection = shelteredSky(world, reflected, ground, reflection);
        if (pool && u_reflectionRange > 0.0 && foam < .96 && spill < .95) {
            // Fine capillaries broaden the light lobe. Let larger waves and the current steer its centre.
            vec3 mirror = normalize(mix(baseNormal, N, .32 + .42 * u_waterWind.z + .18 * running));
            // Keep the full search along banks, at grazing angles and in contact with units.
            // Use the underlying surface for this decision so individual ripples cannot flip it.
            bool sparse = shore > .30 && dot(baseNormal, V) > .35 && wake.a <= 0.0
                  && (u_waterWind.z * (1.0 - windLee) > WINDROW_START || waterOpen > 0.0
                  || (u_wavePixels > 0.0 && u_wavePixels * gl_FragCoord.w < 64.0));
            vec4 hit = waterReflection(reflect(-V, mirror), rough, sparse);
            // The steepening surface breaks up a reflected cliff even before the water turns white.
            float coherence = 1.0 - descent * (.61 + .32 * river.milk);
            reflection += (hit.rgb - hit.a * reflection) * (1.0 - spill) * coherence;
        }
        float glint = pointReflectance(N, L, V, rough, f0).r;
        if (orthographicView()) {
            // A level orthographic lake can reflect the sun across the whole screen.
            float knee = .225 * max(L.z, 0.0);
            if (glint > knee) glint = knee + knee * (glint - knee) / glint;
        }
        // On steep beds the projected foam stretches down the face. Break it into
        // strands with the current's small eddies and scatter light as in the free fall.
        float steep = smoothstep(.46, .92, tilt);
        float bubbles = dot(river.capillary, vec2(.83, .71)) + .32 * river.rapid.g;
        foam *= 1.0 - steep * detail * .32 * (1.0 - smoothstep(-.36, .12, bubbles));
        // The lit faces of small breakers stand out against the air suspended in their troughs.
        // Keep their relief on a shaded reach, where the spray receives mostly skylight.
        float facet = dot(N, L) - dot(baseNormal, L);
        float textureLight = 1.12 * bubbles + .64 * river.rapid.b + .60 * facet;
        froth *= 1.0 + clamp(textureLight - .11, -.64, .68) * descent * detail;
        float broken = smoothstep(-.055, .31, bubbles + .56 * small.a + .37 * small.g);
        float lather = smoothstep(.0, .45, agitation) * descent * detail * foamCoverage(optical, shore);
        foam = mix(foam, max(foam * (.73 + .27 * broken), .82 * broken), lather);
        // A dense stream carries more colour over the rim. As air fills it on the way down,
        // it approaches the lighter foam of the landing pool without losing its source palette.
        float stain = .42 + .16 * steep;
        if (fall) { stain = mix(stain, .74 + .16 * stream.volume - .39 * clamp(stream.air, .0, 1.0), spill); }
        vec3 white = waterFroth(palette, stain)
              * mix(light, fallIrradiance(light, sky, sunlight * max(L.z, 0.0)), max(impactLight, max(spill, steep)));
        vec3 bed = vec3(0.0);
        vec3 column = vec3(0.0);
        if (pool) {
            // Retain the moving part of the refraction. In a channel the mean deflection
            // alone would saturate the bounded search and freeze the wall against the bed.
            // The many tiny facets of a rapid scatter an image of the bed. Only the
            // resolved waves can bend it coherently over the whole column.
            vec3 refractor = normalize(mix(N, baseNormal, .71 * descent));
            vec3 ray = refract(-V, refractor, .7502);
            float shear = running * (1.0 - smoothstep(.21, .36, shore));
            ray -= .90 * shear * (V + refract(-V, baseNormal, .7502));
            vec2 pixel = refractedPixel(ray, depth * edge * (1.0 - spill) * (1.0 - .77 * descent), planeSlope);
            float z = texelFetch(u_depth, ivec2(pixel), 0).r;
            float hidden = beyond * (1.0 - wetBank);
            if (z <= 0.0 && (V.z <= 0.0 || descent > 0.0)) hidden = 1.0;
            vec3 scattered = .28 * waterShallows(palette) * light;
            bed = mix(incident(pixel), scattered, hidden);
            // The colour is the column the light actually crosses: down to whatever the refracted ray reaches, a bed,
            // a rock or a unit, and back up along that ray. From above, that is its depth. Where the snapshot lacks
            // what lies below (sky, terrain beyond the pool, a fall's lower pool), the column's own depth stands in.
            float seen = z > 0.0
                  ? max(0.0, submergedDepth(V, gl_FragCoord.z + dot(planeSlope, pixel - gl_FragCoord.xy), z, incidence)) : depth;
            seen = mix(depth, seen, lip * (1.0 - hidden));
            // At grazing angles the bounded screen-space ray can still hit the near bank
            // far above the refracted bed. Fade the stretched image into the local column.
            // Keep contacts at the surface and the inclined water over a ledge sharp.
            if (!fall) {
                float grazing = (1.0 - smoothstep(.115, .43, incidence)) * (1.0 - smoothstep(.03, .29, tilt));
                float bank = 1.0 - smoothstep(.14, .34, shore);
                float missed = grazing * bank * smoothstep(.008, .10, depth - seen) * smoothstep(.0, .017, seen);
                bed = mix(bed, scattered, missed);
                seen = mix(seen, depth, missed);
            }
            // .5628: the squared ratio of refractive indices. Below the surface the ray is steeper than V.
            float slant = inversesqrt(1.0 - .5628 * (1.0 - incidence * incidence));
            optical = seen * (WATER_PATH - 1.0 + slant) / WATER_PATH;
            vec3 body;
            float opacity;
            vec3 kept = waterTransmission(palette, optical);
            waterBody(palette, optical, kept, waterScatter(palette), light, broad.r, crest, river.milk,
                  small.b, running, body, opacity);
            // Suspended material pools in the shallows of chemical ponds. Follow
            // the continuous bed depth and move only the fine scum with the surface.
            if (palette.w > 0.0) {
                float shoal = 1.0 - smoothstep(.48, 1.89, depth);
                vec2 pond = p * .091 + .015 * (turbulence.rg + .6 * broad.gb);
                float flecks = .34 * turbulence.b + .24 * broad.g + .15 * turbulence.r
                      + .27 * textureLod(u_surfaceNoise, rainNoiseAt(pond), 0.0).g + .20 * small.b;
                float murk = smoothstep(.37, .82, flecks + .16 * shoal);
                vec3 suspension = mix(vec3(.48, .67, .78), vec3(1.35, 1.10, .78), shoal);
                float scum = smoothstep(.68, .87, flecks + .064 * shoal + .23 * small.b + .12 * small.g);
                vec3 matter = mix(body * suspension, waterShallows(palette) * light * opacity, .42 * murk);
                matter += vec3(.068, .087, .016) * light * scum * (.25 + .75 * shoal) * opacity;
                body = mix(body, matter, palette.w * smoothstep(.04, .39, optical));
            }
            body = mix(body, waterSediment(habitat) * light * opacity, wetShore);
            float behind = max(dot(normalize(-V.xy + 1e-5), normalize(L.xy + 1e-5)), 0.0);
            body += waterShallows(palette) * (sun * (.15 + .85 * behind * behind) * .6 + light * .25)
                  * crest * max(opacity, .35) * (1.0 - wetShore);
            // From directly above, alternating crests and troughs remain visible even with little reflection.
            body *= 1.0 + clamp(rainCrest, -1.0, 1.0) * .35;
            body = mix(body, white * .85, aerated);
            opacity = mix(opacity, .85, aerated);
            // The refraction snapshot also contains rocks and objects with no bank profile.
            // Apply the column tint once, across the entire visible bed.
            waterCoast = 0.0;
            vec3 transmission = waterBedTint(palette, optical);
            // Air in fast water scatters light from the bed. With motion off, estimate
            // that loss of clarity from the slope. Shallow margins stay transparent.
            float scatter = (effects ? descent * (.34 + .66 * river.milk) : .83 * smoothstep(.09, .60, tilt))
                  * smoothstep(.015, .29, optical);
            bed = mix(bed, scattered, scatter);
            // The turbulent sheet scatters light that otherwise draws a bright,
            // stationary line of focused sunlight across the incoming crests.
            float frothy = swash * (1.0 - smoothstep(.03, .34, optical));
            column = body + bed * transmission * (1.0 - opacity) * (1.0 - .52 * frothy);
            // Light scattered by air below the surface still crosses coloured water.
            // Fade against a visible shallow bed instead of painting bubbles over it.
            if (plume > .0) {
                vec3 airLight = white * mix(waterShallows(palette), vec3(1.0), .42);
                column = mix(column, airLight, .51 * plume * smoothstep(.0, .38, optical));
            }
            column += light * waterShallows(palette) * (.10 * frothy);
            float suspended = carried.g * smoothstep(.0, .2, optical);
            column = mix(column, light * vec3(.16, .124, .073), .28 * suspended);
        }
        float through = 0.0;
        if (fall) {
            // A gap in the sheet sees the finished lower pool, which isn't in the
            // opaque refraction snapshot. Only send the stream's own light to the blend.
            vec3 kept = waterTransmission(palette, .04 + .28 * stream.volume);
            vec3 scatter = mix(waterScatter(palette), waterShallows(palette), .4);
            float clarity = dot(kept, vec3(.2126, .7152, .0722));
            through = spill * clarity * (1.0 - foam) * (1.0 - fresnel);
            column = mix(column, scatter * light * (1.0 - clarity), spill);
        }
        vec3 water = mix(column, reflection, fresnel) + sun * glint * float(dot(face, L) > 0.0) + localGlint;
        vec3 lit = mix(water, white * froth, foam);
        if (pool) { lit *= mix(grid, 1.0, orthographicView() ? spill : max(spill, .86 * descent * foam)); }
        if (fall) {
            coverage = edge * (1.0 - through);
            if (!blendStreams && coverage <= dissolveThreshold()) discard;
            color = lit / (1.0 - through);
        } else {
            color = mix(bed, lit, edge);
        }
    }
    levelDissolve(u_detailTime);
    outColor = vec4(toDisplay(exposed(color)), blendStreams ? coverage : 1.0);
    outID = objectID;
}
