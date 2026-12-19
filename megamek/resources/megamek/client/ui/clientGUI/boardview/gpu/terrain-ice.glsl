// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// One optical model for frozen lake slabs, land ice and detected black ice on pavement/roads/bridge decks. Every mode
// samples the same world-anchored floes, so a lake slab and the land ice beside it read as one sheet over other ground.
// After terrain-hexes.glsl: land ice meets dry ground along a jagged, shattered border that straddles their shared
// hex edge; the dry side draws its part of it.
#ifdef iceFlag
// ICE_SURFACE: R surface height, G roughness, B cracks and bubbles, A cloudy ice. ICE_FLOES, baked for ICE_FLOE_REPEAT metres:
// R joints, G where snow settles first; for a broken border, B the cracks between its shards and A each shard's value, flat up to
// its edge.
#ifdef roadCoatFlag
// Ice on a road coat takes no other texture unit: the road arrays hold its maps after the road materials'.
#define ICE_COLORS u_roadColors
#define ICE_MAPS u_roadData
// ROAD_ICE_LAYERS
#else
// FULL_SIZE_MAPS
#define ICE_COLORS u_fullSizeColor
#define ICE_MAPS u_fullSizeData
// FULL_SIZE_ICE_LAYERS
#endif
const float ICE_FLOE_REPEAT = 102.0;
const float ICE_SNOW_LINE = .435;
// Turned so that neither the wind's streaks nor the repeat run along the board's axes.
const mat2 ICE_FLOE_TURN = mat2(.94, -.34, .34, .94);
// The ground that shows through land ice's bare interior, where its own shader does not run.
const vec3 ICE_GROUND = vec3(.085, .10, .105);
// 1 land ice, 2 detected thin black ice, 3 floating lake slab; 4 dry ground beside land ice, 5 paved ground beside
// land or black ice, which draw their side of the shared border; 6 solid frozen waterfall curtains and icicles.
#ifndef VK_BOARD
#ifdef ICE_MODE
// Floating slabs and waterfalls: whole draw-uniform paths disappear at compilation, as they need no land borders or base
// shading. The modes on the ground share programs (GpuIceShader.variant), which hold no slab; land ice's holds no black ice.
const float u_iceMode = ICE_MODE;
#else
uniform float u_iceMode;
#endif
uniform float u_iceMetre;
// GpuAssets.coverage of the sheet's maps: a wider texture repeats less often at the same texel density.
uniform float u_iceCoverage;
uniform float u_iceLevel;      // world units per level
uniform float u_iceWaterline;  // world units from a water hex's level down to its surface
uniform float u_iceNormals;
uniform vec2 u_iceBoard;       // the per-hex texture's size where any hex shows ice, else zero
#endif

// Linear albedos. Clear ice returns almost no light of its own over deep water; wind-packed snow and the grey
// refrozen slush in the joints between floes scatter it.
const vec3 ICE_DEEP = vec3(.012, .034, .048);
const vec3 ICE_BARE = vec3(.40, .50, .56);
const vec3 ICE_SNOW = vec3(.84, .88, .91);
const vec3 ICE_JOINT = vec3(.46, .54, .59);

// The normal map is baked for the unturned 24 m field. A transformed sample needs the inverse basis change and
// the matching gradient scale, including the anisotropic wind stretch. Offsets only change the sampled position.
vec3 iceMappedNormal(vec2 uv, mat2 transform, vec2 dx, vec2 dy) {
    vec3 normal = (textureGrad(ICE_MAPS, vec3(uv, ICE_NORMAL), dx, dy).xyz * 255.0 - 128.0) / 127.0;
    return normalize(vec3(transpose(transform) * normal.xy, normal.z));
}

// The shared 64² noise with smoothed cells, texels the given spacing in metres apart. The base level avoids mip
// selection jumps at the cell borders; the fields are broad enough not to alias.
vec3 iceNoise(vec2 metres, float spacing, vec2 offset) {
    vec2 texel = metres / spacing + offset, cell = floor(texel), f = fract(texel);
    return textureLod(u_surfaceNoise, rainNoiseAt((cell + f * f * (3.0 - 2.0 * f) + .5) / 64.0), 0.0).rgb;
}

