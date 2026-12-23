// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Molten pools, rivers and falls. The current carries the rafts while the FFT supplies local convection.
#define u_metre u_boardScale.z
// The molten pattern spans larger, readable rafts. Solid crust retains its authored 12 m repeat.
float magmaRepeatMetres() { return 24.0; }
// MAGMA_CURRENT

vec2 magmaRelief(vec2 uv, vec2 dx, vec2 dy, vec4 surface, vec2 parallax) {
    return uv - parallax * (surface.r - .5);
}

// XY is the skin's slip relative to the melt, Z its thickening from cooling and compression. The hot layer keeps its
// authored spectrum. Raised slabs obscure that light, with the hottest seams visible in broken rock.
Volcanic magmaLayer(vec2 uv, vec2 dx, vec2 dy, vec3 eye, vec3 skin) {
    Volcanic melt = magmaSample(uv, dx, dy, eye, true);
    vec2 cap = uv + skin.xy;
    // A broader, turned sample of the same relief groups the small fragments into drifting rafts.
    // Relative height leaves a uniform material unchanged. The basalt's own clefts split each raft.
    const mat2 plates = mat2(.385, .312, -.312, .385);
    float height = magmaTexel(MAGMA_SURFACE, plates * cap, plates * dx, plates * dy).r;
    const float scale = 1.82;
    vec2 p = cap * scale, du = dx * scale, dv = dy * scale;
    vec4 rock = magmaTexel(u_magmaCrustLayers.z, p, du, dv);
    float ridge = height - melt.surface.r;
    // A broad part of the measured plate surface lies near .55. Its deeper relief
    // should open fissures without melting every raised surface on a quiet pool.
    float thickness = max(ridge, 0.0) + .19 * skin.z - .63 * max(.576 - rock.r, 0.0);
    float solid = smoothstep(.018, .14, thickness);
    float cold = max(solid, .79 * smoothstep(.035, .21, -ridge));

    vec3 basalt = textureGrad(u_fullSizeColor, vec3(p, u_magmaCrustLayers.x), du, dv).rgb;
    melt.albedo *= 1.0 - smoothstep(.28, .56, melt.heat.x);
    melt.albedo = mix(melt.albedo, basalt * mix(.38, .86, max(0.0, skin.z)), cold);
    if (u_normalMaps > .5) {
        vec3 grain = (magmaTexel(u_magmaCrustLayers.y, p, du, dv).rgb * 255.0 - 128.0) / 127.0;
        grain.xy *= scale;
        melt.normal = mix(melt.normal, grain, cold);
    }
    // A thin cooling film glows red before becoming opaque. Coverage never multiplies the source a second time.
    melt.emission *= mix(vec3(1.0), vec3(.28, .028, .026), smoothstep(0.0, .11, thickness)) * (1.0 - solid);
    melt.heat.x *= 1.0 - solid;
    melt.surface.r = max(height, melt.surface.r);
    melt.surface.b = mix(melt.surface.b, rock.b, cold);
    return melt;
}

mat3 magmaDomain(inout vec3 position) {
    // Two successive shears bend the source's long cooling rafts into irregular currents.
    // Their different wavelengths break up the visible tile grid. Each shear is invertible,
    // even at this strength: the texture bends without folding or adding material samples.
    vec2 phaseX = position.y * vec2(1.63, .57) + position.z * vec2(.41, 1.21) + vec2(.1, 2.7);
    vec2 slopeX = vec2(.30, .12) * cos(phaseX);
    position.x += dot(vec2(.30, .12), sin(phaseX));
    mat3 shearX = mat3(vec3(1.0, 0.0, 0.0), vec3(dot(slopeX, vec2(1.63, .57)), 1.0, 0.0),
          vec3(dot(slopeX, vec2(.41, 1.21)), 0.0, 1.0));
    vec2 phaseY = position.x * vec2(1.37, .63) + position.z * vec2(-.53, 1.07) + vec2(1.3, 3.1);
    vec2 slopeY = vec2(.25, .10) * cos(phaseY);
    position.y += dot(vec2(.25, .10), sin(phaseY));
    mat3 shearY = mat3(vec3(1.0, dot(slopeY, vec2(1.37, .63)), 0.0), vec3(0.0, 1.0, 0.0),
          vec3(0.0, dot(slopeY, vec2(-.53, 1.07)), 1.0));
    return shearY * shearX;
}

