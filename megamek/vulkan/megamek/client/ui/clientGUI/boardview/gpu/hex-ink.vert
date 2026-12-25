#version 450
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(local_size_x=8, local_size_y=8) in;
layout(std430, set=0, binding=0) buffer History { vec4 board; vec4 thresholds; vec2 cells[]; };
layout(set=0, binding=1) uniform sampler2D u_scene;
layout(push_constant) uniform View { mat4 u_projection; vec4 bounds; };
#define u_hexSize vec3(board.zw, 1.0)
#define u_thresholds thresholds.xyz
const vec3 u_spaceClear = vec3(0.0);
const float u_exposure = 1.0;
vec3 loadScene(vec3 color) { return color; }
// Sample the finished display without making a full-size copy. Its colour already includes the exposure.
vec4 filteredScene(vec2 uv) { return vec4(toLinear(textureLod(u_scene, vec2(uv.x, 1.0 - uv.y), 0.0).rgb), 1.0); }
const vec2 corners[6] = vec2[6](vec2(.5, 0), vec2(.25, .5), vec2(-.25, .5),
      vec2(-.5, 0), vec2(-.25, -.5), vec2(.25, -.5));

vec4 source(vec3 world, bool edge) {
    vec4 clip = u_projection * vec4(world, 1.0);
    if (clip.w <= 0.0) return vec4(0.0);
    vec3 ndc = clip.xyz / clip.w;
    if (ndc.z < 0.0 || ndc.z > 1.0) return vec4(0.0);
    if (!edge && (any(lessThan(ndc.xy, vec2(-1.0))) || any(greaterThan(ndc.xy, vec2(1.0))))) return vec4(0.0);
    vec2 uv = clamp(ndc.xy * .5 + .5, vec2(0.0), vec2(1.0));
    vec4 sampled = filteredScene(uv);
    return vec4(max(sampled.rgb - u_spaceClear * (1.0 - sampled.a), vec3(0.0)), 1.0);
}

// Only needed to initialize a sliver with no inset tap. Test the full convex hex against the viewport:
// the viewport axes alone would incorrectly learn offscreen hexes beside a diagonal screen corner.
bool footprintVisible(vec3 center) {
    vec2 points[6];
    vec2 low = vec2(2.0), high = vec2(-2.0);
    vec4 projected = u_projection * vec4(center, 1.0);
    vec2 middle = projected.xy / projected.w;
    for (int corner = 0; corner < 6; corner++) {
        vec4 clip = u_projection * vec4(center + vec3(corners[corner] * u_hexSize.xy, 0.0), 1.0);
        if (clip.w <= 0.0) return false;
        points[corner] = clip.xy / clip.w;
        low = min(low, points[corner]);
        high = max(high, points[corner]);
    }
    if (any(lessThan(high, vec2(-1.0))) || any(greaterThan(low, vec2(1.0)))) return false;
    for (int corner = 0; corner < 6; corner++) {
        vec2 edge = points[(corner + 1) % 6] - points[corner];
        vec2 inward = vec2(-edge.y, edge.x);
        if (dot(inward, middle - points[corner]) < 0.0) inward = -inward;
        if (dot(inward, sign(inward) - points[corner]) < 0.0) return false;
    }
    return true;
}

void main() {
    vec2 offset = vec2(gl_GlobalInvocationID.xy);
    if (any(greaterThanEqual(offset, bounds.zw))) return;
    vec2 hex = bounds.xy + offset;
    int index = int(hex.y) * int(board.x) + int(hex.x);
    vec2 cell = cells[index];
    if (cell.y > 1.0) return; // Always white on the space backdrop.
    vec3 a_hex = vec3(hex, cell.x);
    vec2 v_ink = vec2(cell.y, step(0.0, cell.y));
    vec3 center = vec3(a_hex.x * .75 + .5, -(a_hex.y + mod(a_hex.x, 2.0) * .5 + .5), a_hex.z) * u_hexSize;
    vec4 samples = source(center, false);
    for (int corner = 0; corner < 6; corner++) {
        samples += source(center + vec3(corners[corner] * u_hexSize.xy * .65, 0.0), false);
    }
    // A clipped footprint is a different average, not changed illumination. Keep a learned decision
    // until all taps return; a newly visible owner can still choose from its available first sample.
    if (samples.a < 7.0 && v_ink.g > .5) return;
    bool visible = samples.a > 0.0;
    if (!visible) {
        if (v_ink.g > .5) return; // An offscreen hex retains its learned choice.
        samples = source(center, true); // A visible sliver may miss all seven inset taps.
        if (samples.a == 0.0) { v_ink = vec2(0.0); return; }
        visible = footprintVisible(center); // Learn this fallback once only when the full hex really intersects.
    }
    float luminance = dot(max(loadScene(samples.rgb / samples.a), vec3(0.0)), vec3(.2126, .7152, .0722)) * u_exposure;
    float ink = luminance < u_thresholds.x ? 1.0 : 0.0;
    if (v_ink.g > .5) {
        ink = v_ink.r > .5 ? (luminance > u_thresholds.z ? 0.0 : 1.0)
              : (luminance < u_thresholds.y ? 1.0 : 0.0);
    }
    cells[index].y = visible ? ink : -1.0;
}
