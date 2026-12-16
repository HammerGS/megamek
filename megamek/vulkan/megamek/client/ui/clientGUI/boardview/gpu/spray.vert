// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec4 launch;
layout(location=1) in vec3 a_normal;
layout(location=2) in vec4 a_color;
layout(location=3) in vec2 landing;
layout(location=0) out vec3 world;
layout(location=1) out vec2 v_diffuseUV;
layout(location=2) flat out vec4 v_color;
layout(location=3) flat out float palette;
layout(location=4) flat out float against;
layout(location=6) out vec3 lightPosition;

#define waterSprayFlag
#define u_fallTime u_levelClock
#define u_metre u_boardScale.z
#define u_levelHeight u_boardScale.y
#define u_gravity u_eye.x
vec3 u_cameraDirection;
vec3 u_cameraUp;

// SPRAY_MOTION

// One pulse for the whole fan. Recover a fixed birth time from the incident wave
// so individual droplets can follow ballistic arcs while its reflected crest recedes.
bool wallSpray(inout vec4 pos) {
    if (u_seaWind.z <= .21 || u_wavePixels <= 0.0) return false;
    vec4 clip = u_view * pos;
    vec2 pad = vec2(length(vec3(u_view[0].x, u_view[1].x, u_view[2].x)),
          length(vec3(u_view[0].y, u_view[1].y, u_view[2].y))) * (6.0 * max(u_metre, sprayUnits().z));
    if (u_wavePixels < 52.0 * abs(clip.w) || any(greaterThan(abs(clip.xy), vec2(clip.w) + pad))) return false;
    vec2 p = pos.xy / u_boardScale.x;
    float cycle = floor(coastTiming(p).x / COAST_PERIOD);
    vec2 seaward = a_normal.xy;
    float impact = coastImpact(seaward, coastPacket(p, cycle));
    if (impact < .07) return false;
    float seed = fract(a_color.r + a_normal.z + cycle * .618);
    // Invert the local phase at contact, then let gravity carry the droplets
    // independently of the changing wave speed. Only a main crest can throw a fan.
    float target = cycle * COAST_PERIOD + COAST_HIT;
    float birth = target / COAST_RATE;
    for (int i = 0; i < 3; i++) {
        birth += (target - coastTimingAt(p, birth).x) / COAST_RATE;
    }
    float t = u_fallTime - birth - .18 * seed;
    float spread = fract(a_color.g + cycle * .414 + a_normal.z) * 2.0 - 1.0;
    float droplet = step(.25, a_color.a);
    float scale = sqrt(impact);
    float rise = (.57 + 1.83 * a_color.b) * (1.0 - .58 * spread * spread)
          * (.62 + .38 * droplet) * scale;
    float speed = sqrt(2.0 * SPRAY_GRAVITY * rise);
    float age = t * SPRAY_GRAVITY / (2.0 * speed);
    if (age < 0.0 || age >= 1.0) return false;
    vec2 tangent = vec2(-seaward.y, seaward.x);
    vec2 rebound = seaward * (.45 + 1.32 * seed) + tangent * (spread * 2.65);
    vec3 units = sprayUnits();
    vec3 velocity = vec3(rebound * scale, speed);
    vec3 origin = pos.xyz + vec3((seaward * .19 + tangent * spread * .43) * u_metre, 0.0);
    vec3 centre = origin + units * (velocity - vec3(0, 0, .5 * SPRAY_GRAVITY * t)) * t;
    velocity.z -= SPRAY_GRAVITY * t;
    float size = mix(.32 + .34 * age, .051, droplet) * (.73 + .58 * seed) * u_metre * scale;
    // Keep the first torn sheets attached to the impact. Only their tips break
    // free, then fall back alongside the faster, finer droplets.
    vec3 sheet = (centre - origin) * (.48 * (1.0 - smoothstep(.46, .84, age)) * (1.0 - droplet));
    pos.xyz = sprayQuad(centre - sheet, sheet + velocity * units * (.018 * droplet), size);
    v_color = vec4(age, seed, smoothstep(.07, .37, impact) * (.87 + .13 * droplet), a_color.a);
    return true;
}

void main() {
    // The first two projection rows span the image plane under either projection.
    vec3 right = vec3(u_view[0].x, u_view[1].x, u_view[2].x);
    u_cameraUp = normalize(vec3(u_view[0].y, u_view[1].y, u_view[2].y));
    u_cameraDirection = normalize(cross(u_cameraUp, right));
    against = max(dot(u_cameraDirection, normalize(u_light[2].xyz)), 0.0);
    palette = launch.w;
    v_diffuseUV = vec2(gl_VertexIndex < 2 ? 1.0 : 0.0, (gl_VertexIndex & 1) == 0 ? 0.0 : 1.0);
    vec4 pos = vec4(launch.xyz, 1.0);
    if (launch.w < 0.0) {
        palette = -1.0 - launch.w;
        if (!wallSpray(pos)) {
            gl_Position = vec4(2, 2, 2, 1);
            return;
        }
    } else {
        waterSpray(pos);
    }
    world = pos.xyz;
    lightPosition = vec3(dot(u_light[0], pos), dot(u_light[1], pos), dot(u_light[2], pos));
    gl_Position = u_view * pos;
    gl_Position.y = -gl_Position.y;
}
