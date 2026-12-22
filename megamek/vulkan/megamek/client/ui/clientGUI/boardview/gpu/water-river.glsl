// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Both backends sample the same RG slopes, B foam and A lace. Only the field's texture type differs.
vec4 riverSample(vec2 at, vec2 dx, vec2 dy) {
    return textureGrad(u_detail, vec3(at, 0.0), dx, dy) - .5;
}

// Stretch foam along a fixed bearing. Filter the same footprint as the source
// so even a thread narrower than a pixel fades without sparkling.
float foamThread(vec2 axis, vec2 scale, vec2 at, vec2 dx, vec2 dy) {
    mat2 project = mat2(axis.x, -axis.y, axis.y, axis.x);
    return riverSample(scale * (project * at), scale * (project * dx), scale * (project * dy)).b;
}

float riverShore(vec2 at) {
    return (textureLod(u_field, vec3(at, 0.0), 0.0).r * 2.0 - 1.0) * SHORE_RANGE;
}

struct RiverDetail {
    vec3 rapid;
    vec2 capillary;
    float drift;
    float milk;
    float rapids;
    float drawdown;
};

RiverDetail riverDetail(vec2 position, vec2 current, LiquidFlow flow, float running, float descent,
      float wall, float shore, float pixel, float agitation, vec4 broad, vec4 small, vec2 fieldUV, vec2 fieldPerHex) {
    mat2 crossing = CROSSING;
    float weightA = flow.weight.x, weightB = flow.weight.y;
    // Carry foam and fine ripples with the same current. Even a small fixed drift can reverse
    // the flow in the shallows or move the dividing line between two competing outlets.
    // Refresh a whole phase together. Scaling the new source offset by the local current stretches
    // a tile through the narrow strip where bottom drag slows the water, leaving parallel lines.
    vec2 stirA = liquidFlowUv(position, current, flow, 0, vec2(.271, .173), 1.0);
    vec2 stirB = liquidFlowUv(position, current, flow, 1, vec2(.271, .173), 1.0) + .37;
    // Capture the complete advected footprint before the spatial skip, including current and phase variation.
    vec2 dxA = dFdx(stirA), dyA = dFdy(stirA);
    vec2 dxB = dFdx(stirB), dyB = dFdy(stirB);
    vec2 rapidA = crossing * stirA * 1.8, rapidB = crossing * stirB * 1.8;
    vec2 rapidDxA = crossing * dxA * 1.8, rapidDyA = crossing * dyA * 1.8;
    vec2 rapidDxB = crossing * dxB * 1.8, rapidDyB = crossing * dyB * 1.8;
    vec4 rapidDetail = vec4(0.0);
    vec2 capillary = vec2(0.0);
    // Running water carries foam downstream (drift) and air under it (milk, which lightens the water below).
    float drift = 0.0, milk = 0.0, rapids = 0.0, drawdown = 0.0;
    vec2 bedUV = crossing * position * .72;
    vec2 bedDx = dFdx(bedUV), bedDy = dFdy(bedUV);
    if (agitation > 0.0 || running > 0.0) {
        vec4 first = riverSample(rapidA, rapidDxA, rapidDyA);
        vec4 second = riverSample(rapidB, rapidDxB, rapidDyB);
        rapidDetail = (first * weightA + second * weightB) * liquidFlowVariance(flow);
        // Capillary ripples catch the light between foam trails. Filter both phases with their own
        // footprints so the reflections settle into a broad sheen in the distance.
        // The two crossing wave trains have different wavelengths. Bending their crests around
        // larger waves breaks up regular reflection stripes on straight stretches of river.
        vec4 fineA = riverSample(rapidA * 11.3 + first.bg * .48, rapidDxA * 11.3, rapidDyA * 11.3);
        vec4 fineB = riverSample(crossing * (rapidB * 14.7 + second.bg * .48),
              crossing * rapidDxB * 14.7, crossing * rapidDyB * 14.7);
        // Isotropic turbulence scatters the long, wind-aligned highlights on the ripple map.
        capillary = (mix(fineA.gb, fineA.rg, .22) * weightA
              + mix(fineB.bg, fineB.rg, .22) * crossing * weightB) * liquidFlowVariance(flow);
        if (agitation > 0.0) {
            // Standing riffles stay over the bed. The foam they shed travels through the riffles in two
            // phases. Break each phase into strands before fading it, so a reset never switches a patch on.
            vec4 bed = riverSample(bedUV + .23, bedDx, bedDy);
            // A constriction curls the current into narrow tongues. The bank controls their
            // spacing, the bed holds their heads still, and moving ripples tear the tails into lace.
            float lane = shore + bed.b * .066 + rapidDetail.b * .035 + small.b * .016;
            float ribbon = 1.0 - smoothstep(.004, .041 + pixel, abs(lane - (.062 + .052 * agitation)));
            float breaking = agitation * (.85 + bed.b * .97 + broad.b * .26 + .62 * ribbon);
            vec2 streak = vec2(first.b, second.b) * .56 + small.b * .32 + .48 * breaking;
            vec2 lace = vec2(fineA.a, fineB.a) * .23 + vec2(fineA.b, fineB.b) * .5;
            vec2 cover = smoothstep(vec2(.30), vec2(.59), streak + lace);
            rapids = dot(cover, flow.weight) * smoothstep(0.0, .61, breaking);
            milk = smoothstep(.03, .92, breaking) * (.53 + .47 * rapids);
            rapidDetail.rg += bed.rg * (.42 * descent);
            // Accelerating water draws bubbles into long ropes, then tears them apart.
            // Blend the three channel axes at bends. Rotating the world UV by the
            // local velocity would drag streaks sideways across the entire board.
            float rush = descent * smoothstep(.08, .31, length(current));
            if (rush > 0.0) {
                const vec2 axes[3] = vec2[3](vec2(0, 1), vec2(.8660254, .5), vec2(.8660254, -.5));
                vec2 downstream = normalize(current);
                vec2 ropes = vec2(0.0);
                float sum = 0.0;
                for (int i = 0; i < 3; ++i) {
                    float w = smoothstep(.63, .99, abs(dot(downstream, axes[i])));
                    if (w > 0.0) {
                        vec2 scale = vec2(1.22, 6.5);
                        ropes.x += w * foamThread(axes[i], scale, stirA + .057 * first.rg, dxA, dyA);
                        ropes.y += w * foamThread(axes[i], scale, stirB + .057 * second.rg, dxB, dyB);
                        sum += w * w;
                    }
                }
                ropes *= inversesqrt(sum);
                float air = rush * smoothstep(.0, .53, agitation);
                vec2 threads = ropes + .68 * vec2(first.b, second.b) + .71 * lace + .42 * small.b;
                vec2 white = smoothstep(vec2(-.13), vec2(.15), threads + .27 * bed.b + .30 * air - .19);
                rapids = max(rapids, dot(white, flow.weight) * air);
                milk = max(milk, air * (.53 + .47 * rapids));
            }
        }
        if (running > 0.0 && shore < .22) {
            // Foam has a cause. Where the current comes out of open water onto a bank, a bar or a rock (the bank is
            // nearer here than a little way upstream) it piles up and trails along it, and in the lee of one (land
            // a little way upstream) it gathers in the eddy: the outside of a bend, a point, a rock in the stream.
            // The open channel carries none, and pays for none: only the water within reach of a bank comes here.
            // Trace at most five seconds of travel. A full-length probe at a stagnation point
            // sweeps across the whole rock as the flow turns, painting a stationary fan of foam.
            vec2 along = current * fieldPerHex / max(length(current), .06);
            float upstream = riverShore(fieldUV - along * .3);
            // The long probe can skip a narrow point entirely. Measure how far the bank protrudes
            // into the current between here and upstream. A straight bank has zero deviation.
            float nearShore = riverShore(fieldUV - along * .12);
            float bend = smoothstep(.008, .043, mix(shore, upstream, .4) - nearShore);
            float feed = max(smoothstep(.05, .16, upstream - shore), 1.0 - smoothstep(-.1, -.03, upstream));
            float fed = (1.0 - smoothstep(.06, .22, shore)) * max(feed, .65 * bend);
            float driftEdge = mix(1.02, .52, fed) + .12 * (.5 - broad.b);
            // Each phase's foam fades in and out whole, so the cover holds steady through the cycle. A dense core
            // is rare; around it the foam is the lace the current draws out (the detail map's network), thicker
            // towards the core.
            vec2 patchy = vec2(first.b, second.b) * .8 + small.b * .2 + .5;
            vec2 core = smoothstep(vec2(driftEdge), vec2(driftEdge + .14), patchy);
            vec2 around = smoothstep(vec2(driftEdge - .3), vec2(driftEdge - .06), patchy);
            // Fast water tears the coarse foam into flecks. Carry each phase with
            // its own ripples so the strands break up before they reach the drop.
            float speed = smoothstep(.06, .24, length(current));
            vec2 flecks = .8 * vec2(fineA.b, fineB.b) + .39 * vec2(first.r, second.r) + .31 * small.g - .09;
            vec2 strand = mix(vec2(first.a, second.a) + small.a * .3, flecks, speed);
            vec2 net = smoothstep(vec2(.06) - .1 * around, vec2(.26) - .1 * around, strand);
            // Beside a bank the shear draws what little foam the water carries into thin lines that follow the bank,
            // wandering and broken; from afar they fade before they could shimmer.
            float shear = smoothstep(.01, .03, shore) * (1.0 - smoothstep(.08, .2, shore));
            float line = 1.0 - smoothstep(.05, .13, abs(fract(shore * 16.0 + rapidDetail.b * .9) - .5));
            line *= shear * (1.0 - smoothstep(.3, .7, pixel * 16.0));
            vec2 dash = smoothstep(vec2(.66 - .3 * fed), vec2(.80 - .3 * fed), patchy);
            drift = dot(max(max(core, around * net * .9), dash * (line * .8)), vec2(weightA, weightB))
                  * smoothstep(0.0, .3, running);
            milk = max(milk, dot(smoothstep(vec2(driftEdge - .42), vec2(driftEdge + .04), patchy),
                  vec2(weightA, weightB)) * running);
            // A submerged shoulder splits the fast sheet. Air entrained there travels on both
            // sides of the lee, thinning into streaks where the two jets meet again.
            float lee = descent * smoothstep(.005, .065, shore - nearShore)
                  * (1.0 - smoothstep(.012, .082, nearShore));
            float skirt = descent * bend * (1.0 - smoothstep(.025, .115, shore));
            float churn = max(lee, skirt) * (1.0 - smoothstep(.12, .22, shore));
            drift = max(drift, churn * (.23 + .77 * dot(smoothstep(vec2(-.19), vec2(.13), flecks), flow.weight)));
            milk = max(milk, churn * (.6 + .4 * drift));
            rapidDetail.rg *= 1.0 + .54 * churn;
            // Passing crests break against steep walls. Evaluate the foam in each phase
            // before blending so it keeps its coverage through the advection cycle.
            if (wall > 0.0) {
                vec2 surge = vec2(first.r, second.r) + vec2(first.b, second.b) * .55;
                float crest = smoothstep(-.32, .38, dot(surge, flow.weight) * liquidFlowVariance(flow));
                drawdown = wall * mix(.21, .38, speed) * (1.0 - crest);
                float energy = min(1.0, .29 + .22 * crest + .28 * descent + .26 * fed
                      + .32 * agitation + .26 * speed);
                vec2 curl = vec2(fineA.b, fineB.b) * .59 + vec2(fineA.a, fineB.a) * .43;
                float reach = max(0.0, shore) / (.022 + .055 * energy);
                vec2 burst = smoothstep(vec2(.12), vec2(.48 + pixel * 8.0),
                      surge + curl + .52 * small.g + .86 * energy - 1.20 * reach);
                float breaker = wall * dot(burst, flow.weight);
                drift = max(drift, breaker);
                milk = max(milk, .67 * breaker + .42 * wall * energy);
                rapidDetail.rg *= 1.0 + .42 * wall;
            }
        }
    }
    rapidDetail.rg = rapidDetail.rg * crossing;
    return RiverDetail(rapidDetail.rgb, capillary, drift, milk, rapids, drawdown);
}

