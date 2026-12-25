/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Selects the out-of-service signals' amber lenses for the shared model-light controls. */
final class GpuTrafficSignal {
    private static final String LENS = "Amber";

    private GpuTrafficSignal() { }

    private static boolean signal(String asset) {
        return asset.equals("scenery/road/traffic-signal") || asset.equals("scenery/road/traffic-signal-gantry");
    }

    /** Only the placed signal's copy receives the blink. Keep authored lighting overrides. */
    static void mark(String asset, RigidGlb.Data model) {
        if (signal(asset) && model.emissions.getOrDefault(LENS, RigidGlb.Emission.ALWAYS) == RigidGlb.Emission.ALWAYS) {
            model.emissions.put(LENS, RigidGlb.Emission.TRAFFIC);
        }
    }
}