// The border of the iced area, from the per-hex texture, in metres: x is signed to the border shared with dry
// neighbours at this level, which draw their side of it (positive in the ice); y is to ground that cannot (water,
// another level); z is 1 where the nearest ice is thin black ice. Beneath the surface of the water hex a point lies
// in, ice has no footing: x is then far outside. A dry point measures to the ice it borders (fringe), which is
// frozen land, or black ice as well for paved ground (glazed); a frozen lake ends at its own shore.
vec3 iceBorder(vec2 world, float z, bool fringe, bool glazed) {
    if (u_iceBoard.x < 1.0) return vec3(1e4, 1e4, 0.0);
    const float width = 30.0, height = 30.0 * BOARD_HEX.y / BOARD_HEX.x;
    int column = int(floor(world.x / (width * .75)));
    // B bit 7 of a cell's texel: the CPU proved all it can reach frozen land at one level (GpuBiomeSurface): no border near.
    ivec2 iceCell = ivec2(column, int(floor(-world.y / height - mod(float(column), 2.0) * .5)));
    if (all(greaterThanEqual(iceCell, ivec2(0))) && all(lessThan(iceCell, ivec2(u_iceBoard)))
          && (int(boardHex(iceCell).b * 255.0 + .5) & 128) != 0) {
        return vec3(1e4, 1e4, 0.0);
    }
    float ownDistance = 1e4;
    ivec2 owner = ivec2(-1);
    // Find the support geometrically, then stream the neighbours instead of retaining four nine-element arrays.
    for (int i = 0; i < 9; i++) {
        int x = column + i / 3 - 1;
        int y = int(floor(-world.y / height - mod(float(x), 2.0) * .5)) + i % 3 - 1;
        if (x < 0 || y < 0 || float(x) >= u_iceBoard.x || float(y) >= u_iceBoard.y) continue;
        float distance = biomeHexDistance(world - boardHexCenter(x, y));
        if (distance < ownDistance) { ownDistance = distance; owner = ivec2(x, y); }
    }
    vec4 support = owner.x >= 0 ? boardHex(owner) : vec4(0.0);
    float own = owner.x >= 0 ? support.a * 255.0 - 64.0 : 1e4;
    // Low G alone is the aqueous palette: higher bits are coverage metadata.
    bool ownWet = (int(support.g * 255.0 + .5) & 15) != 0 || (int(support.b * 255.0 + .5) & 3) == 2;
    if (ownWet && z < own * u_iceLevel - u_iceWaterline) return vec3(-1e4, -1e4, 0.0);
    float ice = 1e4, soft = 1e4, hard = 1e4, glaze = 0.0;
    for (int i = 0; i < 9; i++) {
        int x = column + i / 3 - 1;
        int y = int(floor(-world.y / height - mod(float(x), 2.0) * .5)) + i % 3 - 1;
        if (x < 0 || y < 0 || float(x) >= u_iceBoard.x || float(y) >= u_iceBoard.y) continue;
        vec4 tile = boardHex(ivec2(x, y));
        int kind = int(tile.b * 255.0 + .5) & 3;
        float level = tile.a * 255.0 - 64.0;
        float distance = biomeHexDistance(world - boardHexCenter(x, y));
        bool wet = (int(tile.g * 255.0 + .5) & 15) != 0 || kind == 2;
        bool iced = fringe ? (kind == 1 || glazed && kind == 3) && level == own : kind != 0;
        if (iced) {
            if (distance < ice) { ice = distance; glaze = kind == 3 ? 1.0 : 0.0; }
        } else if (fringe || !wet && level == own) {
            soft = min(soft, distance);
        } else {
            hard = min(hard, distance);
        }
    }
    return vec3(.5 * (soft - ice), .5 * (hard - ice), glaze);
}

