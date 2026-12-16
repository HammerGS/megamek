#version 330 core
layout(location = 0) out vec4 fragColor;
// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Roads, loose verges, bridge decks and tunnel floors.
// DefaultShader owns the uniforms, material binding and directional shadow map.

in vec2 v_diffuseUV;
in vec3 v_normal;
in vec4 v_color;
uniform sampler2D u_diffuseTexture;
#if defined(normalTextureFlag) || defined(roadCoatFlag) || defined(roadMapsFlag)
uniform float u_normalMaps;
#endif
#ifdef normalTextureFlag
uniform sampler2D u_normalTexture;
#endif
uniform float u_groundResponse;
#ifdef roadMaskFlag
// The board's road masks, a layer each page (GpuRoadMaskAtlas); a coat's region holds its layer in its U offset.
uniform sampler2DArray u_roadMask;
flat in vec4 v_roadMaskRegion;
in vec2 v_roadMaskUV;
#endif
// A road material's repeat at the width it is catalogued for (BoardRelief.detailMetres(1)).
uniform float u_worldMetre;
#ifdef bridgeDeckFlag
uniform float u_bridgeDeckCoverage; // GpuAssets.roadCoverage of the deck's road texture
#endif
#ifdef roadMapsFlag
uniform sampler2D u_roadSurface;
uniform float u_roadTransition;
uniform float u_roadFinish; // the material's place in GpuRoads.MATERIALS, -1 for none
#endif
#if defined(roadMapsFlag) || defined(roadCoatFlag)
// Per road material, its heightmap parallax as Godot draws it: the depth along U and V in UV units (heightmap_scale /
// 100, negative where Godot flips the tangent or binormal); the deep parallax's minimum and maximum layers, 0 for one
// step.
uniform vec4 u_roadRelief[FINISH_COUNT - ROAD_FINISH];
#endif
#if defined(roadMapsFlag) || defined(roadCoatFlag)
uniform vec4 u_roadProfile;
#endif
#ifdef roadCoatFlag
// Every coat of a chunk in one draw. Road maps: colour, normal and surface per material; sculpt maps: colour and
// normal per material. Each coat's own choice, finish and wet response come from its vertices (GpuRoads#coat).
uniform sampler2DArray u_roadColors, u_roadData;
uniform sampler2DArray u_sculptColors, u_sculptData;
// The finish layers follow the sculpt normal/AO layers (finish-arrays.glsl).
#define FINISH_LAYERS u_sculptData
flat in vec4 v_roadCoat;
#endif
uniform float u_levelHeight;
// terrain-ground-color-functions

// ground-surface-functions
// Those shared functions are inserted just before main, after the helpers below.
vec3 groundNormal(vec2 uv, float strength);
#if defined(normalTextureFlag) || defined(roadCoatFlag)
vec3 mappedNormal(vec4 texel, float strength);
#endif
vec3 toLinear(vec3 c);
// Paved wear's noise reads the shared rain noise, which those functions declare: it follows main.
vec4 wearNoise(vec2 m, float size, float offset, float pixel);

// GpuRoads.MATERIALS.size(): a merged coat's maps past the road materials are sculpt materials.
const int ROAD_MATERIALS = FINISH_COUNT - ROAD_FINISH;

// A surface's maps and settings: from its material, or for a merged coat from its vertices.
struct RoadMaps {
    int maps;           // a merged coat's road material, or ROAD_MATERIALS plus its sculpt material
    float transition;   // 1 and 2 are material joins, 3 is paint, negative values cover wear and tracks (GpuRoads#finish)
    float response;     // wet response; negative excludes the surface from liquid water
    bool mapped;        // has a surface map: grain, roughness and occlusion
    bool soil;          // compact soil, which holds mud and shallow water
};

RoadMaps roadMaps() {
#ifdef roadCoatFlag
    vec4 coat = floor(v_roadCoat * 255.0 + .5);
    int maps = int(coat.r);
    return RoadMaps(maps, coat.g - 8.0, coat.b / 255.0, maps < ROAD_MATERIALS, maps == 1);
#else
    RoadMaps m = RoadMaps(-1, 0.0, u_groundResponse, false, false);
#ifdef roadMapsFlag
    m.transition = u_roadTransition;
    m.mapped = true;
#endif
#ifdef roadSoilFlag
    m.soil = true;
#endif
    return m;
#endif
}

