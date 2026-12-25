// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(binding=6) uniform sampler2DArray u_field;
layout(binding=8) uniform sampler2DArray u_ocean;

layout(location=11) out vec4 currentShape; // surface slope, then fractional eddy velocity
layout(location=12) out float restHeight;
layout(location=14) out float windLee;
layout(location=15) flat out vec4 rowBearing;

// Interpolate between fixed world bearings. Rotating one texture with the
// wind would sweep the foam sideways faster the farther it is from the origin.
vec4 foamBearing() {
    float bearing = atan(u_waterWind.y, u_waterWind.x) / WINDROW_STEP;
    float angle = mod(floor(bearing), WINDROW_SECTORS) * WINDROW_STEP;
    float weight = smoothstep(0.0, 1.0, fract(bearing));
    return vec4(cos(angle), sin(angle), normalize(vec2(1.0 - weight, weight)));
}

// Sample the skyline upwind of the undisturbed surface, never the displaced crest.
// The eased ocean bearing turns continuously, including through a compass wrap.
float windShadow(vec3 point) {
    vec2 uv = point.xy * u_waterExposureMap.xy + u_waterExposureMap.zw + vec2(0.0, .5);
    vec2 stepUV = u_waterWind.xy * (u_metre * u_waterExposureMap.xy);
    vec2 margin = .5 / vec2(textureSize(u_waterExposure, 0));
    float level = point.z / u_levelHeight + 64.0;
    // Exponentially spread probes. Use the broader skyline only where the gap
    // between samples could otherwise miss a single building.
    const float metres[7] = float[7](14.0, 35.0, 60.0, 94.0, 141.0, 204.0, 288.0);
    float horizon = 0.0;
    for (int i = 0; i < 7; ++i) {
        vec2 at = clamp(uv - stepUV * metres[i], vec2(0.0, .5) + margin, 1.0 - margin);
        vec2 top = textureLod(u_waterExposure, at, 0.0).gb * 255.0;
        float height = mix(top.x, top.y, smoothstep(60.0, 178.0, metres[i])) - level;
        horizon = max(horizon, (height - .10) * (.25 * WATER_COLUMN_METRES / metres[i]));
    }
    // Half shelter at about four obstacle heights. Let the wind recover
    // continuously behind tall cliffs, without a flat strip of dead water.
    float slope = 4.5 * max(0.0, horizon - .035);
    return slope * slope / (1.0 + slope * slope);
}

// Average the surface across a vertex footprint and slope it toward the lower side.
// The signed height is in metres. Reconstructing the slope here keeps individual
// history texels out of close-up reflections without extra per-pixel lookups.
float currentLift(vec2 uv, vec2 scale, float weight) {
    vec2 stepUV = scale * WATER_PROBE_METRES;
    vec2 east = waterSigned(liquidHistory(uv + vec2(stepUV.x, 0.0)).ba);
    vec2 west = waterSigned(liquidHistory(uv - vec2(stepUV.x, 0.0)).ba);
    vec2 north = waterSigned(liquidHistory(uv + vec2(0.0, stepUV.y)).ba);
    vec2 south = waterSigned(liquidHistory(uv - vec2(0.0, stepUV.y)).ba);
    currentShape.xy = vec2(east.y - west.y, north.y - south.y) * (weight / (2.0 * WATER_PROBE_METRES));
    currentShape.zw = waterSwirl(vec2(east.x - west.x, north.x - south.x)) * weight;
    return (east.y + west.y + north.y + south.y) * (.25 * weight);
}

