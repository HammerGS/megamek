#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later

layout(binding=0) uniform sampler2D page;
layout(push_constant) uniform Sprite { layout(offset=8) int mode; };
layout(location=0) in vec4 ink;
layout(location=1) in vec2 uv;
layout(location=0) out vec4 color;

void main() {
    // Tint in the source palette, then supply premultiplied linear light to the sRGB overlay.
    vec4 texel = texture(page, uv);
    if (mode == 2) {
        color = texel.r * ink;
        return;
    }
    vec4 pixel = (mode == 1 ? vec4(1.0, 1.0, 1.0, texel.r) : texel) * ink;
    vec3 linear = mix(pow((pixel.rgb + 0.055) / 1.055, vec3(2.4)), pixel.rgb / 12.92,
                      lessThanEqual(pixel.rgb, vec3(0.04045)));
    color = vec4(linear * pixel.a, pixel.a);
}
