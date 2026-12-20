// Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later
layout(push_constant) uniform Field { mat4 view; vec4 board; vec4 pulse; float duration;
    float strength; float hexScale; float intensity; int flags; } pc;
