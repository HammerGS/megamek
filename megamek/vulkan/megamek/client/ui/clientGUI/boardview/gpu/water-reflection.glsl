// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Return opaque radiance and confidence. A miss keeps the sky, clouds and local sky occlusion.
vec4 waterReflection(vec3 ray, float roughness) {
    float confidence = smoothstep(.01, .09, ray.z) * (1.0 - smoothstep(.36, .56, roughness));
    if (confidence < .01) return vec4(0.0);

    // At distance t the projected displacement is proportional to t / (1 + t * delta.w).
    // Along this line reversed depth is linear in pixels, even in the flight camera.
    vec2 size = vec2(textureSize(u_depth, 0));
    vec2 halfSize = vec2(.5, -.5) * size;
    vec4 delta = u_view * vec4(ray, 0.0) * gl_FragCoord.w;
    vec2 velocity = halfSize * delta.xy - (gl_FragCoord.xy - .5 * size) * delta.w;
    float speed = length(velocity);
    if (speed < .0001) return vec4(0.0);
    vec3 stepRay = vec3(velocity, delta.z - gl_FragCoord.z * delta.w) / speed;
    vec3 start = gl_FragCoord.xyz;
    // Spend the steps on the visible interval. Fade by true travel so zooming or
    // moving the frame edge does not shorten a reflection already on screen.
    vec2 exitEdge = mix(start.xy, size - start.xy, greaterThan(velocity, vec2(0.0)));
    vec2 travel = (exitEdge - .5) / max(abs(stepRay.xy), vec2(.000001));
    float reach = min(min(travel.x, travel.y), speed * u_reflectionRange / max(.01, 1.0 + delta.w * u_reflectionRange));
    if (reach < 3.0) return vec4(0.0);

    float lo = 0.0;
    float hi = 0.0;
    float surface = 0.0;
    // Keep steps short along the bank. All taps, including refinement, stay inside the copied rectangle.
    const int steps = 16;
    for (int i = 1; i <= steps; i++) {
        float fraction = float(i) / float(steps);
        hi = reach * fraction * fraction * (2.0 - fraction);
        vec3 q = start + stepRay * hi;
        if (q.z <= 0.0 || q.z >= 1.0) return vec4(0.0);
        float last = surface;
        surface = texelFetch(u_depth, ivec2(q.xy), 0).r;
        if (surface > q.z) break;
        // A deck can enter and leave the ray within one step. Check the near side
        // of a jump toward the viewer before passing over its front edge.
        if (stepRay.z < 0.0 && surface > last && i > 1) {
            float t = (lo + hi) * .5;
            vec3 p = start + stepRay * t;
            float z = texelFetch(u_depth, ivec2(p.xy), 0).r;
            if (z > p.z) {
                hi = t;
                surface = z;
                break;
            }
        }
        lo = hi;
    }
    if (lo == hi) return vec4(0.0);
    for (int i = 0; i < 4; i++) {
        float mid = .5 * (lo + hi);
        vec3 q = start + stepRay * mid;
        float z = texelFetch(u_depth, ivec2(q.xy), 0).r;
        if (z > q.z) {
            hi = mid;
            surface = z;
        } else lo = mid;
    }

    // A foreground silhouette can cross the screen ray while lying metres in front of it.
    // A tree crown has depth behind its visible leaves. Let the footprint grow with travel up to
    // a few metres, plus a texel of parallax and the final search interval.
    vec3 hit = start + stepRay * hi;
    float inverseW = 1.0 - delta.w * hi / speed;
    float distance = hi / (speed * inverseW);
    float tolerance = .25 * u_metre + min(4.0 * u_metre, .18 * distance) + (1.0 + hi - lo) / speed;
    float thickness = tolerance * length(waterDepthGradient(surface)) * inverseW;
    confidence *= 1.0 - smoothstep(thickness, 3.0 * thickness, surface - hit.z);
    confidence *= smoothstep(.6, 3.0, hi) * (1.0 - smoothstep(.72, 1.0, distance / u_reflectionRange));
    vec2 border = min(hit.xy, size - hit.xy);
    confidence *= smoothstep(1.0, 24.0, min(border.x, border.y));
    if (confidence < .01) return vec4(0.0);
    return vec4(incident(hit.xy), confidence);
}
