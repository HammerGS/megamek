// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Every custom lit surface shares per-fragment lighting and geometry-shadow sampling, after light-model.glsl.
#ifdef lightingFlag
#ifdef crystalTransmissionFlag
uniform sampler2D u_crystalTransmission;
uniform mat4 u_crystalProjection;
uniform float u_crystalEnabled;
#endif

// Only directional light transmitted to receivers is tinted; ambient sky and self-emission are unchanged.
vec3 crystalTransmission(vec3 position) {
#ifdef crystalTransmissionFlag
    if (u_crystalEnabled < .5) return vec3(1.0);
    vec4 projected = u_crystalProjection * vec4(position, 1.0);
    vec2 uv = projected.xy / projected.w * .5 + .5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) return vec3(1.0);
    vec2 step = .75 / vec2(textureSize(u_crystalTransmission, 0));
    vec3 transmission = (texture(u_crystalTransmission, uv + step).rgb
          + texture(u_crystalTransmission, uv - step).rgb
          + texture(u_crystalTransmission, uv + vec2(step.x, -step.y)).rgb
          + texture(u_crystalTransmission, uv + vec2(-step.x, step.y)).rgb) * .25;
    return mix(vec3(1.0), transmission, u_shadowStrength);
#else
    return vec3(1.0);
#endif
}
uniform vec3 u_ambientCubemap[6];
#if numDirectionalLights > 0
struct DirectionalLight {
    vec3 color;
    vec3 direction;
};
uniform DirectionalLight u_dirLights[numDirectionalLights];
#endif
#ifdef shadowMapFlag
uniform sampler2DShadow u_shadowTexture;
uniform float u_shadowPCFOffset;
uniform mat4 u_shadowMapProjViewTrans;
in vec3 v_shadowMapUv;

// The receiver's plane moves a comparison by the map's drift (shadowDrift) in full and by the rest of its slope at most
// shadowPlaneLimit, in map depth; sculptShadow and surfaceVisibility set both.
vec2 shadowPlaneDrift;
float shadowPlaneLimit;

// The receiver's plane (slope: its depth per unit across the map) offset away across the map.
float shadowPlane(vec2 offset, vec2 slope) {
    return dot(offset, shadowPlaneDrift)
          + clamp(dot(offset, slope - shadowPlaneDrift), -shadowPlaneLimit, shadowPlaneLimit);
}

// The map level comparisons read: the coarser ones (GpuShadowLight#levels) serve contactShadow's widest penumbrae,
// everything else reads the finest.
float shadowLevel = 0.0;

// Two sun maps in one texture (GpuTerrainShadows#drawLayers): the near map round the view's focus in its lower half
// (u_shadowMapProjViewTrans), the outer map round it in its upper half (u_shadowFarProjViewTrans), each square and of
// the map's texels. Lookups work in one map's own coordinates (shadowLayer: 0 near, 1 outer); only a comparison moves
// into its half (shadowAtlas). The vertex stage's v_shadowMapUv is the near map's: a lookup reads its position instead.
uniform mat4 u_shadowFarProjViewTrans;
float shadowLayer = 0.0;

vec2 shadowDrift();
float shadowTent(vec3 uv, vec2 slope, float halfWidth, bool wide);

mat4 shadowMatrix() { return shadowLayer < .5 ? u_shadowMapProjViewTrans : u_shadowFarProjViewTrans; }

// A map's coordinates in the texture, held half a texel of the level read inside the map's edge: a comparison never
// reads the other map.
vec2 shadowAtlas(vec2 at) {
    float edge = exp2(shadowLevel) * u_shadowPCFOffset;
    at = clamp(at, vec2(edge), vec2(1.0 - edge));
    return vec2(at.x, .5 * (at.y + shadowLayer));
}

// How much a receiver at position (world) takes from the near map: all of it well inside, none within NEAR_MARGIN of
// its texels from its edge (the widest tent's reach on its coarsest level), blended across NEAR_BAND of its side
// between, so no edge shows.
const float NEAR_MARGIN = 32.0, NEAR_BAND = .05;
float shadowNear(vec3 position) {
    vec4 projected = u_shadowMapProjViewTrans * vec4(position, 1.0);
    vec2 uv = projected.xy / projected.w * .5 + .5;
    float edge = min(min(uv.x, uv.y), min(1.0 - uv.x, 1.0 - uv.y));
    float margin = NEAR_MARGIN * 2.0 * u_shadowPCFOffset;
    return smoothstep(margin, margin + NEAR_BAND, edge);
}

