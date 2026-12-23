// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(constant_id=0) const bool blendRoad = false;
layout(location=10) flat in vec2 roadCentre;

// The shared noise tile is also sampled by vegetation. Fade unresolved cells to their mean without
// requiring a second copy of the tile or implicit derivatives in material-dependent branches.
vec4 wearNoise(vec2 m, float size, float offset, float pixel) {
    float footprint = pixel * 64.0 / size;
    if (footprint >= 2.0) { return vec4(.5); }
    vec4 noise = textureLod(u_surfaceNoise, rainNoiseAt(m / size + offset), 0.0);
    return mix(noise, vec4(.5), smoothstep(.65, 2.0, footprint));
}

// Distances use the same tile pixels as RailRoute.border. A junction can lose several arms in one edit.
// Sample the charred ground material across every layer, including the former lane markings.
float brokenEnd(int cuts, vec2 position, vec2 metres, float pixel, inout float opacity) {
    const vec2 edge[6] = vec2[](vec2(0, .5), vec2(.375, .25), vec2(.375, -.25),
          vec2(0, -.5), vec2(-.375, -.25), vec2(-.375, .25));
    float scale = BOARD_HEX.x / u_boardScale.x;
    vec2 p = (position - roadCentre) * scale;
    float inward = 100.0;
    while (cuts != 0) {
        int side = findLSB(cuts);
        cuts &= cuts - 1;
        vec2 border = edge[side] * BOARD_HEX;
        vec2 normal = normalize(border);
        float across = abs(dot(p, vec2(normal.y, -normal.x)));
        // Keep the adjacent arm of a tight turn intact.
        if (across < BOARD_HEX.y * .25) { inward = min(inward, dot(border - p, normal)); }
    }
    if (inward >= 14.0) { return 0.0; }
    // A broken slab has a coarse, uneven edge with small chips along it. Filter both at distance.
    vec2 chips = wearNoise(metres, 19.0, .17, pixel).rg;
    float fracture = wearNoise(metres, 78.0, .67, pixel).r;
    float split = .25 + 2.7 * fracture * fracture + 1.15 * chips.x;
    float aa = max(.08, .5 * pixel * u_boardScale.z * scale);
    opacity *= smoothstep(split - aa, split + aa, inward);
    return (.78 + .22 * chips.x) * (1.0 - smoothstep(split, 7.0 + 4.0 * chips.y + 3.0 * fracture, inward));
}

// ROAD_WEAR

// Fragment the apron by the actual scanned relief, with coarse patches of loose soil
// between stones. Fall back to the filtered footprint before individual grains alias.
float brokenCoat(vec2 m, float pixel, vec3 uv, float lod, float grain, float cover, bool sealed) {
    float chips = textureLod(u_albedo, vec3(uv.xy * .63 + .19, uv.z), max(0.0, lod - .67)).a;
    float wash = wearNoise(m, 34.0, .37, pixel).b;
    float surface = (grain - .5) * 2.45 + (chips - .5) * .98 + (wash - .5) * .69;
    float width = clamp(pixel, .032, .23);
    float threshold = clamp(.5 + surface, width, 1.0 - width);
    float fragments = smoothstep(threshold - width, threshold + width, cover);
    float blend = mix(sealed ? .07 : .23, 1.0, smoothstep(.08, .38, pixel));
    return mix(fragments, cover, blend) * smoothstep(0.0, .03, cover);
}

