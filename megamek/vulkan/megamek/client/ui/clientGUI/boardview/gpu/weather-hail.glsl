// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#ifdef WEATHER_VERTEX
const float FALL_SPEED = 10.0;
const float SEED_OFFSET = 2.0;
const float CONTACT_TIME = .34;

float fallRate(float mass) { return mix(.65, 1.19, mass); }
float windCarry(float mass) { return mix(.54, .22, mass); }
vec2 particleDrift(vec3 seed) { return vec2(0.0); }

void land(vec3 seed, float age, inout vec3 center, inout float speed, inout float fade) {
    // The same stone leaves the surface twice, losing most of its energy at each contact.
    float duration = mix(.15, .22, seed.x);
    float rebound = speed * mix(.29, .48, seed.y);
    float direction = 33.0 * seed.z;
    center.xy += vec2(cos(direction), sin(direction)) * rebound * age * .38;
    if (age > duration) {
        age -= duration;
        duration *= .43;
        rebound *= .43;
        fade *= 1.0 - smoothstep(0.0, duration, age);
    }
    float t = min(1.0, age / duration);
    center.z += rebound * duration * t * (1.0 - t);
    speed = rebound * (2.0 * t - 1.0);
}

vec2 iceSize(vec3 seed, float mass, float height, float projectedSpeed, float focus, inout float fade) {
    float spin = seed.x * 23.0 + u_clock * mix(6.0, 15.0, seed.z);
    float radius = mix(.039, .106, mass * mass) * u_level;
    float smear = .0034 * projectedSpeed / radius;
    // Conserve projected energy along the shutter path. A head-on stone flashes as it spins.
    float glint = 1.0 - smoothstep(.0, .43, abs(height - mix(.28, .76, seed.y)));
    fade *= mix(.55, 1.0, glint) * mix(.78, 1.0, mass);
    v_form = vec4(spin, seed.y, 0.0, smear);
    return vec2(radius, radius * (1.0 + smear)) * mix(1.32, 1.0, focus);
}
#else
vec4 particleAppearance(vec2 uv) {
    float spin = v_form.x, smear = v_form.w;
    // The sharp end of the shutter path carries the glint, with a softer, fainter wake behind.
    vec2 p = vec2(uv.x, uv.y * (1.0 + smear) - .47 * smear);
    float trail = length(p + vec2(0.0, 1.05 * smear));
    vec2 facet = vec2(cos(spin), sin(spin));
    p += .12 * facet * dot(facet, p);
    p += .043 * sin(p.yx * 7.0 + spin);
    float r2 = dot(p, p);
    float z = sqrt(max(0.0, 1.0 - r2));
    vec3 normal = vec3(p, z);
    float beam = dot(normal, v_sun.xyz);
    float rim = pow(1.0 - z, 2.0);
    float spec = pow(max(0.0, reflect(-v_sun.xyz, normal).z), 21.0);
    // Cloudy accreted core inside a clear shell. The far edge concentrates transmitted light.
    float core = 1.0 - smoothstep(.07, .65, r2 + .31 * dot(p, facet) + .13 * v_form.y);
    float caustic = smoothstep(.07, .85, -beam) * (1.0 - core);
    vec3 ice = mix(vec3(.53, .68, .79), vec3(1.26, 1.31, 1.34), core);
    ice += .42 * max(0.0, beam) + .52 * rim + .83 * caustic + 2.1 * spec;
    float blur = .45 / max(1.0, v_form.z);
    float mask = 1.0 - smoothstep(.78 - blur, .93 + blur, r2);
    float wake = (1.0 - smoothstep(.22, 1.02, trail)) * smear;
    float opacity = mask * (.51 + .39 * core + .22 * rim + .4 * spec) + .36 * wake;
    float resolved = smoothstep(.67, 2.6, v_form.z);
    float coverage = mix(.78 * particleDisc(uv) * inversesqrt(1.0 + smear), opacity, resolved);
    ice = mix(vec3(1.16, 1.23, 1.31), ice, mask);
    vec3 white = vec3(.94, .97, 1.0);
    return vec4(mix(white, mix(vec3(1.32, 1.37, 1.42), ice, resolved), v_sun.w), coverage);
}
#endif