#ifndef VK_BOARD
// Shared by the full sheet and open leads. Keeping one optical response lets each material skip fields it does not
// use without changing the light, reflection, shadows or the reflection/transmission energy split.
void iceOptics(vec3 normal, vec3 geometric, float roughness, vec3 f0, out vec3 lit, out vec3 reflection, out vec3 sheen,
      out float fresnel) {
    vec3 ambient = vec3(1.0), direct = vec3(0.0);
    sheen = vec3(0.0);
    vec3 view = -viewDirection();
    normal = shadingNormal(normal, geometric, view);
    roughness = antialiasedRoughness(roughness, surfaceVariance);
#ifdef lightingFlag
#ifdef analyticSkyFlag
    ambient = skyLight(normal, GROUND_ALBEDO);
#else
    ambient = skyLight(normal, GROUND_ALBEDO) + lavaIrradiance(v_cloudPosition, normal);
#endif
#if numDirectionalLights > 0
#if defined(simpleShadowFlag) && defined(shadowMapFlag)
    // One bilinear comparison, as Medium's ground.
    float visibility = shadowVisibility(shadowSingle(v_cloudPosition));
#else
    float visibility = surfaceVisibility();
#endif
    vec3 sun = u_dirLights[0].color * visibility;
    direct = sun * max(0.0, dot(normal, -u_dirLights[0].direction));
    sheen = sun * float(dot(geometric, -u_dirLights[0].direction) > 0.0)
          * surfaceReflectance(normal, -u_dirLights[0].direction, view, roughness, f0);
#endif
#ifdef cloudShadowFlag
    float cloudLight = cloudTransmission(v_cloudPosition);
    direct *= cloudLight;
    sheen *= cloudLight;
#endif
#endif
    lit = ambient + direct;
    vec3 albedo = specularAlbedo(max(0.0, dot(view, normal)), roughness, f0);
    fresnel = albedo.r;
#if defined(lightingFlag) && defined(analyticSkyFlag)
    // Snow reflects its face's sky; polished ice the sky along its reflection, whatever may hide it.
    reflection = roughness > .5 ? faceSky * albedo : environmentRadiance(reflect(-view, normal), clamp(roughness, MIN_ROUGHNESS, 1.0),
          environmentGround(GROUND_ALBEDO), ambient) * albedo;
#elif defined(lightingFlag)
    reflection = skyReflection(normal, view, roughness, f0, GROUND_ALBEDO, environmentGround(GROUND_ALBEDO), ambient);
#else
    reflection = environmentSpecular(normal, view, roughness, f0, GROUND_ALBEDO * lit, ambient);
#endif
}

#endif

// A cascade grows in vertical rivulets, unlike a lake's horizontal floes. Geometry supplies its rounded columns and
// hanging icicles; these stationary fields add trapped bubbles, frosted ribs and polished blue ice between them.
// Reuse the lake's maps and optical response, including the scene's actual sun, shadows and environment reflection.
vec3 iceCascade(vec3 worldDx, vec3 worldDy, vec2 dx, vec2 dy) {
    vec3 geometric = visibleFace(worldDx, worldDy, -viewDirection());
    vec3 face = normalize(v_normal);
    vec3 world = v_cloudPosition / u_iceMetre;
    // Authored once with the retained geometry: crest arc length and actual downward path length.
    vec2 uv = v_diffuseUV / u_iceCoverage, uvDx = dx / u_iceCoverage, uvDy = dy / u_iceCoverage;
    // Deliberately retain the broad, world-anchored frost field across the separate closed-surface charts.
    vec2 along = vec2(.79, .61);
    vec4 properties = textureGrad(ICE_MAPS, vec3(uv, ICE_SURFACE), uvDx, uvDy);
    vec3 veins = iceNoise(vec2(dot(world.xy, along), world.z * .09), .65, vec2(18.7, 6.3));
    // The fade follows the texel footprint, which a wider texture keeps at the same density.
    float detail = 1.0 - smoothstep(.008, .08, max(length(uvDx), length(uvDy)) * u_iceCoverage);
    // Crest coordinates span 3.5 m per unit. Freeze broad columns with narrower channels along
    // their sides. Sample both flanks so the brighter rib and its highlight describe one shape.
    float pixelHeight = max(abs(worldDx.z), abs(worldDy.z)) / u_iceMetre;
    float footprint = max(3.5 * max(abs(dx.x), abs(dy.x)), .06 * pixelHeight);
    float ribs = 1.0 - smoothstep(.08, .34, footprint);
    float grooves = 1.0 - smoothstep(.02, .11, footprint);
    vec2 column = vec2(v_diffuseUV.x * 3.5 + .065 * (veins.g - .5), world.z * .060);
    vec3 left = iceNoise(column - vec2(.085, 0.0), .235, vec2(9.3, 5.7));
    vec3 right = iceNoise(column + vec2(.085, 0.0), .235, vec2(9.3, 5.7));
    vec3 ridge = .5 * (left + right) - .5;
    vec3 flute = iceNoise(column * vec2(1.0, 2.4) + .055 * ridge.yz, .077, vec2(17.5, 32.8)) - .5;
    vec3 crust = iceNoise(vec2(column.x + .12 * ridge.g, world.z * .75), .116, vec2(4.1, 27.0)) - .5;
    float spray = 1.0 - smoothstep(.04, .15, max(footprint, .75 * pixelHeight));
    float relief = (ridge.r + .46 * ridge.b) * ribs + .44 * grooves * flute.r + .38 * spray * crust.g;
    float bubbles = properties.b * detail;
    float coating = veins.x * .46 + properties.a * .22 + .20 + .60 * relief;
    float rime = smoothstep(.27, .69, coating);
    // Snow settles on upward shelves; the vertical faces retain glazed ribs instead of lake-shaped snow patches.
    float frost = clamp(rime * .78 + bubbles * .3 + smoothstep(.25, .8, face.z) * .75, 0.0, 1.0);
    vec3 normal = face;
    if (u_iceNormals * max(detail, ribs) > .001) {
        float determinant = uvDx.x * uvDy.y - uvDx.y * uvDy.x;
        if (abs(determinant) > 1e-10) {
            vec3 tangent = (worldDx * uvDy.y - worldDy * uvDx.y) / determinant;
            vec3 bitangent = (worldDy * uvDx.x - worldDx * uvDy.x) / determinant;
            tangent -= face * dot(face, tangent);
            if (dot(tangent, tangent) > 1e-10) {
                tangent = normalize(tangent);
                vec3 perpendicular = cross(face, tangent);
                bitangent = dot(perpendicular, bitangent) < 0.0 ? -perpendicular : perpendicular;
                vec3 mapped = iceMappedNormal(uv, mat2(1.0), uvDx, uvDy);
                vec2 slope = mapped.xy * detail * mix(.32, .65, frost);
                slope.x += dot(left.rb - right.rb, vec2(1.3, .60)) * ribs + flute.g * .68 * grooves;
                slope.y += flute.b * .18 * grooves + .29 * spray * crust.r;
                normal = normalize(face + (tangent * slope.x + bitangent * slope.y) * u_iceNormals);
            }
        }
    }
    float roughness = mix(.10 + .14 * properties.g, .58, frost);
    roughness = mix(roughness, max(roughness, .24), 1.0 - detail);
    vec3 lit, reflection, sheen;
    float fresnel;
    iceOptics(normal, geometric, roughness, vec3(.018), lit, reflection, sheen, fresnel);
    vec3 blue = mix(vec3(.12, .36, .46), vec3(.46, .69, .76), veins.y + .42 * ridge.r * ribs);
    float occlusion = .86 + .14 * smoothstep(-.33, .15, relief);
    vec3 scattering = materialReflectance(mix(blue, ICE_SNOW, frost)) * occlusion;
    float bodyAlpha = mix(.82, .99, frost);
    float alpha = fresnel + (1.0 - fresnel) * bodyAlpha;
    fragColor.a = alpha;
    return scattering * lit * bodyAlpha * (1.0 - fresnel) + reflection + sheen;
}

