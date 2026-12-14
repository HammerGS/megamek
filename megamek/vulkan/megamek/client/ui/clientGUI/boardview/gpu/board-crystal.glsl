// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
vec3 rubyIncident(vec3 position, vec3 ray, float roughness) {
    vec3 L = normalize(-u_light[2].xyz);
    vec3 incoming = sunlightAt(position);
    vec3 ground = groundBounce(incoming, L);
    float optical = max(.12, roughness);
    vec3 sky = environmentRadiance(ray, optical, ground, u_illumination[1].rgb);
    vec3 ambient = shelteredSky(position, ray, ground, sky);
    // The environment excludes the solar disk. Evaluate its filtered lobe only on escaping rays.
    float variance = 2.0 * optical * optical * optical * optical + .0093 * .0093 / 16.0;
    float lobe = .5 / variance * exp((dot(ray, L) - 1.0) / variance);
    if (lobe < .0001) { return ambient; }
    vec4 p = vec4(position, 1.0);
    vec3 clip = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    return ambient + incoming * (lobe * mix(1.0, visibilityAt(clip, 1.0), u_illumination[0].w));
}

// The crystal is faceted. Reflect a narrow polished bevel at a real edge, including edges within a triangle.
// Filter in world units so the bevel fades into its footprint at distance.
vec3 crystalPolish(vec3 normal, vec3 face, float pixel, out float gap) {
    gap = 0.0;
    float radius = .095 * u_boardScale.z;
    if (pixel > radius * 10.0) { return normal; }
    mat3 frame = transpose(crystalVolume());
    int count = (int(surface.y) & 31) + 1;
    gap = radius + pixel;
    vec3 adjacent = face;
    for (int i = 0; i < count; i++) {
        vec4 plane = rubyPlane(i);
        vec3 outer = frame * plane.xyz;
        float cosine = dot(face, outer);
        float squared = dot(outer, outer);
        float width2 = squared - cosine * cosine;
        float d = max(0.0, plane.w - dot(plane.xyz, crystalLocal)) * inversesqrt(max(width2, 1e-20));
        bool closer = width2 > .0009 * squared && d < gap;
        adjacent = closer ? outer : adjacent;
        gap = closer ? d : gap;
    }
    float share = radius / (radius + pixel);
    share *= 1.0 - smoothstep(0.0, radius + pixel, gap);
    share *= 1.0 - smoothstep(radius * 5.0, radius * 10.0, pixel);
    return normalize(normal + share * normalize(adjacent));
}

// Approximate single scattering halfway along the refracted segment. A ray from that point toward the
// sun locates the illuminated facet. The shared pigment attenuates both legs of the light path.
vec3 rubyInclusions(vec3 pigment, vec3 local, vec3 worldPoint, vec3 inward, float lengthInside,
      mat3 volume, int count, float scale) {
    vec3 L = normalize(-u_light[2].xyz);
    vec3 ray = volume * L;
    float toSun = 1e20;
    for (int i = 0; i < count; i++) {
        vec4 plane = rubyPlane(i);
        float along = dot(plane.xyz, ray);
        float distance = (plane.w - dot(local, plane.xyz)) / max(1e-6, along);
        toSun = min(toSun, along > 1e-6 ? distance : 1e20);
    }
    if (toSun > 1e19) { return vec3(0.0); }
    toSun = max(0.0, toSun);
    vec3 entry = worldPoint + toSun * L;
    vec4 p = vec4(entry, 1.0);
    vec3 clip = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    vec3 source = sunlightAt(entry) * mix(1.0, visibilityAt(clip, 1.0), u_illumination[0].w);
    vec3 absorption = pow(clamp(pigment, vec3(.001), vec3(.95)), vec3(max(.10, (toSun + .5 * lengthInside) * scale)));
    float phase = .84 / pow(1.16 - .8 * dot(inward, L), 1.5);
    float scatter = 1.0 - exp(-1.5 * lengthInside * scale);
    return source * absorption * (phase * scatter);
}

// RUBY_TRANSPORT

vec3 crystalTransport(vec3 pigment, vec3 normal, vec3 view, float roughness) {
    mat3 volume = crystalVolume();
    int facets = (int(surface.y) & 31) + 1;
    return rubyTransport(pigment, normal, view, roughness, world, crystalLocal, volume, facets,
          CRYSTAL_WIDTH / (18.0 * u_boardScale.x));
}
