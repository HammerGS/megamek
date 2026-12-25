// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later

float hash(vec3 p) { return fract(sin(dot(p, vec3(12.9898, 78.233, 37.719))) * 43758.5453); }

// Darkening of a joint of half-width w at distance x (metres) from its centre line. A joint narrower than a pixel
// darkens it only by the share it covers, so distant joints neither vanish nor flicker.
float joint(float x, float w) {
    return (1.0 - smoothstep(w - .5 * pixelMetres, w + .5 * pixelMetres, x)) * min(1.0, 2.0 * w / pixelMetres);
}

const float PANEL_METRES = 4.8;

// A straight pour shares its origin with the yard. A diagonal pour turns at the coping
// and keeps its vertical joints on the same axis all the way down to the footing.
const vec2 YARD_ORIGIN = vec2(1.34, 2.71);

vec2 slab(float u, float z, float h, float d, float levelMetres, float tile, float column, vec2 jointNormal, float wallUp,
      out float shade, out vec2 bevel) {
    float course = floor(z / levelMetres);
    float up = z / levelMetres - course;
    float bay = u / PANEL_METRES;
    float along = (fract(bay) - .5) * PANEL_METRES;
    vec3 id = vec3(floor(bay), course, 0.0);
    float window = hash(id);
    float fine = 1.0 - smoothstep(.08, .33, pixelMetres);
    // The column attribute reaches 0 or 1 only at a change of direction.
    float end = min(column, 1.0 - column) * 15.0;
    // A vertical pour meets the sloping return at the joint. On the bank, leave room for the end panel.
    float crossCut = (1.0 - smoothstep(.03, .17, abs(wallUp))) * smoothstep(.18, .32, abs(jointNormal.y));
    float jamb = mix(smoothstep(1.0, 1.7, end), smoothstep(.02, .07, end), crossCut);
    float gap = .5 * PANEL_METRES - abs(along);
    float seat = min(h - .24, d - .36);
    float body = smoothstep(-.04, .04, seat);
    // Recessed sealant and opposed chamfers catch light on opposite sides of a pour.
    float cut = joint(gap, .021) * jamb * (.42 + .58 * body);
    float seal = joint(end, .028) * body;
    float ledge = joint(abs(seat), .022);
    float courseEdge = min(up, 1.0 - up) * levelMetres;
    float inner = smoothstep(.36, .55, min(d, h));
    float lift = joint(courseEdge, .017) * inner;
    bevel = vec2(sign(along) * joint(abs(gap - .044), .021),
          sign(seat) * (d < h ? -1.0 : 1.0) * joint(abs(abs(seat) - .049), .023));
    bevel.x *= jamb;
    bevel.y += .55 * sign(.5 - up) * joint(abs(courseEdge - .038), .018) * inner;
    float mitre = joint(abs(end - .059), .030);
    bevel += .8 * sign(column - .5) * mitre * body * jointNormal;
    bevel *= .52 * fine;
    // Runoff starts at the coping, with deeper staining under joints and at the footing.
    float streak = puddleNoise(vec2(u / 4.1, z / 53.0));
    float runoff = puddleNoise(vec2(u / 1.12, z / 31.0)) - .5;
    float wash = smoothstep(.28, .9, streak + .32 * runoff) * (.32 + .68 * smoothstep(.26, .95, up));
    float trickle = jamb * (1.0 - smoothstep(.025, .24, gap + .055 * runoff)) * (.68 + .52 * runoff);
    float splash = 1.0 - smoothstep(.0, 1.28, h + .72 * (streak + .44 * runoff - .5));
    shade = mix(1.02, .93 + .20 * hash(id + 5.1), jamb) * (1.0 - .23 * wash - .18 * trickle);
    shade = mix(.86 + .15 * streak, shade, body);
    shade *= 1.0 - splash * (.28 - .19 * runoff);
    shade *= 1.0 - .56 * max(ledge, max(cut, max(lift, seal)));
    shade *= 1.0 - body * .23 * exp(-end / .105);
    // Form ties are recessed on the inner face of each pour.
    if (pixelMetres < .13 && end > .81 && seat > .12) {
        vec2 tie = vec2(along - sign(along) * 1.75, (.5 - fract(3.0 * up)) * levelMetres / 3.0);
        float r = length(tie);
        float recess = joint(r, .042);
        float plug = joint(r, .024);
        float lip = recess - plug;
        float close = 1.0 - smoothstep(.0, .13, pixelMetres);
        shade *= 1.0 - close * (.19 * recess + .49 * lip);
        bevel -= .31 * close * lip * tie / max(.028, r);
    }
    if (fine > 0.0 && h < 1.3 && d > .6 && end > .9) {
        vec2 q = vec2(along - 1.05, h - .78);
        float radius = length(q);
        float hole = joint(radius, .067);
        float collar = joint(abs(radius - .088), .016);
        shade *= 1.0 - .22 * (1.0 - smoothstep(.02, .19, abs(q.x))) * (1.0 - smoothstep(-.08, .0, q.y));
        shade *= 1.0 + fine * (.07 * collar - .93 * hole);
        bevel += .48 * fine * collar * vec2(-q.x, q.y) / max(.06, radius);
    }
    // Move only along the course. Keep the formwork rows level and the scan's edges outside the bay.
    return vec2(.5 + .32 * (window - .5), .5) + vec2(along, (.5 - up) * levelMetres) / tile;
}