vec3 magmaDrift(vec3 face, vec2 current) {
    // The field includes the speed limit, bank drag and downhill gain. Applying drag
    // again across the narrow cooling band stretches moving crust into long streaks.
    vec3 velocity = vec3(current * (30.0 * MAGMA_CURRENT_SPEED), 0.0);
    // Steep exposed cuts have no travel-time coordinates. Gravity supplies their tangent.
    vec3 down = vec3(0.0, 0.0, -1.0) + face * face.z;
    return mix(velocity, down * 4.8, smoothstep(.48, .65, length(down)));
}

// Preserve the UI melt coordinates, skin and current in the same moving frame.
vec3 magmaHash(vec2 cell) {
    vec3 p = fract(vec3(cell, cell.x + cell.y) * vec3(.1031, .1030, .0973));
    p += dot(p, p.yzx + 33.33);
    return fract((p.xxy + p.yzz) * p.zyx);
}

Volcanic magmaPatch(vec2 uv, vec2 dx, vec2 dy, vec3 eye, vec3 skin) {
    vec3 random = magmaHash(vec2(17.0, 83.0));
    float angle = random.x * 6.2831853;
    mat2 rotation = mat2(cos(angle), sin(angle), -sin(angle), cos(angle));
    float scale = mix(.8, 1.2, random.z);
    uv = rotation * uv * scale + random.yz;
    dx = rotation * dx * scale;
    dy = rotation * dy * scale;
    eye.xy = rotation * eye.xy * scale;
    skin.xy = rotation * skin.xy * scale;
    Volcanic material = magmaLayer(uv, dx, dy, eye, skin);
    // Rotate the height gradient back with the texture. Rotating colour alone mislights the fissures.
    material.normal.xy = transpose(rotation) * material.normal.xy * (scale * 12.0 / magmaRepeatMetres())
          / max(material.normal.z, .15);
    material.normal.z = 0.0;
    return material;
}

Volcanic magmaSurface(MagmaProjection projection, vec3 face, vec3 eye, vec3 origin, float mobility, vec4 waves);

// Evaluate the eddies at the traced source too. An eddy travels with the raft instead of
// disturbing successive rafts at one fixed spot in the river. The FFT has one mip level.
Volcanic magmaConvection(MagmaProjection projection, vec3 face, vec3 eye, vec3 origin,
      float mobility, float circulation) {
    vec4 waves = textureLod(u_magmaOcean, projection.position.xy / WAVE_METRES, 0.0);
    // Combine spreading and circulation, pin them to the bank and bound their reach to under two metres.
    vec2 shift = 1.35 * waves.zw + 1.38 * vec2(-waves.w, waves.z);
    float amount = circulation * inversesqrt(1.0 + .28 * dot(shift, shift));
    projection.position.xy -= shift * amount;
    waves.zw *= amount;
    return magmaSurface(projection, face, eye, origin, mobility, waves);
}

// Follow the bend in two half steps, in either time direction. Carry the first midpoint's
// velocity forward to the next midpoint so a long trace cannot jump straight across a bend.
Volcanic magmaParcel(MagmaProjection projection, vec3 velocity, vec3 face, vec3 eye,
      float mobility, float circulation, float source, float age) {
    if (u_magmaFieldMap.x > 0.0) {
        vec2 p = projection.position.xy - .25 * age * velocity.xy;
        vec3 first = magmaDrift(face, magmaCurrent(magmaField(p * u_metre)));
        p -= .5 * age * first.xy;
        vec3 second = magmaDrift(face, magmaCurrent(magmaField(p * u_metre)));
        velocity = .5 * (first + second);
    }
    projection.position -= velocity * age;
    // Each reference time starts with fresh material. The offset is constant over the whole river.
    vec3 origin = fract(source * vec3(.414214, .754878, .569840));
    return magmaConvection(projection, face, eye, origin, mobility, circulation);
}

