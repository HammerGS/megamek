// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
const float WHEEL_PATH = .4;  // BoardRoad.WHEEL_OFFSET over half of Kind.PAVED.halfWidth
const float LANE_METRES = 2.7; // half of Kind.PAVED.halfWidth, in metres: B's full range
const float HUB_WHEEL = .6;    // turning traffic crosses a junction's hub everywhere: it wears evenly

vec4 wearHash(vec2 cell) {
    vec4 p = fract(cell.xyxy * vec4(.1031, .1030, .0973, .1099));
    p += dot(p, p.wzxy + 33.33);
    return fract((p.xxyz + p.yzzw) * p.zywx);
}

// Board hexes in the wear frame (metres east and south; HexTile#centerX, #centerY): 30 m corner to corner (BoardRelief
// #metres), HexTile.HEIGHT over MODEL_WIDTH of that tall, columns 22.5 m apart, the odd ones half a hex lower.
const float HEX_TALL = 30.0 * 72.0 / 83.125;

// The board hex border nearest p: its outward unit normal (xy) and how far inside it p lies (z).
vec3 hexBorder(vec2 p) {
    float column = floor((p.x - 15.0) / 22.5);
    vec2 q = vec2(1e9);
    for (int i = 0; i < 2; i++) {
        float c = column + float(i), lower = mod(c, 2.0) * .5;
        vec2 centre = vec2(c * 22.5 + 15.0, (floor(p.y / HEX_TALL - lower) + lower + .5) * HEX_TALL);
        if (dot(p - centre, p - centre) < dot(q, q)) q = p - centre;
    }
    // The north and south sides, then the four slanted ones, from the corners (15, 0) and (7.5, HEX_TALL / 2).
    vec2 slant = normalize(vec2(HEX_TALL * .5, 7.5));
    float level = HEX_TALL * .5 - abs(q.y), side = 15.0 * slant.x - dot(abs(q), slant);
    return level < side ? vec3(0.0, sign(q.y), level) : vec3(slant * sign(q), side);
}

// How far a long feature across the road, centred r before the fragment and w to either side of its centre line, lies
// along the fragment's nearest hex border (hexBorder): 1 within a metre of it and within about 15 degrees, gone by
// half a metre more and 25 degrees. There it would read as the board's seam between two hexes: it is not drawn.
float seamed(vec2 r, vec2 heading, vec3 border, float w) {
    return smoothstep(.9, .97, abs(dot(heading, border.xy)))
          * (1.0 - smoothstep(1.0, 1.5, abs(border.z + dot(r, border.xy)) - w));
}

// A line of half width w at distance d, averaged over a pixel: a line thinner than the pixel fades rather than aliases.
float wearLine(float d, float w, float pixel) {
    float drawn = max(w, pixel * .5);
    return clamp((drawn - abs(d)) / pixel + .5, 0.0, 1.0) * (w / drawn);
}

// The distance to the nearest border of a grid of jittered cells: half the gap between the two nearest points.
float crackBorder(vec2 p) {
    vec2 g = floor(p), f = p - g;
    float d1 = 8.0, d2 = 8.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 r = vec2(x, y) + .15 + .7 * wearHash(g + vec2(x, y)).xy - f;
            float d = dot(r, r);
            if (d < d1) { d2 = d1; d1 = d; } else if (d < d2) { d2 = d; }
        }
    }
    return (sqrt(d2) - sqrt(d1)) * .5;
}

// What a pit exposes: the gravel road's aggregate where the merged coats carry its maps, else darkened asphalt.
// Explicit gradients (the road's UV over the pixel): asphaltWear runs only where the paint shows.
vec3 pitAggregate(vec2 uv, mat2 gradient, vec3 asphalt) {
#ifdef roadCoatFlag
    return textureGrad(u_roadColors, vec3(uv * 1.7, 2.0), gradient[0] * 1.7, gradient[1] * 1.7).rgb * .62;
#else
    return asphalt * vec3(1.5, 1.35, 1.15);
#endif
}