// One map's coordinates at position (world), as the vertex stage's v_shadowMapUv; that map current.
vec3 shadowLayerUv(float layer, vec3 position) {
    shadowLayer = layer;
    vec4 projected = shadowMatrix() * vec4(position, 1.0);
    vec3 uv = projected.xyz / projected.w * .5 + .5;
    uv.z = min(uv.z, .998);
    return uv;
}

// surfaceVisibility's fixed tent at position, from one map.
float shadowFixedLayer(float layer, vec3 position) {
    vec3 uv = shadowLayerUv(layer, position);
    shadowPlaneDrift = shadowDrift();
    shadowPlaneLimit = 0.0;
    float lit = shadowTent(uv, vec2(0.0), 1.5, false);
    shadowLayer = 0.0;
    return lit;
}

// The fixed tent at position: from the near map, the outer one, or both across the band.
float shadowFixed(vec3 position) {
    float near = shadowNear(position);
    float far = near < 1.0 ? shadowFixedLayer(1.0, position) : 1.0;
    float close = near > 0.0 ? shadowFixedLayer(0.0, position) : 1.0;
    return shadowVisibility(mix(far, close, near));
}

// Medium's one bilinear comparison at position (the ice's), from one map.
float shadowSingleLayer(float layer, vec3 position) {
    vec3 uv = shadowLayerUv(layer, position);
    float lit = textureLod(u_shadowTexture, vec3(shadowAtlas(uv.xy), uv.z), 0.0);
    shadowLayer = 0.0;
    return lit;
}

float shadowSingle(vec3 position) {
    float near = shadowNear(position);
    float far = near < 1.0 ? shadowSingleLayer(1.0, position) : 1.0;
    float close = near > 0.0 ? shadowSingleLayer(0.0, position) : 1.0;
    return mix(far, close, near);
}

// One hardware comparison at at (shadow-map coordinates), against the receiver's plane there and depth further along
// it, on level shadowLevel. An explicit level lets taps sit in branches. A comparison's texels lie up to one of its
// level's texels from it, 2^level of the finest, while the casters' slope bias (shadow-depth.frag) covers one: on a
// coarser level the receiver's plane stands the rest of its slope nearer the sun, so a slope never shadows itself.
float shadowTap(vec3 uv, vec2 slope, vec2 at, float depth) {
    float slack = (exp2(shadowLevel) - 1.0) * (abs(slope.x) + abs(slope.y)) * 2.0 * u_shadowPCFOffset;
    return textureLod(u_shadowTexture, vec3(shadowAtlas(at), uv.z + depth - slack + shadowPlane(at - uv.xy, slope)),
          shadowLevel);
}

// Two adjacent texels' tent weights, first and first + 1 (texel centres at whole numbers of p), as one bilinear
// comparison: its position in texels and their summed weight.
vec2 shadowPair(float p, float halfWidth, float first) {
    vec2 w = max(halfWidth - abs(vec2(first, first + 1.0) - p), 0.0);
    float sum = w.x + w.y;
    return vec2(first + .5 + w.y / max(sum, 1e-8), sum);
}

// Texels across the square shadow map: libGDX's u_shadowPCFOffset is half of one.
float shadowMapSize() { return .5 / u_shadowPCFOffset; }

// The map's depth per unit across it at one distance from the sun: none for depth along the light; for height across
// the casters' slab (GpuShadowLight.SlabCamera) the drift shadow-depth.frag leaves out of the casters' slope bias.
vec2 shadowDrift() {
    vec3 across = vec3(shadowMatrix()[0][0], shadowMatrix()[1][0], shadowMatrix()[2][0]);
    vec3 up = vec3(shadowMatrix()[0][1], shadowMatrix()[1][1], shadowMatrix()[2][1]);
    vec3 row = vec3(shadowMatrix()[0][2], shadowMatrix()[1][2], shadowMatrix()[2][2]);
    return vec2(dot(row, across) / dot(across, across), dot(row, up) / dot(up, up));
}

// A pair's comparison at height y (shadowTent), weighted; none where a narrow tent gives it no weight.
float shadowWeighted(vec3 uv, vec2 slope, float size, vec2 x, float y) {
    return x.y > 0.0 ? x.y * shadowTap(uv, slope, vec2(x.x, y) / size, 0.0) : 0.0;
}