// The mask remains in world space while parallax moves the material. Its RGB channels contain
// heading or tread and distance on wheel paths, join coordinates at transitions or the original paint tint.
float roadCoat(vec4 mask, int tag, vec2 m, float pixel, vec3 uv, float lod, float grain,
      inout vec4 base, inout vec3 orm, out vec3 bump, out float water, out float response) {
    int finish = (tag & 15) - 8; // GpuRoads.finish
    bool dirt = (tag & 16) != 0;
    response = dirt ? .15 : .65;
    float rut = mask.b * RUT_RANGE - RUT_OFFSET;
    vec2 across = rutDirection(m, rut);
    vec2 course = (mask.rg * 255.0 - 128.0) / 127.0;
    float hub = smoothstep(.04, .46, 1.0 - length(course));
    vec2 heading = course / max(length(course), .001);
    vec4 properties = vec4(grain, orm.g, orm.r, 0.0);
    float alpha = mask.a + (grain - .5) * min(mask.a, 1.0 - mask.a) * .7;
    vec3 edge = vec3(0.0);
    vec2 slope = vec2(0.0);
    float strength = 1.0;
    water = 0.0;
    bool track = finish == -5;
    if (track) {
        if (dirt) {
            strength = dirtTrack(m, pixel, mask.rg, rut, mask.a, across, base.rgb, properties, edge, slope, water);
        } else {
            strength = looseTrack(m, pixel, heading, mask.b * TRACK_HALF, hub, mask.a,
                  base.rgb, properties, edge, slope, water);
        }
    } else if (finish == -2 || finish == -6) {
        if (mask.a > .001) {
            water = asphaltWear(m, pixel, heading, mask.b, hub, uv.xy, mat2(0.0), base.rgb, properties, slope);
            if (finish == -6 && mask.a < 1.0) {
                alpha = brokenCoat(m, pixel, uv, lod, grain, mask.a, true);
            }
        }
    } else if (finish == -8) {
        base.rgb *= mix(.92, 1.06, wearNoise(m, 108.0, 0.0, pixel).g);
    } else if (finish == -7) {
        bool spill = mask.b > .5;
        float luma = dot(base.rgb, vec3(.2126, .7152, .0722));
        base.rgb = mix(base.rgb, vec3(luma), spill ? .65 : .5) * (spill ? 1.4 : 1.3);
        properties.g = .95;
        float broken = wearNoise(m, 16.0, .29, pixel).r;
        float lane = abs(abs((mask.g - .5) * 2.0 * roadProfile.x) - roadProfile.y);
        float wheels = 1.0 - smoothstep(roadProfile.z * .5, roadProfile.z, lane);
        float grit = mask.a * (spill ? mix(.55, .85, wheels) : 1.0) - (.6 * grain + .4 * broken);
        float dust = mask.a * smoothstep(.3, .7, broken) * (spill ? mask.a * mix(.15, .3, wheels)
              : .6 * smoothstep(.2, .7, wearNoise(m, 3.0, .53, pixel).g));
        alpha = max(smoothstep(-.08, .08, grit + (spill ? 0.0 : .15)) * (spill ? .85 : .6), dust);
    } else if (finish == 3) {
        base.rgb *= toLinear(mask.rgb);
        vec2 paint = paintWear(m, pixel);
        alpha *= 1.0 - paint.x;
        base.rgb *= 1.0 - .22 * paint.y;
    } else if (finish == 0) {
        base.rgb *= toLinear(mask.rgb);
    } else {
        if (finish < 0) { base.rgb *= toLinear(mask.rgb); }
        base.rgb *= mix(.95, 1.05, wearNoise(m, 108.0, 0.0, pixel).g);
        if (finish <= -3) {
            alpha = brokenCoat(m, pixel, uv, lod, grain, mask.a, finish == -3);
        } else if (finish == -1) {
            // Compact next to the asphalt. Beyond it larger stones stand out from the soil
            // where traffic has scattered them in patches along the shoulder.
            vec2 stones = wearNoise(m, 21.0, .37, pixel).bg;
            float wash = wearNoise(m, 187.0, .48, pixel).r;
            float thickness = (.57 - wash) * 1.23 + (stones.x - .5) * .62;
            float scatter = mask.a + 3.75 * mask.a * (1.0 - mask.a) * thickness;
            alpha = brokenCoat(m, pixel, uv, lod, grain, clamp(scatter, 0.0, 1.0), false);
            vec3 fines = mix(vec3(.69, .54, .41), vec3(1.34, 1.14, .87), stones.y);
            base.rgb *= mix(fines, vec3(1.12, 1.08, .99), smoothstep(.32, .8, grain));
            base.rgb *= 1.0 + .62 * (grain - .45);
        } else {
            float loose = wearNoise(m, 30.0, .37, pixel).b;
            float threshold = .05 + .8 * wearNoise(m, 192.0, .19, pixel).r + .12 * loose;
            float broken = smoothstep(threshold - .12, threshold + .12, mask.a + (grain - .5) * .32);
            alpha = mix(mask.a, broken, 4.0 * mask.a * (1.0 - mask.a));
            vec2 join = (mask.rg - .5) * 2.0 * roadProfile.x;
            float broad = textureLod(u_albedo, vec3(uv.xy * .21, uv.z), max(0.0, lod - 2.25)).a;
            float body = smoothstep(-.7, .5, join.x + (broad - .5) * .8 + (grain - .5) * .6);
            float carry = 1.0 - smoothstep(0.0, roadProfile.x, -join.x);
            float dust = (.10 + .15 * broad) * carry * carry;
            float wheels = 1.0 - smoothstep(roadProfile.z * .5, roadProfile.z, abs(abs(join.y) - roadProfile.y));
            float grit = smoothstep(.78 - .3 * carry, .90 - .3 * carry, grain) * carry;
            if (finish == 2) {
                base.rgb *= DIRT_LIGHT * .8 * mix(1.0, roadProfile.w, wheels * body);
                grit = .8 * wheels * (.4 + .6 * grain) * pow(carry, 1.3);
            }
            alpha *= min(1.0, max(body, dust + grit));
        }
    }
    float coverage = trackCoverage(edge, mask.a, dirt);
    orm.rg = vec2(mix(1.0, properties.b, .7), properties.g);
    bump = vec3(slope.x, -slope.y, strength);
    return mask.a < .002 ? 0.0 : (track ? coverage : alpha);
}
