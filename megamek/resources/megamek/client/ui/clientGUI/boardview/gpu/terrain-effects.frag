#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(location=1) out vec4 opacity;
layout(location=0) flat in vec4 volume[7];
layout(input_attachment_index=0, set=0, binding=0) uniform subpassInput u_depth;
layout(set=0, binding=1) uniform sampler2D u_noise;
layout(push_constant) uniform Ray { layout(offset=64) mat4 u_pixelToWorld; };
#define v_origin volume[0]
#define v_shape volume[1]
#define u_wind volume[2].xy
#define u_spread volume[2].z
#define v_lod volume[2].w
#define u_offset volume[3].xyz
#define v_pixels volume[3].w
#define u_heights volume[4].xy
#define u_drift volume[4].zw
#define u_light volume[5].xyz
#define u_sun volume[6].xyz
#else
uniform sampler2D u_depth;
uniform sampler2D u_noise;
uniform mat4 u_inverseProjView;
uniform vec2 u_size;
uniform vec2 u_wind;
uniform vec2 u_drift;
uniform vec3 u_offset;
uniform vec3 u_light;
uniform vec3 u_sun;
uniform vec2 u_heights; // Flame and smoke heights above the fuel, in world units.
uniform float u_spread;
in vec4 v_origin;
in vec4 v_shape;
in vec2 v_detail;
#define v_lod v_detail.x
#define v_pixels v_detail.y
#endif
// LIGHT_MODEL

// Same periodic, two-channel 3D lookup used by board clouds: one filtered fetch per octave.
float noise(vec3 p) {
    vec3 cell = floor(p), f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    vec2 uv = cell.xy + vec2(37.0, 17.0) * cell.z + f.xy;
    // The noise has one level. The ray march exits per pixel, so implicit derivatives are not defined.
    vec2 pair = textureLod(u_noise, (uv + 0.5) / 256.0, 0.0).rg;
    return mix(pair.x, pair.y, f.z);
}

vec3 localVector(vec3 p) {
    p.xy -= u_drift * p.z;
    return p / vec3(v_origin.ww, v_shape.x);
}

vec3 palette(float type) {
    return type < 0.5 ? vec3(1.0) : type < 1.5 ? vec3(0.48, 0.82, 0.25)
          : type < 2.5 ? vec3(0.72, 0.78, 0.88) : vec3(0.88, 0.91, 0.95);
}

float flameHeight() {
    // Inferno extends the flame above the fuel; it must not multiply the building/tree height itself.
    float lift = 1.0 - 0.22 * dot(u_wind, u_wind);
    return max(0.0, v_shape.x - u_heights.y) + u_heights.x * max(1.0, v_shape.y) * lift;
}

// Work in the rising column's frame. Its base stays on the fuel, even during a wind reversal.
vec2 bend(float h) {
    return mix(u_wind, u_drift, h / v_shape.x) * h;
}

// Billows travel with the wind as well as rising. Integer octave multiples preserve the 256-cell
// wrap of the integrated offset. The light ray only needs the broad lobes of the same field.
float soot(vec3 world, vec2 shift, float radius, float z, float rise, bool detail) {
    if (radius >= 1.0 || z <= 0.0 || z >= 1.0) return 0.0;
    vec3 flow = vec3(world.xy - shift * 0.32, world.z) * (2.75 / v_origin.w) - u_offset;
    float roll = noise(flow);
    float folds = abs(2.0 * noise(flow.yzx * 2.0 + vec3(27.0, 13.0, 7.0) + roll * 1.8) - 1.0);
    float billow = 0.78 * roll + 0.32 * folds;
    if (detail) {
        float small = abs(2.0 * noise(flow.zxy * 4.0 + folds * 1.5) - 1.0);
        float fine = noise(flow * 8.0 + small * 2.1);
        billow += 0.22 * (small - 0.32) + 0.13 * (fine - 0.5);
    }
    // Densest inside each billow, with turbulent holes opening towards the outer mixing layer.
    float edge = radius + 1.35 * (0.5 - billow);
    if (v_shape.y > 0.0) edge += 0.12 + 0.4 * (0.5 - roll);
    float body = (1.0 - smoothstep(0.38, 0.78, edge)) * (1.0 - smoothstep(0.78, 1.0, radius));
    float pockets = smoothstep(0.18 + 0.33 * z, 0.63, billow);
    float dilution = (1.0 - z) * (1.0 - z) * smoothstep(0.0, 0.025, z);
    float density = body * pockets;
    // Soot forms as the flame cools. Keep the roots open, especially when looking straight down.
    if (v_shape.y > 0.0) return dilution * density * (0.52 + 0.21 * v_shape.z) * smoothstep(0.1, 0.85, rise);
    // Smoke screens spread over the ground before breaking up into separate rising billows.
    float blanket = (1.0 - smoothstep(0.04, 0.32, z)) * (1.0 - radius * radius);
    return dilution * v_shape.z * mix(density, 0.48 + 0.5 * billow, 0.64 * blanket);
}

