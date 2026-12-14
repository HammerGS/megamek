// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 crystalLocal;
layout(location=1) in vec3 lightClip;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec3 tint;
layout(location=4) flat in vec4 surface;
layout(location=5) flat in vec4 crystalFrame;
layout(location=6) in float incidence;
layout(location=0) out vec4 transmission;
layout(binding=0) uniform texture2DArray albedoMap;
layout(binding=15) uniform sampler meshFilter;
layout(binding=3) uniform sampler2D opaqueDepth;
// CRYSTAL_FACETS

void main() {
    if (incidence <= 0.0) { discard; }
    vec2 uv = lightClip.xy * vec2(.5, -.5) + .5;
    float receiver = textureLod(opaqueDepth, uv, 0.0).r;
    if (receiver <= gl_FragCoord.z) { discard; }
    // Intersect down the sun ray. A crystal buried in a cliff filters only the exposed length.
    float distance = (receiver - gl_FragCoord.z) * 2.0 / length(u_light[2].xyz);
    vec3 ray = crystalVolume() * normalize(u_light[2].xyz);
    int faces = (int(surface.y) & 31) + 1;
    for (int i = 0; i < faces; i++) {
        vec4 plane = rubyPlane(i);
        float along = dot(plane.xyz, ray);
        if (along <= 1e-6) { continue; }
        float t = (plane.w - dot(plane.xyz, crystalLocal)) / along;
        if (t > 1e-4) { distance = min(distance, t); }
    }
    vec3 pigment = textureLod(sampler2DArray(albedoMap, meshFilter), vec3(texCoord, surface.w), 2.0).rgb * tint;
    float path = distance * CRYSTAL_WIDTH / (18.0 * u_boardScale.x);
    transmission = vec4(.85 * pow(clamp(pigment, vec3(.001), vec3(.95)), vec3(max(.12, path))), 1.0);
}