vec4 roadAlbedo(RoadMaps m, vec2 uv) {
#ifdef roadCoatFlag
    return m.mapped ? texture(u_roadColors, vec3(uv, float(m.maps)))
          : texture(u_sculptColors, vec3(uv, float(m.maps - ROAD_MATERIALS)));
#else
    return texture(u_diffuseTexture, uv);
#endif
}

// Only a surface with maps has one; see RoadMaps.mapped.
vec4 roadSurface(RoadMaps m, vec2 uv) {
#ifdef roadCoatFlag
    return texture(u_roadData, vec3(uv, float(m.maps * 2 + 1)));
#elif defined(roadMapsFlag)
    return texture(u_roadSurface, uv);
#else
    return vec4(.5);
#endif
}

vec3 roadNormal(RoadMaps m, vec2 uv, float strength) {
#ifdef roadCoatFlag
    return mappedNormal(m.mapped ? texture(u_roadData, vec3(uv, float(m.maps * 2)))
          : texture(u_sculptData, vec3(uv, float(m.maps - ROAD_MATERIALS))), strength);
#else
    return groundNormal(uv, strength);
#endif
}

#if defined(roadMapsFlag) || defined(roadCoatFlag)
// The material's place in the board's finish arrays (finish-arrays.glsl); -1 for a road material they lack.
int roadFinish(RoadMaps m) {
#ifdef roadCoatFlag
    return m.mapped ? ROAD_FINISH + m.maps : m.maps - ROAD_MATERIALS;
#else
    return u_roadFinish < -.5 ? -1 : ROAD_FINISH + int(u_roadFinish + .5);
#endif
}

// Godot's heightmap parallax over a mapped road material's relief (its surface map's R, white high): the view, in the
// UV frame, moves its colour, normal, surface and finish reads. Deep parallax marches from the maximum layers at grazing
// views to the minimum head-on, then interpolates the crossing.
// A mapped material's height (its surface map's R) with explicit gradients: the march below diverges per pixel.
float roadHeight(RoadMaps m, vec2 uv, mat2 gradient) {
#ifdef roadCoatFlag
    return textureGrad(u_roadData, vec3(uv, float(m.maps * 2 + 1)), gradient[0], gradient[1]).r;
#else
    return textureGrad(u_roadSurface, uv, gradient[0], gradient[1]).r;
#endif
}

// dx and dy are the surface position's derivatives; view points from it to the eye.
vec2 roadParallax(RoadMaps m, vec2 uv, mat2 gradient, vec3 face, vec3 dx, vec3 dy, vec3 view) {
    int material = roadFinish(m) - ROAD_FINISH;
    float determinant = gradient[0].x * gradient[1].y - gradient[0].y * gradient[1].x;
    // The Normal maps switch takes the parallax with the normal maps.
    if (u_normalMaps <= .5 || !m.mapped || material < 0 || abs(determinant) < 1e-12) return vec2(0.0);
    vec4 relief = u_roadRelief[material];
    vec3 tangent = (dx * gradient[1].y - dy * gradient[0].y) / determinant;
    vec3 bitangent = (dy * gradient[0].x - dx * gradient[1].x) / determinant;
    vec3 v = normalize(vec3(dot(view, normalize(tangent)), dot(view, normalize(bitangent)), dot(view, face)));
    vec2 reach = v.xy * relief.xy;
    // A relief shallower than half a pixel moves nothing visible: skip its reads.
    if (dot(reach, reach) < .25 * max(dot(gradient[0], gradient[0]), dot(gradient[1], gradient[1]))) return vec2(0.0);
    float depth = 1.0 - roadHeight(m, uv, gradient);
    if (relief.w < 1.0) return -reach * depth;
    float layers = mix(relief.w, relief.z, abs(v.z));
    vec2 delta = reach / layers;
    vec2 shift = vec2(0.0);
    float current = 0.0;
    for (int layer = 0; layer < 128 && current < depth; layer++) {
        shift -= delta;
        depth = 1.0 - roadHeight(m, uv + shift, gradient);
        current += 1.0 / layers;
    }
    float after = depth - current;
    float before = 1.0 - roadHeight(m, uv + shift + delta, gradient) - current + 1.0 / layers;
    return after - before < -1e-6 ? mix(shift, shift + delta, after / (after - before)) : shift;
}
#endif

