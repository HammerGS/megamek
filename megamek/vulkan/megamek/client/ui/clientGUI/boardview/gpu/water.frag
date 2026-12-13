// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 world;
layout(location=1) in vec3 direction;
layout(location=2) in vec2 texCoord;
layout(location=3) in vec4 tint;
layout(location=4) flat in vec4 surface;
layout(location=5) flat in uint objectID;
layout(location=6) in vec3 lightPosition;
layout(location=0) out vec4 outColor;
layout(location=1) out uint outID;

layout(set=0,binding=6) uniform sampler2DArray u_field;
layout(set=0,binding=7) uniform sampler2DArray u_detail;
layout(set=1,binding=0) uniform sampler2D u_scene;
layout(set=1,binding=1) uniform sampler2D u_depth;
#define specularAntialiasingFlag
MODEL_LIGHTING

// Project the refracted ray to the bed. Bound the screen-space search at grazing angles.
// A bridge or bank in front of the local water plane must never be drawn into the pool.
vec2 refractedPixel(vec3 ray, float levels, vec2 planeSlope) {
    vec2 here = gl_FragCoord.xy;
    vec2 size = vec2(textureSize(u_depth, 0));
    float travel = min(levels, 1.0) * WATER_LEVEL / max(.35, -ray.z);
    vec4 clip = u_view * vec4(world + ray * travel, 1.0);
    if (clip.w <= 0.0) return here;
    vec2 offset = (.5 + vec2(.5, -.5) * clip.xy / clip.w) * size - gl_FragCoord.xy;
    vec2 sampleAt = gl_FragCoord.xy + offset * inversesqrt(1.0 + dot(offset, offset) / (WATER_RADIUS * WATER_RADIUS));
    if (any(lessThan(sampleAt, vec2(0.0))) || any(greaterThanEqual(sampleAt, size))) return here;
    // A bilinear color sample can see four different objects. Reject the whole footprint if any
    // contributor is sky or could be above the water plane. Include the plane slope across one texel.
    vec4 z = textureGather(u_depth, sampleAt / size);
    float plane = gl_FragCoord.z + min(0.0, dot(planeSlope, sampleAt - here)) - abs(planeSlope.x) - abs(planeSlope.y);
    return all(lessThan(z, vec4(plane))) && all(greaterThan(z, vec4(0.0))) ? sampleAt : here;
}

// Decode the RGBA8 snapshot before applying absorption. Bound saturated channels at the white code's
// lower edge so the inverse shoulder cannot amplify quantization into bright streaks under the surface.
vec3 incident(vec2 pixel) {
    vec3 display = textureLod(u_scene, pixel / vec2(textureSize(u_scene, 0)), 0.0).rgb;
    return inverseShoulder(toLinear(min(display, vec3(254.51 / 255.0)))) / u_illumination[1].w;
}

