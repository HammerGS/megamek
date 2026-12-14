// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 v_coverData;
layout(location=3) in vec3 pigment;
layout(location=4) flat in vec2 v_coverRoot;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(binding=1) uniform texture2DArray finishMap;
layout(binding=16) uniform sampler groundFilter;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;
#define specularAntialiasingFlag
// COVER_LIGHTING

void main() {
    // Grass follows the ground normal on both sides. Crop ribbons tilt their visible normal up.
    bool grounded = v_coverData.x < .5;
    vec3 V = towardEye(world);
    vec3 leaf = normalize(direction) * (gl_FrontFacing || grounded ? 1.0 : -1.0);
    vec3 N = grounded ? leaf : normalize(mix(vec3(0.0, 0.0, 1.0), leaf, .45));
    float facing = dot(N, V);
    if (grounded && facing < .05) { N = normalize(N + V * (.05 - facing)); }
    vec3 dx = dFdx(world), dy = dFdy(world);
    vec3 face = visibleFace(dx, dy, V);
    float variance = normalVariance(dFdx(N), dFdy(N));
    if (!grounded) { N = shadingNormal(N, face, V); }

    // Filter the root's finish by the blade's screen footprint. Crops keep their dry leaf finish.
    float rough = .86;
    if (grounded && !groundOption(MEAN_FINISHES) && u_coverParams.w >= 0.0) {
        vec4 entry = u_terrain[int(u_coverParams.w)];
        vec2 scale = vec2(entry.y, -entry.y);
        vec3 uv = vec3(v_coverRoot * scale, entry.x);
        scale /= u_boardScale.z;
        rough = textureGrad(sampler2DArray(finishMap, groundFilter), uv, dx.xy * scale, dy.xy * scale).g * entry.z;
    }
    // Apply the same wet pigment and downhill grade as the ground under the blades.
    vec3 leafColor = materialReflectance(wetAlbedo(pigment, .25 * u_wetness));
    leafColor = levelGrade(leafColor, min(world.z / u_boardScale.y, 0.0));
    float film = .6 * u_wetness;
    rough = antialiasedRoughness(mix(clamp(rough, MIN_ROUGHNESS, 1.0), .06, film), variance);
    vec3 linear = boardBlade(leafColor, N, N, V, rough, film, v_coverData.y);
    outColor = vec4(toDisplay(exposed(linear)), 1.0);
    outID = objectID;
}