Volcanic magmaRiver(MagmaProjection projection, vec3 face, vec3 eye, vec2 current, inout float shore, out float bank) {
    vec3 position = projection.position;
    // A fast reach feeding a drop can touch the edge of the level field. Keep that lip hot and flowing.
    // The current also crosses the corners of the receiving pool. Keep a chilled rim at the rock there.
    float feed = max(smoothstep(.012, .047, length(current)) * smoothstep(.005, .065, shore),
                     smoothstep(.06, .6, length(face.xy)));
    shore = mix(shore, max(shore, .16), feed);
    bank = smoothstep(-.01, .08, shore);
    vec3 velocity = magmaDrift(face, current);
    float circulation = smoothstep(0.0, .18, shore);
    float speed = length(velocity);
    if (speed < .0001) return magmaConvection(projection, face, eye, vec3(0.0), bank, circulation);

    // Compare one second of inflow with the speed here. Stretch opens seams in the crust and
    // compression piles it up. Use speed, so a bend at constant speed doesn't tear the skin.
    float mobility = bank;
    if (u_magmaFieldMap.x > 0.0) {
        vec2 incoming = magmaCurrent(magmaField((position.xy - velocity.xy) * u_metre));
        float change = speed - length(magmaDrift(face, incoming));
        mobility += .24 * bank * clamp(6.0 * change / max(speed, .6), -1.0, 1.0);
#ifdef MAGMA_PASS
        // Compression thickens the raft that travelled here. Strain fractures it and exposes hot melt.
        if (u_transportMix >= 0.0) {
            vec2 uv = position.xy * u_metre * u_magmaFieldMap.xy + u_magmaFieldMap.zw;
            vec4 history = liquidHistory(uv);
            float chill = history.r + .45 * history.g - .72 * history.b;
            mobility -= bank * smoothstep(.002, .016, length(current)) * clamp(.47 * chill - .10, -.26, .42);
        }
#endif
    }

    // Two slow, independent waves shift the overlap each time it passes. Their combined time
    // derivative is below one, so the schedule never reverses. Only the choice of reference
    // changes here. Travel always follows the actual gravity clock.
    const float span = 3.6;
    float clock = u_magmaTime / span;
    float stagger = .33 * sin(dot(position, vec3(.17, .29, .19)) - .86 * clock)
                  + .34 * cos(dot(position, vec3(-.24, .11, .16)) + 1.44 * clock - .55);
    float interval = clock + stagger * mix(.4, 1.0, circulation);
    // Let cracks in a moving sheet decide which pieces turn over first. A new sheet has a
    // different fracture pattern. At either end of the interval every possible mask value
    // selects the same parcel, so changing the mask cannot reset the visible texture.
    float pair = floor(interval);
    vec3 trace = position - velocity * ((clock - pair - .5) * span);
    vec2 uv = (trace.xy + trace.z * vec2(.73, -.48)) / 17.0 + fract(pair * vec2(.618034, .414214));
    float breaks = textureLod(u_fullSizeData, vec3(uv, MAGMA_SURFACE), 5.0).r;
    const float overlap = .34;
    float phase = interval + .5 * (1.0 - overlap) + .64 * (smoothstep(.18, .41, breaks) - .5);
    float source = floor(phase);
    float fade = fract(phase);
    float age = (clock - source) * span;
    Volcanic melt = magmaParcel(projection, velocity, face, eye, mobility, circulation, source, age);
    if (fade > 1.0 - overlap) {
        Volcanic fresh = magmaParcel(projection, velocity, face, eye, mobility, circulation, source + 1.0, age - span);
        float relief = clamp(3.0 * (fresh.surface.r - melt.surface.r), -1.0, 1.0);
        float contact = 1.0 + (fade - 1.0) / overlap + .32 * relief;
        melt = magmaMix(melt, fresh, smoothstep(.32, .68, contact));
    }
    if (speed < .6) {
        Volcanic pool = magmaConvection(projection, face, eye, vec3(0.0), bank, circulation);
        melt = magmaMix(pool, melt, smoothstep(0.0, .6, speed));
    }
    return melt;
}

// LAVA_DISCHARGE
// Match GpuWaterfall.lavaRim at the foot. The main surge spans a whole mouth.
// Shorter folds arrive out of phase so the smaller strands can peel away again.
float magmaRim(float across, float time, float thickness, float tear) {
    float u = across * 6.283185;
    float surge = LAVA_WAVES.x * sin(u + LAVA_RATES.x * time + LAVA_WAVES.w * sin(u + LAVA_RATES.w * time))
                + LAVA_WAVES.y * cos(2.0 * u + LAVA_RATES.y * time) + LAVA_WAVES.z * sin(3.0 * u + LAVA_RATES.z * time);
    return thickness - clamp(LAVA_SPLIT + surge + tear, -.32, .86);
}

