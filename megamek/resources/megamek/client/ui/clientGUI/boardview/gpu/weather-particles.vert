#version 330 core
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef VK_BOARD
layout(location=0) in vec3 a_position;
layout(push_constant) uniform Weather {
    mat4 u_projView;
    vec3 u_origin;
    float u_clock;
    vec3 u_extent;
    float u_level;
    vec2 u_wind;
    float u_pixelHeight;
    float u_travelX;
    vec3 u_particleLight;
    float u_travelY;
};
#define u_travel vec2(u_travelX, u_travelY)
layout(location=0) out vec2 v_uv;
layout(location=1) out float v_fade;
layout(location=2) flat out vec3 v_light;
#else
in vec3 a_position;
in vec2 a_texCoord0;
uniform mat4 u_projView;
uniform vec3 u_origin;
uniform vec3 u_extent;
uniform vec2 u_wind;
uniform vec2 u_travel;
uniform float u_pixelHeight;
uniform float u_clock;
uniform float u_level;
out vec2 v_uv;
out float v_fade;
#endif

#define WEATHER_VERTEX
// WEATHER_CONDITION

// Two oblique shear waves travel downwind faster than the particles. Evaluate them on the wrapped
// world position, never the viewport or the current bearing. A wind turn cannot relocate the drops.
// The derivative along the trajectory gives the streak its true tangent (at most 10% local shear).
vec2 localWind(inout vec2 point) {
    if (all(equal(u_travel, vec2(0.0))) && all(equal(u_wind, vec2(0.0)))) return u_wind;
    const mat2 axes = mat2(.8, -.6, .6, .8);
    const vec2 rate = vec2(.48, .73);
    vec2 origin = axes * (point / u_level - u_travel);
    vec2 phase = rate * (origin - axes * u_travel);
    vec2 displacement = .10 * (sin(phase) - sin(rate * origin)) / rate;
    point += (displacement.yx * axes) * u_level;
    vec2 shear = .10 * cos(phase) * (axes * u_wind);
    return u_wind - shear.yx * axes;
}

void main() {
#ifdef VK_BOARD
    // Four strip corners in the order 1, 2, 0, 3 keep the same diagonal as the indexed mesh.
    vec2 a_texCoord0 = vec2(gl_VertexIndex < 2 ? 1.0 : -1.0, (gl_VertexIndex & 1) == 0 ? -1.0 : 1.0);
    v_light = u_particleLight;
#endif
    float speed = FALL_SPEED * u_level;
    vec3 seed = fract(a_position + vec3(0.173, 0.371, 0.619) * SEED_OFFSET);
#ifdef RAIN_DROPS
    float drop = fract(dot(seed.xy, vec2(23.71, 51.13)));
    speed *= mix(.82, 1.12, drop);
#endif
    float fall = seed.z - u_clock * speed / u_extent.z;
    float height = fract(fall);
#ifdef RAIN_DROPS
    // Recycle at zero opacity. Without wind the next drop would otherwise repeat the same path.
    seed.xy = fract(seed.xy + floor(fall) * fract(seed.yx * vec2(13.53, 31.27)));
#endif
    // Wrap on world periods, never the exact viewport width. Otherwise resizing by one pixel
    // moves a drop one pixel for every crossing since the storm started. Stagger the scale
    // changes per particle and hide the change of period at both ends of each band.
    vec2 phase = fract(a_position.xy * 17.0 + a_position.z * vec2(13.27, 7.31));
    vec2 band = 3.0 * log2(u_extent.xy) - phase;
    vec2 period = exp2((ceil(band) + phase) / 3.0);
    vec2 weight = smoothstep(vec2(0.0), vec2(.08), .5 - abs(fract(band) - .5));
    // The wider periods and soft band edges retain about 68% of the original coverage.
    float fade = 1.38 * weight.x * weight.y;
    vec2 point = seed.xy * period + mod(u_travel * u_level, period) + particleDrift(seed);
    vec2 middle = u_origin.xy + .5 * u_extent.xy;
    vec3 center;
    center.xy = point + period * floor((middle - point) / period + .5);
    vec2 wind = localWind(center.xy);
    center.z = u_origin.z + height * u_extent.z;
    // Preserve the scene boundary even when the frustum spans more than the board.
    vec2 edge = abs(center.xy - middle) / u_extent.xy;
    fade *= 1.0 - smoothstep(.495, .5, max(edge.x, edge.y));
    fade *= smoothstep(0.0, 0.12, height) * (1.0 - smoothstep(0.85, 1.0, height));
    // The lengths of the first two projection rows convert camera-plane distances to clip space.
    vec3 rowX = vec3(u_projView[0].x, u_projView[1].x, u_projView[2].x);
    vec3 rowY = vec3(u_projView[0].y, u_projView[1].y, u_projView[2].y);
    vec2 scale = vec2(length(rowX), length(rowY));
    gl_Position = u_projView * vec4(center, 1.0);
#ifdef RAIN_DROPS
    vec3 velocity = vec3(wind * u_level, -speed);
    // Differentiate clip.xy / clip.w along the path. Depth motion also moves a perspective
    // drop towards the vanishing point, while orthographic velocity has zero W.
    vec4 motion = u_projView * vec4(velocity, 0.0);
    vec2 projected = (motion.xy - gl_Position.xy * (motion.w / max(gl_Position.w, .0001))) / scale;
    float projectedLength = length(projected);
    vec2 axis = projectedLength > .001 ? projected / projectedLength : vec2(0.0, -1.0);
    vec2 size = particleSize(min(projectedLength, length(velocity)));
    rainGlint(drop, seed.x, height, projectedLength, size, fade);
#else
    // Snow and hail use circular footprints. Rotating the quad would resample a paused particle on a wind turn.
    const vec2 axis = vec2(0.0, -1.0);
    vec2 size = particleSize(0.0);
#endif
    // A fixed pool fills a shrinking view as we zoom in. Bound its projected area using the geometric
    // mean of the two half-spans at the particle's depth, so aspect and resolution do not bias coverage.
    float span = max(gl_Position.w, 0.0) * inversesqrt(scale.x * scale.y);
    size *= min(1.0, .105 * span / u_level);
    // Broaden subpixel drops over a pixel footprint and conserve integrated opacity. Tiny drops
    // otherwise flash at full brightness when their centres cross a pixel sample.
    float pixel = max(gl_Position.w, 0.0) * u_pixelHeight / scale.y;
    vec2 filtered = max(size, vec2(.9 * pixel));
    fade *= (size.x * size.y) / max(filtered.x * filtered.y, 1e-8);
    vec2 offset = filtered * a_texCoord0;
    gl_Position.xy += (vec2(-axis.y, axis.x) * offset.x + axis * offset.y) * scale;
    v_uv = a_texCoord0;
    v_fade = fade;
#ifdef VK_BOARD
    gl_Position.y = -gl_Position.y;
#endif
}
