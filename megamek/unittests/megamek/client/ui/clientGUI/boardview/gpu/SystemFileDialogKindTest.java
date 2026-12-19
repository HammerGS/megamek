/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.SystemFileDialog.Kind.AWT;
import static megamek.client.ui.clientGUI.boardview.gpu.SystemFileDialog.Kind.NATIVE;
import static megamek.client.ui.clientGUI.boardview.gpu.SystemFileDialog.Kind.SWING;
import static megamek.client.ui.clientGUI.boardview.gpu.SystemFileDialog.X11_TOOLKIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.Platform;

/** Which file dialog each system gets, and that the switch and a failed dialog fall back to Swing's. */
class SystemFileDialogKindTest {
    private static final String WINDOWS_TOOLKIT = "sun.awt.windows.WToolkit";
    private static final String MAC_TOOLKIT = "sun.lwawt.macosx.LWCToolkit";

    @Test
    void eachSystemGetsItsOwnDialog() {
        assertEquals(NATIVE, SystemFileDialog.kind(Platform.WINDOWS, null, WINDOWS_TOOLKIT, null, true, true));
        assertEquals(AWT, SystemFileDialog.kind(Platform.MACOSX, null, MAC_TOOLKIT, null, false, true));
        assertEquals(AWT, SystemFileDialog.kind(Platform.LINUX, null, X11_TOOLKIT, null, false, true));
    }

    @Test
    void theSwitchTurnsEverySystemsDialogOff() {
        assertEquals(SWING, SystemFileDialog.kind(Platform.WINDOWS, "false", WINDOWS_TOOLKIT, null, true, true));
        assertEquals(SWING, SystemFileDialog.kind(Platform.MACOSX, " FALSE ", MAC_TOOLKIT, null, false, true));
        assertEquals(SWING, SystemFileDialog.kind(Platform.LINUX, "false", X11_TOOLKIT, null, false, true));
        assertEquals(AWT, SystemFileDialog.kind(Platform.MACOSX, "true", MAC_TOOLKIT, null, false, true));
        assertEquals(NATIVE, SystemFileDialog.kind(Platform.WINDOWS, "", WINDOWS_TOOLKIT, null, true, true));
    }

    @Test
    void aDialogThatFailedOrCantShowGtksFallsBackToSwings() {
        assertEquals(SWING, SystemFileDialog.kind(Platform.WINDOWS, null, WINDOWS_TOOLKIT, null, false, true));
        assertEquals(SWING, SystemFileDialog.kind(Platform.MACOSX, null, MAC_TOOLKIT, null, false, false));
        assertEquals(SWING, SystemFileDialog.kind(Platform.LINUX, null, X11_TOOLKIT, null, false, false));
        assertEquals(SWING, SystemFileDialog.kind(Platform.LINUX, null, X11_TOOLKIT, "true", false, true));
        assertEquals(SWING, SystemFileDialog.kind(Platform.LINUX, null, "sun.awt.wl.WLToolkit", null, false, true));
        assertEquals(SWING, SystemFileDialog.kind(null, null, null, null, false, true));
    }

    @Test
    void onlyMacOsSavePanelIsTrustedToConfirmAReplace() {
        assertTrue(SystemFileDialog.awtAsksReplace(Platform.MACOSX));
        assertFalse(SystemFileDialog.awtAsksReplace(Platform.LINUX));
    }
}