// One row of a tent (shadowTent): the pairs x0..x2 at the pair y, in texels.
float shadowRow(vec3 uv, vec2 slope, float size, vec2 x0, vec2 x1, vec2 x2, vec2 y) {
    return y.y > 0.0 ? y.y * (shadowWeighted(uv, slope, size, x0, y.x) + shadowWeighted(uv, slope, size, x1, y.x)
          + shadowWeighted(uv, slope, size, x2, y.x)) : 0.0;
}

// A separable tent filter, halfWidth texels to each side along each map axis (1 to 3; up to 2 without wide), as 3 by 3
// (2 by 2) bilinear comparisons whose weights make it exact: smooth in position and width, with no rotation pattern.
// Written out, as Intel's compiler does not unroll such loops.
float shadowTent(vec3 uv, vec2 slope, vec2 halfWidth, bool wide) {
    float size = shadowMapSize();
    vec2 p = uv.xy * size - .5, first = floor(p) - (wide ? 2.0 : 1.0);
    vec2 x0 = shadowPair(p.x, halfWidth.x, first.x), x1 = shadowPair(p.x, halfWidth.x, first.x + 2.0);
    vec2 y0 = shadowPair(p.y, halfWidth.y, first.y), y1 = shadowPair(p.y, halfWidth.y, first.y + 2.0);
    vec2 x2 = wide ? shadowPair(p.x, halfWidth.x, first.x + 4.0) : vec2(0.0);
    vec2 y2 = wide ? shadowPair(p.y, halfWidth.y, first.y + 4.0) : vec2(0.0);
    float lit = shadowRow(uv, slope, size, x0, x1, x2, y0) + shadowRow(uv, slope, size, x0, x1, x2, y1)
          + shadowRow(uv, slope, size, x0, x1, x2, y2);
    return lit / ((x0.y + x1.y + x2.y) * (y0.y + y1.y + y2.y));
}

float shadowTent(vec3 uv, vec2 slope, float halfWidth, bool wide) {
    return shadowTent(uv, slope, vec2(halfWidth), wide);
}

// Comparisons at middle and spacing away from it along each axis: the centre and edges of a block grid (sculptShadow).
float shadowCross(vec3 uv, vec2 slope, vec2 middle, float spacing, float depth) {
    vec2 x = vec2(spacing, 0.0), y = vec2(0.0, spacing);
    return shadowTap(uv, slope, middle, depth) + shadowTap(uv, slope, middle + x, depth)
          + shadowTap(uv, slope, middle - x, depth) + shadowTap(uv, slope, middle + y, depth)
          + shadowTap(uv, slope, middle - y, depth);
}

// Comparisons spacing away from middle along both axes: the grid's corners.
float shadowCorners(vec3 uv, vec2 slope, vec2 middle, float spacing, float depth) {
    vec2 rising = vec2(spacing), falling = vec2(spacing, -spacing);
    return shadowTap(uv, slope, middle + rising, depth) + shadowTap(uv, slope, middle - rising, depth)
          + shadowTap(uv, slope, middle + falling, depth) + shadowTap(uv, slope, middle - falling, depth);
}

// Where a lookup on map level `level` lands: each of its texels is the top left one of the block it stands for
// (shadow-levels.frag), so the level's grid sits that far off the finest one's.
vec3 shadowOnLevel(vec3 uv, float level) {
    return vec3(uv.xy + (exp2(level - 1.0) - .5) * 2.0 * u_shadowPCFOffset, uv.z);
}

// shadowCross on map level `level`, two of its texels apart, and with corners shadowCorners too: round its grid's
// middle (snap: contactShadow's early outs, whose blocks must be the level's) or round uv itself (the caster search,
// smooth along an edge).
float shadowLevelCross(vec3 uv, vec2 slope, float level, float depth, bool snap, bool corners) {
    float size = shadowMapSize() / exp2(level), spacing = 2.0 / size;
    vec3 at = shadowOnLevel(uv, level);
    vec2 middle = snap ? (floor(at.xy * size - .5) + 1.0) / size : at.xy;
    shadowLevel = level;
    float lit = shadowCross(at, slope, middle, spacing, depth)
          + (corners ? shadowCorners(at, slope, middle, spacing, depth) : 0.0);
    shadowLevel = 0.0;
    return lit;
}