// The asphalt's wear at m (metres, Y flipped as the road UVs) over a pixel of `pixel` metres: its albedo and surface
// (R height, G roughness, B cavity), and the slope its damage gives the normal (in m's frame). Lane-bound and oriented
// marks give way to even wear across a junction's hub. Wear never makes the surface glossier: it would glint in the sun.
// Returns how much water it holds: ruts, cracks and potholes fill first.
float asphaltWear(vec2 m, float pixel, vec2 heading, float lane, float hub, vec2 uv, mat2 gradient, inout vec3 albedo,
      inout vec4 surface, out vec2 slope) {
    slope = vec2(0.0);
    vec2 across = vec2(-heading.y, heading.x);
    float along = dot(m, heading);
    float grain = surface.r;
    // Broad state: how old a stretch is (its binder oxidises from black to grey) and how far it has broken down.
    float age = wearNoise(m, 173.0, .61, pixel).g;
    float decay = smoothstep(.36, .76, wearNoise(m, 61.0, .29, pixel).r * .6 + age * .4);
    float oxidised = smoothstep(.2, .8, age);
    float fine = wearNoise(m, 2.3, .43, pixel).b;
    float luma = dot(albedo, vec3(.2126, .7152, .0722));
    albedo = mix(albedo, vec3(luma), .55 * oxidised) * mix(.8, 1.3, oxidised);
    float wheel = mix(1.0 - smoothstep(.07, .2, abs(lane - WHEEL_PATH)), HUB_WHEEL, hub);
    float marks = 1.0 - hub;
    // Old binder loosens its aggregate between the wheel paths: open texture.
    float ravel = smoothstep(.55, .85, age * .6 + fine * .4) * (1.0 - wheel);
    albedo *= 1.0 + ravel * (grain - .5) * .6;
    surface.g = min(.98, surface.g + .08 * ravel);
    // Traffic polishes the wheel paths dark and smooth, streaked along with rubber; the paths sink into ruts.
    vec2 streak = vec2(along / 7.0, dot(m, across) * 1.3);
    float rubbed = .5 * (wearNoise(streak, 1.0, 0.0, pixel * 1.3).r + wearNoise(-streak, 1.0, 0.0, pixel * 1.3).r);
    rubbed = mix(rubbed, wearNoise(m, 1.3, .21, pixel).r, hub);
    float polish = wheel * mix(.45, 1.0, rubbed);
    albedo *= mix(1.0, .62, polish * mix(.55, 1.0, oxidised));
    float hollow = wheel * decay * .6;
    // Binder squeezed up in hot wheel paths: black.
    float bleed = wheel * smoothstep(.74, .9, wearNoise(m, 9.0, .17, pixel).g);
    albedo = mix(albedo, albedo * .42, bleed);
    // Engines drip down the middle of each lane.
    vec2 dripUV = vec2(along / 2.2, dot(m, across) * 3.0);
    float drops = .5 * (wearNoise(dripUV + .3, 1.0, 0.0, pixel * 3.0).g + wearNoise(.3 - dripUV, 1.0, 0.0, pixel * 3.0).g);
    float drip = (1.0 - smoothstep(.06, .17, lane)) * smoothstep(.45, .78, drops) * marks;
    albedo *= mix(1.0, .55, drip);
    // Grit and dust gather where no wheel sweeps: along the kerbs and the middle.
    float grit = smoothstep(.82, .99, lane) * smoothstep(.3, .7, fine) * .55 * marks;
    albedo = mix(albedo, toLinear(vec3(.44, .41, .36)) * (.8 + .4 * grain), grit);
    surface.g = mix(surface.g, .95, grit);
    float crack = 0.0, sealant = 0.0, fresh = 0.0, seam = 0.0, cut = 0.0, pit = 0.0, skid = 0.0, stain = 0.0;
    if (pixel < .35) {
        // The longitudinal joint between the lanes opens in stretches (the lane edge also runs along the kerb).
        float joint = wearLine((1.0 - lane) * LANE_METRES, .008 + .01 * decay, pixel);
        crack = max(crack, joint * smoothstep(.45, .7, wearNoise(m, 5.0, .53, pixel).b)
              * smoothstep(.15, .5, decay + oxidised * .3) * marks);
    }
    // Features of 8 m cells, each in its own frame along the traffic: thermal cracks across the road, sealed or open;
    // repairs, utility trenches, potholes, skid marks and oil stains.
    vec2 g = floor(m / 8.0);
    vec3 border = hexBorder(m);
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 cell = g + vec2(x, y);
            vec4 h = wearHash(cell);
            float kind = h.z;
            // Empty cells and unresolved cracks need neither the second hash nor the local frame.
            if (kind < .7 && (pixel > .35 || kind >= .35 + .3 * oxidised)) continue;
            vec4 k = wearHash(cell + 71.3);
            vec2 r = m - (cell + .2 + .6 * h.xy) * 8.0;
            float u = dot(r, heading), v = dot(r, across);
            if (kind < .7) {
                if (abs(v) > 7.0) continue;
                float d = u + (wearNoise(m, 1.9, h.w, pixel).r - .5) * .4;
                float line = wearLine(d, k.x < .45 ? .045 : .008 + .012 * decay, pixel)
                      * smoothstep(-7.0, -5.5, -(abs(v) + k.y * 3.0)) * marks * (1.0 - seamed(r, heading, border, .2));
                if (k.x < .45) sealant = max(sealant, line); else crack = max(crack, line);
            } else if (kind < .78) {
                // A repair (a rectangle of newer asphalt) or a trench across the road, refilled with asphalt or
                // concrete; their saw cuts are sealed.
                vec2 extent = kind < .75 ? vec2(.7 + 2.2 * k.y, .6 + 1.6 * k.z) : vec2(.3 + .25 * k.y, 7.0);
                float inside = min(extent.x - abs(u), extent.y - abs(v));
                if (inside < -.05) continue;
                // A trench along a hex border is not dug (seamed).
                float keep = kind < .75 ? 1.0 : 1.0 - seamed(r, heading, border, extent.x);
                float area = clamp(inside / pixel + .5, 0.0, 1.0) * keep;
                if (kind > .75 && k.w < .5) cut = max(cut, area); else fresh = max(fresh, area);
                seam = max(seam, wearLine(inside, .025, pixel) * keep);
            } else if (kind < .78 + .1 * decay) {
                // The largest irregular pit reaches .92 m. Its centre is at least 1.6 m from the cell edge.
                if (x != 0 || y != 0) continue;
                float radius = .25 + .55 * k.y;
                float d = length(r) + (wearNoise(m, .6, h.w, pixel).r - .5) * .3 * radius;
                float inside = smoothstep(-radius, .06 - radius, -d);
                pit = max(pit, inside);
                // The pit's wall faces inwards.
                slope -= r / max(length(r), 1e-4) * (inside - smoothstep(.06 - radius, .2 - radius, -d)) * .9;
            } else if (kind < .92 && kind > .87) {
                // One vehicle's braking: its two tyres' streaks, broken and fading at both ends.
                float reach = 2.0 + 4.0 * k.y;
                float streak = (1.0 - smoothstep(.07, .13, abs(abs(v) - .9))) * (1.0 - smoothstep(reach * .5, reach, abs(u)));
                skid = max(skid, streak * mix(.4, 1.0, wearNoise(m, .7, h.w, pixel).r) * .8 * marks);
            } else if (kind > .95) {
                float radius = .5 + 1.1 * k.y;
                float d = length(r) + (wearNoise(m, .9, h.w, pixel).g - .5) * .5 * radius;
                stain = max(stain, smoothstep(-radius, -radius * .6, -d) * mix(.5, 1.0, k.z));
            }
        }
    }
    // Weathered stretches crack into blocks of a few metres, sealed into black bands where the road is maintained; the
    // decayed wheel paths into small fatigue cells.
    float blocks = smoothstep(.5, .8, age * .5 + decay * .5);
    if (blocks > 0.0 && pixel < .3) {
        vec2 q = m / 2.6 + (vec2(wearNoise(m, 3.1, .11, pixel).r, wearNoise(m, 3.1, .63, pixel).g) - .5) * .45;
        float border = crackBorder(q) * 2.6, present = blocks * smoothstep(.35, .6, wearNoise(m, 7.0, .71, pixel).b);
        float sealed = smoothstep(.45, .6, wearNoise(m, 40.0, .37, pixel).g);
        crack = max(crack, wearLine(border, .007 + .008 * decay, pixel) * present * (1.0 - sealed));
        sealant = max(sealant, wearLine(border, .03, pixel) * present * sealed);
    }
    float fatigue = wheel * smoothstep(.5, .85, decay + (fine - .5) * .4);
    if (fatigue > 0.0 && pixel < .06) {
        vec2 q = m / .32 + (vec2(wearNoise(m, .5, .37, pixel).r, wearNoise(m, .5, .81, pixel).g) - .5) * .5;
        crack = max(crack, wearLine(crackBorder(q) * .32, .004, pixel) * fatigue);
    }
    albedo *= mix(1.0, .9, fatigue);
    // Repairs and trenches: newer binder, smoother and darker; some trenches are filled with concrete.
    vec3 newer = mix(albedo, vec3(dot(albedo, vec3(.2126, .7152, .0722))), .3) * .6;
    albedo = mix(albedo, newer, fresh);
    albedo = mix(albedo, toLinear(vec3(.47, .46, .43)) * (.8 + .4 * grain), cut * .8);
    // Open cracks are dark slits; sealed ones, and the saw cuts round repairs, black bands.
    sealant = max(sealant, seam);
    albedo = mix(albedo, albedo * .15, crack);
    albedo = mix(albedo, toLinear(vec3(.055)), sealant);
    albedo = mix(albedo, albedo * .35, skid);
    albedo = mix(albedo, albedo * .5, stain);
    // A pothole: broken through to the base course, its aggregate shadowed deeper in.
    albedo = mix(albedo, pitAggregate(uv, gradient, albedo) * mix(.55, 1.0, grain), pit);
    surface.g = mix(surface.g, .92, pit);
    surface.b = mix(surface.b, surface.b * .55, pit);
    hollow = max(hollow, max(pit, crack * .8));
    surface.r = mix(surface.r, 0.0, hollow);
    return hollow;
}

