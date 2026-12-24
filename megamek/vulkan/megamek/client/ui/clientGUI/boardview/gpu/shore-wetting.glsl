// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The upper hex records only edges that actually emitted spray. Follow the same six
// compass directions as BoardGeometry, including the half-row offset of odd columns.
float cliffSpray(int owner, ivec2 pool) {
    if (owner <= 0 || textureSize(u_hexes, 0).z < 2) return 0.0;
    ivec2 high = ivec2((owner - 1) / u_board.y, (owner - 1) % u_board.y);
    ivec2 delta = pool - high;
    if (delta == ivec2(0)) return 0.0;
    int row = 2 * delta.y + (pool.x & 1) - (high.x & 1);
    if (abs(delta.x) > 1 || abs(row) != 2 - abs(delta.x)) return 0.0;
    int side = row < 0 ? 0 : 3;
    if (delta.x > 0) side = row < 0 ? 1 : 2;
    if (delta.x < 0) side = row < 0 ? 5 : 4;
    // Packed big-endian, starting with north in the low nibble.
    vec4 rates = texelFetch(u_hexes, ivec3(high, 1), 0);
    int pair = int(rates[3 - side / 2] * 255.0 + .5);
    return float((pair >> ((side & 1) * 4)) & 15) / 15.0;
}

// Green's low nibble excludes ice, lava and dry ground. Sample just outside
// the face to clear overhanging rock, or directly below a bridge deck.
bool waterBelow(vec3 position, vec2 outward, out ivec2 pool, out float level) {
    vec2 point = position.xy / u_boardScale.x + outward * .29;
    pool = ivec2(boardHex(point * vec2(1.0, -BOARD_HEX.x / BOARD_HEX.y)));
    if (any(lessThan(pool, ivec2(0))) || any(greaterThanEqual(pool, u_board))) return false;
    vec4 tile = boardHex(pool);
    level = round(tile.a * 255.0) - 64.0;
    return (int(tile.g * 255.0 + .5) & 15) != 0;
}

// Trace from the receiver back to the water plane. Snell's law compresses
// the sun angle underwater. Above water the reflected ray rises at the sun angle.
void waterLight(sampler2DArray detail, vec3 face, vec3 wx, vec3 wy, vec2 profile) {
    vec3 sun = normalize(-u_light[2].xyz);
    float pixel = max(length(wx), length(wy)) / u_metre;
    if (sun.z <= .025 || pixel > .52) return;
    float height = profile.x;
    if (profile.y >= 0.0) {
        if (face.z > .45) return;
        ivec2 pool;
        float level;
        if (!waterBelow(world, face.xy, pool, level)) return;
        height = (world.z - level * u_levelHeight + u_boardScale.x / BOARD_HEX.x) / u_metre;
    }
    if (abs(height) > 14.0) return;
    bool reflected = height > 0.0;
    vec2 ray = sun.xy / (reflected ? max(.30, sun.z) : sqrt(1.333 * 1.333 - dot(sun.xy, sun.xy)));
    vec3 toward = normalize(vec3(ray, reflected ? -1.0 : 1.0));
    float incidence = max(dot(face, toward), 0.0);
    if (incidence < .015) return;
    vec3 offset = vec3(ray * abs(height), -height) * u_metre;
    vec2 at = (world.xy + offset.xy) / u_boardScale.x;
    float energy = smoothstep(.025, .35, sun.z) * (1.0 - smoothstep(.18, .52, pixel))
          * smoothstep(.025, .46, abs(height)) * (1.0 - smoothstep(8.0, 14.0, abs(height)));
    if (reflected) {
        // The receiving face can itself be in shadow. Test the patch of water
        // feeding it so a deck casts a gap into its own reflected light.
        ivec2 pool;
        float level;
        if (!waterBelow(world + offset, vec2(0.0), pool, level)) return;
        if (abs(world.z + offset.z - level * u_levelHeight + u_boardScale.x / BOARD_HEX.x) > u_metre) return;
        if (u_illumination[0].w > 0.0) {
            vec3 probe = lightPosition + vec3(dot(u_light[0].xyz, offset), dot(u_light[1].xyz, offset),
                  dot(u_light[2].xyz, offset));
            vec4 depths = textureGather(u_shadow, probe.xy * vec2(.5, -.5) + .5);
            float bias = max(.00001, u_metre * length(u_light[2].xyz));
            float visible = dot(smoothstep(-bias, 0.0, depths - (.5 * probe.z + .5)), vec4(.25));
            energy *= mix(1.0, visible, u_illumination[0].w);
        }
    }
    // Project the pixel footprint too. This keeps patterns on a vertical
    // support from stretching into stripes or sparkling at grazing angles.
    vec2 slope = sign(height) * ray;
    mat2 footprint = mat2(wx.xy + slope * wx.z, wy.xy + slope * wy.z) / u_boardScale.x;
    vec2 drift = (vec2(.012, .008) + .041 * u_seaWind.xy * u_seaWind.z) * u_fallTime;
    vec4 ripple = textureGrad(detail, vec3(at * 1.16 + drift, 0.0), footprint[0] * 1.16, footprint[1] * 1.16);
    float bend = .033 + .042 * u_seaWind.z + .005 * abs(height);
    float scale = reflected ? 1.58 : 2.43;
    vec2 focus = at * scale - drift.yx * .54 + bend * (ripple.rg - .5);
    float lines = textureGrad(detail, vec3(focus, 0.0), footprint[0] * scale, footprint[1] * scale).a;
    float flux = lines * (.27 + .73 * ripple.a) + .18 * ripple.a;
    energy *= exp(-abs(height) * (reflected ? .15 : .24)) * (1.0 - .46 * u_seaWind.z);
    if (reflected) {
        waterBounce = incidence * energy * (.025 + .58 * flux);
    } else {
        caustic = energy * (1.84 * flux - .14);
    }
}