struct ConcretePanel {
    vec3 tangent;
    vec2 uv;
    mat2 gradient;
    float shade;
    float occlusion;
    vec2 bevel;
};

ConcretePanel concretePanel(vec3 world, vec3 worldDx, vec3 worldDy, vec2 projection, float h, float d,
      float levelMetres, float tile, float column, vec2 columnSlope, float wallUp) {
    ConcretePanel panel;
    panel.occlusion = (1.0 - .48 * exp(-h / 1.4)) * (1.0 - .42 * exp(-abs(d - .39) / .16));
    // Follow the rim's fixed azimuth. Blending world XZ/YZ projections shears diagonal slopes' slab joints and grain.
    // Keep courses at their actual elevations and the same coordinates across the wall's lighting facets.
    panel.tangent = normalize(vec3(-projection.y, projection.x, 0.0));
    float along = dot(world.xy + YARD_ORIGIN, panel.tangent.xy);
    // Follow constant column down the actual face in metres, then turn across the corner joint.
    vec3 seam = worldDx * columnSlope.y - worldDy * columnSlope.x;
    vec2 jointNormal = vec2(seam.z, dot(seam, panel.tangent));
    jointNormal *= sign(jointNormal.x) / max(length(jointNormal), 1e-12);
    panel.uv = slab(along, world.z, h, d, levelMetres, tile, column, jointNormal, wallUp,
          panel.shade, panel.bevel);
    // Slab windows translate the map; their discrete changes do not enlarge its physical footprint.
    panel.gradient = mat2(vec2(dot(worldDx, panel.tangent), -worldDx.z), vec2(dot(worldDy, panel.tangent), -worldDy.z)) / tile;
    return panel;
}

vec3 concreteNormal(vec3 tangent, vec3 face, vec3 detail) {
    vec3 down = normalize(cross(tangent, face));
    vec3 across = cross(face, down);
    return normalize(across * detail.x + down * detail.y + face * detail.z);
}