float smokeAt(vec3 world, float top) {
    float h = world.z - v_origin.z, z = h / v_shape.x;
    vec2 shift = bend(h);
    float radius = length(world.xy - v_origin.xy - shift) / (v_origin.w * (1.0 + u_spread * z));
    return soot(world, shift, radius, z, h / top, false);
}

// Advect long tongues along the bent streamlines, wrinkling them with smaller, faster eddies.
// The temperature controls emitted radiance independently of how much fuel is in the ray.
vec2 flameAt(vec3 p, float radius, float rise) {
    if (rise >= 1.0 || radius >= 1.0 || v_shape.y == 0.0) return vec2(0.0);
    vec3 flow = p * vec3(2.8, 2.8, 2.7);
    flow.z -= u_offset.z * 2.0;
    // Eddies carried across the front pull neighbouring tongues in and out of the mean flow.
    flow.xy += u_wind * rise;
    vec2 curl = vec2(noise(flow), noise(flow.yzx + 37.0)) - 0.5;
    vec3 tongue = p * vec3(7.4, 7.4, 2.8);
    tongue.xy += curl * (1.1 + 3.3 * rise) + u_wind * (curl.x + curl.y) * rise * 2.5;
    tongue.z -= u_offset.z * 4.0;
    float fuel = noise(tongue);
    float fold = noise(tongue.yzx * 2.0 + fuel * 1.8);
    float tip = noise(flow.zxy * 8.0 + fold * 2.0);
    float bed = noise(vec3(p.xy * 3.6, 7.0));
    float field = fuel * 0.61 + fold * 0.24 + tip * 0.15 + (bed - 0.5) * 0.35;
    float front = field - (0.40 + 0.38 * rise + 0.21 * radius * radius);
    float flame = smoothstep(-0.025, 0.07, front) * (1.0 - smoothstep(0.7, 1.0, radius))
          * (1.0 - smoothstep(0.72, 1.0, rise));
    float heat = clamp(0.16 + front * 3.25 + 0.36 * (tip - 0.5) + 0.09 * bed, 0.0, 1.0);
    return vec2(flame * 2.6, heat);
}

vec3 emission(float t) {
    // Linear HDR, from deep red edges through orange to a pale yellow core.
    float t2 = t * t;
    return vec3(0.35 + 5.2 * t2, 0.01 + 2.15 * t2 * t, 0.001 + 0.45 * t2 * t2 * t2);
}

// Clip the ray against a half-space of the widening, wind-sheared coverage frustum.
bool clipPlane(vec3 normal, float limit, vec3 origin, vec3 direction, inout vec2 interval) {
    float slope = dot(normal, direction), remaining = limit - dot(normal, origin);
    if (abs(slope) < 0.0000001) return remaining >= 0.0;
    float t = remaining / slope;
    if (slope > 0.0) interval.y = min(interval.y, t);
    else interval.x = max(interval.x, t);
    return interval.y > interval.x;
}