void main() {
    bool fall = surface.x == 1.0;
    bool cut = surface.x == 2.0;
    vec3 V = towardEye(world);
    vec3 L = normalize(-u_light[2].xyz);
    vec3 N = normalize(direction);
    vec2 p = world.xy / WATER_WIDTH;
    // Capture gradients together before rejecting coverage or choosing the surface program.
    vec3 wxWorld = dFdx(world), wyWorld = dFdy(world);
    vec3 face = visibleFace(wxWorld, wyWorld, V);
    float variance = normalVariance(dFdx(N), dFdy(N));
    vec2 planeSlope = vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z));
    vec2 dx = dFdx(p), dy = dFdy(p);
    float height = tint.z * (120.0 * WATER_LEVEL / WATER_WIDTH);
    float drop = fall ? clamp(tint.x, 0.0, 1.0) : 0.0;
    vec2 sheet = vec2(texCoord.x, drop * height);
    vec2 sheetDx = dFdx(sheet), sheetDy = dFdy(sheet);

    // Evaluate the current's derivatives before choosing the sheet or pool. The masks keep
    // sheets and board sections out of the turbulence and bank lookups.
    bool pool = !fall && !cut;
    vec2 uv = (world.xy * surface.y - surface.zw) / vec2(textureSize(u_field, 0).xy);
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    float shore = (field.r * 2.0 - 1.0) * .4;
    float depth = field.g * 4.0;
    vec2 current = waterSurfaceCurrent(field);
    float flowing = waterFlowShare(current);
    float running = pool ? flowing * smoothstep(0.0, .04, depth) : 0.0;
    float descent = running * smoothstep(.025, .28, length(N.xy));
    float agitation = pool ? tint.z : 0.0;
    float detail = rainRippleDetail(dx, dy);
    vec4 broad = textureLod(u_surfaceNoise, rainNoiseAt(p * .008 + .29), 0.0);
    LiquidFlow flow = liquidFlow(u_levelClock, 2.4, broad.g);
    vec2 wx = CROSSING * dx, wy = CROSSING * dy;
    vec2 drift = vec2(sin(u_levelClock * .47), cos(u_levelClock * .31)) * .025;
    vec2 a = CROSSING * liquidFlowUv(p, current, flow, 0, vec2(0.0), 0.0) * 3.8 + drift;
    vec2 b = CROSSING * liquidFlowUv(p, current, flow, 1, vec2(0.0), 0.0) * 3.8 + drift;
    vec4 small = mix(riverSample(a, wx * 3.8, wy * 3.8), riverSample(b, wx * 3.8, wy * 3.8), flow.weight.y);
    small *= mix(1.0, liquidFlowVariance(flow), flowing);
    small.rg = small.rg * CROSSING;
    vec2 fieldPerHex = vec2(WATER_WIDTH * surface.y) / vec2(textureSize(u_field, 0).xy);
    RiverDetail river = riverDetail(p, current, flow, flowing, running, descent, shore, fwidth(shore),
          agitation, broad, small, uv, fieldPerHex);

    if (cut && !gl_FrontFacing) discard;
    waterCoast = fall ? 0.0 : 1.0 - flowing;
    vec4 palette = waterPalette(tint.w);
    vec3 sunlight = sunlightAt(world);
    vec3 sun = directLight(sunlight, dot(face, L));
    vec3 sky = u_illumination[1].rgb;
    vec3 light = sky + sun * max(L.z, 0.0);
    vec3 color;
    if (cut) {
        // A board-edge section shows the column below its surface, without surface glints.
        vec3 kept = waterTransmission(palette, tint.y);
        float alpha = 1.0 - (1.0 - WATER_MAX_OPACITY) * max(max(kept.r, kept.g), kept.b);
        color = mix(incident(gl_FragCoord.xy), waterScatter(palette) * light * kept, alpha);
    } else {
        if (dot(N, face) < 0.0) N = -N;
        float edge = 1.0;
        float foam;
        float rough;
        float froth = 1.0;
        float aerated = 0.0;
        if (fall) {
            // Crest speed 1.5 m/s. Flight time stretches the ribbons towards the foot of the fall.
            float fallen = sheet.y;
            float speed = sqrt(2.25 + 2.0 * WATER_GRAVITY * fallen);
            sheet.y = 2.0 * sheet.y / (speed + 1.5) - u_levelClock;
            sheetDx.y /= speed;
            sheetDy.y /= speed;
            // Sample broad streams in world space. The sheet's repeating UVs carry only the fine strands,
            // which filter away as the camera pulls back. Both move with the water's time of flight.
            // Project along both horizontal axes so scrolling the clock never pulls a stream sideways.
            vec3 uv = vec3(p * 1.48, sheet.y * .16);
            vec3 ux = vec3(dx * 1.48, sheetDx.y * .16), uy = vec3(dy * 1.48, sheetDy.y * .16);
            float weight = N.y * N.y / max(.01, dot(N.xy, N.xy));
            vec3 streams = mix(textureGrad(u_detail, vec3(uv.yz, 0.0), ux.yz, uy.yz).rgb,
                  textureGrad(u_detail, vec3(uv.xz, 0.0), ux.xz, uy.xz).rgb, weight);
            vec2 strands = vec2(1.0, .14);
            float narrow = textureGrad(u_detail, vec3(sheet * strands + streams.xy * .16, 0.0),
                  sheetDx * strands, sheetDy * strands).b;
            vec2 tumble = vec2(.47, 1.65);
            float billow = textureGrad(u_detail, vec3(sheet * tumble + streams.xy * .24, 0.0),
                  sheetDx * tumble, sheetDy * tumble).b;
            float bubbles = mix(mix(streams.b, narrow, .35), billow, smoothstep(.42, .98, drop));
            float air = max(.9 * pow(drop, 1.3), 1.0 - exp(-fallen * .14));
            float threshold = mix(.74, .17, air);
            edge = smoothstep(.05, .9, tint.y + (billow - .5) * .5);
            foam = max(smoothstep(.8, 1.0, drop) * .82, smoothstep(threshold, threshold + .39, bubbles));
            froth = mix(.51, 1.6, bubbles);
            rough = mix(.16, .45, air);
            depth = mix(depth, .18 + .15 * streams.b, smoothstep(.0, .08, drop));
        } else {
            edge = smoothstep(0.0, .02, shore);
            vec2 swell = riverSample(CROSSING * p * 1.65 + vec2(u_levelClock * .018, 0.0),
                  wx * 1.65, wy * 1.65).rg * CROSSING * (.22 * (1.0 - flowing));
            float channel = running * smoothstep(.0, .055, shore);
            vec2 large = swell + river.rapid.rg * (.61 * running);
            vec2 slope = swell + riverSlope(river, small.rg, running, descent, channel, agitation, detail, u_wind.z);
            if (u_wetness > 0.0) { slope += rainRippleField(p, detail).xy; }
            vec3 broadNormal = normalize(N - vec3(large, 0.0));
            float slopeRoughness = waterSlopeRoughness(N);
            N = normalize(mix(N, vec3(0.0, 0.0, 1.0), .62 * descent * river.milk) - vec3(slope * edge, 0.0));
            light += sun * (.8 * (max(dot(broadNormal, L), 0.0) - max(L.z, 0.0)));
            light *= clamp(1.0 - dot(large, normalize(L.xy + vec2(0.0, .001))) * 1.1, .6, 1.4);

            float churn = mix(.55, 1.0, detail);
            float wash = foamCoverage(depth, shore);
            float boil = 1.0 - smoothstep(.35, 2.4, tint.x + small.b * .45);
            float landing = smoothstep(.27, .98, boil + small.b * .65) * boil;
            foam = max(max(river.rapids, river.drift), landing) * churn * wash;
            froth = mix(.78 + .34 * (small.b + .5), 1.25 + small.b, boil);
            aerated = max(agitation * mix(.10, .35, river.rapids) + channel * (.023 + .13 * river.milk),
                  boil * boil * .5) * churn * wash;
            vec2 footprint = (abs(dx) + abs(dy)) * 256.0;
            rough = clamp(.16 + .04 * u_wind.z + .06 * log2(1.0 + max(footprint.x, footprint.y)), .16, .45);
            rough = max(rough, max(.22 * running, slopeRoughness));
        }
        N = shadingNormal(N, face, V);
        rough = max(rough, antialiasedRoughness(.16, variance));
        const vec3 f0 = vec3(.02037);
        float fresnel = specularAlbedo(max(dot(N, V), 0.0), rough, f0).r;
        vec3 reflected = reflect(-V, N);
        vec3 ground = groundBounce(sunlight, L);
        vec3 reflection = environmentRadiance(reflected, rough, ground, sky);
        if (u_cloudEnabled > .5 && reflected.z > .02) {
            float coverage = reflectedClouds(world, reflected, rough, wxWorld, wyWorld);
            // Isotropic scattering from sky, ground and the unoccluded source. Match the analytic
            // environment's upper-hemisphere fraction without shading the cloud by its own shadow.
            vec3 source = u_illumination[0].rgb;
            vec3 cloud = .5 * (sky + groundBounce(source, L)) + .25 * source;
            reflection += coverage * (.5 + .5 * reflected.z) * (cloud - .9 * sky);
        }
        float glint = pointReflectance(N, L, V, rough, f0).r;
        if (orthographicView()) {
            // A level orthographic lake can reflect the sun across the whole screen.
            float knee = .225 * max(L.z, 0.0);
            if (glint > knee) glint = knee + knee * (glint - knee) / glint;
        }
        vec2 pixel = fall ? gl_FragCoord.xy : refractedPixel(refract(-V, N, .7502), depth * edge, planeSlope);
        vec3 bed = incident(pixel);
        vec3 white = toLinear(vec3(.94, .97, 1.0)) * light;
        vec3 column;
        if (fall) {
            vec3 scatter = mix(waterShallows(palette), waterScatter(palette), smoothstep(.1, 1.6, depth));
            column = mix(scatter * light, bed, waterTransmission(palette, depth));
        } else {
            vec3 body;
            float opacity;
            vec3 kept = waterTransmission(palette, depth);
            waterBody(palette, depth, kept, waterScatter(palette), light, broad.r, .5, river.milk,
                  small.b, running, body, opacity);
            body = mix(body, white * .85, aerated);
            opacity = mix(opacity, .85, aerated);
            // The refraction snapshot also contains rocks and objects with no bank profile.
            // Apply the column tint once, across the entire visible bed.
            waterCoast = 0.0;
            vec3 transmission = waterBedTint(palette, depth);
            column = body + bed * transmission * (1.0 - opacity);
        }
        vec3 water = mix(column, reflection, fresnel) + sun * glint * float(dot(face, L) > 0.0);
        color = mix(bed, mix(water, white * froth, foam), edge);
    }
    levelDissolve();
    outColor = vec4(toDisplay(exposed(color)), 1.0);
    outID = objectID;
}
