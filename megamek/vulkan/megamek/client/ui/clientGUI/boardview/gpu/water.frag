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
    vec3 face = visibleFace(dFdx(world), dFdy(world), V);
    float variance = normalVariance(dFdx(N), dFdy(N));
    vec2 planeSlope = vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z));
    vec2 dx = dFdx(p), dy = dFdy(p);
    float height = tint.z * (120.0 * WATER_LEVEL / WATER_WIDTH);
    float drop = fall ? clamp(tint.x, 0.0, 1.0) : 0.0;
    vec2 sheet = vec2(texCoord.x, drop * height);
    vec2 sheetDx = dFdx(sheet), sheetDy = dFdy(sheet);

    if (cut && !gl_FrontFacing) discard;
    vec2 uv = (world.xy * surface.y - surface.zw) / vec2(textureSize(u_field, 0).xy);
    vec4 field = textureLod(u_field, vec3(uv, 0.0), 0.0);
    float shore = (field.r * 2.0 - 1.0) * .4;
    // The mesh owns the shoreline. Filtering a coarse shore field must not punch holes in narrow channels.
    float depth = field.g * 4.0;
    vec2 current = waterSurfaceCurrent(field);
    float running = waterFlowShare(current);
    waterCoast = fall ? 0.0 : 1.0 - running;
    vec4 palette = waterPalette(tint.w);
    vec3 sun = directLight(dot(face, L));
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
            running *= smoothstep(0.0, .04, depth);
            // Two phases restart at zero weight. Filter the original wave footprint, independent of resets.
            const mat2 turn = mat2(.52, .85, -.85, .52);
            vec2 drift = vec2(sin(u_levelClock * .47), cos(u_levelClock * .31)) * .025;
            vec2 wx = turn * dx, wy = turn * dy;
            vec3 swell = textureGrad(u_detail, vec3(turn * p * 1.65 + vec2(u_levelClock * .018, 0.0), 0.0),
                  wx * 1.65, wy * 1.65).rgb - .5;
            LiquidFlow flow = liquidFlow(u_levelClock, 2.4, dot(p, vec2(.061, .043)));
            vec2 a = turn * liquidFlowUv(p, current, flow, 0, vec2(0.0), 0.0) * 3.8 + drift;
            vec2 b = turn * liquidFlowUv(p, current, flow, 1, vec2(0.0), 0.0) * 3.8 + drift;
            vec3 fine = mix(textureGrad(u_detail, vec3(a, 0.0), wx * 3.8, wy * 3.8).rgb,
                  textureGrad(u_detail, vec3(b, 0.0), wx * 3.8, wy * 3.8).rgb, flow.weight.y) - .5;
            fine *= mix(1.0, liquidFlowVariance(flow), running);
            vec2 slope = swell.xy * (.22 * (1.0 - running)) + fine.xy * (.05 + .24 * running + .4 * tint.z);
            vec2 waveSlope = slope * turn;
            if (u_wetness > 0.0) { waveSlope += rainRippleField(p, rainRippleDetail(dx, dy)).xy; }
            float slopeRoughness = waterSlopeRoughness(N);
            N = normalize(N - vec3(waveSlope * edge, 0.0));
            light += sun * (.55 * (max(dot(N, L), 0.0) - max(L.z, 0.0)));
            float grain = fine.b + swell.b * .4;
            float churn = 1.0 - smoothstep(.35, 2.4, tint.x + grain * .45);
            float rapids = tint.z * smoothstep(.02, .38, grain);
            foam = max(rapids, smoothstep(.27, .98, churn + grain * .65)) * smoothstep(.06, .45, depth);
            froth += churn * (grain * .75 + .28);
            vec2 footprint = (abs(dx) + abs(dy)) * 256.0;
            rough = clamp(.16 + .06 * log2(1.0 + max(footprint.x, footprint.y)), .16, .45);
            rough = max(rough, slopeRoughness);
        }
        N = shadingNormal(N, face, V);
        rough = max(rough, antialiasedRoughness(.16, variance));
        const vec3 f0 = vec3(.02037);
        float fresnel = specularAlbedo(max(dot(N, V), 0.0), rough, f0).r;
        vec3 reflection = environmentRadiance(reflect(-V, N), rough, groundBounce(L), sky);
        float glint = pointReflectance(N, L, V, rough, f0).r;
        if (orthographicView()) {
            // A level orthographic lake can reflect the sun across the whole screen.
            float knee = .225 * max(L.z, 0.0);
            if (glint > knee) glint = knee + knee * (glint - knee) / glint;
        }
        vec2 pixel = fall ? gl_FragCoord.xy : refractedPixel(refract(-V, N, .7502), depth * edge, planeSlope);
        vec3 bed = incident(pixel);
        vec3 scatter = mix(waterShallows(palette), waterScatter(palette), smoothstep(.1, 1.6, depth));
        vec3 column = mix(scatter * light, bed, waterTransmission(palette, depth));
        vec3 water = mix(column, reflection, fresnel) + sun * glint * float(dot(face, L) > 0.0);
        color = mix(bed, mix(water, toLinear(vec3(.94, .97, 1.0)) * light * froth, foam), edge);
    }
    levelDissolve();
    outColor = vec4(toDisplay(exposed(color)), 1.0);
    outID = objectID;
}
