// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
#version 450
// Four adjacent layers share each horizon walk, including the floor search and the step coordinates.
layout(local_size_x=8, local_size_y=8) in;
layout(std430, binding=0) readonly buffer Relief { float data[]; };
layout(binding=1, rgba8) uniform writeonly image3D sky;
layout(push_constant) uniform Search {
    float bottom;
    float layer;
    float highest;
    int steps;
};

vec4 quarter(ivec2 cell, ivec2 size, vec4 z, int first) {
    vec4 sum = vec4(0.0);
    for (int d = 0; d < 4; d++) {
        vec4 steepest = vec4(0.0);
        int at = first + 3 * steps * d;
        for (int s = 0; s < steps; s++, at += 3) {
            // Match Math.round(cell + offset) even for rays pointing towards negative coordinates.
            precise vec2 point = vec2(cell) + vec2(data[at], data[at + 1]);
            ivec2 p = ivec2(floor(point + .5));
            if (any(lessThan(p, ivec2(0))) || any(greaterThanEqual(p, size))) { break; }
            float top = data[p.y * size.x + p.x];
            if (top > z.x) {
                steepest = max(steepest, (top - z) / data[at + 2]);
                // Later samples are farther away and cannot rise higher.
                if (top == highest) { break; }
            }
        }
        sum += 1.0 / (1.0 + steepest * steepest);
    }
    return sum * .25;
}

void main() {
    ivec2 cell = ivec2(gl_GlobalInvocationID.xy);
    ivec3 size = imageSize(sky);
    if (any(greaterThanEqual(cell, size.xy))) { return; }
    int first = 4 * int(gl_GlobalInvocationID.z);
    int count = size.x * size.y;
    precise vec4 z = bottom + (float(first) + vec4(0, 1, 2, 3)) * layer;
    // Invalid floors are above every top. An off-board cell still sees the board from its actual height.
    float low = data[count + cell.y * size.x + cell.x];
    if (low <= highest) {
        ivec2 end = min(cell + 1, size.xy - 1);
        for (int j = max(cell.y - 1, 0); j <= end.y; j++) {
            for (int i = max(cell.x - 1, 0); i <= end.x; i++) {
                low = min(low, data[count + j * size.x + i]);
            }
        }
        z = max(z, low);
    }
    mat4 shares = mat4(vec4(1.0), vec4(1.0), vec4(1.0), vec4(1.0));
    if (z.x < highest) {
        // One column per quarter, NE, NW, SW, SE. Rows correspond to increasing receiver heights.
        for (int q = 0; q < 4; q++) {
            shares[q] = quarter(cell, size.xy, z, 2 * count + q * 12 * steps);
        }
    }
    mat4 values = transpose(shares);
    for (int k = 0; k < min(4, size.z - first); k++) {
        // Match the CPU's half-up quantization, including exact byte midpoints.
        imageStore(sky, ivec3(cell, first + k), floor(values[k] * 255.0 + .5) / 255.0);
    }
}
