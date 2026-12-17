// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;
layout(location=2) out vec2 texCoord;
layout(location=3) out vec4 tint;
layout(location=4) flat out vec4 surface;
#ifdef CRYSTAL_PASS
layout(location=8) out vec3 crystalLocal;
layout(location=10) flat out vec4 crystalFrame;
#endif
#ifdef SOIL_PASS
layout(location=8) out vec4 bankProfile;
layout(location=10) out vec4 lowerCover;
#endif
#if !defined(SHADOW_PASS) || defined(VK_BOARD)
layout(location=12) in vec4 recordData;
#endif
#ifdef CAMERA_DEPTH
layout(location=7) flat out float v_levelDissolve;
#elif !defined(SHADOW_PASS)
layout(location=1) in vec3 normal;
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=5) flat out uint objectID;
layout(location=6) out vec3 lightPosition;
layout(location=7) flat out float v_levelDissolve;
#ifdef VK_BOARD
layout(location=9) flat out int surfaceOwner;
#if !defined(SOIL_PASS) && !defined(CRYSTAL_PASS)
layout(location=8) out float portalDepth;
layout(location=10) flat out vec2 stoneTurn;
#endif
#endif
#endif
#if defined(VK_BOARD) && !defined(SOIL_PASS) && !defined(LIQUID_PASS)
#define CROWN_WIND
layout(location=13) in vec4 crownWavesData;
#endif
#if defined(VK_BOARD) && !defined(SHADOW_PASS) && !defined(CAMERA_DEPTH) && !defined(LIQUID_PASS)
layout(location=12) flat out vec2 structure;
#endif
INSTANCE_PLACE
invariant gl_Position;
void main() {
#ifdef FADE_PASS
    // An indirect model draw can contain a trunk and leaves. Only authored fade triangles need a replay.
    if (material.z <= 1.0) { gl_Position = vec4(0.0, 0.0, -1.0, 1.0); return; }
#endif
#ifdef CROWN_WIND
    precise vec3 placed = boardPoint(place, turn, crownWavesData, recordData, position);
#else
    precise vec3 placed = placePoint(place, turn, position);
#endif
    vec4 p = vec4(placed, 1.0);
#ifdef CROWN_WIND
    // Camera and light compact the same travelling wind at the foot of each living plant.
    vec2 shear = vec2(0.0);
    vec2 lean = vec2(recordData.x - 1.0, recordData.w);
    vec4 waves = crownWavesData;
    mat3 rotation;
    bool tipped = recordData.x >= 2.0;
    if (tipped) { rotation = crownRotation(recordData, waves, lean); }
    if (recordData.x > .5 && waves.z > 0.0) {
        vec3 local = placeTurn(turn, position * placeScale(place, turn));
        float tip = material.y == -2.0 || material.y == -3.0 ? branchTip(uv.y, material.y == -3.0) : 0.0;
        p.xyz += crownOffset(local, lean, waves, tip, shear);
    }
    if (tipped) { p.xyz = place.xyz + rotation * (p.xyz - place.xyz); }
#endif
#ifdef WATER_PASS
    p.z += waveLift(p, material, color, uv);
#elif defined(LIQUID_PASS)
    p.z += waveLift(p, material, color);
#endif
    vec3 light = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    texCoord = uv;
#ifdef CRYSTAL_PASS
    // Each instanced volume stays in its small local frame, even on the far side of a large board.
    crystalLocal = position;
    crystalFrame = vec4(turn.xy, place.w, turn.z);
#ifdef CROWN_WIND
    if (fullPose(recordData)) {
        crystalLocal = linearPose(place, turn, crownWavesData, recordData) * position;
        crystalFrame = vec4(1.0, 0.0, 1.0, 1.0);
    }
#endif
#endif
    tint = color;
#ifdef SOIL_PASS
    // Decode before interpolation. Keep the distance from the toe across the wall and its adjoining floor.
    bankProfile = vec4(99.0, 0.0, 99.0, 0.0);
    lowerCover = vec4(0.0);
    if (material.w < 0.0 && material.x < 0.0) {
        float tag = material.z;
        float hardness = .5;
        if (uv.x < 0.0) {
            // Unpack the bed before interpolation and leave the rock exposure in texCoord.x.
            float bed = floor((-1.0 - uv.x) * .5);
            texCoord.x += 2.0 * bed;
            hardness = bed / 63.0;
            int lower = int(-2.0 - material.x);
            lowerCover = vec4((ivec4(lower) >> ivec4(0, 6, 12, 18)) & 63) / 63.0;
            bankProfile.w = float(int(-1.0 - material.w) & 63) / 63.0;
        } else if (material.x <= -2.0) {
            // Mixed surfaces project in metres. Use their constant scale slot for authored transitions.
            bankProfile.w = uv.x - 1.0;
            texCoord.x = 1.0 / u_boardScale.z;
        }
        // Positive Y marks the wall. Carry its bed hardness here, keeping height in Z.
        if (tag > 0.0) { bankProfile.xyz = vec3(material.y, 1.0 + hardness, tag - 1.0); }
        else if (tag <= -3.0) {
            // Level ground only needs the adjacent step height, never the wall's lower shares.
            float levels = floor((-3.0 - tag) / 128.0);
            lowerCover.x = levels;
            bankProfile.xyz = vec3(material.y, 0.0, -3.0 - tag - levels * 128.0);
            // Only an impact carries a plateau above the ordinary rim-distance range. Interpolate its signed
            // height in metres over the bowl and ejecta. Clipped stones carry a waterline distance instead.
            if (material.y >= 128.0 && uv.y >= 0.0) {
                float plateau = floor(material.y / 128.0);
                bankProfile.x -= 128.0 * plateau;
                lowerCover.y = (p.z - (plateau - 65.0) * u_boardScale.y) / u_boardScale.z;
            }
        } else {
            float kind = ceil(tag * 2.0) * .5;
            bankProfile.xyz = vec3(material.y, kind, (kind - tag) * 256.0);
        }
    }
    surface = terrainMaterial(material, uv.x);
#else
    surface = material;
#endif
#if defined(VK_BOARD) && !defined(SHADOW_PASS) && !defined(CAMERA_DEPTH) && !defined(LIQUID_PASS)
    // Classic liquid atlas. Keep continuous UVs across the frame boundary for the fragment derivatives.
    if (material.y == -11.0 && material.w >= 0.0 && material.z == 0.0) {
        float frame = floor(fract(u_fallTime * color.z) * floor(material.x));
        float cell = fract(material.x);
        float across = floor(1.0 / cell);
        vec2 center = (vec2(mod(frame, across), floor(frame / across)) + .5) * cell;
        texCoord += fract(u_fallTime * color.xy);
        tint = vec4(center, cell, color.a);
        surface = vec4(.5, 1.75, 0.0, material.w);
    }
#endif
#ifdef CAMERA_DEPTH
    v_levelDissolve = turn.w;
    precise vec4 clip = u_view * p;
#elif defined(SHADOW_PASS)
    precise vec4 clip = vec4(light, 1.0);
#else
    world = p.xyz;
    // Scatter carries a signed brightness variation derived once from the plant's turn.
    if (!fullPose(recordData)) { tint.rgb *= 1.0 + recordData.z; }
#ifdef CROWN_WIND
    if (material.y == -2.0 && material.x >= 0.0 && material.z > 0.0) { tint.rgb *= crownPigment(turn.xy); }
#endif
    // As in GpuTreeInstances, project after placement. Road coats use tint.zw as signed mask UVs.
    if (color.a < 0.0 && material.z == 0.0 && material.w >= 0.0) {
        vec2 way = placeTurn(turn, vec3(uv, 0.0)).xy;
        texCoord = vec2(placed.x, -placed.y);
        if (dot(way, way) >= 1e-8) {
            way = normalize(way);
            if (way.y < -1e-4 || (abs(way.y) <= 1e-4 && way.x < 0.0)) { way = -way; }
            texCoord = vec2(dot(placed.xy, way), placed.x * way.y - placed.y * way.x);
        }
        texCoord /= -color.a;
        tint.a = 1.0;
    }
#ifdef CROWN_WIND
    direction = boardNormal(place, turn, crownWavesData, recordData, normal);
    direction.z -= dot(direction.xy, shear);
    if (tipped) { direction = rotation * direction; }
#else
    direction = placeTurn(turn, normal / placeScale(place, turn));
#endif
#if defined(VK_BOARD) && !defined(LIQUID_PASS)
    structure = vec2(structureInk(recordData), 0.0);
#ifdef CROWN_WIND
    // Static walls borrow the wind lane. Tumbling walls need it for their matrix and have no LOD group.
    if (recordData.x < 0.0) { structure.y = fullPose(recordData) ? recordData.w : crownWavesData.w; }
#endif
#endif
    objectID = uint(recordData.y);
#ifdef VK_BOARD
#if !defined(SOIL_PASS) && !defined(CRYSTAL_PASS)
    // Decode the sub-tag fraction before interpolation (VulkanRoads.portalOffset).
    stoneTurn = turn.xy;
    portalDepth = -96.0;
    if (material.x >= 0.0 && material.w >= 0.0) {
        if (material.z < 0.0) { portalDepth = fract(-64.0 * material.z) * 512.0 - 96.0; }
        else if (material.y == 2.0) { portalDepth = color.g; }
    }
#endif
    // Do not project structure damage onto foliage, road coats or scatter with the same picking ID.
    surfaceOwner = structureInk(recordData) < 0.0 ? -int(objectID)
          : (material.x < 0.0 || material.w < 0.0) ? int(objectID) : 0;
#if defined(CROWN_WIND) && !defined(CRYSTAL_PASS)
    // Static road coats need neither stone rotation nor a structure damage page.
    if (material.z < 0.0 && material.x >= 0.0 && crownWavesData.z > 0.0) {
        stoneTurn = crownWavesData.xy;
        surfaceOwner = int(crownWavesData.z);
    }
#endif
#endif
    lightPosition = light;
    v_levelDissolve = turn.w;
    precise vec4 clip = u_view * p;
#endif
#ifdef VK_BOARD
    clip.y = -clip.y;
#if defined(SHADOW_PASS) && !defined(CAMERA_DEPTH)
    clip.z = (clip.z + clip.w) * 0.5;
#endif
#endif
    gl_Position = clip;
}
