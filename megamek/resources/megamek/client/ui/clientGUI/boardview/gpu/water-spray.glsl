// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Added only to the waterfall spray vertex shader. GpuWaterfall supplies the speed used to encode the particle vertices.
#if defined(colorFlag) && defined(normalFlag) && defined(diffuseTextureFlag)
#define waterSprayFlag
uniform float u_fallTime;
uniform float u_metre;
uniform float u_levelHeight;
uniform float u_gravity;
uniform vec4 u_sprayPath[5];
uniform vec3 u_cameraDirection;
uniform vec3 u_cameraUp;
#endif

#ifdef waterSprayFlag
// WATER_DISCHARGE
const float SPRAY_GRAVITY = @STANDARD_GRAVITY@;
vec3 sprayUnits() { return vec3(u_metre, u_metre, u_levelHeight / @METRES_PER_LEVEL@); }
// Each vec4 holds two XY offsets. Only mist survives long enough for the wind to carry it.
vec2 sprayOffset(int tick) {
    vec4 pair = u_sprayPath[tick / 2];
    return (tick & 1) == 0 ? pair.xy : pair.zw;
}

// Project the trail onto the camera plane. Round puffs have no trail.
vec3 sprayQuad(vec3 p, vec3 trail, float size) {
    vec3 onScreen = trail - u_cameraDirection * dot(trail, u_cameraDirection);
    vec3 across = normalize(cross(u_cameraDirection, u_cameraUp));
    vec3 along = normalize(cross(across, u_cameraDirection));
    if (dot(onScreen, onScreen) > 1e-8) {
        along = normalize(onScreen);
        across = normalize(cross(u_cameraDirection, along));
    }
    float stretch = size + length(onScreen);
    vec2 corner = v_diffuseUV * 2.0 - 1.0;
    return p + across * (corner.x * size) + along * (corner.y * stretch);
}
#endif

void waterSpray(inout vec4 pos) {
    #ifdef waterSprayFlag
    #ifndef VK_BOARD
    // The signs select the corner, leaving both magnitudes for the sheet's full-precision coordinates.
    vec2 landing = abs(a_texCoord0) - 1.0;
    v_diffuseUV = step(vec2(0.0), a_texCoord0);
    #endif
    // Solve in metres and gravity-scaled seconds. The board can stretch its vertical axis.
    vec3 units = sprayUnits();
    float gravity = SPRAY_GRAVITY;
    float mist = step(0.75, a_color.a), droplet = step(0.25, a_color.a) - mist;
    float speed = a_color.b * @SPRAY_SPEED@;
    vec3 aim = normalize(a_normal);
    // Keep the schedule independent of the hit. Sample the packet once at launch, so a later
    // surge cannot redirect airborne droplets. Only real elapsed seconds drive the wind trail.
    float period = mix(2.0 * speed * aim.z / gravity + .09, 2.5 + 1.6 * a_color.r, mist);
    float cycle = u_fallTime / period + a_color.r;
    float t = fract(cycle) * period;
    float launch = floor(cycle);
    float birth = (launch - a_color.r) * period;
    float volume = waterDischarge(landing.x, landing.y - birth, a_color.g);
    vec2 jitter = fract(sin(vec2(launch * 12.9898 + a_color.r * 78.233,
          launch * 39.346 + a_color.g * 11.135)) * 43758.5453) - 0.5;
    vec3 flight = normalize(aim + vec3(jitter * 0.4, 0.0));
    speed *= .38 + .62 * volume;
    float life = mix(2.0 * speed * flight.z / gravity, period, mist);
    vec3 p = pos.xyz + vec3(jitter * .46 * u_metre, 0.0);
    p += units * flight * (speed * t) * (1.0 - mist);
    p.z -= 0.5 * units.z * gravity * t * t * (1.0 - mist);
    if (mist > 0.5) {
        float tick = min(t * 2.0 * sqrt(SPRAY_GRAVITY / max(.01, u_gravity)), 9.0);
        int first = min(int(tick), 8);
        vec2 carried = mix(sprayOffset(first), sprayOffset(first + 1), tick - float(first));
        p += units * vec3(flight.xy * (0.8 * t) + 2.0 * carried, speed * t);
    }
    float age = t / life;
    float alive = step(t, life) * smoothstep(.03, .55, volume);
    float seed = jitter.x + .5;
    float puff = mix(.72, 1.52, seed) * (.68 + 1.15 * age);
    float size = mix(mix(puff, mix(.036, .087, seed), droplet),
          mix(2.4, 4.5, seed) * (.6 + 1.1 * age), mist) * u_metre * alive * (.52 + .48 * volume);
    vec3 velocity = units * (flight * speed - vec3(0.0, 0.0, gravity * t));
    pos.xyz = sprayQuad(p, velocity * (.022 * droplet * alive), size);
    v_color = vec4(age, seed, alive * (.48 + .52 * volume), a_color.a);
    #endif
}
