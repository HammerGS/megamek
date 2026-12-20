// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A distant procedural skybox shared by every transparent SPACE cell and the exterior of its board.
// A single slowly rotated sampling direction keeps every layer coherent; no fractal flicker or rapid swirling.
const float SPACE_DRIFT_SPEED = .004;
const float SPACE_DENSITY = 1.7;

// A sine hash changes entire constellations with GPU trig precision and multiply-add contraction.
// Integer lattice keys give every renderer the same stellar positions and the same nebula.
uint starHash(uint seed) {
    uint state = seed * 747796405u + 2891336453u;
    uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
    return (word >> 22u) ^ word;
}

vec4 dustHash(uvec4 key) {
    key ^= key >> 16u;
    key *= 0x7feb352du;
    key ^= key >> 15u;
    key *= 0x846ca68bu;
    return vec4(key >> 8u) * (1.0 / 16777216.0);
}

const uint STEP_X = 0x8da6b343u, STEP_Y = 0xd8163841u, STEP_Z = 0xcb1ab31fu;
uvec4 dustCorners(ivec2 cell) {
    uint key = uint(cell.x) * STEP_X + uint(cell.y) * STEP_Y;
    return key + uvec4(0u, STEP_X, STEP_Y, STEP_X + STEP_Y);
}

float spaceNoise(vec2 p) {
    vec2 t = fract(p);
    t = t * t * (3.0 - 2.0 * t);
    vec4 v = dustHash(dustCorners(ivec2(floor(p))));
    return mix(mix(v.x, v.y, t.x), mix(v.z, v.w, t.x), t.y);
}

float spaceVolumeNoise(vec3 p) {
    ivec3 cell = ivec3(floor(p));
    vec3 t = fract(p);
    t = t * t * (3.0 - 2.0 * t);
    uvec4 key = dustCorners(cell.xy) + uint(cell.z) * STEP_Z;
    vec4 v = mix(dustHash(key), dustHash(key + STEP_Z), t.z);
    return mix(mix(v.x, v.y, t.x), mix(v.z, v.w, t.x), t.y);
}

vec3 spaceDust(vec3 direction) {
    // A bounded multifractal on the sphere supplies depth and filament detail without a per-pixel ray march.
    // All layers use the same drifting direction; the volume never evolves independently or flickers.
    vec3 p = direction * 4.3 + vec3(21.7, 37.2, 11.5);
    vec3 warp = vec3(spaceVolumeNoise(p), spaceVolumeNoise(p + 17.1), spaceVolumeNoise(p - 13.4));
    p += (warp - .5) * 1.6;
    float cloud = 0.0, weight = .43, detail = 0.0, detailWeight = .25;
    for (int octave = 0; octave < 6; octave++) {
        float layer = spaceVolumeNoise(p);
        cloud += layer * weight;
        float ridge = 1.0 - abs(layer * 2.0 - 1.0);
        detail += ridge * ridge * ridge * detailWeight;
        p = p * 2.13 + vec3(11.3, 7.1, 19.7);
        weight *= .58;
        detailWeight *= .75;
    }
    float latitude = dot(direction, normalize(vec3(.3, .7, .24))) / .43;
    float band = exp(-latitude * latitude);
    // Density expands the emitting dust and reveals finer filaments, instead of only scaling brightness.
    float emission = smoothstep(.31 - SPACE_DENSITY * .09, .81 - SPACE_DENSITY * .09, cloud);
    float wisps = smoothstep(.21 - SPACE_DENSITY * .05, .67 - SPACE_DENSITY * .05, detail);
    // Dark foreground lanes carve the glowing dust. A dim cool layer remains outside the warmer central band.
    float lanes = smoothstep(.25, .67, warp.z * .65 + warp.x * .35);
    vec3 cool = vec3(.055, .073, .11) * emission * (.3 + .7 * wisps);
    vec3 warm = vec3(.22, .145, .082) * emission * (.45 + .55 * wisps);
    vec3 color = mix(cool, warm, .25 + band * .65) * (.38 + .62 * band);
    color *= (.22 + .78 * lanes) * (.6 + .8 * wisps);
    color += vec3(.008, .009, .014) * (.4 + cloud);
    // Lift faint dust without letting its brightest filaments compete with units or labels.
    return sqrt(color) * .5 * min(SPACE_DENSITY, 1.0);
}

// A star's light, in proportion: its profile's integral over the plane, over pi.
float spaceStarArea(float radius, float soft) {
    return radius * radius + radius * soft + .3 * soft * soft;
}

