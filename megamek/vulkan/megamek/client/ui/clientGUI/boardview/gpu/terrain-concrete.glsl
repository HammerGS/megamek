// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later

float hash(vec3 p) { return fract(sin(dot(p, vec3(12.9898, 78.233, 37.719))) * 43758.5453); }

// Darkening of a joint of half-width w at distance x (metres) from its centre line. A joint narrower than a pixel
// darkens it only by the share it covers, so distant joints neither vanish nor flicker.
float joint(float x, float w) {
    return (1.0 - smoothstep(w - .5 * pixelMetres, w + .5 * pixelMetres, x)) * min(1.0, 2.0 * w / pixelMetres);
}

const float PANEL_METRES = 4.8;

// Cast concrete stands in courses one level tall with staggered joints. Each slab samples its own window of the
// map and takes its own tone and grime, so the map's repeat never shows. u runs along the face and z up it; h and d
// are the height above the wall's foot and the depth below its rim, all in metres. Returns the map coordinates (V down
// the face) and writes the slab's colour factor, joints included, to shade.
vec2 slab(float u, float z, float h, float d, float levelMetres, float tile, out float shade) {
    float course = floor(z / levelMetres + .001);
    float up = z / levelMetres + .001 - course;
    float width = PANEL_METRES;
    float along = u / width + .5 * mod(course, 2.0);
    vec3 id = vec3(floor(along), course, 0.0);
    vec2 window = vec2(hash(id), hash(id + 17.3));
    // Each slab's own tone, grime settling toward its foot and run-off stains hanging from its top edge.
    shade = mix(.9, 1.07, hash(id + 5.1)) * mix(.84, 1.0, smoothstep(0.0, .3, up));
    float runoff = smoothstep(.55, .85, puddleNoise(vec2(u / 3.1 + window.x * 7.0, z / 45.0)));
    shade *= 1.0 - .14 * runoff * smoothstep(.45, 1.0, up);
    float seam = joint(min(fract(along), 1.0 - fract(along)) * width, .03);
    seam = max(seam, joint(min(up, 1.0 - up) * levelMetres, .03) * smoothstep(.1, .3, d) * smoothstep(.1, .3, h));
    shade *= 1.0 - .55 * seam;
    return vec2(u, -z) / tile + window;
}

struct ConcretePanel {
    vec3 tangent;
    vec2 uv;
    mat2 gradient;
    float shade;
    float occlusion;
};

ConcretePanel concretePanel(vec3 world, vec3 worldDx, vec3 worldDy, vec2 projection, float h, float d,
      float levelMetres, float tile) {
    ConcretePanel panel;
    // Evaluate contact shading per fragment so it stays at the foot and rim of a large planar panel.
    float shelterDistance = (d - 2.2) / 1.6;
    float shelter = max(0.0, 1.0 - shelterDistance * shelterDistance);
    panel.occlusion = (1.0 - .4 * exp(-h / 1.6)) * (1.0 - .25 * shelter * shelter);
    // Follow the rim's fixed azimuth. Blending world XZ/YZ projections shears diagonal slopes' slab joints and grain.
    // Keep courses at their actual elevations and the same coordinates across the wall's lighting facets.
    panel.tangent = normalize(vec3(-projection.y, projection.x, 0.0));
    panel.uv = slab(dot(world, panel.tangent), world.z, h, d, levelMetres, tile, panel.shade);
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
void concreteYard(vec2 p, float setback, inout vec3 color, inout vec3 orm, inout vec3 normal) {
    float detail = 1.0 - smoothstep(.14, .44, pixelMetres);
    if (detail <= 0.0) { return; }
    vec2 grid = (p + vec2(1.34, 2.71)) / PANEL_METRES;
    vec2 bay = floor(grid);
    vec2 local = fract(grid) * PANEL_METRES;
    vec2 edge = min(local, PANEL_METRES - local);
    float d = min(edge.x, edge.y);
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
