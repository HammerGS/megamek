// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The pool and a waterfall's rounded crest use exactly the same surface calculation.
void waterHabitat(out vec4 habitat, out vec4 mixture) {
    habitat = vec4(0.0);
    mixture = waterPalette(u_waterMaterial.x);
    // A heaving surface keeps the liquid of its rest level, not of the height a crest reaches.
    vec3 at = v_cloudPosition;
#ifdef waterSurfaceFlag
    at = v_waterRest;
#endif
    vec4 fringe, connected;
    terrainCoverage(at / u_metre, 14.0, (at.z + u_waterLine) / u_levelHeight, habitat, fringe, connected);
    if (dot(connected, vec4(1.0)) > .5) mixture = connected;
}

// The local lights complete illumination here, in the walk that also gives their reflection: a fall's sheet (sheet,
// sheetRoughness) receives its own in sheetGlint.
vec4 waterPool(bool falling, vec3 geometric, vec4 habitat, vec4 mixture, vec3 tint, vec3 authored,
      inout WaterLighting illumination, vec3 sheet, float sheetRoughness, out vec3 sheetGlint) {
    bool procedural = u_waterMaterial.y > 0.5;
#ifdef waterSurfaceFlag
    vec2 rest = v_waterRest.xy;
    float offshore = v_waterOpen.z;
#else
    vec2 rest = v_cloudPosition.xy;
    float offshore = waterOffshore(rest);
#endif
    vec2 position = rest * u_rainScale;
    float effects = u_waterEffects;
    float detail = u_rainDetail * effects;
    float churn = mix(0.55, 1.0, u_rainDetail) * effects;
    vec3 view = -viewDirection(), color;
    float alpha;
    // The pool's own surface. A fall starts with exactly this look where it leaves its pool, from the same field,
    // ripples, foam and agitation at the same place, so the two join without a seam; only its curving lip then
    // turns into falling water.
    vec3 surfaceNormal = normalize(v_normal);
    vec4 field = texture(u_waterField, rest * u_waterFieldMap.xy + u_waterFieldMap.zw);
    float shore = (field.r * 2.0 - 1.0) * SHORE_RANGE;
    float depth = field.g * WATER_DEPTH_RANGE;
    float wetShore = falling ? 0.0 : clamp(dot(habitat.yzw, vec3(3.0)), 0.0, 1.0)
          * (1.0 - smoothstep(.12, .65, depth)) * mix(.45, 1.0, mixture.x);
    float agitation = (falling ? v_color.a : v_color.r) * effects;
    // What units stir (GpuWaterWake), one read: their churn is the water's own agitation, their foam its own
    // whitecaps below, so a unit's foam frays, laces and fades as all foam does.
    vec4 wake = texture(u_waterWake, rest * u_waterWakeMap.xy + u_waterWakeMap.zw) * effects;
    // Near a unit (the wake map's alpha), its true cross-section at the water (GpuWaterCut) shapes its waterline
    // and the foam and churn it piles and sheds; the wake map keeps what it leaves behind. The cut blurred over
    // the near field (a coarser mip) says how near the body a point lies; the direction from the unit's centre
    // stands for the outline's normal.
    float cutLine = 0.0, cutFoam = 0.0, cutChurn = 0.0, cutNear = 0.0;
    bool cut = false;
    if (wake.a > 0.0) {
        // The first tile that holds the point: every tile draws every unit within it.
        int i = -1;
        vec2 t = vec2(0.0);
        for (int k = 0; k < 12; k++) {
            if (k >= u_waterCutCount) break;
            vec2 at = (rest - u_waterCuts[k].xy) * u_waterCuts[k].z;
            if (min(at.x, at.y) > 0.0 && max(at.x, at.y) < 1.0) { i = k; t = at; break; }
        }
        // A tile whose cut is empty (its coarsest mip, a texel a tile, reads zero) keeps the wake map's waterline.
        vec2 cell = vec2(float(i % 4), float(i / 4));
        if (i >= 0 && textureLod(u_waterCut, (cell + 0.5) * 0.25, 7.0).a > 0.0) {
            cut = true;
            vec2 uv = (cell + t) * 0.25;
            cutNear = textureLod(u_waterCut, uv, u_waterCutWinds[i].w).a;
            vec2 normal = normalize(t - 0.5 + 1e-5);
            vec4 flow = u_waterCutFlows[i];
            float facing = dot(normal, flow.xy), ahead = max(-facing, 0.0);
            float shed = max(max(facing, 0.0), 1.0 - abs(facing)) * flow.w;
            float windward = max(-dot(normal, u_waterCutWinds[i].xy), 0.0);
            float reach = smoothstep(0.0, 0.35, cutNear);
            cutFoam = reach * max(max(ahead * ahead * flow.z, shed), pow(windward, 1.5) * u_waterCutWinds[i].z);
            cutChurn = reach * shed;
            cutLine = textureLod(u_waterCut, uv, u_waterCuts[i].w).a;
        }
    }
    // Near the body the cut's foam and churn stand in for the wake map's, which only an ellipse shapes.
    float coarse = 1.0 - smoothstep(0.05, 0.35, cutNear);
    agitation = max(agitation, smoothstep(0.1, 0.6, max(wake.g * coarse, cutChurn)));

    // Broad noise, slow enough never to shear an advected pattern: G staggers the flow's restarts, B gathers
    // rapids foam into clusters a hex or two across, R varies the deep water's tone and the surf along a bank.
    // What varies only over tens of metres the open surface takes from its vertices (water-waves.vert): the broad
    // noise, the gusts and the open water's fetch. A fall's sheet, which has no such vertices, reads them here.
#ifdef waterSurfaceFlag
    vec4 broad = vec4(v_waterBroad.rgb, 0.0);
#else
    vec4 broad = texture(u_surfaceNoise, rainNoiseAt(position * 0.008 + 0.29));
#endif
    // Gusts roll downwind in patches, so the wind never roughens a lake evenly: cat's paws on the chop. The drift
    // is integrated as the wind turns, so the patches never jump.
#ifdef waterSurfaceFlag
    float gust = v_waterBroad.a;
#else
    float gust = texture(u_surfaceNoise, rainNoiseAt(position * 0.035 - u_waterDrift * 0.006)).r;
#endif

    // Foam grain and, in rapids, fine chop. A current advects them in two phases, each restarting only while
    // its weight is zero, however weak the current, so no restart ever shows; in still water both phases read
    // the same texels and nothing pulses. Samples stay outside non-uniform branches: mip selection stays defined.
    vec2 current = waterSurfaceCurrent(field);
    float flowing = waterColumn(current, offshore) * effects;
    current *= effects;
    float level = smoothstep(.975, .995, surfaceNormal.z);
    // The current already includes gradual shallow drag. Fade its detail out at the actual waterline without
    // selecting a separate surface style for depth-zero hexes.
    float running = flowing * smoothstep(0.0, 0.04, depth) * (1.0 - wetShore);
    float descent = running * smoothstep(.025, .28, length(surfaceNormal.xy));
    LiquidFlow flow = liquidFlow(u_rainTime, FLOW_CYCLE, broad.g);
    float phase = flow.phase.x;
    float weightA = flow.weight.x, weightB = flow.weight.y;
    // Uncorrelated patterns blend with preserved variance, so flowing water never calms mid-cycle.
    float preserve = mix(1.0, liquidFlowVariance(flow), flowing);
    vec2 advectedA = liquidFlowUv(position, current, flow, 0, vec2(0.0), 0.0);
    vec2 advectedB = liquidFlowUv(position, current, flow, 1, vec2(0.0), 0.0);
    // Fixed in the world: the simulated cascades carry the wind's direction, and a detail map turning with the wind
    // would sweep across the whole board whenever it changed.
    mat2 crossing = CROSSING;
    // Fine facets gently oscillate instead of transporting the lake along an arbitrary fixed bearing. River
    // advection still comes from its current; the oscillation has bounded displacement and one shared clock.
    vec2 driftB = vec2(sin(u_rainTime * .47), cos(u_rainTime * .31)) * .025;
    vec4 small = ((texture(u_surfaceNoise, vec3(crossing * advectedA * 3.8 + driftB, WATER_DETAIL)) - 0.5) * weightA
          + (texture(u_surfaceNoise, vec3(crossing * advectedB * 3.8 + driftB, WATER_DETAIL)) - 0.5) * weightB) * preserve;
    small.rg = small.rg * crossing;
    // Rapids churn in larger patches than ordinary current ripples, carried by the current alone. Still, agitated
    // water (a lake's pouring lip) keeps a slow churn in the same restarting phases, whose patterns never overlap.
    // Keep one clock and blend by agitation: multiplying time by local agitation would shear the texture at joins.
    // Refresh a whole phase together. Scaling the new source offset by the local current stretches
    // a tile through the narrow strip where bottom drag slows the water, leaving parallel lines.
    vec2 stir = current + vec2(0.06, -0.06) * (1.0 - flowing);
    vec2 stirA = liquidFlowUv(position, stir, flow, 0, vec2(.271, .173), 1.0);
    vec2 stirB = liquidFlowUv(position, stir, flow, 1, vec2(.271, .173), 1.0) + .37;
    vec2 rapidA = crossing * stirA * 1.8, rapidB = crossing * stirB * 1.8;
    // Capture the complete advected footprint before the spatial skip, including current and phase variation.
    vec2 rapidDxA = dFdx(rapidA), rapidDyA = dFdy(rapidA);
    vec2 rapidDxB = dFdx(rapidB), rapidDyB = dFdy(rapidB);
    vec4 rapidDetail = vec4(0.0);
    vec2 capillary = vec2(0.0);
    float pixel = fwidth(shore);
    // Running water carries foam downstream (drift) and air under it (milk, which lightens the water below).
    float drift = 0.0, milk = 0.0, rapids = 0.0;
    vec2 bedUV = crossing * position * .72;
    vec2 bedDx = dFdx(bedUV), bedDy = dFdy(bedUV);
    if (agitation > 0.0 || running > 0.0) {
        vec4 first = textureGrad(u_surfaceNoise, vec3(rapidA, WATER_DETAIL), rapidDxA, rapidDyA) - 0.5;
        vec4 second = textureGrad(u_surfaceNoise, vec3(rapidB, WATER_DETAIL), rapidDxB, rapidDyB) - 0.5;
        rapidDetail = (first * weightA + second * weightB) * liquidFlowVariance(flow);
        // Capillary ripples catch the light between foam trails. Filter both phases with their own
        // footprints so the reflections settle into a broad sheen in the distance.
        // The two crossing wave trains have different wavelengths. Bending their crests around
        // larger waves breaks up regular reflection stripes on straight stretches of river.
        vec4 fineA = textureGrad(u_surfaceNoise, vec3(rapidA * 11.3 + first.bg * .48, WATER_DETAIL),
              rapidDxA * 11.3, rapidDyA * 11.3) - .5;
        vec4 fineB = textureGrad(u_surfaceNoise, vec3(crossing * (rapidB * 14.7 + second.bg * .48), WATER_DETAIL),
              crossing * rapidDxB * 14.7, crossing * rapidDyB * 14.7) - .5;
        // Isotropic turbulence scatters the long, wind-aligned highlights on the ripple map.
        capillary = (mix(fineA.gb, fineA.rg, .22) * weightA
              + mix(fineB.bg, fineB.rg, .22) * crossing * weightB) * liquidFlowVariance(flow);
        if (agitation > 0.0) {
            // Standing riffles stay over the bed. The foam they shed travels through the riffles in two
            // phases. Break each phase into strands before fading it, so a reset never switches a patch on.
            vec4 bed = textureGrad(u_surfaceNoise, vec3(bedUV + .23, WATER_DETAIL), bedDx, bedDy) - .5;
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
        }
        if (running > 0.0 && shore < .22) {
            // Foam has a cause. Where the current comes out of open water onto a bank, a bar or a rock (the bank is
            // nearer here than a little way upstream) it piles up and trails along it, and in the lee of one (land
            // a little way upstream) it gathers in the eddy: the outside of a bend, a point, a rock in the stream.
            // The open channel carries none, and pays for none: only the water within reach of a bank comes here.
            vec2 heading = current / max(length(current), 1e-5);
            float upstream = (textureLod(u_waterField, rest * u_waterFieldMap.xy + u_waterFieldMap.zw
                  - heading * u_waterFieldMap.xy * (.3 / u_rainScale), 0.0).r * 2.0 - 1.0) * SHORE_RANGE;
            float fed = (1.0 - smoothstep(.06, .22, shore))
                  * max(smoothstep(.05, .16, upstream - shore), 1.0 - smoothstep(-.1, -.03, upstream));
            float driftEdge = mix(1.02, .52, fed) + .12 * (.5 - broad.b);
            // Each phase's foam fades in and out whole, so the cover holds steady through the cycle. A dense core
            // is rare; around it the foam is the lace the current draws out (the detail map's network), thicker
            // towards the core.
            vec2 patchy = vec2(first.b, second.b) * .8 + small.b * .2 + .5;
            vec2 core = smoothstep(vec2(driftEdge), vec2(driftEdge + .14), patchy);
            vec2 around = smoothstep(vec2(driftEdge - .3), vec2(driftEdge - .06), patchy);
            vec2 strand = vec2(first.a, second.a) + small.a * .3;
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
        }
    }
    rapidDetail.rg = rapidDetail.rg * crossing;

    // Wind waves: three cascades of one simulated sea at the undisplaced position. The same local exposure shapes
    // both geometry and shading; sheltered water must not regain an open sea's swell through a shading floor.
#ifdef waterSurfaceFlag
    vec3 energy = waterFieldEnergy(field) * v_waterFetchEnergy;
    float openWater = v_waterOpen.x;
#else
    vec4 fetchMetres = waterFetch(rest);
    vec3 energy = waterWaveEnergy(rest, field, fetchMetres);
    float openWater = smoothstep(0.0, 4.0, dot(fetchMetres, vec4(1.0)));
#endif
    vec3 scatter = waterScatter(mixture), froth = waterFroth(mixture, tint);
    // Open water keeps this floor. Running water is too narrow for the wind to raise a sea on: a strong wind raises
    // only short steep chop there, the ripple band, carried along with its current below. A descent keeps its own
    // current-driven surface: its mesh normal, exactly up on level water, tilts from the lip.
    vec3 minimum = mix(vec3(0.0, .08, .2) * openWater, vec3(0.0, 0.0, level), flowing);
    vec3 lit = max(energy, minimum * (smoothstep(0.0, .01, shore) * waterWindShare(field))) * effects;
    lit.yz *= mix(.75, 1.25, gust);
    // In a unit's lee the wind's chop and ripples die down (the wake map's blue, the same read).
    float leeCalm = 1.0 - 0.85 * wake.b;
    lit.yz *= leeCalm;
    energy.yz *= leeCalm;
    vec4 swell = vec4(0.0), chop = vec4(0.0), ripple = vec4(0.0);
    // The fine slope shapes reflections and glitter; the broad one, swell and some chop, shapes how the waves
    // are lit, so the big crests read from a tactical height instead of drowning in ripples.
    vec2 slope, broadSlope;
    float noise, height = 0.0, whitecaps = 0.0, fineUV = 1.0;
    if (u_waterOceanScale.x > 0.0) {
        swell = texture(u_waterOcean0, rest * u_waterOceanScale.x);
        // Wind waves on a current ride along with it: in running water they are read where the current has carried
        // them, in the same two restarting phases as the detail above, so they travel with the flow plus the wind.
        vec2 chopDx = dFdx(rest * u_waterOceanScale.y), chopDy = dFdy(rest * u_waterOceanScale.y);
        vec2 rippleDx = dFdx(rest * u_waterOceanScale.z), rippleDy = dFdy(rest * u_waterOceanScale.z);
        if (flowing > 0.0) {
            vec2 carriedA = advectedA / u_rainScale, carriedB = advectedB / u_rainScale;
            chop = textureGrad(u_waterOcean1, carriedA * u_waterOceanScale.y, chopDx, chopDy) * weightA
                  + textureGrad(u_waterOcean1, carriedB * u_waterOceanScale.y, chopDx, chopDy) * weightB;
            ripple = textureGrad(u_waterOcean2, carriedA * u_waterOceanScale.z, rippleDx, rippleDy) * weightA
                  + textureGrad(u_waterOcean2, carriedB * u_waterOceanScale.z, rippleDx, rippleDy) * weightB;
            chop.xyz *= preserve;
            // A river's short chop keeps its real height: the storm's art-directed gain is for a sea's crests.
            ripple.xyz *= preserve / mix(1.0, u_waterStorm, flowing);
        } else {
            chop = textureGrad(u_waterOcean1, rest * u_waterOceanScale.y, chopDx, chopDy);
            ripple = textureGrad(u_waterOcean2, rest * u_waterOceanScale.z, rippleDx, rippleDy);
        }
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
        fineUV = u_waterOceanScale.z;
        noise = small.b;
    } else {
        vec4 large = texture(u_surfaceNoise, vec3(crossing * position * 1.65 + vec2(u_rainTime * 0.018, 0.0), WATER_DETAIL)) - 0.5;
        slope = large.rg * crossing * 0.5 * lit.x * smoothstep(0.0, .25, u_waterWind.z);
        broadSlope = slope;
        noise = large.b * 0.6 + small.b * 0.4;
    }
    float marshShare = habitat.y / max(dot(habitat.yzw, vec3(1.0)), .0001);
    float calmed = 1.0 - wetShore * mix(.75, .25, marshShare);
    slope *= calmed;
    broadSlope *= calmed;
    // Slopes are the surface's gradient: the normal leans away from the way the water rises.
    // Ordinary rivers carry the same fine facets as lakes, not a separate layer of enormous reflective faces.
    // Their speed and strength ease into still water and over shallow shelves; coarse churn requires agitation.
    // A current raises its own waves: riffles a few metres long that travel with it and take the light.
    float channel = running * smoothstep(.0, .055, shore);
    slope += (small.rg * (0.004 + 0.046 * u_waterWind.z + .24 * running + .20 * descent) * detail
          + rapidDetail.rg * (.4 * agitation + .24 * running + .16 * descent)
          + capillary * (channel * (.54 + rapidDetail.b * .80) + 1.12 * descent + .55 * agitation)) * effects;
    broadSlope += rapidDetail.rg * (.61 * running * effects);
    vec3 ripples = effects > 0.0 ? rainRippleField(position) * effects : vec3(0.0);
    slope += ripples.xy;

    float breaker = 0.0, retreat = 0.0;
#ifdef waterSurfaceFlag
    // The long sea supplies energy offshore. Shorter crests turn and slow in the shallows,
    // breaking in groups over the shelf. The inter-crest trough carries the return flow.
    if (v_waterBank.z > .001 && shore < .28 && effects > 0.0) {
        vec2 seaward = v_waterBank.xy / max(length(v_waterBank.xy), .45);
        float dist = max(0.0, shore * HEX_METRES);
        vec2 timing = coastTiming(position - seaward * min(shore, .12));
        float arriving = max(dot(u_waterWind.xy, -seaward), 0.0);
        float exposure = v_waterBank.z * level * (1.0 - wetShore) * (1.0 - flowing);
        float shallows = (1.0 - smoothstep(2.0, 8.2, dist)) * exposure;
        float strength = (.23 + .17 * v_waterOpen.y + .60 * u_waterWind.z * mix(.15, 1.0, arriving))
              * (.56 + .64 * timing.y);
        // The local derivative of this phase is the inverse crest speed, in radians per metre.
        float march = timing.x + dist * (1.24 - .050 * dist);
        float age = coastAge(march);
        float advance = clamp(age, -.85, 2.8) * .8 / (1.24 - .10 * dist);
        vec3 frothing = coastFoam(position + seaward * (advance / HEX_METRES), pixel * HEX_METRES);
        float rough = frothing.x - .5;
        float front = age + .56 * rough + .19 * (frothing.y - .5);
        float spill = smoothstep(.32, .87, timing.y + .23 * arriving + .74 * rough);
        // Sharp plunging lip, then torn sheets of aerated water and finally scattered bubbles.
        float lip = smoothstep(-.24, .01, front) * (1.0 - smoothstep(.05, .45, front));
        float tail = smoothstep(.0, .3, front) * (1.0 - smoothstep(.32, 2.35, front));
        float bubbles = smoothstep(.47, .87, frothing.y + frothing.z * .48 + rough * .64 - .16 * front);
        float zone = 1.0 - smoothstep(1.3, 3.2 + 1.8 * timing.y, dist);
        breaker = exposure * zone * spill * (.48 + .59 * strength)
              * (lip * (.53 + .45 * frothing.y) + tail * bubbles);
        float crest = cos(march);
        vec2 wave = -seaward * (strength * sin(march) * (.22 + .14 * crest));
        float shoal = smoothstep(0.0, .5, dist) * shallows;
        slope = slope * (1.0 - .61 * shallows) + wave * shoal;
        broadSlope = broadSlope * (1.0 - .61 * shallows) + wave * shoal;
        retreat = shallows * (.45 - coastSurge(timing.x)) * .022;
    }
#endif

    WaterImpact landing = waterFallImpacts(position, shore, noise, phase, vec2(weightA, weightB), effects, slope);
    float boil = landing.boil, bubbles = landing.bubbles, impact = landing.foam;
    // Over a rapid, standing crests turn back into the current before spilling forward.
    vec3 normal = normalize(mix(surfaceNormal, vec3(0.0, 0.0, 1.0), .62 * descent * milk)
          + vec3(-slope, 0.0));
    vec3 broadNormal = normalize(surfaceNormal + vec3(-broadSlope, 0.0));

    // The foam follows the advancing face. Between waves the wet sand stays darker than the foam.
    float grainy = noise + 0.5;
    // Whitecaps where the simulated crests fold over; the simulation drags their foam out into downwind streaks.
    // Dense where the crest folds, fraying into lace as the foam thins. Seen from afar the lace averages out, so the
    // threshold widens and thin foam fades instead of hardening into solid patches.
    float lace = texture(u_surfaceNoise, vec3(crossing * position * 2.3 + .53, WATER_DETAIL)).b;
    // A unit's foam is lace that never closes (capped below the solid core); its waterline is drawn nearly solid.
    whitecaps = max(whitecaps, max(min(max(max(wake.r * coarse, cutFoam) - 0.08, 0.0) * 1.4, 0.95),
          (cut ? smoothstep(0.03, 0.3, cutLine) : smoothstep(0.15, 0.5, wake.a)) * 1.3));
    float laceEdge = mix(.8, .12, u_rainDetail);
    float whitecap = smoothstep(1.0 - .65 * whitecaps, 1.0 - .65 * whitecaps + laceEdge, mix(grainy, lace, .6))
          * smoothstep(0.0, .35, whitecaps) * mix(.55, 1.0, u_rainDetail);
    float foam = clamp(max(whitecap, max(max(rapids, drift), impact)) * churn, 0.0, 1.0);
    // A thin wash over sand is mostly clear, with only a trace of foam. Use the actual water column so the
    // effect fades around emerging bars and rocks instead of painting the old hex-shaped shoreline white.
    float foamWater = falling ? 1.0 : mix(0.035, 1.0, smoothstep(0.06, 0.45, depth))
          * smoothstep(0.0, 0.006, shore);
    foam *= foamWater * (1.0 - wetShore * .94);
    foam = max(foam, min(1.0, breaker * churn * smoothstep(0.0, .012 + pixel, shore)));

    vec3 kept = waterTransmission(mixture, depth);
    // One optical normal owns the Fresnel budget, direct glint and environment reflection.
    normal = shadingNormal(normal, geometric, view);
    float facing = clamp(dot(normal, view), 0.0, 1.0);
    // Pixel footprint broadens unresolved wave facets. The same roughness filters sky and directional reflection.
    // The footprint filter is always on; specular anti-aliasing adds the mesh's own variance. The larger of the two
    // widenings applies, so the water never widens twice and keeps its look with the setting off.
    vec2 texels = fwidth(u_waterOceanScale.x > 0.0 ? rest * fineUV : position * 2.0) * OCEAN_SIZE;
    float calm = clamp(0.16 + 0.04 * u_waterWind.z, 0.16, 0.45);
    float footprint = clamp(calm + 0.06 * log2(1.0 + max(texels.x, texels.y)), 0.16, 0.45);
    float roughness = max(footprint, antialiasedRoughness(calm, surfaceVariance));
    // Unresolved ripples spread the reflection of the sun, especially across level reaches.
    roughness = max(roughness, falling ? 0.0 : .22 * max(running, smoothstep(.0, .25, length(surfaceNormal.xy))));
    // Fires, lava, fungi and weapon fire light the water and glint on the same facets.
    vec3 localGlint = waterLocalLighting(illumination, normal, view, roughness, falling, sheet, sheetRoughness,
          sheetGlint);
    float fresnel = specularAlbedo(facing, roughness, vec3(.02037)).r;
    // The pool's facets stay near level: their mirror takes the Fresnel term above and the level surface's sky.
    vec3 reflection = waterEnvironmentReflection(normal, view, roughness, illumination, fresnel, illumination.sky);
    vec3 glint = vec3(0.0);
    vec3 glow = vec3(0.0);
    vec3 facets = illumination.light;
    vec2 key = vec2(-0.6, 0.8);
    // A crest's height over the local sea, relative to what this wind raises: 0 in a trough, 1 on a high crest. Where
    // the swell gathers the surface tightest, the sharp top of the crest, the water is thinnest and glows most.
    float crest = smoothstep(-.1, 1.0, height / (.25 + 1.6 * u_waterWind.z));
#ifdef waterSurfaceFlag
    crest = max(crest, smoothstep(.15, .55, v_waterCrest));
#endif
#if defined(lightingFlag) && numDirectionalLights > 0
    vec3 toSun = -u_dirLights[0].direction;
    key = normalize(toSun.xy + vec2(0.0, 0.001));
    // Wave faces turned toward the sun catch more of it: the waves read even where nothing reflects.
    facets += illumination.sunlight * (max(dot(broadNormal, toSun), 0.0) - toSun.z) * 0.8;
    // The sun's glitter, from facets as rough as the waves a pixel averages: close up each wave flashes, far off
    // their spread becomes a broad path of glitter instead of aliasing into lines.
    // Water running down a slope is broken: a descent spreads the sun's glitter instead of drawing it as a line along
    // its curve. The mesh normal is exactly up on level water, which keeps its sharp glint.
    glint = illumination.sunlight * float(dot(geometric, toSun) > 0.0)
          * waterDirectReflection(normal, toSun, view, roughness);
    // Thin crests let the sun through, brightest when the viewer looks toward it: they glow turquoise like the
    // shallows. Light scattered inside the water lifts every crest a little even with the sun behind the viewer.
    float behind = max(dot(normalize(viewDirection().xy + 1e-5), normalize(toSun.xy + 1e-5)), 0.0);
    glow = waterShallows(mixture) * (illumination.sunlight * (0.15 + 0.85 * behind * behind) * 0.6
          + illumination.light * 0.25) * crest * effects;
#endif
    glint += localGlint;
    // The brighter side of the sky lights the faces tilted toward it, even overcast or seen from straight above.
    facets *= clamp(1.0 - dot(broadSlope, key) * 1.1, 0.6, 1.4);
    vec3 body;
    float bodyAlpha;
    if (procedural) {
        // The thin column of depth-zero water needs visible turquoise as well as absorption; ramp it within the
        // shallows, not across whole game levels. The waterline still fades to clear. Cap opacity and let the bed
        // take the rest of the absorption, so submerged units stay readable.
        float column = max(1.0 - max(max(kept.r, kept.g), kept.b),
              0.3 * smoothstep(0.0, 0.1, depth));
        // Deep water varies a little in tone over a few hexes, as depth and silt do, and troughs run darker than
        // the crests beside them.
        vec3 deep = scatter * mix(0.86, 1.12, broad.r) * mix(0.8, 1.15, crest);
        // Air carried under the drifting lace lightens the water towards its shallows' colour. Shallow water takes
        // its colour from the bed seen through it; the surface adds only what a deepening column scatters back.
        float deepening = smoothstep(0.1, 1.6, depth);
        body = mix(waterShallows(mixture), deep, deepening * (1.0 - .35 * milk)) * facets * (column * deepening);
        float veil = mix(WATER_MAX_OPACITY, WATER_COAST_OPACITY, waterCoast);
        bodyAlpha = min(column, veil);
        // Only a trace of fine suspended variation: broad bright/dark patches would look like giant river waves.
        float clarity = 1.0 + .08 * small.b * running;
        body *= clarity;
        bodyAlpha = min(bodyAlpha * clarity, veil);
    } else {
        bodyAlpha = 1.0;
        body = materialReflectance(authored * tint) * facets;
    }
    // Suspended peat/silt joins shallow marsh pools and bare mud to open water over several metres.
    vec3 wetColor = mix(toLinear(vec3(.105, .14, .072)), toLinear(vec3(.24, .195, .105)),
          clamp((habitat.z + habitat.w) / max(dot(habitat.yzw, vec3(1.0)), .0001), 0.0, 1.0));
    body = mix(body, wetColor * facets * bodyAlpha, wetShore);
    body += glow * max(bodyAlpha, 0.35) * (1.0 - wetShore);
    // Raindrop rings: each crest and trough catches the light differently.
    body *= 1.0 + clamp(ripples.z, -1.0, 1.0) * 0.35;
    // Churning water carries air: paler and more opaque long before it breaks into foam; spray thrown up by a
    // fall lights the water around it.
    float aerated = max(agitation * mix(0.10, 0.35, rapids) + channel * (.023 + .13 * milk),
          boil * boil * 0.5) * churn * foamWater;
    body = mix(body, froth * mix(facets, illumination.whiteLight, 0.5) * 0.85, aerated);
    bodyAlpha = mix(bodyAlpha, 0.85, aerated);
    // The column thins to nothing at the bank, so water meets its shore without a drawn edge.
    float edge = smoothstep(retreat, .02 + retreat, shore);
    color = (body * (1.0 - fresnel) + reflection + glint * (1.0 - foam)) * edge;
    alpha = (bodyAlpha * (1.0 - fresnel) + fresnel) * edge;
    // Foam is never flat white: thicker and thinner froth, and bubbles churning below a fall, whose freshly
    // aerated water glows brightest; the churned foam's bubbles stand out in relief, in shade as much as in sun.
    float grain = mix(noise + 0.5, bubbles, boil);
    vec3 foamReflectance = materialReflectance(froth * ((mix(0.78, 0.5, boil) + mix(0.34, 0.9, boil) * grain)
          * (1.0 + 0.25 * boil)));
    color = mix(color, foamReflectance * illumination.whiteLight, foam);
    alpha = mix(alpha, 1.0, foam);
    float grid = terrainGrid(position);
    color *= grid;
    alpha = 1.0 - (1.0 - alpha) * grid;
    return vec4(color, alpha);
}
