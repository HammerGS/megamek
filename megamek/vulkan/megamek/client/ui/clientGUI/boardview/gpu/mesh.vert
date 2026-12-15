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
layout(location=11) out vec3 v_incident;
layout(location=12) flat out float structurePaint;
// Same buffer as GroundChanges. Bypass its dynamic damage header and address the static part in vec4s.
layout(std430, binding=14) readonly buffer SurfaceValues {
    vec4 damageHeader[6];
    ivec4 lightData[];
};

// Sample the installed lights once at each vertex. Only a source's finite support enters the cell list.
vec3 localIrradiance(vec3 p, vec3 n) {
    ivec2 cell = ivec2(p.xy * vec2(u_lightGrid.z, -u_lightGrid.z) + 1.0);
    if (any(lessThan(cell, ivec2(0))) || any(greaterThanEqual(cell, ivec2(u_lightGrid.xy)))) { return vec3(0.0); }
    int directory = 4 * int(u_lightGrid.w) + cell.y * int(u_lightGrid.x) + cell.x;
    int first = lightData[directory >> 2][directory & 3];
    int last = lightData[(directory + 1) >> 2][(directory + 1) & 3];
    vec4 energy = vec4(0.0);
    vec4 lamps = vec4(0.0);
    for (int i = first; i < last; i++) {
        int record = lightData[i >> 2][i & 3];
        int index = record & 0xffffff;
        vec4 source = intBitsToFloat(lightData[index]);
        int colour = int(u_lightGrid.w) - int(uint(record) >> 24);
        vec3 ray = (source.xyz - p) * abs(source.w);
        if (source.w < 0.0) {
            if (u_daylight >= 1.0) { continue; }
            vec4 span = intBitsToFloat(lightData[index + 1]);
            ray += span.xyz * clamp(-dot(ray, span.xyz) / max(span.w, 1e-12), 0.0, 1.0);
            float distance2 = dot(ray, ray);
            float reach = max(0.0, 1.0 - .25 * distance2);
            if (span.w == 0.0) { ray.xy *= max(0.0, 1.0 - .42 / max(length(ray.xy), .001)); }
            float d2 = dot(ray, ray);
            float facing = max(0.0, .08 + .92 * dot(n, ray) * inversesqrt(max(d2, .00001)));
            lamps += intBitsToFloat(lightData[colour]) * (facing * reach * reach / (1.0 + 9.0 * d2));
            continue;
        }
        float d2 = dot(ray, ray);
        float reach = max(0.0, 1.0 - .25 * d2);
        float facing = max(0.0, .15 + .85 * dot(n, ray) * inversesqrt(d2 + .10));
        energy += intBitsToFloat(lightData[colour]) * (facing * reach * reach / (.75 + 4.5 * d2));
    }
    // Preserve hue as several adjacent caps illuminate the same stems.
    lamps *= 1.0 - u_daylight;
    return energy.rgb / (1.0 + .65 * energy.w) + lamps.rgb * ((1.0 - exp(-lamps.w)) / max(lamps.w, .00001));
}
#endif
INSTANCE_PLACE
invariant gl_Position;
void main() {
#ifdef FADE_PASS
    // An indirect model draw can contain a trunk and leaves. Only authored fade triangles need a replay.
    if (material.z <= 1.0) { gl_Position = vec4(0.0, 0.0, -1.0, 1.0); return; }
#endif
    precise vec3 placed = placePoint(place, turn, position);
    vec4 p = vec4(placed, 1.0);
#ifdef CROWN_WIND
    // Camera and light compact the same travelling wind at the foot of each living plant.
    vec2 shear = vec2(0.0);
    if (recordData.x > .5 && crownWavesData.z > 0.0) {
        vec2 lean = vec2(recordData.x - 1.0, recordData.w);
        vec3 local = placeTurn(turn, position * placeScale(place, turn));
        float tip = material.y == -2.0 || material.y == -3.0 ? branchTip(uv.y, material.y == -3.0) : 0.0;
        p.xyz += crownOffset(local, lean, crownWavesData, tip, shear);
    }
#endif
#ifdef LIQUID_PASS
    p.z += waveLift(p, material, color);
#endif
    vec3 light = vec3(dot(u_light[0], p), dot(u_light[1], p), dot(u_light[2], p));
    texCoord = uv;
#ifdef CRYSTAL_PASS
    // Each instanced volume stays in its small local frame, even on the far side of a large board.
    crystalLocal = position;
    crystalFrame = vec4(turn.xy, place.w, turn.z);
#endif
    tint = color;
#ifdef SOIL_PASS
    // Decode before interpolation. Keep the distance from the toe across the wall and its adjoining floor.
    bankProfile = vec4(99.0, 0.0, 99.0, 0.0);
    lowerCover = vec4(0.0);
    if (material.w < 0.0 && material.x < 0.0) {
        float tag = material.z;
        if (uv.x < 0.0) {
            int lower = int(-2.0 - material.x);
            lowerCover = vec4((ivec4(lower) >> ivec4(0, 6, 12, 18)) & 63) / 63.0;
            bankProfile.w = float(int(-1.0 - material.w) & 63) / 63.0;
        } else if (material.x <= -2.0) {
            // Mixed surfaces project in metres. Use their constant scale slot for authored transitions.
            bankProfile.w = uv.x - 1.0;
            texCoord.x = 1.0 / u_boardScale.z;
        }
        if (tag > 0.0) { bankProfile.xyz = vec3(material.y, tag, tag - 1.0); }
        else if (tag <= -3.0) {
            // Level ground only needs the adjacent step height, never the wall's lower shares.
            float levels = floor((-3.0 - tag) / 128.0);
            lowerCover.x = levels;
            bankProfile.xyz = vec3(material.y, 0.0, -3.0 - tag - levels * 128.0);
        } else {
            float kind = ceil(tag * 2.0) * .5;
            bankProfile.xyz = vec3(material.y, kind, (kind - tag) * 256.0);
        }
    }
    surface = terrainMaterial(material, uv.x);
#else
    surface = material;
#endif
#if defined(VK_BOARD) && !defined(SHADOW_PASS) && !defined(CAMERA_DEPTH)
    // Classic liquid atlas. Select the frame once per vertex, keeping all frames in a single layer.
    if (material.y == -11.0 && material.w >= 0.0 && material.z == 0.0) {
        float frame = floor(fract(u_levelClock * color.y) * color.x);
        texCoord += vec2(mod(frame, color.w), floor(frame / color.w)) * color.z;
        surface.y = 0.0;
        tint = vec4(1.0);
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
    tint.rgb *= 1.0 + recordData.z;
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
    direction = placeTurn(turn, normal / placeScale(place, turn));
#ifdef CROWN_WIND
    direction.z -= dot(direction.xy, shear);
#endif
#if defined(VK_BOARD) && !defined(LIQUID_PASS)
    structurePaint = recordData.x;
    v_incident = u_lightGrid.w > 0.0 ? localIrradiance(world, normalize(direction)) : vec3(0.0);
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
    surfaceOwner = recordData.x < 0.0 ? -int(objectID)
          : (material.x < 0.0 || material.w < 0.0) ? int(objectID) : 0;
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