// A tent of halfWidth texels of map level `level` along each axis, up to five: six by six bilinear comparisons, exact
// as shadowTent.
float shadowWideTent(vec3 uv, vec2 slope, vec2 halfWidth, float level) {
    float size = shadowMapSize() / exp2(level), lit = 0.0, across = 0.0, down = 0.0;
    vec3 at = shadowOnLevel(uv, level);
    vec2 p = at.xy * size - .5, first = floor(p) - 5.0;
    shadowLevel = level;
    for (int i = 0; i < 6; i++) { across += shadowPair(p.x, halfWidth.x, first.x + 2.0 * float(i)).y; }
    for (int j = 0; j < 6; j++) {
        vec2 y = shadowPair(p.y, halfWidth.y, first.y + 2.0 * float(j));
        down += y.y;
        if (y.y <= 0.0) continue;
        float row = 0.0;
        for (int i = 0; i < 6; i++) {
            row += shadowWeighted(at, slope, size, shadowPair(p.x, halfWidth.x, first.x + 2.0 * float(i)), y.x);
        }
        lit += y.y * row;
    }
    shadowLevel = 0.0;
    return lit / (across * down);
}

// The tent for a penumbra of halfWidth texels of the finest level along each axis: shadowTent up to three; past that six
// by six on the finest level that holds it in five of its texels, blended into the next coarser one across the top
// fifth of its range, so no change of level shows along a long shadow. levels: the coarser levels there are. Neither
// axis narrows below one of the level's texels, whose tent always holds a weight.
float shadowPenumbra(vec3 uv, vec2 slope, vec2 halfWidth, float levels) {
    float widest = max(halfWidth.x, halfWidth.y);
    if (widest <= 3.0) return shadowTent(uv, slope, halfWidth, true);
    float level = max(0.0, ceil(log2(widest / 5.0) - 1e-3));
    vec2 width = halfWidth / exp2(level);
    float lit = shadowWideTent(uv, slope, max(width, 1.0), level), blend = clamp(widest / exp2(level) - 4.0, 0.0, 1.0);
    if (blend > 0.0 && level < levels) {
        lit = mix(lit, shadowWideTent(uv, slope, max(.5 * width, 1.0), level + 1.0), blend);
    }
    return lit;
}
#endif

vec3 surfaceAmbient(vec3 normal) {
    vec3 squared = normal * normal;
    vec3 positive = step(vec3(0.0), normal);
    return squared.x * mix(u_ambientCubemap[0], u_ambientCubemap[1], positive.x)
          + squared.y * mix(u_ambientCubemap[2], u_ambientCubemap[3], positive.y)
          + squared.z * mix(u_ambientCubemap[4], u_ambientCubemap[5], positive.z);
}

// Direct light on level ground, which the ground reflects into walls and undersides.
vec3 sunOnGround() {
#if numDirectionalLights > 0
    return u_dirLights[0].color * max(0.0, -u_dirLights[0].direction.z);
#else
    return vec3(0.0);
#endif
}

// Sky light on a face along normal: the sky from above, the sunlit ground of this albedo from below. A cloud's shadow
// over the face shades that ground too.
vec3 environmentGround(vec3 groundAlbedo) {
    vec3 ground = sunOnGround();
#ifdef cloudShadowFlag
    ground *= cloudTransmission(v_cloudPosition);
#endif
    return groundAlbedo * (surfaceAmbient(vec3(0.0, 0.0, 1.0)) + ground);
}

// The board's relief and buildings hide part of the sky in canyons, streets and at the feet of walls
// (sky-visibility.glsl). What hides it is not black: seen from shade, the faces hiding the sky mostly turn away from the
// sun, so the hidden share takes ground lit by the sky alone (sunlit ground, about as bright as the sky, erased the
// occlusion). Along direction the sky is the share (1 + direction.z) / 2; the ground below keeps its own bounce. Never
// above open, the light there unoccluded: a dim lighting image or snow's bounce must not turn occlusion into a lift.
vec3 hiddenSky(vec3 direction, vec3 ground, vec3 groundAlbedo, vec3 open) {
    float upper = .5 + .5 * direction.z;
    return min((1.0 - upper) * ground + upper * groundAlbedo * surfaceAmbient(vec3(0.0, 0.0, 1.0)), open);
}

#ifdef analyticSkyFlag
vec3 faceSky = vec3(0.0); // The sky on this face (skyLight), which rough surfaces reflect in its stead (shadeSurface).
#endif

