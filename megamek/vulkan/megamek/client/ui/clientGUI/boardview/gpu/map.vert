// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
layout(location=2) in vec2 uv;
layout(location=3) in vec4 color;
layout(location=4) in vec4 material;
layout(location=12) in vec4 recordData;
layout(location=13) in vec4 extra;
layout(location=14) in vec4 place;
layout(location=15) in vec4 turn;
INSTANCE_PLACE
layout(location=0) out vec3 world;
layout(location=1) out vec3 direction;
layout(location=2) out vec4 weights;
layout(location=3) flat out vec2 maskRegion;
layout(location=4) flat out uint owner;
layout(location=5) out float drySoil;

// Grass, earth and snow come from the layer. The palette also identifies dry soil in mixed grassland.
vec3 land(int layer) {
    if (layer < 0 || layer >= 64) { return vec3(0.0); }
    int flags = int(u_land[layer / 4][layer % 4]);
    return vec3(flags & 1, (flags >> 1) & 1, (flags >> 2) & 1);
}

void main() {
    // Ground (0), water (1), paint (2) or a structure's negative lift.
    bool structure = u_mapLayer < 0.0;
    bool water = u_mapLayer == 1.0;
    bool paint = u_mapLayer == 2.0;
    // Paint on an elevated support should not clear the plants beneath it.
    if (paint && material.y > .5) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        return;
    }
    world = structure ? boardPoint(place, turn, extra, recordData, position) : position;
    direction = normal;
    drySoil = 0.0;
    vec4 surface = paint || water || structure ? material : terrainMaterial(material, uv.x);
    bool road = !paint && !water && !structure && surface.z < 0.0;
    // A low-altitude cloud deck has a picking ID but cannot inherit layer zero's grass.
    bool muddyDeck = material.x < 0.0 && material.w >= 0.0 && color.g < 0.0;
    owner = paint || water || road || structure || muddyDeck || surface.y == -10.0 ? 0u : uint(recordData.y);
    maskRegion = road ? vec2(-1.0 - surface.z, surface.y) : vec2(-1.0);
    if (paint) {
        // An asphalt fill clears the entire footprint. The stencil above it only covers the printed parts.
        if (material.z == -1.0) { maskRegion = vec2(-2.0, material.w); }
        weights = vec4(uv, 0.0, color.a);
    } else if (road || water || structure) {
        weights = color; // Road atlas coordinates and local mask UV.
    } else if (surface.w < 0.0) {
        // Mixed ground uses palette slots. Resolve their layers once per vertex.
        ivec4 slots = ivec4(int(-1.0 - surface.w) & 63, surface.xyz);
        ivec4 families = terrainFamilies(int(-1.0 - surface.w));
        drySoil = dot(color, vec4(equal(families, ivec4(int(u_aridGravel.y)))));
        vec3 shares = vec3(0.0);
        for (int i = 0; i < 4; i++) { shares += color[i] * land(int(u_terrain[slots[i]].x)); }
        weights = vec4(shares, dot(color, vec4(1.0)));
    } else {
        weights = vec4(land(int(surface.w)), 1.0);
    }
    float lift = structure ? u_mapLayer : (road || paint ? .25 : water ? .15 : 0.0) * u_boardScale.z;
    // The map's row zero is the lower edge in world coordinates.
    gl_Position = vec4((world.xy - u_groundMap.xy) * 2.0 * u_groundMap.z - 1.0,
          (world.z + lift - u_groundLevels.x) / -u_groundLevels.y, 1.0);
}
