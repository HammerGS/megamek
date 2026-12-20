// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
// BoardFlow slows lava to a quarter of water's speed. This keeps its ordinary reach near 2.4 m/s at 1g.
const float MAGMA_CURRENT_SPEED = 3.2;

// The field stores signed XY in sixteenths of a hex per second (GpuWaterShader.Field).
vec2 magmaCurrent(vec4 field) { return (field.ba * 255.0 - 128.0) / (127.0 * 16.0); }
