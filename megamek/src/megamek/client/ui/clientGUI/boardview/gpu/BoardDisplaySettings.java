/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.client.ui.clientGUI.GUIPreferences;

/**
 * The saved Display choices, applied identically by the full board view and an embedded map inspection: the quality
 * switches (a preset's or a Custom set, BoardSwitches) and the choices beside them.
 */
record BoardDisplaySettings(BoardSwitches switches, float resolution, boolean antiAliasing, boolean normalMaps,
      boolean depthCues, boolean vignette) {
    static BoardDisplaySettings capture(GUIPreferences preferences) {
        return new BoardDisplaySettings(BoardSwitches.saved(preferences), preferences.getBoardRenderResolution(),
              "SMAA".equalsIgnoreCase(preferences.getBoardAntiAliasing()), preferences.getBoardNormalMaps(),
              preferences.getBoardDepthCues(), preferences.getBoardVignette());
    }
}
