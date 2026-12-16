// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Integrate the same four strata in both renderers, ending at the first visible surface.
float fogOpacity(vec3 origin, vec3 direction, vec2 segment) {
    // Keep fog/haze sampling independent of the taller cloud-shaft volume.
    float top = max((u_fog.y + u_fogVariation.x) * 3.0, u_haze > 0.0 ? u_fog.y * 6.0 : 0.0);
    vec2 fogSegment = belowHeight(segment, origin, direction, u_fog.z + top);
    float stepLength = max(0.0, fogSegment.y - fogSegment.x) * 0.25;
    float opticalDepth = 0.0;
    for (int i = 0; i < 4; i++) {
        float from = fogSegment.x + float(i) * stepLength;
        vec3 first = origin + direction * from;
        vec3 last = first + direction * stepLength;
        vec3 position = (first + last) * 0.5;
        float height = u_fog.y, density = 1.0;
        if (u_fog.x > 0.0 && u_fogVariation.x + u_fogVariation.y > 0.0) {
            vec3 point = vec3(position.xy * u_noiseScale - u_fogOffset,
                  (position.z - u_fog.z) / u_fog.y);
            float bank = smoothstep(0.22, 0.78, groundNoise(point) * 0.7 + groundNoise(point * 2.0) * 0.3);
            height = max(u_fogVariation.z, height + (bank * 2.0 - 1.0) * u_fogVariation.x);
            density = mix(1.0, bank * bank * bank * bank, u_fogVariation.y);
        }
        density *= 1.0 - smoothstep(height * 1.5, height * 3.0, position.z - u_fog.z);
        float integral = heightIntegral(first.z - u_fog.z, last.z - u_fog.z, stepLength, height);
        vec2 hazeSegment = belowHeight(vec2(from, from + stepLength), origin, direction, u_fog.z + u_fog.y * 6.0);
        float edge = groundEdge(position, 0.5 / u_noiseScale);
        opticalDepth += (u_fog.x * integral * density + u_haze * max(0.0, hazeSegment.y - hazeSegment.x)) * edge;
    }
    return min(u_maxOpacity, 1.0 - exp(-opticalDepth));
}

// The backends supply visibility from their own shadow maps. Both integrate the same air column.
float sunlight(vec3 position);

void sunShafts(vec3 origin, vec3 direction, vec2 range, inout vec3 scattered, inout float opacity) {
    if (range.y <= range.x || opacity >= u_maxOpacity) return;
    float lit = 0.0;
    float transmission = 1.0;
    float stepLength = (range.y - range.x) / 12.0;
    for (int i = 0; i < 12; i++) {
        vec3 position = origin + direction * (range.x + (float(i) + 0.5) * stepLength);
        float density = u_rays * (0.35 + 0.65 * exp(-max(0.0, position.z - u_fog.z) / (u_fog.y * 4.0)));
        density *= groundEdge(position, 0.5 / u_noiseScale);
        float segment = 1.0 - exp(-density * stepLength);
        lit += transmission * segment * sunlight(position);
        transmission *= 1.0 - segment;
    }
    float shaftOpacity = min(u_maxOpacity - opacity, (1.0 - opacity) * (1.0 - transmission));
    float phase = scatteringPhase(dot(direction, u_sunDirection), 0.5);
    vec3 shaftLight = u_fogColor * 0.05 + u_sunColor * (lit / max(0.00001, 1.0 - transmission)) * phase * 2.0;
    scattered += shaftLight * shaftOpacity;
    opacity += shaftOpacity;
}