// Floating modes return premultiplied linear radiance; opaque land/glaze compose their support here. Land ice has measured its
// border already when measured says so; interior means no ground ran beneath this point.
vec3 iceFinish(vec3 underlying, vec3 worldDx, vec3 worldDy, vec3 border, bool measured, bool interior) {
    vec3 geometric = visibleFace(worldDx, worldDy, -viewDirection());
    vec3 face = normalize(v_normal);
#ifdef ICE_COAT
    // The bed rounds down under the sheet. On the level lip the ice continues flat,
    // independent of the terrain's smoothed bank normals.
    if (interior && v_diffuseUV.y > .5) {
        float levelLip = smoothstep(.42, .72, face.z)
              * (1.0 - smoothstep(1.0, 2.0, v_diffuseUV.x * u_iceMetre / u_iceWaterline));
        face = normalize(mix(face, vec3(0.0, 0.0, 1.0), levelLip));
    }
#endif
#if defined(VK_BOARD) && !defined(ICE_COAT)
    const float slab = 1.0;
#elif defined(ICE_MODE)
    float slab = step(2.5, u_iceMode) * (1.0 - step(3.5, u_iceMode));
#else
    const float slab = 0.0;
#endif
    bool fringe = u_iceMode > 3.5;
#ifdef ICE_LAND
    float thin = 0.0;
    const bool glazed = false;
#else
    float thin = step(1.5, u_iceMode) * (1.0 - step(2.5, u_iceMode));
    bool glazed = u_iceMode > 4.5;
#endif
    bool lead = slab > .5 && v_color.r < .5;
    vec2 world = v_cloudPosition.xy / u_iceMetre;
    vec2 metres = vec2(world.x, -world.y), uv = metres / (24.0 * u_iceCoverage);
    // The caller captured derivatives before the supporting surface's road/scar coverage discard.
    vec2 metresDx = vec2(worldDx.x, -worldDx.y) / u_iceMetre;
    vec2 metresDy = vec2(worldDy.x, -worldDy.y) / u_iceMetre;
    vec2 uvDx = metresDx / (24.0 * u_iceCoverage), uvDy = metresDy / (24.0 * u_iceCoverage);
    float pixel = max(length(abs(metresDx) + abs(metresDy)), 1e-4);
    // Snow and ice cover ground up to steep banks; a slab's own cut edges are ice as well.
    float coverage = max(slab, smoothstep(.2, .45, face.z));
    if (coverage <= 0.0) { return underlying; }
    // Shift the fracture pattern and snow drifts together over several floes. Derivatives stay bounded
    // at the noise-cell edges and the ice on land and water follows a single continuous field.
    vec3 broad = iceNoise(metres, 32.0, vec2(9.3, 41.7));
    // Shift the fine glaze separately from the larger plates. The slow change of phase across
    // each broad cell breaks the repeating pattern without moving the land/water join.
    uv += (broad.zx - .5) * .27 / u_iceCoverage;
    vec2 drift = metres + 5.5 * (broad.yz - .5);
    vec4 floes = textureGrad(ICE_MAPS, vec3(ICE_FLOE_TURN * drift / ICE_FLOE_REPEAT, ICE_FLOES),
          ICE_FLOE_TURN * metresDx / ICE_FLOE_REPEAT, ICE_FLOE_TURN * metresDy / ICE_FLOE_REPEAT);
    // How far inside the ice a point on land lies, the ice's thickness there, and its broken edge.
    float inside = 1e4, thickness = 1.0, rim = 0.0, shattered = 0.0;
    vec2 tilt = vec2(0.0);
    if (slab < .5) {
        if (!measured) { border = iceBorder(world, v_cloudPosition.z, fringe, glazed); }
        if (fringe) { thin = border.z; }
        const float maximumJag = 5.0;
        if (min(border.x + maximumJag, border.y - .4) <= -1.2 - pixel) return underlying;
        if (min(border.x - maximumJag, border.y - maximumJag - .4) >= max(5.0, .12 + pixel)) {
            inside = 5.0;
        } else {
            // The border runs jaggedly either side of the hex edge, along the map's shards. Where the far side cannot draw
            // its part, the ice breaks off short instead.
            // Cracks open between the shards toward the broken edge and close a few metres in; along them the ice retreats.
            float near = 1.0 - smoothstep(1.0, 5.0, min(border.x, border.y));
            float jag = 3.6 * (2.0 * floes.a - 1.0);
            inside = min(border.x - jag, border.y - abs(jag) - .4);
            shattered = near * smoothstep(.35, .65, floes.b);
            coverage *= smoothstep(-pixel, pixel, inside) * (1.0 - shattered);
            if (coverage <= 0.0) {
                // Meltwater darkens the ground just off the ice.
                float wet = (1.0 - smoothstep(0.0, 1.2 + pixel, -inside)) * (1.0 - thin);
#ifdef VK_BOARD
                fragColor.a = .22 * wet;
#endif
                return underlying * (1.0 - .22 * wet);
            }
            thickness = smoothstep(0.0, 5.0, inside);
            // Fracture faces at the edge catch the light; each shard leans its own way.
            rim = max(1.0 - smoothstep(0.0, .12 + pixel, inside), near * smoothstep(.1, .35, floes.b) * .6);
            tilt = vec2(floes.a - .5, fract(floes.a * 7.0) - .5) * .16 * (1.0 - thickness);
        }
    }
    vec2 footprint = max(abs(uvDx), abs(uvDy));
    // Shading LOD follows projected texel footprint; mipmaps filter every map with the same derivatives.
    float detail = 1.0 - smoothstep(.006, .07, max(footprint.x, footprint.y) * u_iceCoverage);
    vec4 properties = textureGrad(ICE_MAPS, vec3(uv, ICE_SURFACE), uvDx, uvDy);
    if (lead) {
        // Leads use only cloudy slush and the unperturbed face.
        vec3 lit, reflection, sheen;
        float fresnel;
        iceOptics(face, geometric, MIN_ROUGHNESS, vec3(.02037), lit, reflection, sheen, fresnel);
        float slush = .056 + .42 * smoothstep(.34, .79, properties.a * .59 + floes.g * .41);
        vec3 water = mix(ICE_DEEP * lit, ICE_BARE * lit * .8, slush);
        float alpha = mix(.86, .95, slush);
        fragColor.a = alpha;
        return water * alpha * (1.0 - fresnel) + reflection + sheen * (1.0 - slush);
    }
    float cloudy = clamp(properties.a * mix(.3, .9, floes.g), 0.0, 1.0);
    if (slab > .5 && face.z < .5) {
        // A cut face exposes the sheet's ice, not its snow cover.
        float roughness = clamp(properties.g, MIN_ROUGHNESS, 1.0);
        roughness = mix(roughness, max(roughness, .22), 1.0 - detail);
        vec3 lit, reflection, sheen;
        float fresnel;
        iceOptics(face, geometric, roughness, vec3(.018), lit, reflection, sheen, fresnel);
        vec3 edge = mix(vec3(.42, .70, .76), ICE_SNOW, .25 + .4 * cloudy) * lit;
        fragColor.a = .94;
        return fragColor.a * (edge * (1.0 - fresnel) + reflection + sheen);
    }
    // Fine wind-packed powder follows the drifts. Filter out the narrow streaks as their
    // projected size approaches one pixel. The noise is fixed in world space.
    vec3 grain = vec3(0.0);
    if (pixel < .30 && thin < .5) {
        vec2 streaks = (ICE_FLOE_TURN * drift) * (vec2(3.35, 6.35) / 64.0);
        grain = (textureLod(u_surfaceNoise, rainNoiseAt(streaks), 0.0).rgb - .5)
              * (1.0 - smoothstep(.066, .30, pixel));
    }
    float margin = slab * (1.0 - v_color.a);
    float snow = 0.0, depth = 0.0, joint = 0.0;
    // Thin black ice has exactly zero snow and joints.
    if (thin < .5) {
        // Thin ice at a broken edge carries less snow.
        // A broad field moves the snow line, so that no two repeats of the map look alike.
        // The packed height and cloudy inclusions break up the feathered tips of the drifts. The same
        // mip footprint as the cracks keeps the snow still as the camera moves away.
        float crust = (.56 * properties.r + .44 * properties.a - .465) * detail;
        float line = ICE_SNOW_LINE + .006 + (broad.x - .5) * .20 + .39 * crust + .095 * grain.z;
        float spread = .056 + min(.077, .036 * pixel);
        snow = (1.0 - .6 * margin) * mix(.3, 1.0, thickness) * smoothstep(line - spread, line + spread, floes.g);
        depth = clamp(.68 + (floes.g - ICE_SNOW_LINE) * 1.18 + (broad.y - .5) * .25 + .45 * crust, .35, 1.0);
        // Snow partly buries the joints; toward open water they open.
        joint = floes.r * (1.0 - .38 * snow * smoothstep(.6, .9, depth));
        joint = max(joint, margin * floes.r);
        joint *= .72 + .42 * broad.z;
    }
    // The green sheet channel distinguishes ice that formed in vacuum from snow-covered winter ice.
    // UV runs across and down the former current. Bubbles stretch into filaments down the chute,
    // then collect along broken wave fronts in the runout. All fields are fixed in metres.
    bool frozenRiver = slab > .5 && v_color.g < .5;
    vec2 ripple = vec2(0.0);
    float foam = 0.0;
    if (frozenRiver) {
        float rush = clamp(1.0 - v_color.b, 0.0, 1.0);
        vec3 flow = iceNoise(metres, 2.4, vec2(27.1, 6.4)) - .5;
        vec3 chop = iceNoise(metres + .55 * flow.xy, .53, vec2(4.7, 17.3)) - .5;
        float fine = 1.0 - smoothstep(.055, .34, pixel);
        if (rush > .001) {
            vec2 run = v_diffuseUV;
            float toe = smoothstep(1.2, 8.0, run.y);
            // The centre of a breaking wave outruns its margins. Bend the front around water trapped at the banks.
            run.y += .08 * run.x * run.x + 1.9 * flow.z + .45 * chop.r;
            run.x = run.x / (1.0 + .42 * toe) + .75 * flow.x + .16 * chop.g;
            vec3 strands = iceNoise(run * vec2(1.0, .17), .30, vec2(9.6, 27.9)) - .5;
            vec3 fronts = iceNoise(run * vec2(.43, 1.0), .87, vec2(31.2, 19.3)) - .5;
            vec3 beads = iceNoise(run * vec2(1.1, .57) + .08 * strands.xy, .14, vec2(17.7, 14.8)) - .5;
            float crest = 1.0 - smoothstep(.023, .18, abs(fronts.g + .12 * chop.b + .21 * fine * beads.x));
            float lip = crest * smoothstep(-.33, .14, fronts.r + .35 * flow.y);
            float air = .52 * strands.r + .31 * chop.g + .22 * flow.x + fine * (.42 * beads.g + .21 * grain.z);
            float spray = smoothstep(.03, .32, air + .12 * toe);
            float beadsAtLip = smoothstep(.22, .46, beads.z + .24 * strands.x);
            foam = rush * clamp(.80 * lip + .86 * spray + .21 * toe + .12 * cloudy
                  + fine * .40 * beadsAtLip, 0.0, 1.0);
            ripple = rush * (.16 * fronts.xy + fine * (.16 * strands.yz + .15 * chop.xy + .10 * beads.xy));
        }
        float rime = smoothstep(.49, .8, floes.g + .22 * flow.z + .12 * chop.x);
        snow = mix(.38 * rime + .24 * snow, 1.0, foam);
        depth = mix(.68, 1.0, foam);
        joint *= .49 * (1.0 - rush);
        ripple += fine * (.075 * flow.xy + .064 * chop.xy);
    }
    float cracks = properties.b * detail * (1.0 - snow);
    vec3 normal = face;
    if (detail * u_iceNormals > .001 && face.z > .5) {
        // Polished bare ice undulates gently, snow more softly; shards at a broken edge lean each their own way.
        vec3 micro = iceMappedNormal(uv, mat2(1.0), uvDx, uvDy);
        vec3 tangent = normalize(vec3(face.z, 0.0, -face.x));
        micro.xy = (micro.xy + grain.xy * (.028 * snow)) * detail * mix(.68, 1.05, snow) + tilt;
        normal = normalize(tangent * micro.x - cross(face, tangent) * micro.y + face * micro.z);
        if (frozenRiver) { normal = normalize(normal + vec3(ripple, -dot(ripple, face.xy) / face.z)); }
    }
    float roughness = mix(mix(.06, .22, cloudy), .8, snow * depth);
    if (frozenRiver) {
        float broken = clamp(2.6 * length(face.xy) + (1.0 - v_color.b), 0.0, 1.0);
        roughness = max(roughness, .27 + .20 * broken + .09 * grain.g);
    }
    roughness = mix(roughness, max(roughness, .22), 1.0 - detail);
    vec3 lit, reflection, sheen;
    float fresnel;
    iceOptics(normal, geometric, roughness, vec3(.018), lit, reflection, sheen, fresnel);
    vec3 tint = textureGrad(ICE_COLORS, vec3(uv, ICE_COLOR), uvDx, uvDy).rgb;
    tint /= max(dot(tint, vec3(.333)), .05);
    vec3 bare = materialReflectance(ICE_BARE * mix(vec3(1.0), tint, .44) * (.91 + cloudy * .54)
          + vec3(.69) * cracks);
    if (frozenRiver) { bare *= mix(vec3(.28, .64, .74), vec3(1.0), .5 * cloudy + .5 * foam); }
    // Snow grain from the depth's streaks and the ice's height field.
    vec3 snowColor = materialReflectance(mix(ICE_BARE, ICE_SNOW, depth)
          * (.89 + .28 * (depth - .5) + .52 * (properties.r - .5) + .19 * grain.x));
    if (slab > .5) {
        // Over the already-drawn bed and water: bare ice scatters part of the light and darkens what it transmits;
        // snow and slush replace it; open leads show the water; reflection takes over at grazing angles.
        float bareAlpha = min(1.0, .46 + .38 * cloudy + .44 * cracks);
        vec3 body = mix(mix(ICE_DEEP, bare, .8) * lit * bareAlpha, snowColor * lit, snow);
        float bodyAlpha = mix(bareAlpha, 1.0, snow);
        float jointAlpha = mix(.85, .1, margin);
        body = mix(body, mix(ICE_DEEP, ICE_JOINT, 1.0 - margin) * lit * jointAlpha, joint);
        bodyAlpha = mix(bodyAlpha, jointAlpha, joint);
        float alpha = fresnel + (1.0 - fresnel) * bodyAlpha;
        fragColor.a = alpha;
#if defined(VK_BOARD) && !defined(ICE_COAT)
        if (alpha < .999) {
            // The camera may see an adjacent hex through the ice. Tint the whole ray once here. The frozen
            // bank rises to meet the slab, so fade to the land ice's support in the last few centimetres.
            float z = texelFetch(u_depth, ivec2(gl_FragCoord.xy), 0).r;
            float levels = z > 0.0 ? submergedDepth(towardEye(v_cloudPosition), z) : 8.0;
            waterCoast = 0.0;
            // Far sheets have no bed. Do not transmit sky colour through them.
            vec3 bed = z > 0.0 ? incident(gl_FragCoord.xy) * waterBedTint(0.0, levels) : vec3(0.0);
            float glazing = .45 + .25 * cloudy;
            vec3 footing = mix(ICE_GROUND * vec3(.55, .63, .7), bare, glazing);
            vec3 shoal = mix(mix(footing, snowColor, snow), ICE_JOINT, joint) * lit;
            body = mix(shoal, body + (1.0 - bodyAlpha) * bed, smoothstep(.04, .32, levels));
            fragColor.a = 1.0;
        }
#endif
        return body * (1.0 - fresnel) + reflection + sheen;
    }
    // Land ice and glaze over their support: the ground shows darker and cooler beneath bare ice, and more plainly where the
    // ice thins toward a broken edge. Deep inside it no ground ran: a flat tone stands for it.
#ifdef VK_BOARD
    // Ease from the shaded bank to the opaque core over the first metres inside a continuous sheet.
    float core = interior ? smoothstep(1.4, 8.5, min(border.x, border.y - .4)) : 0.0;
    vec3 ground = ICE_GROUND * lit * core;
#else
    vec3 ground = interior ? ICE_GROUND * lit : underlying;
#endif
    vec3 beneath = ground * mix(vec3(.55, .63, .70), vec3(.80, .85, .88), thin);
    float glazing = mix(.45 + .25 * cloudy, .08 + .3 * cracks, thin) * mix(.35, 1.0, thickness);
    vec3 glaze = mix(beneath, bare * lit, glazing);
    vec3 body = mix(mix(glaze, snowColor * lit, snow), ICE_JOINT * lit, joint);
    body = mix(body, ICE_SNOW * lit, rim * .35 * (1.0 - thin * .6));
    vec3 iced = body * (1.0 - fresnel) + reflection + sheen;
#ifdef VK_BOARD
    // A second pass has already shaded the real support. Keep its transmitted fraction in the framebuffer.
    float transmission = mix(.63, .85, thin) * (1.0 - glazing) * (1.0 - snow) * (1.0 - joint)
          * (1.0 - rim * .35 * (1.0 - thin * .6)) * (1.0 - fresnel);
    fragColor.a = coverage * (1.0 - transmission * (1.0 - core));
    return iced * coverage;
#else
    return mix(ground, iced, coverage);
#endif
}
#endif

