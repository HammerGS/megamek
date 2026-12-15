// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(std430, binding=0) readonly buffer Panorama { vec4 image[]; };
layout(input_attachment_index=0, binding=1) uniform subpassInput depthImage;
layout(push_constant) uniform View {
    mat4 pixelToWorld;
    vec2 size;
    float gain;
    float perspective;
    vec2 tile;
};
layout(location=0) out vec4 outColor;
// TONE_CURVE

void main() {
    if (subpassLoad(depthImage).r > 0.0) discard;
    vec4 a = pixelToWorld * vec4(gl_FragCoord.xy, 1, 1);
    vec4 b = pixelToWorld * vec4(gl_FragCoord.xy, 0, 1);
    vec3 ray = normalize(b.xyz / b.w - a.xyz / a.w);
    float longitude = dot(ray.xy, ray.xy) > 1e-12 ? atan(ray.y, ray.x) : 0.0;
    float height = smoothstep(0.0, 1.0, 1.0 - gl_FragCoord.y / size.y);
    float z = perspective > .5 ? ray.z : height * height;
    const float pi = 3.14159265;
    vec2 coord = vec2(.5 + longitude / (2.0 * pi), acos(clamp(z, -1.0, 1.0)) / pi) * tile + .5;
    int row = int(tile.x) + 2;
    int i = int(coord.y) * row + int(coord.x);
    vec2 f = fract(coord);
    vec3 sky = mix(mix(image[i], image[i + 1], f.x), mix(image[i + row], image[i + row + 1], f.x), f.y).rgb;
    outColor = vec4(shoulder(sky * gain), 1.0);
}
