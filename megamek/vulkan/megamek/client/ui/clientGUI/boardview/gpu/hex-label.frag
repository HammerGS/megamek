// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(set=0, binding=0) uniform sampler2DArray maskAtlas;
layout(std430, set=1, binding=0) readonly buffer History { vec4 board; vec4 thresholds; vec2 cells[]; };
layout(input_attachment_index=0, set=1, binding=2) uniform subpassInput terrain;
layout(push_constant) uniform View { layout(offset=64) mat4 inverseView; };
layout(location=0) in vec2 uv;
layout(location=1) flat in vec4 ink;
layout(location=2) flat in float dark;
layout(location=3) in vec3 clip;
layout(location=4) in vec2 world;
layout(location=5) flat in vec2 surface;
layout(location=0) out vec4 color;
// BOARD_HEX

void main() {
    float coverage = textureGrad(maskAtlas, vec3(uv, 0.0), dFdx(uv) * .72, dFdy(uv) * .72).r;
    float depth = subpassLoad(terrain).r;
    vec4 p = inverseView * vec4(clip.xy * vec2(1.0, -1.0) / clip.z, depth, 1.0);
    vec3 position = p.xyz / p.w;
    // Y grows down the framebuffer. Nudge a shared cliff edge inside the occluding solid.
    vec3 normal = cross(dFdy(position), dFdx(position));
    normal /= max(length(normal), .000001);
    if (depth > gl_FragCoord.z) {
        vec2 inside = position.xy - normal.xy * (min(board.z, board.w) * .002);
        vec2 scale = vec2(1.0, -1.0) / board.zw;
        bool ownHex = all(equal(boardHex(inside * scale), boardHex(world * scale)));
        bool decoration = surface.y > 0.0 && position.z >= surface.x - board.z * .001
              && position.z <= surface.x + surface.y;
        // Roof HEIGHT pierces local contents, including a unit, but never a different hex.
        if (!ownHex || (surface.y >= 0.0 && !decoration)) discard;
    }
    color = ink * (coverage + dark * coverage * (1.0 - coverage));
}
