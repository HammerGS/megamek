// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
layout(location=0) in vec3 head;
layout(location=1) in vec3 tail;
layout(location=2) in vec3 viewport;
layout(location=3) in vec3 clock;
layout(location=4) in float gauge;
layout(location=5) in vec2 interval;
layout(push_constant) uniform View { mat4 projection; };
layout(location=0) noperspective out vec2 local;
layout(location=1) flat out vec4 shape;

void main() {
    vec3 a = head, b = tail;
    float power = viewport.z;
    float width = abs(gauge);
    float t = clock.y;
    if (gauge < 0.0) {
        float prev = max(0.0, t - .018);
        vec3 gravity = vec3(0, 0, .43 * interval.x);
        a = head + prev * (tail - gravity * prev);
        b = head + t * (tail - gravity * t);
        power = t < 0.0 ? 0.0 : 1.65 * clock.z * (1.0 - smoothstep(.08, interval.y, t));
    } else {
        float leader = clamp((clock.x - interval.x) / max(.00001, interval.y - interval.x), 0.0, 1.0);
        if (leader <= 0.0) power = 0.0;
        b = mix(a, b, leader);
        if (gauge < 1.0) power *= exp(-max(t, 0.0) * 2.4) * gauge * 1.24;
    }
    vec4 p = projection * vec4(a, 1), q = projection * vec4(b, 1);
    // Clip against the reversed near plane before expanding. A leader can pass behind a flight camera.
    if (power < .003 || (p.z > p.w && q.z > q.w)) {
        gl_Position = vec4(2, 2, 0, 1);
        return;
    }
    float u = p.w - p.z, v = q.w - q.z;
    if (u < 0.0) p = mix(p, q, u / (u - v));
    if (v < 0.0) q = mix(q, p, v / (v - u));
    vec2 axis = (q.xy / q.w - p.xy / p.w) * .5 * viewport.xy;
    float len = length(axis);
    axis = len < .001 ? vec2(1, 0) : axis / len;
    float radius = max(.53, width * max(1.15, viewport.y / 555.0) * (.72 + .4 * min(power, 1.5)));
    float extent = radius * (gauge < 0.0 ? 5.0 : 22.0);
    vec2 corner = vec2(gl_VertexIndex >= 2 ? 1 : -1, (gl_VertexIndex & 1) == 0 ? -1 : 1) * extent;
    vec4 clip = gl_VertexIndex >= 2 ? q : p;
    clip.xy += (axis * corner.x + vec2(-axis.y, axis.x) * corner.y) * 2.0 * clip.w / viewport.xy;
    gl_Position = vec4(clip.x, -clip.y, clip.z, clip.w);
    local = corner + vec2(gl_VertexIndex >= 2 ? len : 0.0, 0.0);
    shape = vec4(len, radius, power, gauge);
}
