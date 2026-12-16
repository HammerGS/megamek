// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// The liquid pass borrows the mesh albedo and finish slots.
layout(binding=0) uniform texture2D u_mirrorColor;
layout(binding=1) uniform texture2D u_mirrorDepth;
layout(binding=15) uniform sampler mirrorNearest;
layout(binding=16) uniform sampler mirrorFilter;

float mirrorDepth(bool wide, vec2 pixel) {
    if (wide) return texelFetch(sampler2D(u_mirrorDepth, mirrorNearest), ivec2(pixel), 0).r;
    return texelFetch(u_depth, ivec2(pixel), 0).r;
}

float reflectionTap(bool wide, float reach, float fraction) {
    return reach * fraction * (wide ? (1.5 - .5 * fraction) : fraction * (2.2 - 1.2 * fraction));
}

// Along a screen ray reversed depth is linear in pixels, even in the flight camera.
// Return premultiplied radiance and confidence, plus the world distance at which
// the wider view can take over if this interval runs out of screen.
vec4 traceReflection(bool wide, vec3 ray, float from, bool sparse, out float resume) {
    resume = u_reflectionRange;
    vec2 size = vec2(wide ? textureSize(sampler2D(u_mirrorDepth, mirrorNearest), 0) : textureSize(u_depth, 0));
    vec2 halfSize = vec2(.5, -.5) * size;
    vec4 start = gl_FragCoord;
    mat4 view = u_view;
    if (wide) {
        view = u_reflectionView;
        vec4 clip = view * vec4(world + ray * from, 1.0);
        if (clip.w <= 0.0 || any(greaterThanEqual(abs(clip.xy), vec2(clip.w)))) return vec4(0.0);
        start = vec4(halfSize * (clip.xy / clip.w) + .5 * size, clip.z / clip.w, 1.0 / clip.w);
    }
    vec4 delta = view * vec4(ray, 0.0) * start.w;
    vec2 velocity = halfSize * delta.xy - (start.xy - .5 * size) * delta.w;
    float speed = length(velocity);
    if (speed < .0001) return vec4(0.0);
    vec3 stepRay = vec3(velocity, delta.z - start.z * delta.w) / speed;
    vec2 exitEdge = mix(start.xy, size - start.xy, greaterThan(velocity, vec2(0.0)));
    vec2 travel = (exitEdge - .5) / max(abs(stepRay.xy), vec2(.000001));
    float edge = min(travel.x, travel.y);
    float range = min(u_reflectionRange, (u_reflectionTop - world.z) / ray.z) - from;
    if (range <= 0.0) return vec4(0.0);
    float reach = min(edge, speed * range / max(.01, 1.0 + delta.w * range));
    if (!wide && edge - 36.0 < reach) {
        // Overlap by a few texels of the coarse view. Reproject from the edge, even during a pan.
        float handoff = max(0.0, edge - 36.0);
        resume = handoff / max(.0001, speed - delta.w * handoff);
    }
    if (reach < (wide ? .5 : 3.0)) return vec4(0.0);

    float lo = 0.0;
    float hi = 0.0;
    float surface = 0.0;
    // Keep steps short along the bank. All taps, including refinement, stay inside the copied rectangle.
    // Open water probes every other tap. Recover the skipped one only at a crossing
    // so refinement follows the same interval as the full search.
    int steps = wide ? 10 : 14;
    int stride = sparse ? 2 : 1;
    float next = reflectionTap(wide, reach, float(stride) / float(steps));
    float ahead = mirrorDepth(wide, start.xy + stepRay.xy * next);
    for (int i = stride; i <= steps; i += stride) {
        hi = next;
        vec3 q = start.xyz + stepRay * hi;
        if (q.z <= 0.0 || q.z >= 1.0) return vec4(0.0);
        float last = surface;
        surface = ahead;
        // Queue the next independent depth read before waiting for this one.
        if (i < steps) {
            next = reflectionTap(wide, reach, float(i + stride) / float(steps));
            ahead = mirrorDepth(wide, start.xy + stepRay.xy * next);
        }
        if (surface > q.z) {
            if (sparse) {
                float t = reflectionTap(false, reach, float(i - 1) / float(steps));
                vec3 p = start.xyz + stepRay * t;
                float z = mirrorDepth(false, p.xy);
                if (z > p.z) {
                    hi = t;
                    surface = z;
                } else lo = t;
            }
            break;
        }
        // A deck can enter and leave the ray within one step. Check the near side
        // of a jump toward the viewer before passing over its front edge.
        if (stepRay.z < 0.0 && surface > last && i > stride) {
            float t = (lo + hi) * .5;
            vec3 p = start.xyz + stepRay * t;
            float z = mirrorDepth(wide, p.xy);
            if (z > p.z) {
                hi = t;
                surface = z;
                break;
            }
        }
        lo = hi;
    }
    if (lo == hi) return vec4(0.0);
    for (int i = 0; i < (wide ? 3 : 4); i++) {
        float mid = .5 * (lo + hi);
        vec3 q = start.xyz + stepRay * mid;
        float z = mirrorDepth(wide, q.xy);
        if (z > q.z) {
            hi = mid;
            surface = z;
        } else lo = mid;
    }

    // A foreground silhouette can cross the screen ray while lying metres in front of it.
    // A tree crown has depth behind its visible leaves. Let the footprint grow with travel up to
    // a few metres, plus a texel of parallax and the final search interval.
    vec3 hit = start.xyz + stepRay * hi;
    float inverseW = 1.0 - delta.w * hi / speed;
    float distance = from + hi / (speed * inverseW);
    float tolerance = .25 * u_metre + min(4.0 * u_metre, .18 * distance) + (1.0 + hi - lo) / speed;
    vec3 gradient = waterDepthGradient(view, surface);
    float thickness = tolerance * length(gradient) * start.w * inverseW;
    float confidence = 1.0 - smoothstep(thickness, 3.0 * thickness, surface - hit.z);
    confidence *= 1.0 - smoothstep(.72, 1.0, distance / u_reflectionRange);
    vec2 border = min(hit.xy, size - hit.xy);
    float fade = wide ? smoothstep(1.0, 32.0, min(border.x, border.y)) : smoothstep(1.0, 24.0, edge - hi);
    if (!wide) {
        if (fade >= 1.0) resume = u_reflectionRange;
        confidence *= smoothstep(.6, 3.0, hi);
    }
    confidence *= fade;
    if (confidence < .01) return vec4(0.0);
    vec3 light = wide
          ? incidentRadiance(textureLod(sampler2D(u_mirrorColor, mirrorFilter), hit.xy / size, 0.0).rgb)
          : incident(hit.xy);
    return vec4(light, 1.0) * confidence;
}

vec4 waterReflection(vec3 ray, float roughness, bool sparse) {
    float confidence = smoothstep(.01, .09, ray.z) * (1.0 - smoothstep(.36, .56, roughness));
    if (confidence < .01) return vec4(0.0);

    float resume;
    vec4 hit = traceReflection(false, ray, 0.0, sparse, resume);
    if (resume < u_reflectionRange) {
        float unused;
        hit += (1.0 - hit.a) * traceReflection(true, ray, resume, false, unused);
    }
    return hit * confidence;
}