// Follow only wavelengths the triangulation can carry. The short ripples stay in the normal map.
// Use the projected size at the shared vertex, independent of the chunk and its mesh LOD.
float waveLift(vec4 p, vec4 patchData, vec4 contact, vec2 landing, vec3 normal) {
    restHeight = p.z;
    rowBearing = u_waterWind.z > WINDROW_START ? foamBearing() : vec4(0.0);
    currentShape = vec4(0.0);
    pressure = vec3(0.0);
    float pixels = u_wavePixels / max(abs((u_view * p).w), 1.0);
    float visible = smoothstep(40.0, 90.0, pixels);
    float breeze = smoothstep(CALM_BREEZE, .22, u_waterWind.z);
    // A board cut follows its pool at the top. Its foot and the waterfall sheets stay anchored.
    bool pool = patchData.x == 0.0;
    bool anchored = patchData.x > 0.0 || (patchData.x < 0.0 && contact.g > .0001);
    windLee = breeze > 0.0 && u_wavePixels > 0.0 && !anchored ? breeze * windShadow(p.xyz) : 0.0;
    bool plunge = pool && contact.x < 3.0;
    bool rapid = pool && u_waterEffects > 0.0 && normal.z < .99998;
    if (anchored || visible <= 0.0
          || (breeze <= 0.0 && u_transportMix < 0.0 && !plunge && !rapid && u_wakeEnabled <= 0.0)) return 0.0;
    vec2 fieldPixel = 1.0 / vec2(textureSize(u_field, 0).xy);
    vec2 uv = (p.xy * patchData.y - patchData.zw) * fieldPixel;
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    vec4 fetch = waterFetch(p.xy);
    float bank = (field.r * 2.0 - 1.0) * SHORE_RANGE;
    float reach = smoothstep(1.0, 12.0, dot(fetch, vec4(1.0)));
    float height = 0.0;
    float displacement = 1.0;
    // Flow lifts the surface even in still air. Keep it out of falls, slopes and dry cuts.
    vec2 velocity = waterSurfaceCurrent(field);
    if (u_transportMix >= 0.0 && reach > 0.0 && field.r >= .5 && dot(velocity, velocity) > .002 * .002) {
        height = currentLift(uv, fieldPixel * (patchData.y * u_metre), reach);
    }
    if (rapid) {
        // Equal heights on either side of the mouth see the same crest. Advancing
        // the phase in elevation sends it downhill regardless of the channel bearing.
        vec2 metres = p.xy / u_metre;
        float vertical = .25 * WATER_COLUMN_METRES * u_metre / u_levelHeight;
        float head = p.z / u_metre * vertical;
        float tilt = length(normal.xy);
        float speed = length(velocity);
        // A subpixel ripple at a steep lip can uncover the pool several metres below for one frame.
        // Keep the moving normals and foam, lifting the mesh only as the ripple becomes resolvable.
        const float riffleHeight = .22;
        float slope = smoothstep(.008, .08, tilt);
        displacement = mix(1.0, smoothstep(.5, 1.0, riffleHeight * pixels / HEX_METRES), slope);
        float strength = slope * smoothstep(.0, .05, bank)
              * smoothstep(.009, .074, speed) * (.58 + .76 * contact.z);
        vec2 k = vec2(.82, .47), h = vec2(-.61, .94);
        float bend = dot(metres, k) + 1.3 * u_fallTime;
        float crest = 1.12 * head + 6.8 * u_fallTime + 1.26 * sin(bend);
        float riffle = dot(metres, h) + 1.45 * head + .68 * sin(2.9 * u_fallTime);
        vec2 grade = -vertical * normal.xy / max(normal.z, .35);
        // Short standing waves lift the last part of the approach. The same current
        // draws them out and flattens them as the water accelerates over the brow.
        float jet = max(smoothstep(.072, .13, speed), smoothstep(.014, .16, contact.z));
        float roll = smoothstep(.007, .044, tilt) * (1.0 - smoothstep(.21, .48, tilt))
              * smoothstep(.0, .046, bank) * smoothstep(.003, .038, speed) * (1.0 - jet);
        float boil = 2.08 * dot(metres, h) + 1.69 * sin(bend) + 1.8 * u_fallTime;
        height += roll * (.24 + .21 * sin(boil));
        currentShape.xy += roll * .21 * cos(boil) * (2.08 * h + 1.69 * cos(bend) * k);
        pressure.z += roll * .27 * (1.0 + sin(boil));
        // Preserve the fine chop in the normals. A full height wave on a short
        // landing would fold the sheet over the jet behind it.
        height += strength * (1.0 - .78 * jet) * (.33 * sin(crest) + riffleHeight * sin(riffle));
        currentShape.xy += strength * (.33 * cos(crest) * (1.12 * grade + 1.26 * cos(bend) * k)
              + riffleHeight * cos(riffle) * (h + 1.45 * grade));
        // A standing crest piles up against the upstream face of a rock. The local current
        // has already turned, so use the bed's fall line for the direction of incidence.
        float gap = bank * HEX_METRES;
        if (gap > 0.0 && gap < 2.8 && length(grade) > .24) {
            vec2 seaward = coastNormal(u_field, uv, fieldPixel * (patchData.y * u_metre));
            float hit = smoothstep(.24, .65, dot(grade, seaward));
            float pile = hit * (1.0 - smoothstep(.35, 2.8, gap)) * (.59 + .17 * sin(crest));
            height += pile;
            currentShape.xy -= seaward * pile * smoothstep(.2, 1.3, gap);
            pressure.z += .32 * pile;
        }
    }
    if (breeze > 0.0) {
        vec3 energy = waterWaveEnergy(p.xy, field, fetch) * exposedBands(windLee);
        if (energy.y > 0.0 || energy.x > 0.0) {
            float spacing = max(3.5, 5.5 * pow(64.0 / pixels, .6));
            vec2 mip = max(vec2(0.0), log2(spacing * OCEAN_SIZE / WAVE_PATCHES.xy));
            vec2 metres = p.xy / u_metre - shelfOffset(field) * HEX_METRES;
            float swell = textureLod(u_ocean, vec3(metres / WAVE_PATCHES.x, 3.0), mip.x).b;
            float chop = textureLod(u_ocean, vec3(metres / WAVE_PATCHES.y, 1.0), mip.y).b;
            height += breeze * (swell * energy.x + chop * energy.y);
        }
        float distance = max(0.0, bank) * HEX_METRES;
        if (distance < 6.0 && reach > 0.0) {
            float depth = field.g * WATER_COLUMN_METRES;
            float lead = coastLead(distance, depth);
            vec2 at = p.xy / u_boardScale.x;
            float wall = riverWall(field.g * 4.0, bank);
            float reflectance = windReflection(distance, depth);
            if (wall > 0.0 || reflectance > 0.0) {
                CoastSet waves = coastSet(at, lead);
                float rise = wall * coastReach() * (1.35 * coastRun(waves, 0.0) - .45);
                float echo = coastEcho(coastSet(at, -lead)).x;
                height += breeze * reach * (1.0 - .72 * windLee) * (rise + reflectance * echo);
            }
        }
    }
    if (pool && field.r >= .5 && (u_wakeEnabled > 0.0 || plunge)) {
        float depth = field.g * WATER_COLUMN_METRES;
        float distance = bank * HEX_METRES;
        float bounce = coastReflectance(distance, depth);
        vec2 metre = fieldPixel * (patchData.y * u_metre);
        if (u_wakeEnabled > 0.0) {
            vec3 pulse = contactWaves(u_field, p.xyz, uv, metre, distance, bounce);
            pressure.xy = pulse.xy;
            height += pulse.z;
        }
        if (plunge) {
            float volume = waterBoil(landing.x, landing.y, contact.y, contact.x);
            float arrival = waterImpactTime(landing.y, contact.x);
            float wave = cos(plungePhase(arrival, landing.x));
            float core = 1.0 - smoothstep(.0, .85, contact.x);
            float apron = 1.0 - smoothstep(.38, 3.0, contact.x);
            height += volume * apron * (.23 * wave - .15 * core);
            if (bounce > .01) {
                // A hard bank sends the roller back after a round trip across the gap.
                float speed = sqrt(9.81 * clamp(depth, .3, 8.0));
                float phase = plungePhase(arrival + 2.0 * distance / speed, landing.x);
                float reflected = .085 * bounce * volume * apron * smoothstep(.0, .85, contact.x);
                height += reflected * cos(phase);
                pressure.xy -= coastNormal(u_field, uv, metre) * (9.5 / speed * reflected * sin(phase));
                pressure.z += max(0.0, reflected * cos(phase));
            }
        }
    }
    // Shoaling limits the trough before the shallow bed can break through it.
    float limit = min(WAVE_LIMIT, max(.01, .40 * field.g * 4.0 * u_levelHeight / u_metre));
    float ratio = height / limit;
    float attenuation = visible * inversesqrt(1.0 + ratio * ratio);
    currentShape *= attenuation;
    pressure *= attenuation;
    return height * attenuation * u_metre * displacement;
}