// ---- Loose tracks ---------------------------------------------------------------------------------------------------
// A dirt or gravel road is one track in one coat (GpuRoads#patches). Its mask carries a heading (RG) and its coverage
// (A); B says where across it a point lies. The coat never paints grass: where it opens, the ground under it shows. Its
// maps tell the kinds apart. Sizes are metres.
// - Dirt (dirtTrack): a farm track, pale packed wheel ruts along the courses its traffic drives, grass between them and
//   beside them. B is the signed distance from the nearest rut's centre line (BoardRoad#ruts).
// - Gravel (looseTrack): a graded road of crushed stone: two smoother wheel paths where its fines are packed and its
//   stones pressed in, loose stone windrows along its crown and edges (the grader's berms), a firm edge with stray stones
//   beyond it, and a hint of washboard and potholes in the wheel paths. B is where across the whole road the point lies
//   (BoardRoad#track: 0 on a centre line, 1 at the footprint's edge); RG's length falls to a half across a junction's hub
//   (BoardRoad#trackHub).
// Its sizes, and where its stone or soil lies, are the ground map's too (ground-map-cover.frag): grass stands where
// the coat shows ground.
const float TRACK_WHEEL = 1.08; // BoardRoad.WHEEL_OFFSET in metres: the wheel tracks' centres, where joins carry their ruts
const float GRAVEL_STRAY = .5;  // how far beyond a gravel road's graded edge stray stones run into the grass
// The dirt maps hold the photographed soil at the old grey-brown maps' brightness (other dirt patches keep theirs):
// a track's own ground is the photograph's.
const float DIRT_LIGHT = 1.85;
const vec3 GRAVEL_MEAN = vec3(.31, .286, .252);

