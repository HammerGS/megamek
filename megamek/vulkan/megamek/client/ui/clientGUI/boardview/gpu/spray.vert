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

// Each sample along the fitted waterline breaks as the same crest reaches it.
bool wallSpray(inout vec4 pos) {
    if (u_seaWind.z <= .21 || u_wavePixels <= 0.0) return false;
    vec4 clip = u_view * pos;
    vec2 pad = vec2(length(vec3(u_view[0].x, u_view[1].x, u_view[2].x)),
          length(vec3(u_view[0].y, u_view[1].y, u_view[2].y))) * (6.0 * max(u_metre, sprayUnits().z));
    if (u_wavePixels < 52.0 * abs(clip.w) || any(greaterThan(abs(clip.xy), vec2(clip.w) + pad))) return false;
    vec2 p = pos.xy / u_boardScale.x;
    float phase = coastTiming(p).x - COAST_HIT;
    float beat = floor(phase / COAST_STEP);
    vec2 seaward = a_normal.xy;
    float impact = coastImpact(seaward, coastPower(p, beat));
    if (impact < .055) return false;
    vec3 random = fract(a_color.rgb + a_normal.z * vec3(1.0, 3.21, 7.54) + beat * vec3(.618, .414, .273));
    float seed = random.r;
    // Invert the local phase at contact, then let gravity carry the droplets
    // independently of the changing wave speed.
    float target = beat * COAST_STEP + COAST_HIT;
    float birth = target / COAST_RATE;
    for (int i = 0; i < 3; i++) {
        birth += (target - coastTimingAt(p, birth).x) / COAST_RATE;
    }
    float t = u_fallTime - birth - .14 * seed;
    float spread = random.g * 2.0 - 1.0;
    float droplet = step(.25, a_color.a);
    float scale = sqrt(impact);
    float rise = (.92 + 1.61 * random.b + .82 * droplet) * (1.0 - .38 * spread * spread) * impact;
    float speed = sqrt(2.0 * SPRAY_GRAVITY * rise);
    float age = t * SPRAY_GRAVITY / (2.0 * speed);
    if (age < 0.0 || age >= 1.0) return false;
    vec2 tangent = vec2(-seaward.y, seaward.x);
    // The face redirects the normal momentum upward but retains the along-wall
    // component. An oblique breaker leaves a low, swept trail of spindrift.
    float sweep = dot(tangent, u_seaWind.xy) * u_seaWind.z;
    vec2 rebound = seaward * (.53 + 1.47 * seed) + tangent * (spread * 1.56 + 3.55 * sweep);
    vec3 units = sprayUnits();
    vec3 velocity = vec3(rebound * scale, speed);
    vec3 origin = pos.xyz + vec3((seaward * .19 + tangent * spread * .43) * u_metre, 0.0);
    vec3 centre = origin + units * (velocity - vec3(0, 0, .5 * SPRAY_GRAVITY * t)) * t;
    velocity.z -= SPRAY_GRAVITY * t;
    float size = mix(.62 + .65 * age, .062, droplet) * (.84 + .42 * seed) * u_metre * sqrt(scale);
    if (landing.x > 0.0) {
        // Overlap neighbouring roots along the actual wall. The narrow lip rises
        // away from the rock and shears downwind while its foot stays attached.
        float up = v_diffuseUV.y;
        float width = landing.x * (1.47 - .67 * up) * u_metre;
        vec3 foot = pos.xyz + vec3(seaward * (.16 * u_metre), -.18 * units.z);
        vec3 tip = centre + vec3(0, 0, .61 * scale * units.z);
        pos.xyz = mix(foot, tip, up) + vec3(tangent, 0.0) * width * (v_diffuseUV.x * 2.0 - 1.0);
    } else {
        vec3 sheet = (centre - origin) * (.38 * (1.0 - smoothstep(.36, .74, age)) * (1.0 - droplet));
        pos.xyz = sprayQuad(centre - sheet, sheet + velocity * units * (.018 * droplet), size);
    }
    v_color = vec4(age, seed, smoothstep(.055, .35, impact), a_color.a);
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