// Pigment stays dark after the reflective film drains. Reconstruct the last wash from the same
// phase as the breakers so pause, rewind and camera motion need no persistent wetness buffer.
vec4 shoreWetting(vec3 position, vec3 normal, vec2 profile, int owner, float rim, float pixel,
      sampler2DArray waterDetail, inout vec3 N) {
    float detail = 1.0 - smoothstep(.35, 1.2, pixel);
    if (detail <= 0.0) return vec4(0.0);
    float above = profile.x;
    float spray = 0.0;
    vec2 p = position.xy / u_boardScale.x;
    if (profile.y > 0.0) {
        // Exposed concrete and rock carry cliff distances. Find the water on the outside
        // of the face, past the irregular shoreline and any overhanging lip.
        ivec2 pool;
        float level;
        if (!waterBelow(position, normal.xy, pool, level)) return vec4(0.0);
        above = (position.z - level * u_levelHeight + u_boardScale.x / BOARD_HEX.x) / u_metre;
        spray = cliffSpray(owner, pool);
        // Taller falls throw spray higher. A wind blowing into the cliff carries more mist onto it.
        if (spray > 0.0) {
            ivec2 source = ivec2((owner - 1) / u_board.y, (owner - 1) % u_board.y);
            float drop = round(boardHex(source).a * 255.0) - 64.0 - level;
            float drift = dot(normal.xy, u_seaWind.xy) * u_seaWind.z;
            spray = clamp(spray * (.78 + .98 * smoothstep(.0, 4.0, drop) - .36 * drift), 0.0, 1.0);
        }
    }
    if (above < -.55 || above > 2.3 + 9.0 * spray) return vec4(0.0);

    vec2 grain = (position.xy + position.z * vec2(.57, -.82)) / u_metre;
    float patchiness = biomeNoise(grain * 1.6) - .5;
    float runs = biomeNoise(position.xy / u_metre * 3.2 + position.z / u_metre * .17) - .5;
    float visible = detail * smoothstep(-.55, -.04, above);
    if (profile.y < 0.0 && normal.z > .52 && above < rim) {
        vec2 seaward = normal.xy / max(.08, length(normal.xy));
        // Keep the run-up on the sloping ground. The thin submerged overlap fills
        // the translucent edge where the water column fades into the bed.
        float height = above - (.044 * patchiness + .026 * runs) * detail * smoothstep(.0, .12, above);
        ShoreWave wave = shoreWave(waterDetail, p, seaward, -RUN_PER_RISE * height, pixel, 0.0, max(0.0, -height));
        visible *= 1.0 - smoothstep(.68 * rim, rim, above);
        visible *= smoothstep(.025, .21, u_seaWind.z);
        float cover = visible * smoothstep(.52, .86, normal.z) * smoothstep(-.16, -.025, above);
        float layer = cover * wave.sheet * smoothstep(.0, .30, u_seaWind.z)
              * (1.0 - smoothstep(.0, .24, above) * .57);
        vec3 ripple = vec3(seaward * (.065 + .25 * wave.slope) + .12 * vec2(patchiness, runs), 1.0);
        N = normalize(mix(N, ripple, .90 * layer));
        return vec4(visible * max(.66 * wave.sheet, .57 * wave.damp),
              visible * max(wave.sheet, .27 * wave.damp), layer * .67, cover * wave.foam);
    }
    CoastSet waves = coastSet(p, 0.0);
    float wash = coastRun(waves, 0.0);
    float reach = coastReach();
    float edge = above - (.22 * patchiness + .20 * runs) * detail;
    float blur = .075 + .55 * pixel;
    float front = .06 + reach * wash;
    if (profile.y > 0.0 && u_seaWind.z > .21) {
        float leap = coastLeap(normal.xy, waves);
        front += leap * (.89 + .68 * runs + .37 * patchiness);
    }
    float film = 1.0 - smoothstep(front - blur, front + blur, edge);
    // The fast front deposits a film and then a slower capillary stain remains.
    float trail = coastRun(waves, .83);
    float damp = 1.0 - smoothstep(.12 + reach * .51, .35 + reach * (1.10 + .38 * trail) + blur, edge);
    float mist = 0.0;
    if (spray > 0.0) {
        // The wall stays soaked behind the plunge. Smaller rivulets drain down the rock between impacts.
        float trickle = biomeNoise(grain * vec2(1.7, .9) + vec2(.12, .53) * u_fallTime);
        float fringe = edge - spray * (2.7 * runs + 1.6 * patchiness + .7 * trickle);
        mist = sqrt(spray) * (1.0 - smoothstep(.72, 1.45 + 7.1 * spray, fringe));
    }
    if (profile.y < 0.0) {
        // A beach rises from the drawn water to the surrounding land datum. Even a long surge
        // must drain before the profile ends there. Walls keep their independent splash height.
        float soak = .23 + .18 * trail + .27 * runs + .31 * patchiness;
        visible *= 1.0 - smoothstep(rim * soak, rim, above);
    }
    return visible * vec4(max(.64 * damp + .18 * film, .90 * mist), max(.84 * film, .89 * mist), 0.0, 0.0);
}