void main() {
#ifdef VK_BOARD
    vec4 nearPoint = u_pixelToWorld * vec4(gl_FragCoord.xy, 1.0, 1.0);
    float depth = subpassLoad(u_depth).r;
    vec4 endPoint = u_pixelToWorld * vec4(gl_FragCoord.xy, depth, 1.0);
#else
    vec2 uv = gl_FragCoord.xy / u_size;
    vec4 nearPoint = u_inverseProjView * vec4(uv * 2.0 - 1.0, -1.0, 1.0);
    float depth = texture(u_depth, uv).r;
    vec4 endPoint = u_inverseProjView * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
#endif
    vec3 nearWorld = nearPoint.xyz / nearPoint.w;
    vec3 worldRay = endPoint.xyz / endPoint.w - nearWorld;
    float distance = length(worldRay);
    if (distance < 0.0001) discard;
    vec3 direction = localVector(worldRay / distance);
    vec3 origin = localVector(nearWorld - v_origin.xyz);
    vec2 interval = vec2(0.0, distance);
    vec2 margin = abs(u_wind - u_drift) * v_shape.x / v_origin.w * 0.25;
    if (!clipPlane(vec3(0.0, 0.0, -1.0), 0.0, origin, direction, interval)
          || !clipPlane(vec3(0.0, 0.0, 1.0), 1.0, origin, direction, interval)
          || !clipPlane(vec3(1.0, 0.0, -u_spread), 1.0 + margin.x, origin, direction, interval)
          || !clipPlane(vec3(-1.0, 0.0, -u_spread), 1.0 + margin.x, origin, direction, interval)
          || !clipPlane(vec3(0.0, 1.0, -u_spread), 1.0 + margin.y, origin, direction, interval)
          || !clipPlane(vec3(0.0, -1.0, -u_spread), 1.0 + margin.y, origin, direction, interval)) discard;
    float nearT = interval.x, farT = interval.y;
    // Anchor the sample planes on the source. Stretching a fixed number of steps from the proxy
    // edge to the floor imprints horizontal stripes on the flames, especially at grazing angles.
    vec3 ray = worldRay / distance;
    float top = flameHeight();
    float pace = max(1.0, length(ray.xy - u_wind * ray.z));
    float spacing = v_origin.w * (v_shape.y > 0.0 ? 0.04 / pace : 0.09);
    spacing *= clamp(220.0 / v_pixels, 1.0, 2.4);
    float budget = v_lod < 0.5 ? 80.0 : v_lod < 1.5 ? 18.0 : 9.0;
    spacing = max(spacing, (farT - nearT) / (budget - 1.0));
    float center = dot(v_origin.xyz - nearWorld, ray);
    float next = nearT + spacing * (1.0 - fract((nearT - center) / spacing));
    float start = nearT;
    vec3 lightStep = u_sun * v_origin.w;
    float transmission = 1.0;
    vec3 radiance = vec3(0.0);
    vec3 smokeTint = toLinear(palette(v_shape.w)) * u_light;
    for (int i = 0; i < 80; i++) {
        if (start >= farT || transmission < 0.025) break;
        float end = min(next, farT);
        float stepSize = end - start;
        vec3 p = nearWorld + ray * ((start + end) * 0.5);
        start = end;
        next += spacing;
        float h = p.z - v_origin.z, z = h / v_shape.x, rise = h / top;
        vec2 shift = bend(h);
        float radius = length(p.xy - v_origin.xy - shift) / v_origin.w;
        float smoke = soot(p, shift, radius / (1.0 + u_spread * z), z, rise, true);
        vec2 flame = flameAt(vec3(p.xy - shift, p.z) / v_origin.w, radius, rise);
        float density = smoke + flame.x;
        float absorption = 1.0 - exp(-density * stepSize / v_origin.w * 5.5);
        if (absorption < 0.0001) continue;
        float shade = smoke * 2.5;
        if (v_lod < 1.5 && smoke > 0.001) {
            shade = 3.4 * smokeAt(p + lightStep * 0.09, top);
            if (v_lod < 0.5) shade += 4.0 * smokeAt(p + lightStep * 0.32, top);
        }
        float sunlight = exp(-shade);
        vec3 scatter = smokeTint * (vec3(0.02, 0.022, 0.026) + vec3(0.34, 0.335, 0.33) * sunlight);
        if (v_shape.y > 0.0) {
            float glow = (1.0 - smoothstep(0.1, 1.08, rise)) * (1.0 - smoothstep(0.4, 1.2, radius));
            scatter = scatter * (0.18 + 0.82 * sunlight * sunlight) + vec3(0.32, 0.041, 0.003) * glow;
        }
        vec3 source = mix(scatter, emission(flame.y), flame.x / density);
        radiance += transmission * absorption * source;
        transmission *= 1.0 - absorption;
    }
    // Warm the visible ground and scenery within the fire. This is light, not extra opacity.
    if (v_shape.y > 0.0 && depth > 0.0 && depth < 1.0) {
        vec3 surface = endPoint.xyz / endPoint.w;
        float h = surface.z - v_origin.z;
        float r = length(surface.xy - v_origin.xy - bend(h)) / v_origin.w;
        float falloff = (1.0 - smoothstep(0.35, 1.0, r)) * (1.0 - smoothstep(0.15, 0.93, abs(h) / top));
        float flicker = noise(surface * (3.6 / v_origin.w) - vec3(0.0, 0.0, u_offset.z * 3.0));
        radiance += transmission * falloff * (0.4 + flicker) * vec3(0.24, 0.045, 0.003);
    }
    fragColor = vec4(radiance, 1.0 - transmission);
#ifdef VK_BOARD
    // Same premultiplied blend on both attachments also works without independentBlend.
    opacity = vec4(fragColor.a);
#endif
}