// Filter the three simulated bands with the local water column and wind exposure.
vec3 waveLighting(vec4 field, vec3 energy, float openWater, float flowing, float level, float shore, float gust) {
    // Open water keeps a minimum of short ripples. In a narrow river, strong wind raises only short chop
    // carried along by the current. Where the surface tilts into a descent, the current takes over.
    vec3 minimum = mix(vec3(0.0, .08, .2) * openWater, vec3(0.0, 0.0, level), flowing);
    vec3 lit = max(energy, minimum * (smoothstep(0.0, .01, shore) * waterWindShare(field)));
    lit.yz *= mix(.75, 1.25, gust);
    return lit;
}

void waveSlopes(vec4 swell, vec4 chop, vec4 ripple, vec3 energy, vec3 lit, float flowing,
      out vec2 slope, out vec2 broadSlope, out float height, out float whitecaps) {
    // Turn and steepen only the short slopes. Keep the swell, crest positions and current advection continuous.
    mat2 gust = mat2(u_waterGust, vec2(-u_waterGust.y, u_waterGust.x));
    chop.xy = gust * chop.xy;
    ripple.xy = gust * ripple.xy;
    // A river's short chop is all the wave it has: its faces take the light as the sea's crests do.
    broadSlope = swell.xy * lit.x + chop.xy * (lit.y * .35) + ripple.xy * (lit.z * flowing * 1.5);
    slope = swell.xy * lit.x + chop.xy * lit.y + ripple.xy * (lit.z * .7);
    // Metres above the mean surface, from the crests the geometry and the eye both see.
    height = swell.z * energy.x + chop.z * energy.y;
    // A river's short chop is steep enough in a gale to break at its highest crests: small flecks, never a sea's
    // whitecaps. In a breeze its crests rarely reach that height.
    float flecks = smoothstep(.06, .12, ripple.z) * lit.z * flowing;
    // GpuOcean steers the open sea's whitecaps by this combination and lace (ocean-water-finish.frag).
    whitecaps = max(max(swell.w * energy.x, chop.w * energy.y * .8), flecks);
}