vec3 skyLight(vec3 normal, vec3 groundAlbedo) {
    // At roughness one the normalized GGX prefilter is the cosine convolution: irradiance divided by pi.
    vec3 ground = environmentGround(groundAlbedo);
    vec3 open = environmentRadiance(normal, 1.0, ground, surfaceAmbient(vec3(0.0, 0.0, 1.0)));
#ifdef analyticSkyFlag
    faceSky = open;
#endif
    return mix(hiddenSky(normal, ground, groundAlbedo, open), open, skyVisibility(v_cloudPosition, normal));
}

// The environment's reflection, as environmentSpecular: the relief hides the reflected sky as it hides the sky, seen
// along the reflection, and the hidden share takes the light of what hides it.
vec3 skyReflection(vec3 normal, vec3 view, float roughness, vec3 f0, vec3 groundAlbedo, vec3 ground,
      vec3 fallbackSky) {
    if (dot(normal, view) <= 0.0) return vec3(0.0);
    roughness = clamp(roughness, MIN_ROUGHNESS, 1.0);
    vec3 reflected = reflect(-view, normal);
    vec3 radiance = environmentRadiance(reflected, roughness, ground, fallbackSky);
    float visible = skyVisibility(v_cloudPosition, reflected);
    if (visible < 1.0) radiance = mix(hiddenSky(reflected, ground, groundAlbedo, radiance), radiance, visible);
    return radiance * specularAlbedo(dot(normal, view), roughness, f0);
}

// The other surfaces, and models at Medium: the terrain's tent (sculptShadow) at a fixed width, in four comparisons.
// Without the receiver's plane, it keeps the texels a four-tap box read, so a surface lit at an angle does not shadow
// itself: the casters' slope bias covers the box. The comparisons follow only the map's drift, which that bias leaves out.
float surfaceVisibility() {
#ifdef shadowMapFlag
    return shadowFixed(v_cloudPosition);
#else
    return 1.0;
#endif
}

#ifdef impostorFlag
// From an impostor's quad to the surface of its plant that the texel shows, in world units (terrain-foliage.frag sets it).
vec3 impostorSurface = vec3(0.0);
#endif

// The sculpted terrain, its trees and, at High, models widen the tent with the distance to what casts the shadow
// (contact hardening). The sun's disc, about half a degree across: a penumbra is this share of the distance from what
// casts it.
const float SUN_DIAMETER = .0093;
// Beyond the map's drift, the receiver's plane moves a comparison at most this far along the light, in metres
// (shadowPlaneLimit).
const float RECEIVER_PLANE_METRES = 1.0;

#ifdef shadowMapFlag
// One texel of the shadow map, in world units, along each of its axes: the fit (GpuTerrainShadows) stretches the
// square map over a view's footprint, so a low sun's map can be twice as fine along one.
vec2 shadowTexels() {
    vec3 across = vec3(shadowMatrix()[0][0], shadowMatrix()[1][0], shadowMatrix()[2][0]);
    vec3 up = vec3(shadowMatrix()[0][1], shadowMatrix()[1][1], shadowMatrix()[2][1]);
    return 4.0 * u_shadowPCFOffset / max(vec2(length(across), length(up)), 1e-6);
}

// One texel along the map's first axis: the normal offset's measure (shadowLookup).
float shadowTexel() { return shadowTexels().x; }

// Where a surface at position (world) looks its shadow up in the map. Normal offset: out along its normal by half a
// texel, and by up to two where the light skims it, so a flat face lit at a grazing angle never shadows itself. Then
// 1.5 texels toward the sun along its own ray: relief finer than a texel (a concave foot, scree, bumps), which a coarse
// map's texels round off, does not shadow the ground it stands on. Both scale with the texel, so a coarser map (a lower
// view's fit) only softens the shadows a finer one shows, and adds none.
vec3 shadowLookup(vec3 position, vec3 normal, vec3 light, float texel) {
    float skim = 1.0 - abs(dot(normal, light));
    vec4 lifted = shadowMatrix() * vec4(position + normal * texel * (.5 + 1.5 * skim) + light * texel * 1.5,
          1.0);
    vec3 shadowUv = lifted.xyz / lifted.w * .5 + .5;
    shadowUv.z = min(shadowUv.z, .998);
    return shadowUv;
}

