// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=12) in vec4 recordData;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;

layout(location=0) out vec3 world;
layout(location=1) flat out vec3 direction;
layout(location=2) out vec3 v_impostorPoint;
layout(location=3) flat out vec4 tint;
layout(location=4) flat out vec4 surface;
layout(location=5) flat out uint objectID;
layout(location=6) flat out vec3 v_impostorFrame;
layout(location=7) flat out float v_levelDissolve;
layout(location=8) flat out vec4 v_impostorTree;

INSTANCE_PLACE
// IMPOSTOR_FRAMES

void main() {
    // The camera's first two rows span the image before Vulkan's Y flip. Undo the tree's turn and scale
    // to select the same view as the frames baked by prepare_tree_lods.py.
    mat3 rows = transpose(mat3(u_view));
    vec3 toward = normalize(cross(rows[0], rows[1]));
    vec3 unturned = vec3(dot(turn.xy, toward.xy), turn.x * toward.y - turn.y * toward.x, toward.z);
    vec3 scale = placeScale(place, turn);
    vec3 view = normalize(unturned / scale);
    float radius = abs(position.x);
    if (dot(view.xy, view.xy) < 1e-12) {
        // At zenith azimuth is undefined. The quad's stored UVs cover column zero of the top view.
        vec2 corner = (vec2(uv.x, 1.0 - uv.y) * vec2(IMPOSTOR_AZIMUTHS, IMPOSTOR_ROWS) * 2.0 - 1.0) * radius;
        v_impostorPoint = vec3(-corner.y, corner.x, 0.0);
        v_impostorFrame = vec3(0.0, IMPOSTOR_ROWS - 1.0, radius);
    } else {
        vec3 right = normalize(vec3(-view.y, view.x, 0.0));
        v_impostorPoint = right * position.x + cross(view, right) * position.y;
        v_impostorFrame = vec3(impostorPlace(view), radius);
    }
    v_impostorTree = vec4(turn.xy, place.w, turn.z);
    v_levelDissolve = turn.w;
    direction = placeTurn(turn, normal / scale);
    tint = color;
    surface = material;
    objectID = uint(recordData.y);

    // Rasterize at the front of the scaled sphere. A texel writes its own depth behind this plane.
    vec3 center = placePoint(place, turn, vec3(0.0, 0.0, position.z));
    world = center + placeTurn(turn, v_impostorPoint * scale);
    vec3 front = center + toward * radius * length(unturned * scale);
    vec4 clip = u_view * vec4(world, 1.0);
    vec4 bound = u_view * vec4(front, 1.0);
    float depth = bound.w > 0.0 ? max(0.0, 0.5 * (bound.z / bound.w + 1.0)) : 0.0;
    gl_Position = vec4(clip.x, -clip.y, depth * clip.w, clip.w);
}