#ifdef SOIL_PASS
// Expansion cuts in a poured yard line up across hex borders. The joint is filled with
// dark sealant, with pitted lips and a trace of fine sediment on either side.
void concreteYard(vec2 p, float setback, float reach, vec2 inward, inout vec3 color, inout vec3 orm, inout vec3 normal) {
    float detail = 1.0 - smoothstep(.14, .44, pixelMetres);
    if (detail <= 0.0) { return; }
    vec2 grid = (p + YARD_ORIGIN) / PANEL_METRES;
    vec2 bay = floor(grid);
    vec2 local = fract(grid) * PANEL_METRES;
    vec2 edge = min(local, PANEL_METRES - local);
    float d = min(edge.x, edge.y);
    // The yard pours stop at a continuous cast edge, including where the rim cuts across both grid axes.
    float trim = reach - .52;
    float filterWidth = max(.5 * pixelMetres, .002);
    if (trim < filterWidth + .08) {
        float seat = 1.0 - smoothstep(-filterWidth, filterWidth, trim);
        float reveal = joint(abs(trim), .017);
        color *= 1.0 - detail * (.25 * seat + .42 * reveal);
        if (u_normalMaps > .5) {
            float lip = sign(trim) * joint(abs(abs(trim) - .046), .018) + joint(reach, .046);
            normal = normalize(normal - vec3(inward * (.43 * lip * detail), 0.0));
        }
        orm.r *= 1.0 - .40 * detail * reveal;
        detail *= 1.0 - seat;
        if (detail <= 0.0) { return; }
    }
    float batch = hash(vec3(bay, 7.0));
    float grit = puddleNoise(p / 16.0);
    float weather = smoothstep(.22, .77, puddleNoise(p / 168.0));
    float cut = joint(d, .009 + .010 * grit) * (.42 + .58 * weather);
    float silt = (1.0 - smoothstep(.018, .10 + .23 * grit, d)) * (.035 + .19 * grit) * (.68 + .32 * weather);
    color *= 1.0 + detail * ((batch - .5) * vec3(.090, .074, .060)
          - vec3(.64 * cut) - silt * vec3(.83, .91, 1.0));
    orm.r *= 1.0 - .38 * detail * cut;
    if (u_normalMaps > .5 && d < .18) {
        float lip = joint(abs(d - .026), .010) * (.48 + .52 * weather);
        vec2 face = edge.x < edge.y ? vec2(1, 0) : vec2(0, 1);
        normal = normalize(normal + vec3(face * sign(local - .5 * PANEL_METRES) * (.39 * lip * detail), 0.0));
    }
    // A recessed catch basin near a slab corner. Filter the iron slots to a dark
    // average well before a single bar falls below the pixel footprint.
    vec2 block = floor(bay / 5.0);
    vec2 drain = floor(5.0 * vec2(hash(vec3(block, 21.0)), hash(vec3(block, 46.0))));
    if (any(notEqual(mod(bay, 5.0), drain))) { return; }
    vec2 q = local - vec2(.93, .69);
    vec2 box = abs(q) - vec2(.46, .265);
    float rim = max(box.x, box.y);
    float aa = max(.5 * pixelMetres, .002);
    float damp = (1.0 - smoothstep(.03, .38, rim)) * (.13 + .24 * grit);
    color *= 1.0 - detail * damp;
    if (rim > aa + .05) { return; }
    float iron = (1.0 - smoothstep(-aa, aa, rim)) * detail * smoothstep(.02, .25, setback);
    float lip = joint(abs(rim + .023), .010);
    float slots = (1.0 - smoothstep(-.058 - aa, -.058 + aa, rim)) * smoothstep(.015 - aa, .015 + aa, abs(q.y));
    float pitch = .083;
    float slat = joint(abs(fract(q.x / pitch) - .5) * pitch, .019);
    slat = mix(slat, .46, smoothstep(.018, .058, pixelMetres));
    float hole = slat * slots;
    color = mix(color, vec3(.112, .100, .086) * (1.0 - .92 * hole + .52 * lip + .24 * grit), iron);
    orm = mix(orm, vec3(.84 - .61 * hole, .57 + .27 * hole, .69 - .61 * hole), iron);
    normal = normalize(mix(normal, vec3(0, 0, 1), iron));
}
#endif
