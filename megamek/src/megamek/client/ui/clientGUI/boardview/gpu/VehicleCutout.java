/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Locale;

/**
 * Open spaces on the double-sided cards in the vehicle kit. The rigid panels use the same UVs without alpha testing.
 * Evaluate coverage once in the board's material loader so the colour, depth and shadow passes share its mip chain.
 */
enum VehicleCutout {
    RAKE, CRANE, GANTRY, SHELTER;

    static VehicleCutout read(GodotMaterial material) {
        String key = material.text("metadata/mmCutout");
        return key == null ? null : valueOf(key.toUpperCase(Locale.ROOT));
    }

    boolean solid(float u, float v) {
        // The panel coordinates come from the orthographic projections in tools/vehicle-assets/build.py.
        return switch (this) {
            case CRANE -> crane(u, v);
            case SHELTER -> shelter(u, v);
            case GANTRY -> gantry(u, v);
            case RAKE -> {
                float x = (u * (832 / .68f) - 680) / 145;
                float y = (v * 848 - 240) / 172;
                yield y < .31f && x < .88f || Math.abs(x - (.75f - .36f * y * y)) < .13f
                      || y > .83f && x < .54f && x > .26f;
            }
        };
    }

    private static boolean crane(float u, float v) {
        float px = u * (1060 / .78f) + 45;
        float py = v < .52f ? v * (425 / .52f) + 40 : (v - .52f) * (310 / .48f) + 622;
        if (px > 815) {
            // The two A-frames behind the boom.
            float y = (py - 50) / 190;
            return Math.abs(Math.abs(px - 930) - 53 * y) < 11 || y < .13f || Math.abs(y - .62f) < .04f;
        }
        if (py > 338 && py < 500) {
            // Pulley block and the open hook underneath.
            float radius = (float) Math.hypot(px - 81, py - 405);
            return py < 381 && Math.abs(px - 82) < 23 || Math.abs(px - 88) < 5 && py < 406
                  || (Math.abs(radius - 16) < 5 && (py > 405 || px > 81));
        }
        float y = v < .52f ? (py - 273) / 64 : (py - 740) / 62;
        float run = (px - 75) / 62.5f;
        float diagonal = Math.abs(run - 2 * Math.round(run * .5f));
        return y < .115f || y > .885f || Math.abs(diagonal - y) < .09f || px < 86 || px > 688;
    }

    private static boolean shelter(float u, float v) {
        if (u < .34f) {
            float x = u / .34f, y = 2 * v;
            return y < .075f + .13f * x || Math.abs(x - .91f) < .033f
                  || x > .44f && x < .92f && Math.abs(y - (.78f * x - .20f)) < .044f;
        }
        float run = (u - .362f) * (4 / .613f);
        return v < .085f || Math.abs(run - Math.round(run)) < (v > .41f ? .081f : .045f);
    }

    private static boolean gantry(float u, float v) {
        float px = u * (720 / .70f) + 145, py = v * (526 / .63f);
        if (py < 145) {
            float run = (px - 262) / 48;
            return py < 76 || py > 115 || Math.abs(run - Math.round(run)) < .062f;
        }
        float y = (py - 157) / 173;
        float x = Math.abs(px - 516);
        return y > .76f || Math.abs(x - 152) < 5 || Math.abs(x - (170 - 38 * y)) < 4;
    }
}