// The receiver's plane at shadowUv, from the pixel's own derivatives: its depth per unit across the map. Each tap then
// compares against this surface's own depth at the tap, not at the pixel centre, so walls and grazing ground do not
// shadow themselves across the filter. Sets the plane's limits for the comparisons that follow (shadowPlane);
// depthPerUnit takes the map's depth per world unit toward the light: the depth row along it, whatever the map's depth
// measures (GpuShadowLight.SlabCamera: height across the casters' slab). metre: world units per metre.
vec2 receiverPlane(vec3 shadowUv, vec3 light, float metre, out float depthPerUnit) {
    vec3 du = dFdx(shadowUv), dv = dFdy(shadowUv);
    float det = du.x * dv.y - du.y * dv.x;
    depthPerUnit = .5 * abs(dot(vec3(shadowMatrix()[0][2], shadowMatrix()[1][2],
          shadowMatrix()[2][2]), light));
    shadowPlaneLimit = RECEIVER_PLANE_METRES * metre * depthPerUnit;
    shadowPlaneDrift = shadowDrift();
    return abs(det) > 1e-14 ? vec2(dv.y * du.z - du.y * dv.z, du.x * dv.z - dv.x * du.z) / det : vec2(0.0);
}

#ifndef simpleShadowFlag
// The contact-hardened tent at shadowUv on the receiver's plane (receiverPlane: slope, depthPerUnit), texel the map's in
// world units (shadowTexel), its half width at least narrowest texels. The widest tent (shadowTent) reaches six by six
// texels: nine blocks of two by two, each one comparison at its middle. Against the highest depth any tent compares in
// a block (half a texel of the receiver's plane above: its drift in full, the plane's clamp bounding the rest), the
// centre and its four edges lit: lit, the corners, a fifth of the widest tent's weight, unseen. Against the lowest, all
// nine shadowed: every texel any tent reads is shadowed, the umbra, exactly.
float contactShadow(vec3 shadowUv, vec2 slope, float depthPerUnit, float narrowest) {
    float size = shadowMapSize(), spacing = 2.0 / size;
    vec2 drift = abs(shadowPlaneDrift), bent = abs(slope - shadowPlaneDrift);
    float bound = .5 * (drift.x + drift.y) / size + min(.5 * (bent.x + bent.y) / size, 2.0 * shadowPlaneLimit);
    vec2 middle = (floor(shadowUv.xy * size - .5) + 1.0) / size;
#ifdef SHADOW_LEVELS
    float levels = float(SHADOW_LEVELS);
#else
    float levels = 0.0;
#endif
    // The widest penumbra this frame can show, in the finest level's texels along each axis (shadowTexels: the map's
    // texels may be finer along one): a caster stands at most the casters' slab (the map's whole depth) along the light
    // from what it shades. Past shadowTent's three, the map's coarser levels take it, up to three texels of the coarsest;
    // the level whose blocks span it decides lit and umbra too, in the same five comparisons, as a far caster's penumbra
    // reaches past the finest blocks. For lit it looks only for casters farther than the finest tent's widest shows
    // (fartherDepth): nearer ones the finest blocks have seen, and a receiver's own plane, extended across the coarse
    // blocks, would read as one. A high sun over low casters needs none.
    vec2 texels = shadowTexels();
    vec2 widestAxes = clamp(.5 * SUN_DIAMETER / max(depthPerUnit * texels, 1e-12) + .5, 3.0, 3.0 * exp2(levels));
    float widest = max(widestAxes.x, widestAxes.y);
    float coarse = ceil(log2(widest / 3.0) - 1e-3), coarseBound = bound * exp2(coarse);
    float fartherDepth = 5.0 * min(texels.x, texels.y) / SUN_DIAMETER * depthPerUnit;
    float lit = shadowCross(shadowUv, slope, middle, spacing, bound);
    if (lit >= 4.9999 && (coarse < .5 || shadowLevelCross(shadowUv, slope, coarse, -fartherDepth, true, false) >= 4.9999)) {
        return 1.0;
    }
    if (lit <= 1e-4 && shadowCross(shadowUv, slope, middle, spacing, -bound)
          + shadowCorners(shadowUv, slope, middle, spacing, -bound) <= 1e-4
          && (coarse < .5 || shadowLevelCross(shadowUv, slope, coarse, -coarseBound, true, true) <= 1e-4)) {
        return shadowVisibility(0.0);
    }
    // Contact hardening: a bank's rim casts a crisp edge and a tower a soft one. What casts the shadow is found by
    // comparisons alone, without a second sampler: those five blocks at the receiver's own depth, and again nearer the
    // sun; a blocker still found there stands farther away. None at its own depth: the crispest. The probes scale with
    // the map: reach is the distance whose penumbra fills the frame's widest tent, so they look as far as the tent can
    // show, a few hexes up close and many from afar. At a twentieth (in frames wider than three texels: a contact stays
    // crisp), then every fifth of it, each past a blocker at the one before, they place the caster between two of them.
    // They sit on the pixel, not on a grid, so the width changes smoothly along an edge. Where the finest blocks find no
    // caster, the coarse level's do: a far caster's penumbra reaches past them.
    float level = 0.0, blocked = 5.0 - shadowLevelCross(shadowUv, slope, 0.0, 0.0, false, false);
    if (blocked <= 1e-4 && coarse > .5) {
        level = coarse;
        blocked = 5.0 - shadowLevelCross(shadowUv, slope, coarse, 0.0, false, false);
    }
    // Half the penumbra in texels along each axis, as the tent's half widths: from the narrowest to the widest.
    vec2 halfWidth = vec2(narrowest);
    if (blocked > 1e-4) {
        float reach = (2.0 * widest - 1.0) * min(texels.x, texels.y) / SUN_DIAMETER, depth = reach * depthPerUnit;
        float contact = coarse > .5 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -.05 * depth, false, false) : blocked;
        float nearer = contact > 1e-4 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -.2 * depth, false, false) : 0.0;
        float farther = nearer > 1e-4 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -.4 * depth, false, false) : 0.0;
        float further = farther > 1e-4 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -.6 * depth, false, false) : 0.0;
        float furthest = further > 1e-4 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -.8 * depth, false, false) : 0.0;
        float beyond = furthest > 1e-4 ? 5.0 - shadowLevelCross(shadowUv, slope, level, -depth, false, false) : 0.0;
        // The share still blocked at each probe, joined by straight lines from all at the receiver: the area under them.
        float caster = reach * (.025 + (.1 * contact + .175 * nearer + .2 * (farther + further + furthest) + .1 * beyond)
              / blocked);
        halfWidth = clamp(.5 * SUN_DIAMETER * caster / texels + .5, vec2(narrowest), widestAxes);
    }
    return shadowVisibility(shadowPenumbra(shadowUv, slope, halfWidth, levels));
}
#endif
#endif