vec4 roadProfile() {
#if defined(roadMapsFlag) || defined(roadCoatFlag)
    return u_roadProfile;
#else
    return vec4(1.0);
#endif
}

// ---- Colony slabs ---------------------------------------------------------------------------------------------------
// A paved road laid in a colony's precast slabs (GpuRoads#slabs): its maps follow its course. The coat's mask carries the
// phase along it as a unit vector (RG; a period of a plain slab and an X-braced one, BoardRoad#slab) and where across it
// a point lies (B: 0 one edge, 1 the other). Its UVs wrap at every period, so their reads take the course's own
// gradients. The maps are symmetric along and across, so neighbouring hexes agree whichever way their courses run.
bool slabCoat(RoadMaps m) {
    return m.mapped && abs(m.transition + 8.0) < .5;
}

vec4 slabAlbedo(RoadMaps m, vec2 uv, mat2 g) {
#ifdef roadCoatFlag
    return textureGrad(u_roadColors, vec3(uv, float(m.maps)), g[0], g[1]);
#else
    return textureGrad(u_diffuseTexture, uv, g[0], g[1]);
#endif
}

vec4 slabSurface(RoadMaps m, vec2 uv, mat2 g) {
#ifdef roadCoatFlag
    return textureGrad(u_roadData, vec3(uv, float(m.maps * 2 + 1)), g[0], g[1]);
#elif defined(roadMapsFlag)
    return textureGrad(u_roadSurface, uv, g[0], g[1]);
#else
    return vec4(.5);
#endif
}

// Its normal, from its maps' frame (U along `along`, V along `onward`, in world XY) to the world frame mappedNormal reads
// a texel in (U along X, V along -Y).
vec3 slabNormal(RoadMaps m, vec2 uv, mat2 g, vec2 along, vec2 onward, float strength) {
#ifdef roadCoatFlag
    vec4 texel = textureGrad(u_roadData, vec3(uv, float(m.maps * 2)), g[0], g[1]);
#elif defined(normalTextureFlag)
    vec4 texel = textureGrad(u_normalTexture, uv, g[0], g[1]);
#else
    return normalize(v_normal);
#endif
#if defined(roadCoatFlag) || defined(normalTextureFlag)
    vec2 detail = (texel.rg * 255.0 - 128.0) / 127.0;
    vec2 world = detail.x * along + detail.y * onward;
    return mappedNormal(vec4((vec2(world.x, -world.y) * 127.0 + 128.0) / 255.0, texel.ba), strength);
#endif
}

// ---- Paved wear -----------------------------------------------------------------------------------------------------
// A paved carriageway ages, carries traffic and breaks down; its core coat shows it, under the paint (GpuRoads#patches).
// That coat's mask carries the traffic's heading (RG; its length falls to a half across a junction's hub,
// BoardRoad#wearHub) and where across its lane a point lies (B, BoardRoad#wearLane: 0 the lane's centre, 1 its edge, the
// wheel paths at WHEEL_PATH). World-anchored fields place every feature and the heading only orients them,
// symmetrically, so neighbouring hexes agree whichever way their paths run. Sizes are metres.
uniform float u_metre;       // world units per metre
uniform float u_gravity;     // scenario acceleration; without it there is no water (GpuTerrain.waterVisible)

bool pavedWear(RoadMaps m) {
#if (defined(roadMapsFlag) || defined(roadCoatFlag)) && defined(roadMaskFlag)
    return m.mapped && abs(m.transition + 2.0) < .5 && roadFinish(m) == ROAD_FINISH;
#else
    return false;
#endif
}

bool trackCoat(RoadMaps m) {
#if (defined(roadMapsFlag) || defined(roadCoatFlag)) && defined(roadMaskFlag)
    // -5 on the ground, -6 on a built deck (GpuRoads#finish).
    return m.mapped && m.transition < -4.5 && m.transition > -6.5;
#else
    return false;
#endif
}

