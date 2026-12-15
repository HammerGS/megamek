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
    float range = 90.0 * u_metre;
    float reach = min(u_reflectionPixels, speed * range / max(.01, 1.0 + delta.w * range));
    if (reach < 3.0) return vec4(0.0);
    vec3 stepRay = vec3(velocity, delta.z - gl_FragCoord.z * delta.w) / speed;
    vec3 start = gl_FragCoord.xyz;
    float lo = 0.0;
    float hi = 0.0;
    float surface = 0.0;
    // Keep steps short along the bank. All taps, including refinement, stay inside the copied rectangle.
    const int steps = 14;
    for (int i = 1; i <= steps; i++) {
        float fraction = float(i) / float(steps);
        hi = reach * fraction * fraction;
        vec3 q = start + stepRay * hi;
        if (q.z <= 0.0 || q.z >= 1.0 || any(lessThan(q.xy, vec2(0.0))) || any(greaterThanEqual(q.xy, size))) {
            return vec4(0.0);
        }
        surface = texelFetch(u_depth, ivec2(q.xy), 0).r;
        if (surface > q.z) break;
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
    float tolerance = .25 * u_metre + min(4.0 * u_metre, .18 * hi / speed) + (1.0 + hi - lo) / speed;
    float thickness = tolerance * length(waterDepthGradient(surface)) * inverseW;
    confidence *= 1.0 - smoothstep(thickness, 3.0 * thickness, surface - hit.z);
    confidence *= smoothstep(.6, 3.0, hi) * (1.0 - smoothstep(.7, 1.0, hi / reach));
    vec2 border = min(hit.xy, size - hit.xy);
    confidence *= smoothstep(1.0, 24.0, min(border.x, border.y));
    if (confidence < .01) return vec4(0.0);
    return vec4(incident(hit.xy), confidence);
}