// A tyre's lugs printed in soil, `off` metres from the tyre's middle: a chevron of lines across the track.
float tread(float along, float off, float pixel) {
    return wearLine((fract((along + off * .7) / .26) - .5) * .26, .035, pixel);
}

// A gravel road at m (metres, Y flipped as the road UVs) over a pixel of `pixel` metres, `across` metres from its centre
// line: its albedo and surface (R height, G roughness, B cavity), its alpha, which opens onto the ground under it past
// its edge and where it ends, never on a built deck; the slope its washboard gives the normal (in m's frame); and how
// much water its potholes hold. Returns its normal maps' strength. Resolve its edge with trackCoverage after the branch.
float looseTrack(vec2 m, float pixel, vec2 heading, float across, float hub, float coverage,
      inout vec3 albedo, inout vec4 surface, out vec3 edgeFields, out vec2 slope, out float water) {
    float grain = surface.r;
    // Edges wander slowly along the road (2 m cells) and break up at the size of a tuft or a stone heap (0.3 to 1 m).
    vec4 slow = wearNoise(m, 128.0, .23, pixel), clump = wearNoise(m, 64.0, .17, pixel), tuft = wearNoise(m, 20.0, .61, pixel);
    // Turning traffic wears a junction's hub evenly: the wheel paths merge into it, the crown is gone before it.
    float worn = smoothstep(0.0, .8, hub);
    // The wheel paths give out before the road's material does at its end.
    float track = 1.0 - smoothstep(.3, .46, abs(across - TRACK_WHEEL) + (slow.g - .5) * .24 + (tuft.b - .5) * .06);
    track = mix(track, .55, worn) * smoothstep(.45, .9, coverage);
    float edge = .58 + (slow.r - .5) * .3 + (tuft.g - .5) * .2;
    float crown = (1.0 - smoothstep(edge - .12, edge + .08, across)) * (1.0 - smoothstep(0.0, .35, hub));
    // Broad stretches dry paler or stay damper.
    float broad = wearNoise(m, 400.0, .57, pixel).r;
    float along = dot(m, heading);
    slope = vec2(0.0);
    water = track;
    // The ragged break-up of its outline, and its end, where it thins out.
    float ragged = .5 * slow.b + .3 * clump.r + .2 * tuft.g + (grain - .5) * .1;
    float ends = 2.0 * coverage - ragged;
    // Loose stone lies where no wheel runs: heaped along the crown and in berms along both edges. Packed wheel
    // paths show little of the stone's grain and its dust lies pale on them; the windrows show more grain, as bright
    // on the crown, darker in the edge berms' stone. A junction's turns grade its corners (BoardRoad#track).
    float outside = across - GRAVEL_EDGE + (slow.r - .5) * .3 + (tuft.g - .5) * .12;
    float berm = smoothstep(-.9, -.35, outside);
    float loose = max(crown, berm) * (1.0 - track);
    albedo = GRAVEL_MEAN + (albedo - GRAVEL_MEAN) * mix(mix(1.0, .6, track), 1.4, loose);
    albedo *= mix(.94, 1.06, broad) * mix(mix(1.12, .98, berm), 1.16, track);
    surface.g = mix(surface.g, mix(.82, .96, loose), .7);
    surface.b = mix(surface.b, 1.0, .4 * track);
    // A few shallow potholes in the wheel paths, which hold the rain.
    float pit = smoothstep(.84, .9, wearNoise(m, 2.6, .41, pixel).b) * smoothstep(.4, .8, track);
    albedo *= 1.0 - .2 * pit;
    surface.b *= 1.0 - .35 * pit;
    water = pit;
    // Washboard: shallow ripples across the wheel paths, in stretches, where a pixel resolves them. Even in the
    // heading, so neighbouring hexes agree whichever way their courses run.
    float board = smoothstep(.55, .75, wearNoise(m, 40.0, .13, pixel).g) * track * (1.0 - worn)
          * (1.0 - smoothstep(.08, .15, pixel));
    float phase = 6.2832 * along / .7;
    albedo *= 1.0 + .06 * cos(phase) * board;
    slope = -heading * sin(phase) * .25 * board;
    // A firm edge; where the stone ends, spread on over dirt or at a road's end, it runs out in tongues. Past both,
    // stray stones run on into the ground, the high grains of the stone's own map.
    float firm = -outside / .06;
    float tongues = ends - (clump.g - .5) * .9 - (tuft.b - .5) * .3;
    float stray = clamp(max(outside / GRAVEL_STRAY, -tongues / .4), 0.0, 1.0);
    float stones = grain + (tuft.r - .5) * .3 - mix(.5, 1.1, stray);
    float kept = max(min(firm, tongues), stones);
    // Past the firm edge the stone thins out into the grass over most of a metre, as a dirt track's soil does
    // (dirtTrack): in patches between ever fewer tufts, under a film of grit nearest the road. The blades thin out there
    // too (ground-map-cover.frag). Where the road ends, so does its fringe.
    float gaps = trackFringe(-outside, ends);
    float between = .6 * gaps - (.6 * tuft.b + .4 * wearNoise(m, 6.0, .71, pixel).b);
    edgeFields = vec3(kept, between, gaps);
    return mix(mix(1.0, 1.35, loose), .45, track);
}

