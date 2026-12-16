// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// Preserve mirrored UV handedness. Degenerate UVs leave the original normal in use.
bool modelFrame(vec3 normal, vec3 dx, vec3 dy, vec2 ux, vec2 uy, out vec3 tangent, out vec3 bitangent) {
    float determinant = ux.x * uy.y - ux.y * uy.x;
    if (abs(determinant) > 1e-10) {
        tangent = (dx * uy.y - dy * ux.y) / determinant;
        tangent -= normal * dot(normal, tangent);
        if (dot(tangent, tangent) > 1e-10) {
            tangent = normalize(tangent);
            bitangent = cross(normal, tangent);
            vec3 uvBitangent = (dy * ux.x - dx * uy.x) / determinant;
            bitangent *= dot(bitangent, uvBitangent) < 0.0 ? -1.0 : 1.0;
            return true;
        }
    }
    return false;
}