// metre: world units per metre. lift: how far the visible surface stands out along normal from the mesh, its relief
// (terrain parallax): raised grains catch the light at a shadow's edge and hollows fall into it first.
// One map's sculptShadow (shadowLayer): its derivatives always, its comparisons only where receivesSun.
float sculptShadowLayer(float layer, vec3 normal, vec3 light, float metre, float lift, bool receivesSun) {
#ifdef shadowMapFlag
    shadowLayer = layer;
    float texel = shadowTexel();
    vec3 receiver = v_cloudPosition + normal * lift;
#ifdef impostorFlag
    // An impostor's quad stands in the middle of its plant: its texel takes the shadow at the surface it shows, as the
    // mesh it stands for does, its own crown and other casters alike.
    receiver += impostorSurface;
#endif
    vec3 shadowUv = shadowLookup(receiver, normal, light, texel);
    float depthPerUnit;
    vec2 slope = receiverPlane(shadowUv, light, metre, depthPerUnit);
    // Derivatives above remain defined across the light horizon; only unused comparisons are skipped.
    if (!receivesSun) return 1.0;
#ifdef simpleShadowFlag
    // One bilinear comparison, without looking for what casts the shadow.
    return shadowVisibility(textureLod(u_shadowTexture, vec3(shadowAtlas(shadowUv.xy), shadowUv.z), 0.0));
#else
    // From one texel: the map resolves no finer.
    return contactShadow(shadowUv, slope, depthPerUnit, 1.0);
#endif
#else
    return 1.0;
#endif
}

// Both maps' derivatives in uniform control flow, each map's comparisons only where the receiver takes it (shadowNear).
float sculptShadow(vec3 normal, vec3 light, float metre, float lift, bool receivesSun) {
#ifdef shadowMapFlag
    float near = shadowNear(v_cloudPosition + normal * lift);
    float far = sculptShadowLayer(1.0, normal, light, metre, lift, receivesSun && near < 1.0);
    float close = sculptShadowLayer(0.0, normal, light, metre, lift, receivesSun && near > 0.0);
    shadowLayer = 0.0;
    return mix(far, close, near);
#else
    return 1.0;
#endif
}

