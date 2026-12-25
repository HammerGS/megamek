// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The waterline cuts and entry pulses already share a buffer. Reuse it for
// displacement so pause, seek and the end of an impact need no extra state.
struct WaterCut { vec4 tile; vec4 wind; vec4 flow; };
layout(std430,set=0,binding=14) readonly buffer Contacts {
    vec4 wakeMap;
    float cutCount;
    float splashCount;
    float multiHexMask;
    WaterCut cuts[];
};

bool largeHull(int slot) { return (int(multiHexMask) & (1 << slot)) != 0; }

// Distance in impact radii includes travel from the lip to the pool. A slow
// second oscillation breaks the symmetry of the outgoing crests along the toe.
float plungePhase(float arrival, float across) {
    return 9.5 * arrival + .67 * sin(3.8 * arrival + 6.2831853 * across);
}

// An elongated entry rounds out as the leading pulse travels away.
vec2 entryRay(vec2 delta, vec4 shape) {
    return delta - shape.xy * dot(delta, shape.xy) * (.38 / (1.0 + shape.w));
}

#ifdef LIQUID_PASS
layout(location=13) out vec3 pressure; // gradient of contact waves and returning crest load

// A crest displaces water into two adjacent troughs. Carry its analytic
// gradient so the facets of the displacement mesh never show in reflections.
vec3 pressureWave(float gap, float width, vec2 outward) {
    float t = gap / width;
    float square = t * t;
    float weight = exp(-square);
    return vec3(outward * ((4.0 * square - 6.0) * t / width), 1.0 - 2.0 * square) * weight;
}

// A moving hull piles up a bow and leaves two diverging shoulders. Relative
// flow also handles a stationary unit standing in a running stream.
vec3 bowWave(vec2 delta, vec4 flow, float radius) {
    vec2 crossFlow = vec2(-flow.y, flow.x);
    float along = dot(delta, flow.xy);
    float side = dot(delta, crossFlow);
    float distance = length(delta);
    float trail = smoothstep(-.6, 1.8, along);
    float gap = mix(distance, abs(side) - .38 * along, trail) - radius;
    vec2 outward = mix(delta / max(distance, .1), sign(side) * crossFlow - .38 * flow.xy, trail);
    float spread = 1.91 + .08 * radius + .042 * max(0.0, along);
    float height = mix(.17 * flow.z, .12 * flow.w, trail) * (1.0 - smoothstep(radius, radius + 12.0, distance));
    return height * pressureWave(gap, spread, outward);
}

// Evaluate only inside a source's reach. A dry crossing suppresses transmission
// through a rock. Shallow shoulders delay the front as it wraps around the sides.
vec3 contactWaves(sampler2DArray map, vec3 point, vec2 uv, vec2 metre, float shore, float bounce) {
    vec3 sum = vec3(0.0);
    vec2 seaward = vec2(0.0);
    int hulls = int(cutCount);
    for (int i = 0; i < hulls + int(splashCount); ++i) {
        vec4 source = cuts[i].tile;
        bool hull = i < hulls;
        float radius = hull ? .5 / (source.z * u_metre) : source.w;
        vec2 delta = (point.xy - source.xy) / u_metre;
        vec4 flow = cuts[i].flow;
        if (hull) {
            // The radial approximation would create a bow around each part of a connected hull.
            if (flow.w <= .001 || largeHull(i)) continue;
            delta -= radius;
            radius /= WATER_CUT_HALF;
        } else {
            if (abs(point.z - source.z) > .45 * u_levelHeight) continue;
            delta -= flow.xy / u_metre;
        }
        float range = radius + (hull ? 12.0 : 5.5);
        if (dot(delta, delta) > range * range) continue;
        vec4 mid = coastField(map, uv - .5 * delta * metre);
        float clear = smoothstep(.48, .54, mid.r);
        if (clear <= .001) continue;
        vec4 shape = cuts[i].wind;
        float delay = min(1.6, .14 * length(delta)) * (1.0 - smoothstep(.0, .12, mid.g));
        // Filter the entry to a wavelength the three-metre lattice can support.
        float width = 1.45 * shape.z + 1.52;
        float amplitude = hull ? 1.0 : .31 * flow.z * flow.w / (1.0 + .52 * shape.w);
        vec2 ray = hull ? delta : entryRay(delta, shape);
        float distance = length(ray);
        vec3 incident = hull ? bowWave(delta, flow, radius) : amplitude
              * pressureWave(distance + delay - radius, width, ray / max(.08, distance));
        sum += clear * incident;
        if (bounce < .01) continue;
        if (dot(seaward, seaward) == 0.0) {
            seaward = coastNormal(map, uv, metre);
            bounce *= dot(seaward, seaward);
        }
        // Mirror the receiver across the local bank tangent. The rebound has
        // a longer path than the incident wave and reverses its normal slope.
        vec2 echo = delta - 2.0 * shore * seaward;
        if (!hull) echo = entryRay(echo, shape);
        float path = length(echo);
        vec3 back = hull ? bowWave(echo, flow, radius) : amplitude
              * pressureWave(path + delay - radius, width, echo / max(.08, path));
        back.xy = reflect(back.xy, seaward);
        back *= clear * bounce * .58 * smoothstep(.0, 1.25, shore - dot(delta, seaward));
        sum += back;
        pressure.z += max(0.0, back.z);
    }
    return sum;
}
#else
layout(location=13) in vec3 pressure;
#endif