vec2 riverSlope(RiverDetail river, vec2 small, float running, float descent, float channel, float agitation,
      float detail, float wind) {
    return small * (0.004 + 0.046 * wind + .24 * running + .20 * descent) * detail
          + river.rapid.rg * (.4 * agitation + .24 * running + .16 * descent)
          + river.capillary * (channel * (.54 + river.rapid.b * .80) + 1.12 * descent + .55 * agitation);
}

// A thin wash over sand carries a trace of foam, fading continuously at the shoreline.
float foamCoverage(float depth, float shore) {
    return mix(.035, 1.0, smoothstep(.06, .45, depth)) * smoothstep(0.0, .006, shore);
}

void waterBody(vec4 mixture, float depth, vec3 kept, vec3 scatter, vec3 facets, float broad, float crest,
      float milk, float grain, float running, out vec3 body, out float bodyAlpha) {
    // The thin column of depth-zero water still needs visible absorption; ramp it within the
    // shallows, not across whole game levels. The waterline still fades to clear. Cap opacity and let the bed
    // take the rest of the absorption, so submerged units stay readable.
    float absorbed = 1.0 - max(max(kept.r, kept.g), kept.b);
    float column = max(absorbed, 0.3 * smoothstep(0.0, 0.1, depth));
    // Deep water varies a little in tone over a few hexes, as depth and silt do, and troughs run darker than
    // the crests beside them.
    vec3 deep = scatter * mix(0.86, 1.12, broad) * mix(0.8, 1.15, crest);
    // Shallow water takes its colour from the bed seen through it. The column adds only its own deep colour, as
    // much as it absorbs of the bed, so depth darkens the water rather than painting it. Air carried under the
    // drifting lace lightens the water towards its shallows' colour.
    body = mix(deep, waterShallows(mixture), .35 * milk) * facets * absorbed;
    float veil = mix(WATER_MAX_OPACITY, WATER_COAST_OPACITY, waterCoast);
    bodyAlpha = min(column, veil);
    // Only a trace of fine suspended variation: broad bright/dark patches would look like giant river waves.
    float clarity = 1.0 + .08 * grain * running;
    body *= clarity;
    bodyAlpha = min(bodyAlpha * clarity, veil);
}