// A dirt track at m, as looseTrack, `rut` metres from the nearest wheel rut's centre line, negative between a course's
// two ruts (BoardRoad#ruts). Pale packed ruts a few centimetres deep, each with a crumbly lip; between them the crown,
// which grass has mostly taken back but for patches of bare soil beside the ruts; outside them a ragged band of loose
// soil, dust and straw, then grass. Water stands in the ruts. Resolve its edge with trackCoverage after the branch.
float dirtTrack(vec2 m, float pixel, vec2 heading, float rut, float coverage, vec2 across,
      inout vec3 albedo, inout vec4 surface, out vec3 edgeFields, out vec2 slope, out float water) {
    float grain = surface.r;
    // Edges wander slowly along the track (2 m cells) and break up at the size of a clod or a tuft (0.3 to 1 m).
    vec4 slow = wearNoise(m, 128.0, .23, pixel), clump = wearNoise(m, 64.0, .17, pixel), tuft = wearNoise(m, 20.0, .61, pixel);
    float broad = wearNoise(m, 400.0, .57, pixel).r;
    // Grass and crumbs nibble at a rut's edges, at the size of a tuft and of the soil's own clods.
    float off = abs(rut) + (slow.g - .5) * .1 + (tuft.b - .5) * .14 + (grain - .5) * .08;
    float pressed = rutPressed(off);
    // Loose soil outside the ruts, in a ragged band; inside them the crown's bare patches, most beside the ruts.
    float soil = dirtSoil(rut, clump.rg, tuft.rg, grain);
    float kept = max(soil, pressed - .5);
    // Where it wears out (its end, or its ruts' run-on over a paved road's landing) it crumbles at the soil's own grain.
    float ends = 2.0 * coverage - (.5 * slow.b + .3 * clump.r + .2 * tuft.g) - (grain - .5) * 1.4 * (1.0 - coverage);
    kept = min(kept, ends - .5);
    // Past that edge the soil thins out into the grass over most of a metre: bare between ever fewer tufts, under a
    // film of dust nearest the track. The blades thin out there too (ground-map-cover.frag). Where the coat ends, RUT_REACH
    // past the ruts (BoardRoad#rutReach), the soil field lies below -.8, and where the track ends so does its end term.
    float gaps = trackFringe(soil, ends);
    float between = .6 * gaps - (.6 * tuft.b + .4 * wearNoise(m, 6.0, .71, pixel).b);
    edgeFields = vec3(kept, between, gaps);
    // Packed ruts: pale and dusty, a little less of the soil's grain; loose soil darker and crumbly.
    vec3 mean = vec3(.277, .213, .154);
    albedo = mix(albedo, mean + (albedo - mean) * .8, pressed) * DIRT_LIGHT * mix(.8, 1.06, pressed) * mix(.93, 1.06, broad);
    // A darker lip of crumbs along each rut's edge, and damp patches where water stood.
    float lip = 1.0 - smoothstep(0.0, .09, abs(off - RUT_HALF - .03));
    float damp = smoothstep(.62, .82, wearNoise(m, 9.0, .29, pixel).g) * pressed;
    albedo *= (1.0 - .16 * lip * (.5 + .5 * clump.b)) * (1.0 - .2 * damp);
    surface.g = mix(min(.98, surface.g + .05), .76, pressed);
    surface.b = mix(surface.b, 1.0, .5 * pressed) * (1.0 - .25 * lip);
    // Tread lugs where a pixel resolves them, each way printed in its own patches: the same whichever way the heading runs.
    float along = dot(m, heading);
    if (pixel < .05) {
        // Faint and broken: most passes have been driven over and blown smooth.
        vec2 passes = smoothstep(.5, .7, vec2(wearNoise(m + heading * .7, 14.0, .37, pixel).g,
              wearNoise(m - heading * .7, 14.0, .37, pixel).g)) * (.4 + .6 * grain);
        float lugs = max(tread(along, abs(rut), pixel) * passes.x, tread(-along, abs(rut), pixel) * passes.y);
        lugs *= pressed * (1.0 - smoothstep(.03, .05, pixel));
        albedo *= 1.0 - .16 * lugs;
        surface.b *= 1.0 - .2 * lugs;
    }
    float wall = RUT_HALF + .06 - (RUT_HALF - .12), t = clamp((abs(rut) - RUT_HALF + .12) / wall, 0.0, 1.0);
    float steep = .05 * 6.0 * t * (1.0 - t) / wall;
    slope = -across / max(length(across), 1e-4) * steep * sign(rut) * (1.0 - smoothstep(.02, .06, pixel));
    water = pressed * (.6 + .4 * damp);
    return mix(1.15, .5, pressed);
}

