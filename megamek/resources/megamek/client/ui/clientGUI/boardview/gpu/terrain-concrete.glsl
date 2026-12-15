// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifndef VK_BOARD
// The surface length one pixel covers, in metres. Set once per fragment in main().
float pixelMetres;
#endif

float hash(vec3 p) { return fract(sin(dot(p, vec3(12.9898, 78.233, 37.719))) * 43758.5453); }

// Darkening of a joint of half-width w at distance x (metres) from its centre line. A joint narrower than a pixel
// darkens it only by the share it covers, so distant joints neither vanish nor flicker.
float joint(float x, float w) {
    return (1.0 - smoothstep(w - .5 * pixelMetres, w + .5 * pixelMetres, x)) * min(1.0, 2.0 * w / pixelMetres);
}

// Cast concrete stands in courses one level tall with staggered joints. Each slab samples its own window of the
// map and takes its own tone and grime, so the map's repeat never shows. u runs along the face and z up it; h and d
// are the height above the wall's foot and the depth below its rim, all in metres. Returns the map coordinates (V down
// the face) and writes the slab's colour factor, joints included, to shade.
vec2 slab(float u, float z, float h, float d, float levelMetres, float tile, out float shade) {
    float course = floor(z / levelMetres + .001);
    float up = z / levelMetres + .001 - course;
    float width = 4.8;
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

#ifndef VK_BOARD
void concreteSlab(vec3 world, vec3 worldDx, vec3 worldDy, vec3 face, vec3 projection, float h, float d,
      inout vec3 albedo, inout vec3 normal, inout float occlusion, inout float cavity, inout Finish finish) {
    ConcretePanel panel = concretePanel(world, worldDx, worldDy, projection.xy, h, d, u_levelHeight / u_metre, u_sculptTiles.w);
    occlusion = panel.occlusion;
    albedo = mapTexel(u_sculptLayers.w, panel.uv).rgb * panel.shade;
    finish = finishTexel(u_sculptLayers.w, panel.uv, panel.gradient);
    if (u_normalMaps > .5) {
        vec4 texel = normalTexel(u_sculptLayers.w + 1.0, panel.uv);
        normal = concreteNormal(panel.tangent, face, texel.rgb * 2.0 - 1.0);
        cavity = texel.a * .5 + .5;
    }
}
#endif