// A loose road's grit carried on along the wheel paths of the paved road it meets, or a gravel road's spill onto it
// (B 1) (GpuRoads#finish, -7).
bool carriedCoat(RoadMaps m) {
#if (defined(roadMapsFlag) || defined(roadCoatFlag)) && defined(roadMaskFlag)
    return m.mapped && abs(m.transition + 7.0) < .5;
#else
    return false;
#endif
}

// Whether a road's maps are gravel's (GpuRoads.MATERIALS).
bool gravelMaps(RoadMaps m) {
#if defined(roadMapsFlag) || defined(roadCoatFlag)
    return roadFinish(m) == ROAD_FINISH + 2;
#else
    return false;
#endif
}

// ROAD_TRACK
// ROAD_WEAR

void main() {
    vec4 roadColor = v_color;
    // Off its mask a fragment is discarded at the end: it keeps its neighbours' lanes through the material's filtering
    // and fwidth, but skips the asphalt's wear (and, without the quad vote below, the lighting).
    bool roadHidden = false;
#ifdef roadMaskFlag
    vec2 maskUV = v_roadMaskUV;
    // The mask's place (GpuRoadMaskAtlas.Place): its layer, and its cell's corner and size, with a tint (1 + red, green,
    // blue) in their integer parts, or none where its colour is data.
    float maskLayer = floor(v_roadMaskRegion.x);
    vec3 maskTint = floor(v_roadMaskRegion.yzw);
    vec4 maskCell = vec4(v_roadMaskRegion.x - maskLayer, v_roadMaskRegion.yzw - maskTint);
    vec2 maskAt = maskCell.xy + maskUV * maskCell.zw;
    roadColor.a = texture(u_roadMask, vec3(maskAt, maskLayer)).r;
    if (maskTint.x > .5) {
        roadColor.rgb = vec3(maskTint.x - 1.0, maskTint.yz) / 255.0;
    } else {
        // Red, green and blue lie a cell right of, under, and right of and under the coverage: its texels and their
        // doubled edge, to whole 4-texel blocks.
        vec2 cell = 4.0 * ceil((maskCell.zw * 2048.0 + 2.0) / 4.0) / 2048.0;
        roadColor.rgb = vec3(texture(u_roadMask, vec3(maskAt + vec2(cell.x, 0.0), maskLayer)).r,
              texture(u_roadMask, vec3(maskAt + vec2(0.0, cell.y), maskLayer)).r,
              texture(u_roadMask, vec3(maskAt + cell, maskLayer)).r);
    }
    roadHidden = any(lessThan(maskUV, vec2(0.0))) || any(greaterThan(maskUV, vec2(1.0))) || roadColor.a < .002;
#if __VERSION__ >= 450
    // A quad wholly off its mask draws nothing: it stops before the material. Fine derivatives make it the quad's
    // decision (one shown lane keeps all four), so no lane below loses a neighbour its derivatives read.
    float shown = roadHidden ? 0.0 : 1.0;
    float row = shown + abs(dFdxFine(shown));
    if (row + abs(dFdyFine(row)) == 0.0) discard;
#endif
#endif
    vec3 geometric = visibleFace(dFdx(v_cloudPosition), dFdy(v_cloudPosition), -viewDirection());
    // Before the mask's discard, like the face above.
    vec3 face = normalize(v_normal);
    surfaceVariance = normalVariance(dFdx(face), dFdy(face));
    vec2 uv = v_diffuseUV;
#ifdef bridgeDeckFlag
    // A rotated bridge shares the adjacent road's scale, orientation and texture phase, widened with its texture.
    uv = vec2(v_cloudPosition.x, -v_cloudPosition.y) / (u_worldMetre * u_bridgeDeckCoverage);
#endif
    mat2 roadGradient = mat2(dFdx(uv), dFdy(uv));
    // Use, mud and loose clumps are anchored to the ground: they keep their size in metres whatever ground a material's
    // texture covers. The material's own maps, magnified or not, take uv, so its grain keeps its size too.
    vec2 groundUV = vec2(v_cloudPosition.x, -v_cloudPosition.y) / u_worldMetre;
    RoadMaps m = roadMaps();
    // A colony slab road's UVs and their gradients, from its course (slabCoat), and the world directions of its maps'
    // U and V, which turn their normals.
    bool slabs = slabCoat(m);
    vec2 slabAlong = vec2(1.0, 0.0), slabOnward = vec2(0.0, -1.0);
    vec2 slabPhase = (roadColor.rg * 255.0 - 128.0) / 127.0;
    vec2 phaseX = dFdx(slabPhase), phaseY = dFdy(slabPhase);
    vec2 acrossGradient = vec2(dFdx(roadColor.b), dFdy(roadColor.b));
    if (slabs) {
        // The phase's angle, in periods: its gradient is the unit vector's turn, smooth through the wrap at a period.
        float turn = 1.0 / (6.2831853 * max(dot(slabPhase, slabPhase), 1e-4));
        vec2 onward = vec2(slabPhase.x * phaseX.y - slabPhase.y * phaseX.x,
              slabPhase.x * phaseY.y - slabPhase.y * phaseY.x) * turn;
        uv = vec2(roadColor.b, dot(slabPhase, slabPhase) > 1e-6 ? atan(slabPhase.y, slabPhase.x) / 6.2831853 : 0.0);
        roadGradient = mat2(vec2(acrossGradient.x, onward.x), vec2(acrossGradient.y, onward.y));
        vec3 dx = dFdx(v_cloudPosition), dy = dFdy(v_cloudPosition);
        float determinant = roadGradient[0].x * roadGradient[1].y - roadGradient[0].y * roadGradient[1].x;
        if (abs(determinant) > 1e-12) {
            slabAlong = normalize(((dx * roadGradient[1].y - dy * roadGradient[0].y) / determinant).xy);
            slabOnward = normalize(((dy * roadGradient[0].x - dx * roadGradient[1].x) / determinant).xy);
        }
    }
    // Paved wear's ground in metres and the pixel it covers, taken before the varying branches.
    vec2 wearMetres = vec2(v_cloudPosition.x, -v_cloudPosition.y) / u_metre;
    float wearPixel = max(length(dFdx(wearMetres)), length(dFdy(wearMetres)));
    bool paved = pavedWear(m), track = trackCoat(m), carried = carriedCoat(m);
    bool spill = carried && roadColor.b > .5;
    carried = carried && !spill;
    // The material's own reads take its parallax; world-anchored patterns and its other grain scales do not.
    vec2 materialUV = uv;
#if defined(roadMapsFlag) || defined(roadCoatFlag)
    materialUV += roadParallax(m, uv, roadGradient, face, dFdx(v_cloudPosition), dFdy(v_cloudPosition), -viewDirection());
#endif
    vec3 tint = roadColor.rgb;
    // Markings and landings carry ordinary colour. Joins carry road coordinates in the same channels.
    bool markings = m.transition > 2.5;
    bool joining = m.transition > .5 && !markings;
    bool landing = m.transition < -2.5 && m.transition > -4.5;
    if (m.mapped && !landing && (joining || m.transition < -1.5)) { tint = vec3(1.0); }
#ifdef roadMaskFlag
    // Ordinary masks repeat one authored tint at every texel, including transparent borders, so filtering cannot
    // change it. Their shared atlas also holds join coordinates and wheel directions, which must remain data.
    else { tint = toLinear(tint); }
#endif
    vec3 albedo = (slabs ? slabAlbedo(m, materialUV, roadGradient) : roadAlbedo(m, materialUV)).rgb * tint;
    vec4 properties = slabs ? slabSurface(m, materialUV, roadGradient) : m.mapped ? roadSurface(m, materialUV) : vec4(.5);
    float roadCoverage = 1.0;
    // Reuse the shared, stable noise field. These masks describe use and loose material, not road width.
    float wearPatches = 0.0, loosePatches = 0.0;
    vec2 wearSlope = vec2(0.0);
    float wearWater = 0.0, normalStrength = 1.0;
    float rut = roadColor.b * RUT_RANGE - RUT_OFFSET;
    vec2 acrossRuts = rutDirection(wearMetres, rut);
    vec3 trackEdge = vec3(0.0);
    if (paved) {
        vec2 heading = (roadColor.rg * 255.0 - 128.0) / 127.0;
        float hub = smoothstep(.04, .46, 1.0 - length(heading));
        wearWater = roadHidden ? 0.0 : asphaltWear(wearMetres, wearPixel, heading / max(length(heading), 1e-3), roadColor.b, hub,
              materialUV, roadGradient, albedo, properties, wearSlope);
    } else if (track) {
        // Opposing headings filter to nothing at a hub's centre, where it wears flat anyway.
        vec2 heading = (roadColor.rg * 255.0 - 128.0) / 127.0;
        vec2 unit = heading / max(length(heading), 1e-3);
        if (gravelMaps(m)) {
            float hub = smoothstep(.04, .46, 1.0 - length(heading));
            normalStrength = looseTrack(wearMetres, wearPixel, unit, roadColor.b * TRACK_HALF, hub, roadColor.a,
                  albedo, properties, trackEdge, wearSlope, wearWater);
        } else {
            normalStrength = dirtTrack(wearMetres, wearPixel, unit, rut, roadColor.a,
                  acrossRuts, albedo, properties, trackEdge, wearSlope, wearWater);
        }
    } else if (spill) {
        // Grit and dust carried onto a paved road: pale and grey.
        albedo = mix(albedo, vec3(dot(albedo, vec3(.2126, .7152, .0722))), .65) * 1.4;
        properties.g = .95;
    } else if (carried) {
        // Grit and dust from the loose road: paler and greyer than its own ground.
        albedo = mix(albedo, vec3(dot(albedo, vec3(.2126, .7152, .0722))), .5) * 1.3;
        properties.g = .95;
    } else if (slabs) {
        // Settled dust, anchored to the ground, varies the repeating slabs.
        wearPatches = texture(u_surfaceNoise, rainNoiseAt(groundUV / 18.0)).g;
        albedo *= mix(.92, 1.06, wearPatches);
    } else if (m.mapped && !markings && abs(m.transition) > .5) {
        wearPatches = texture(u_surfaceNoise, rainNoiseAt(groundUV / 18.0)).g;
        loosePatches = texture(u_surfaceNoise, rainNoiseAt(groundUV / 5.0 + .37)).b;
        albedo *= mix(.95, 1.05, wearPatches);
    }
    float trackAlpha = trackCoverage(trackEdge, roadColor.a, !gravelMaps(m), m.transition < -5.5);
    if (m.mapped && joining) {
        vec4 profile = roadProfile();
        float along = (roadColor.r - .5) * 2.0 * profile.x;
        float across = abs((roadColor.g - .5) * 2.0 * profile.x);
        float rut = 1.0 - smoothstep(profile.z * .5, profile.z, abs(across - profile.y));
        float grain = properties.r;
        float broad = roadSurface(m, uv * .21).r;
        // A full-width construction edge, chipped only at a small scale.
        float seam = along + (broad - .5) * .8 + (grain - .5) * .6;
        float body = smoothstep(-.7, .5, seam);
        float carry = 1.0 - smoothstep(0.0, profile.x, -along);
        float dust = (.10 + .15 * broad) * carry * carry;
        if (m.transition > 1.5) {
            // Soil dragged by tyres continues onto asphalt at the same axle spacing; no central blotch.
            float tracked = rut * (.4 + .6 * grain) * pow(carry, 1.3);
            // The same dusty soil as a dirt track's (dirtTrack).
            albedo *= DIRT_LIGHT * .8;
            roadCoverage = max(body, dust + .8 * tracked);
            albedo *= mix(1.0, profile.w, rut * body);
        } else {
            // Crushed aggregate leaves discrete grains as well as a little mineral dust.
            float stones = smoothstep(.78 - .3 * carry, .90 - .3 * carry, grain) * carry;
            roadCoverage = max(body, dust + stones);
        }
        roadCoverage = clamp(roadCoverage, 0.0, 1.0);
    }
    vec3 normal = slabs ? slabNormal(m, materialUV, roadGradient, slabAlong, slabOnward, normalStrength)
          : roadNormal(m, materialUV, normalStrength);
    // Potholes' walls (asphaltWear's slope), washboard (looseTrack's) and rut walls (dirtTrack's), in the road UVs' frame.
    if (paved || track) normal = normalize(normal + vec3(wearSlope.x, -wearSlope.y, 0.0));
    // Only exposed, upward-facing ground receives liquid water. No accumulation or terrain-rule changes.
    float wet = u_wetness * step(0.0, m.response) * smoothstep(0.2, 0.8, v_normal.z);
    float response = max(0.0, m.response);
    float absorption = groundAbsorption(wet, response);
    float soilBasins = 0.0, soilMud = 0.0;
    if (m.soil) {
        // Compact soil holds patchy mud and shallow water; the basins stay put as rainfall changes.
        soilBasins = texture(u_surfaceNoise, rainNoiseAt(groundUV / 22.0)).r * .7
              + texture(u_surfaceNoise, rainNoiseAt(groundUV / 7.0 + .37)).g * .3;
        // A track's puddles lie in its wheel tracks.
        if (track) soilBasins += .3 * wearWater - .15;
        float mud = wet * smoothstep(.24, .68, soilBasins);
        absorption = max(absorption, .7 * mud);
        properties.g = mix(properties.g, .55, mud);
        soilMud = mud;
    }
    float puddle = groundPuddle(wet, response);
    if (wet * u_rainDetail > 0.0 && m.mapped) {
        // Microscopic depressions wet first, without moving the road or its supporting terrain.
        puddle *= mix(1.0, 1.0 - smoothstep(.18, .78, properties.r), .35);
        if (m.soil) {
            float basinWater = smoothstep(mix(.86, .51, wet), mix(.92, .59, wet), soilBasins);
            puddle = max(puddle, basinWater * wet * smoothstep(.98, .999, v_normal.z) * u_rainDetail);
        }
        // Ruts, cracks and potholes hold water first.
        if (paved || track && !m.soil) puddle = max(puddle, smoothstep(.3, .9, wearWater) * wet * u_rainDetail);
    }
    albedo = wetAlbedo(albedo, absorption);
    groundFilm(normal, puddle);
    // The material's finish; a mapped material's roughness is its surface map's, with the wear and mud above.
    Finish finish = Finish(m.mapped ? properties.g : -1.0, 0.0, 0.0, vec3(0.0));
#if defined(roadMapsFlag) || defined(roadCoatFlag)
    int material = roadFinish(m);
    if (material >= 0) {
        Finish authored = finishTexel(material, materialUV, roadGradient);
        finish = Finish(m.mapped ? properties.g : authored.roughness, authored.metallic, authored.scatter, authored.emission);
        // Mud buries the soil's own finish.
        coverFinish(finish, soilMud);
    }
#endif
    // Roads share their ground's step down into a recession; the uphill lift stays the ground's alone.
    albedo = levelGrade(materialReflectance(albedo), min(v_cloudPosition.z / u_levelHeight, 0.0));
#ifdef roadMaskFlag
    // A coat on a water hex's ground keeps the hue its column of water passes, as the bed does. Its alpha packs the
    // water's palette and the levels over it (GpuRoads#underWater); a dry coat's is opaque.
    if (v_color.a < .98 && u_gravity > 0.0) {
        float waterTag = v_color.a * 127.5;
        float palette = floor(waterTag / 31.0 + .001);
        // Tinted as running water's, as every bed is (terrain-sculpt.frag): still water hides the rest by its surface.
        waterCoast = 0.0;
        albedo *= waterBedTint(palette, (waterTag - 31.0 * palette) * .1);
    }
#endif
#if defined(roadMaskFlag) && __VERSION__ < 450
    // Without the quad vote, a hidden lane skips the lighting; the vote keeps whole quads, whose lanes all light so
    // that the shadow receiver's derivatives (sculptShadow) read live neighbours. The hidden ones go at the end.
    if (!roadHidden)
#endif
    albedo = groundLighting(albedo, normal, geometric, wet, response, puddle, finish,
          m.mapped ? mix(1.0, properties.b, .7) : 1.0);
#ifdef roadFlag
    // The road's outer strip carries coverage. World-anchored grain breaks up its dusty verge.
    float grain = m.mapped ? properties.r : roadAlbedo(m, uv * 2.3).r;
    float alpha = clamp(roadColor.a + (grain - .5) * min(roadColor.a, 1.0 - roadColor.a) * .7, 0.0, 1.0);
    if (track) {
        alpha = trackAlpha;
    } else if (slabs) {
        // A cast kerb: its edge is the coverage's own.
    } else if (spill) {
        // Sparse, broken grains over a thin film of dust, both thinning out over the spill's reach (A), most in the wheel
        // bands: G runs across the nearest arm, as a transition's does (GpuRoads#color).
        vec4 profile = roadProfile();
        float lane = abs(abs((roadColor.g - .5) * 2.0 * profile.x) - profile.y);
        float wheels = 1.0 - smoothstep(profile.z * .5, profile.z, lane);
        float broken = wearNoise(wearMetres, 16.0, .29, wearPixel).r;
        float grit = roadColor.a * mix(.55, .85, wheels) - (.6 * grain + .4 * broken);
        float dust = roadColor.a * roadColor.a * mix(.15, .3, wheels) * smoothstep(.3, .7, broken);
        alpha = max(clamp(grit / max(.03, fwidth(grit)) + .5, 0.0, 1.0) * .85, dust);
    } else if (carried) {
        // Faint: sparse grains over patchy dust on the paved road's wheel paths, thinning out away from the loose road
        // (A, GpuRoads#coverage).
        float broken = wearNoise(wearMetres, 16.0, .29, wearPixel).r;
        float fine = wearNoise(wearMetres, 3.0, .53, wearPixel).g;
        float grit = roadColor.a - (.6 * grain + .4 * broken) + .15;
        float dust = roadColor.a * .6 * smoothstep(.3, .7, broken) * smoothstep(.2, .7, fine);
        alpha = max(clamp(grit / max(.03, fwidth(grit)) + .5, 0.0, 1.0) * .6, dust);
    } else if (m.mapped && m.transition < -2.5) {
        // Grounded bridge landings: individual asphalt chips/aggregate expose soil and grass. The broad
        // envelope is in the mask; material grain supplies the small fractured edge at every orientation.
        float chips = roadSurface(m, uv * .63 + .19).r;
        float fragments = clamp((.56 * grain + .28 * chips + .16 * loosePatches - .2) / .6, 0.0, 1.0);
        float filterWidth = max(.025, fwidth(fragments));
        float broken = smoothstep(fragments - filterWidth, fragments + filterWidth, roadColor.a);
        broken *= smoothstep(0.0, .025, roadColor.a);
        float dust = m.transition < -3.5 ? .16 : .025;
        alpha = mix(broken, roadColor.a, dust);
    } else if (markings) {
        vec2 paint = paintWear(wearMetres, wearPixel);
        alpha *= 1.0 - paint.x;
        albedo *= 1.0 - .22 * paint.y;
    } else if (m.mapped && abs(m.transition) > .5 && !paved) {
        // The wide loose margin has no opaque shoulder underneath it. Clumps give way to isolated grains
        // and exposed ground; the compacted core remains continuous and at the authored road width.
        float clumps = texture(u_surfaceNoise, rainNoiseAt(groundUV / 32.0 + .19)).r;
        float threshold = .05 + .8 * clumps + .12 * loosePatches;
        float broken = smoothstep(threshold - .12, threshold + .12, roadColor.a + (grain - .5) * .32);
        alpha = mix(roadColor.a, broken, 4.0 * roadColor.a * (1.0 - roadColor.a));
        alpha *= roadCoverage;
    }
    fragColor = vec4(albedo, alpha);
#else
    fragColor = vec4(albedo, 1.0);
#endif
#ifdef roadMaskFlag
    if (roadHidden) discard;
#endif
}

// The shared noise over cells of `size` metres, filtered for the pixel: explicitly, as its reads sit in varying branches.
vec4 wearNoise(vec2 m, float size, float offset, float pixel) {
    return textureLod(u_surfaceNoise, rainNoiseAt(m / size + offset), log2(max(pixel * 64.0 / size, 1.0)));
}
