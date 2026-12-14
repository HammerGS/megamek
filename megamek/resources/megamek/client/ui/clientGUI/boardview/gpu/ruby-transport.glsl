// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Internal refraction through a closed convex crystal. The escaped ray sees the filtered sky/ground environment:
// inclusions make it translucent, not a clear alpha window onto the scene. Two internal reflections are retained.
vec3 rubyTransport(vec3 pigment, vec3 normal, vec3 view, float roughness,
      vec3 worldExit, vec3 position, mat3 volume, int facets, float absorptionScale) {
    vec3 direction = refract(-view, normal, 1.0 / 1.76);
    float energy = 1.0 - specularAlbedo(max(0.0, dot(normal, view)), roughness, vec3(.0758)).r;
    float path = 0.0;
    vec3 radiance = vec3(0.0);
    for (int bounce = 0; bounce < 3; bounce++) {
        vec3 ray = volume * direction;
        float nearest = 1e20;
        vec3 exitNormal = vec3(0.0);
        for (int face = 0; face < facets; face++) {
            vec4 plane = rubyPlane(face);
            float along = dot(plane.xyz, ray);
            float distance = (plane.w - dot(plane.xyz, position)) / max(1e-6, along);
            bool closer = along > 1e-6 && distance > 1e-4 && distance < nearest;
            exitNormal = closer ? plane.xyz : exitNormal;
            nearest = closer ? distance : nearest;
        }
        if (nearest > 1e19) break;
#ifdef CRYSTAL_PASS
        if (bounce == 0) {
            radiance += .6 * energy * rubyInclusions(pigment, position + ray * (.5 * nearest),
                  worldExit + direction * (.5 * nearest), direction, nearest, volume, facets, absorptionScale);
        }
#endif
        path += nearest;
        worldExit += direction * nearest;
        vec3 worldNormal = normalize(transpose(volume) * exitNormal);
        vec3 escaped = refract(direction, -worldNormal, 1.76);
        float fresnel = 1.0;
        if (dot(escaped, escaped) > 1e-6) {
            escaped = normalize(escaped);
            // Exact interior Fresnel tends continuously to one at the critical angle. Retain the reflected share
            // at every interface, including below TIR, rather than switching between two unrelated exit rays.
            float ci = max(0.0, dot(direction, worldNormal)), ct = max(0.0, dot(escaped, worldNormal));
            vec2 ratios = vec2(1.76 * ci - ct, ci - 1.76 * ct) / max(vec2(1.76 * ci + ct, ci + 1.76 * ct), vec2(1e-6));
            fresnel = .5 * dot(ratios, ratios);
            vec3 light = rubyIncident(worldExit, escaped, roughness);
            vec3 absorption = pow(clamp(pigment, vec3(.001), vec3(.95)), vec3(max(.12, path * absorptionScale)));
            radiance += light * absorption * energy * (1.0 - fresnel);
        }
        energy *= fresnel;
        position += ray * nearest - exitNormal * .001;
        direction = reflect(direction, worldNormal);
    }
    return radiance;
}