float sculptShadow(vec3 normal, vec3 light, float metre, float lift) {
    return sculptShadow(normal, light, metre, lift, true);
}

// Shared dielectric response: callers can reuse their shadow sample for mapped leaves as well as opaque surfaces.
// The water film's smooth coat widens too: every lobe, budget and environment call takes the antialiased roughness.
float dielectricRoughness(float film, float roughness) {
    return antialiasedRoughness(mix(clamp(roughness < 0.0 ? .85 : roughness, MIN_ROUGHNESS, 1.0), .06,
          clamp(film, 0.0, 1.0)), surfaceVariance);
}

vec3 dielectricF0(float film) { return vec3(mix(.04, .02037, clamp(film, 0.0, 1.0))); }

float dielectricSheen(vec3 normal, vec3 light, vec3 view, float film, float roughness) {
    return surfaceReflectance(normal, light, view, dielectricRoughness(film, roughness), dielectricF0(film)).r;
}

float dielectricDiffuse(vec3 normal, vec3 light, vec3 view, float film, float roughness) {
    return diffuseReflectance(normal, light, view, dielectricRoughness(film, roughness), dielectricF0(film)).r;
}

float dielectricBudget(vec3 normal, vec3 view, float film, float roughness) {
    return 1.0 - specularAlbedo(max(0.0, dot(normal, view)), dielectricRoughness(film, roughness), dielectricF0(film)).r;
}

vec3 surfaceEnvironment(vec3 normal, float film, float roughness, vec3 groundAlbedo) {
    return skyReflection(normal, -viewDirection(), dielectricRoughness(film, roughness), dielectricF0(film),
          groundAlbedo, environmentGround(groundAlbedo), surfaceAmbient(vec3(0.0, 0.0, 1.0)));
}

// Irradiance for scattering volumes and optical coats, before their own reflection/transmission split. Without local,
// it leaves out the local lights, for water that walks them once with their reflection (lavaLighting).
void incidentLighting(vec3 normal, bool local, out vec3 ambient, out vec3 direct) {
    ambient = skyLight(normal, GROUND_ALBEDO);
    if (local) ambient += lavaIrradiance(v_cloudPosition, normal);
    direct = vec3(0.0);
#if numDirectionalLights > 0
    for (int i = 0; i < numDirectionalLights; i++) {
        direct += u_dirLights[i].color * crystalTransmission(v_cloudPosition) * max(0.0, dot(normal, -u_dirLights[i].direction));
    }
#endif
    direct *= surfaceVisibility();
}

void incidentLighting(vec3 normal, out vec3 ambient, out vec3 direct) {
    incidentLighting(normal, true, ambient, direct);
}

void surfaceLighting(vec3 normal, vec3 face, float film, float roughness,
      out vec3 ambient, out vec3 direct, out vec3 sheen) {
    vec3 view = -viewDirection();
    ambient = (skyLight(normal, GROUND_ALBEDO) + lavaIrradiance(v_cloudPosition, normal))
          * dielectricBudget(normal, view, film, roughness);
    direct = vec3(0.0);
    sheen = vec3(0.0);
#if numDirectionalLights > 0
    for (int i = 0; i < numDirectionalLights; i++) {
        vec3 light = -u_dirLights[i].direction;
        if (dot(face, light) > 0.0) {
            vec3 transmitted = u_dirLights[i].color * crystalTransmission(v_cloudPosition);
            direct += transmitted * dielectricDiffuse(normal, light, view, film, roughness);
            sheen += transmitted * dielectricSheen(normal, light, view, film, roughness);
        }
    }
#endif
#ifdef shadowMapFlag
    float visibility = surfaceVisibility();
    direct *= visibility;
    sheen *= visibility;
#endif
}

// A proxy canopy's card is not an opaque incident-light boundary. Its signed botanical cosine owns the lobes.
void surfaceLighting(vec3 normal, float film, float roughness, out vec3 ambient, out vec3 direct, out vec3 sheen) {
    surfaceLighting(normal, normal, film, roughness, ambient, direct, sheen);
}

// Materials without a roughness map use a matte dielectric, with the same water-film boundary.
void surfaceLighting(vec3 normal, float film, out vec3 ambient, out vec3 direct, out vec3 sheen) {
    surfaceLighting(normal, film, -1.0, ambient, direct, sheen);
}
#endif