// Travel time increases from crest to landing. Its spatial derivative shrinks as the fall
// accelerates, so a single clock stretches each ribbon naturally without accumulating shear.
// Adjacent mouths agree on the fractional part of U. Use only integer multiples across them.
Volcanic magmaFall(vec4 sheet, vec2 dx, vec2 dy, vec3 face, float lip, out float coverage) {
    float time = sheet.y;
    vec2 rate = vec2(1.0, .39);
    vec2 uv = vec2(sheet.x, time * rate.y);
    vec2 stretch = vec2(2.0, .167);
    float rope = magmaTexel(MAGMA_SURFACE, vec2(sheet.x, time) * stretch, dx * stretch, dy * stretch).r;
    uv.x += .028 * (rope - .3);
    uv.y += .027 * sin(uv.x * 18.849556 + time * 1.7);
    Volcanic melt = magmaSample(uv, dx * rate, dy * rate, vec3(0.0, 0.0, 1.0), false);
    // Thin stretched films expose hot melt between the dragged-out pieces of crust.
    vec2 stream = vec2(1.0, .154);
    vec4 hot = magmaTexel(MAGMA_HEAT, vec2(uv.x, time * stream.y), dx * stream, dy * stream);
    // Stretching the skin over the lip tears it open before it starts to drop.
    float exposure = mix(.65 * smoothstep(.21, .42, rope), .8 * smoothstep(.12, .44, rope), lip);
    melt.emission = mix(melt.emission, max(melt.emission, hot.rgb * u_magmaEmissionScale), exposure);
    melt.heat.x = mix(melt.heat.x, max(melt.heat.x, hot.a), exposure);
    // Follow the discharge released at the crest at this parcel's departure time. The two banks
    // of a split share the same coordinate, so a surge can actually close the gap between them.
    float edge = 0.0;
    coverage = 1.0;
    if (sheet.w < 1.0) {
        float fold = textureLod(u_fullSizeData, vec3(uv.x, time * .81, MAGMA_SURFACE), 5.0).r;
        float tear = .24 * (smoothstep(.18, .49, fold) - .5) + .31 * (rope - melt.surface.r);
        float rim = magmaRim(sheet.x, time, sheet.w, tear);
        float feather = clamp(length(vec2(dx.x, dy.x)) * 6.0, .018, .12);
        coverage = smoothstep(-feather, feather, rim);
        edge = 1.0 - smoothstep(.0, .13, rim);
    }
    float crust = max(edge, (1.0 - .78 * lip) * smoothstep(.05, .21, rope - melt.surface.r));
    melt.emission *= mix(vec3(1.0), vec3(.055, .006, .003), crust) * (1.0 - .98 * edge);
    melt.heat.x *= 1.0 - crust;
    melt.albedo *= 1.0 - smoothstep(.28, .56, melt.heat.x);
    vec3 across = vec3(-face.y, face.x, 0.0);
    melt.normal = normalize(face + .36 * (melt.normal.x * across + melt.normal.y * cross(across, face)));
    return melt;
}

Volcanic magmaFlowSurface(vec3 position, vec3 face, vec3 eye, vec2 current, vec4 sheet,
      inout float shore, out float bank, out float coverage) {
    MagmaProjection projection = magmaProjectionFor(position);
    coverage = 1.0;
    float lip = 1.0 - smoothstep(0.0, .62, sheet.y);
    // Stagger the material entering a long crest in world space, continuous around shared corners.
    sheet.y += dot(position.xy, LAVA_STAGGER) - u_magmaTime;
    vec2 dx = dFdx(sheet.xy), dy = dFdy(sheet.xy);
    float weight = smoothstep(0.0, mix(.98, .85, lip), sheet.z);
    // The two ends lie on the pools. Keep their currents horizontal as the normal turns
    // through the fillet, so nearby fragments never trace several metres apart.
    Volcanic pool;
    bank = 1.0;
    if (weight < 1.0) {
        vec3 flowFace = weight > 0.0 ? vec3(0.0, 0.0, 1.0) : face;
        pool = magmaRiver(projection, flowFace, eye, current, shore, bank);
        if (weight <= 0.0) return pool;
    }
    Volcanic falling = magmaFall(sheet, dx, dy, face, lip, coverage);
    coverage = mix(1.0, coverage, weight);
    shore = mix(shore, .4, weight);
    bank = mix(bank, 1.0, weight);
    return weight >= 1.0 ? falling : magmaMix(pool, falling, weight);
}

Volcanic magmaChill(Volcanic material, float shore) {
    float core = smoothstep(.01, .22, shore);
    material.emission *= mix(vec3(.28, .028, .035), vec3(1.0), core);
    material.surface.g = max(material.surface.g, .92);
    return material;
}

vec3 magmaRadiance(Volcanic material, float bank, float strength) {
    return material.emission * (mix(.72, 1.0, bank) * strength);
}