// Road paint wears with its road, most on weathered stretches (asphaltWear's age): how much has flaked off (x), and
// how dull and grimy the rest is (y).
vec2 paintWear(vec2 m, float pixel) {
    float worn = smoothstep(.15, .85, wearNoise(m, 173.0, .61, pixel).g);
    float flakes = wearNoise(m, .9, .13, pixel).r * .6 + wearNoise(m, .23, .57, pixel).g * .4;
    return vec2(worn * smoothstep(.78 - .32 * worn, .92 - .3 * worn, flakes), worn);
}

// All fragments compute these gradients before any material-specific branches.
vec2 rutDirection(vec2 m, float rut) {
    // The ruts' walls: their depth's slope across the course, where a pixel resolves it. B's gradient in m gives the
    // direction (from the mask's smooth field, not the steep profile).
    vec2 mx = dFdx(m), my = dFdy(m);
    float rx = dFdx(rut), ry = dFdy(rut), det = mx.x * my.y - mx.y * my.x;
    vec2 across = vec2(my.y * rx - mx.y * ry, mx.x * ry - my.x * rx) / (abs(det) < 1e-12 ? 1e-12 : det);
    return across;
}

// Filter the loose edge after the material branches rejoin, with derivatives from the full pixel quad.
float trackCoverage(vec3 fields, float coverage, bool dirt, bool built) {
    vec2 width = max(vec2(dirt ? .03 : .04, .04), 1.5 * fwidth(fields.xy));
    vec2 edge = clamp(fields.xy / width + .5, 0.0, 1.0);
    float alpha = max(max(edge.x, edge.y), .18 * fields.z * fields.z);
    return built ? coverage : alpha * (dirt ? mix(.5, 1.0, coverage) : 1.0);
}