#ifndef VK_BOARD
void main() {
#ifdef iceFlag
    // Capture before iceBaseSurface can discard a road-mask fragment.
    vec3 worldDx = dFdx(v_cloudPosition), worldDy = dFdy(v_cloudPosition);
    vec3 iceFace = normalize(v_normal);
    float iceVariance = normalVariance(dFdx(iceFace), dFdy(iceFace));
    surfaceVariance = iceVariance;
#ifdef ICE_MODE
    if (u_iceMode > 5.5) {
        fragColor.rgb = iceCascade(worldDx, worldDy, dFdx(v_diffuseUV), dFdy(v_diffuseUV));
        return;
    }
#endif
    // Floating slabs replace both RGB and alpha in every optical path. Their ordinary ground material has no
    // discard or depth side effects: computing its maps, rain response and lighting would only discard the result.
    // Land and black ice still need their actual underlying surface for transmission and the broken border.
    vec3 iceBorderHere = vec3(0.0);
    bool iceMeasured = false, iceInterior = false;
#ifdef ICE_MODE
    if (u_iceMode > 2.5 && u_iceMode < 3.5) fragColor = vec4(0.0, 0.0, 0.0, 1.0);
    else
#endif
    {
#if !defined(roadCoatFlag) && !defined(SURFACE_SCARS)
        // Well inside land ice on a flat top, nothing of the ground below shows but a tone: its whole shader is spared.
        if (u_iceMode < 1.5 && iceFace.z > .45) {
            iceBorderHere = iceBorder(v_cloudPosition.xy / u_iceMetre, v_cloudPosition.z, false, false);
            iceMeasured = true;
            iceInterior = min(iceBorderHere.x, iceBorderHere.y - .4) > 10.5;
        }
#endif
        if (iceInterior) fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        else iceBaseSurface();
    }
    // The coat's own normal, not the variance of the support's maps.
    surfaceVariance = iceVariance;
    fragColor.rgb = iceFinish(fragColor.rgb, worldDx, worldDy, iceBorderHere, iceMeasured, iceInterior);
#ifdef GROUND_DAMAGE_TILE
    // The same deposit coverage as the ground below; ice keeps its existing optical layer.
    fragColor.rgb *= 1.0 - .9 * scorchCoverage(groundScorchAt(v_cloudPosition.xy));
#endif
#else
    iceBaseSurface();
#endif
#ifdef SURFACE_SCARS
    maskSurfaceScar(fragColor);
#endif
}
#endif
