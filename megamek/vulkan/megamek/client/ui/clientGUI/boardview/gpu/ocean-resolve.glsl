// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(local_size_x=8, local_size_y=8) in;
layout(binding=3, rgba16f) uniform writeonly image2DArray waves;
layout(std430, binding=5) readonly buffer Spatial { vec4 spatial[]; };
layout(push_constant) uniform Step { float seconds; float gravity; int axis; float blend; float wind; };

vec4 oceanSample(int cascade, ivec2 texel) {
    ivec2 wrapped = texel & ivec2(WAVE_SIZE - 1);
    return spatial[(cascade * WAVE_SIZE + wrapped.y) * WAVE_SIZE + wrapped.x];
}

// OCEAN_CREST

void main() {
    ivec2 at = ivec2(gl_GlobalInvocationID.xy);
    vec3 texels = WAVE_PATCHES / float(WAVE_SIZE);
    Crest longest = crest(at, 0, texels.x, 1.0 + .8 * wind);
    Crest middle = crest(at, 1, texels.y, 1.1);
    Crest shortest = crest(at, 2, texels.z, .6);
    // Short chop breaks only at its highest crests. Mask whitecaps by the local fetch in the surface pass.
    float breaking = smoothstep(FOAM_ONSET, 1.0, wind);
    imageStore(waves, ivec3(at, 0), vec4(longest.shading.xyz, breaking * smoothstep(.22, .45, longest.compression)));
    imageStore(waves, ivec3(at, 1), vec4(middle.shading.xyz, breaking * smoothstep(.22, .45, middle.compression)));
    imageStore(waves, ivec3(at, 2), shortest.shading);
    imageStore(waves, ivec3(at, 3), vec4(longest.displacement, longest.shading.z, longest.compression));
}
