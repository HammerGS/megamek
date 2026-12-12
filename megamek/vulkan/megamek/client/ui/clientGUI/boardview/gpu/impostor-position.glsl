// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// A tree quad faces the camera in the tree's unscaled axes. EID uses the quad's actual depth,
// while the shaded pass needs the sphere front and frame to reconstruct the surface of each texel.
vec3 impostorPosition(vec3 corner, vec2 topCorner, out vec3 point, out vec3 frame, out vec3 front) {
    mat3 rows = transpose(mat3(u_view));
    vec3 toward = normalize(cross(rows[0], rows[1]));
    vec3 unturned = vec3(dot(turn.xy, toward.xy), turn.x * toward.y - turn.y * toward.x, toward.z);
    vec3 scale = placeScale(place, turn);
    vec3 view = normalize(unturned / scale);
    float radius = abs(corner.x);
    if (dot(view.xy, view.xy) < 1e-12) {
        // At zenith the azimuth is undefined. Column zero has right=Y and up=-X.
        point = vec3(-topCorner.y, topCorner.x, 0.0);
        frame = vec3(0.0, IMPOSTOR_ROWS - 1.0, radius);
    } else {
        vec3 right = normalize(vec3(-view.y, view.x, 0.0));
        point = right * corner.x + cross(view, right) * corner.y;
        frame = vec3(impostorPlace(view), radius);
    }
    vec3 center = placePoint(place, turn, vec3(0.0, 0.0, corner.z));
    front = center + toward * radius * length(unturned * scale);
    return center + placeTurn(turn, point * scale);
}