vec3 spaceStars(vec2 sky, mat2 toPixels, float scale, float density, float strength) {
    vec2 p = sky * vec2(scale * 2.0, scale), cell = floor(p);
    cell.x = mod(cell.x, scale * 2.0);
    uint key = uint(cell.x) + 1024u * uint(cell.y);
    uint random = starHash(key);
    float seed = float(random & 4095u) / 4096.0;
    if (seed < 1.0 - density) return vec3(0);
    float brightness = float((random >> 12u) & 1023u) / 1023.0;
    float temperature = float(random >> 22u) / 1023.0;
    uint point = starHash(key ^ 0xb5297a4du);
    vec2 at = .12 + (.76 / 65535.0) * vec2(point & 65535u, point >> 16u);
    vec2 pixel = toPixels * (fract(p) - at) / scale;
    // Sizes in window pixels. Below 100% render resolution the soft edge widens with the composite's pixels so that no
    // star falls between samples, dimmed by the area it gains so that each keeps its light.
    float distance = length(pixel);
    float radius = mix(.3, .85, pow(brightness, 4.0)), soft = .7 * u_windowPixels;
    float star = (1.0 - smoothstep(radius, radius + soft, distance))
          * (spaceStarArea(radius, .7) / spaceStarArea(radius, soft));
    star += step(.985, brightness) * .12 * exp(-distance * distance * .35);
    vec3 tint = mix(vec3(.58, .73, 1.0), vec3(1.0, .87, .68), temperature);
    return tint * star * mix(.12, 1.6, pow(brightness, 3.0)) * strength;
}

vec3 spaceGalaxy(vec3 direction, vec3 center, float size, float flattening, vec3 tint) {
    center = normalize(center);
    float forward = dot(direction, center);
    if (forward < .8) return vec3(0);
    vec3 right = normalize(cross(center, vec3(0, 0, 1)));
    vec3 up = cross(right, center);
    vec2 p = vec2(dot(direction, right), dot(direction, up)) / (size * (.75 + .25 * SPACE_DENSITY));
    float c = cos(center.x * 17.0), s = sin(center.x * 17.0);
    p = vec2(p.x * c - p.y * s, p.x * s + p.y * c) * vec2(1, flattening);
    float r = length(p);
    if (r > 3.0) return vec3(0);
    float arms = pow(.5 + .5 * cos((r > 0.0 ? atan(p.y, p.x) : 0.0) * 2.0 - r * 7.0), 3.0);
    float dust = spaceNoise(p * 14.0) * .65 + .35;
    return (tint * exp(-r * 2.8) * mix(.2, 1.0, arms) * dust
          + mix(tint, vec3(.65, .8, 1.0), .5) * exp(-r * 12.0)) * min(SPACE_DENSITY, 1.0);
}

vec3 spaceTurn(vec3 direction, float seconds) {
    float rotation = seconds * SPACE_DRIFT_SPEED;
    float c = cos(rotation), s = sin(rotation);
    return vec3(mat2(c, s, -s, c) * direction.xy, direction.z);
}

vec3 spaceSky(vec3 direction, bool visible) {
    if (SPACE_DENSITY <= 0.0) return vec3(0);
    // A fixed rotation keeps the normal board cameras away from the star map's poles.
    vec3 d = vec3(dot(direction, vec3(.8, .6, 0)),
          dot(direction, vec3(-.3, .4, .8660254)), dot(direction, vec3(.5196152, -.6928203, .5)));
    vec2 sky = vec2((dot(d.xy, d.xy) > 0.0 ? atan(d.y, d.x) : 0.0) / (2.0 * PI) + .5, asin(clamp(d.z, -1.0, 1.0)) / PI + .5);
    // Invert the angular footprint once for all stellar layers. Correct the longitude seam
    // before testing opaque coverage so every lane in a quad contributes valid derivatives.
    vec2 dx = dFdx(sky), dy = dFdy(sky);
    dx.x = (dx.x - round(dx.x)) * 2.0;
    dy.x = (dy.x - round(dy.x)) * 2.0;
    if (!visible) return vec3(0);
    float det = dx.x * dy.y - dy.x * dx.y;
    mat2 toPixels = mat2(dy.y, -dx.y, -dy.x, dx.x) * (u_windowPixels / (abs(det) > 1e-14 ? det : 1e-14));
    vec3 color = spaceDust(direction);
    color += spaceGalaxy(direction, vec3(-.35, .4, -.85), .22, 2.8, vec3(.28, .35, .55));
    color += spaceGalaxy(direction, vec3(.55, -.45, -.7), .14, 1.3, vec3(.3, .22, .12));
    color += spaceGalaxy(direction, vec3(.5, .75, .35), .16, 3.8, vec3(.35, .22, .13));
    color += spaceGalaxy(direction, vec3(-.75, -.55, .4), .12, 1.6, vec3(.2, .3, .55));
    // Numerous distant, dim stars establish scale; the sparse nearer layer supplies occasional bright pinpoints.
    return color + spaceStars(sky, toPixels, 270.0, .26 * SPACE_DENSITY, .3)
          + spaceStars(sky + 13.7, toPixels, 113.0, .15 * SPACE_DENSITY, .75)
          + spaceStars(sky + 29.4, toPixels, 37.0, .10 * SPACE_DENSITY, 1.0);
}

vec3 spaceLight(vec3 direction) {
    float distance = length(direction - u_spaceLight.xyz);
    float aa = max(fwidth(distance), .0003);
    float disk = 1.0 - smoothstep(.004, .004 + aa, distance);
    float halo = .2 * exp(-distance * 90.0);
    return u_spaceLightColor * u_spaceLight.w * (disk * 3.0 + halo);
}
