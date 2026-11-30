/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;

import megamek.client.ui.clientGUI.MapMenu;
import org.junit.jupiter.api.Test;

class GpuMenuCommandsTest {
    @Test
    void aMenuMarkedSwingOnlyIsLeftOutOfTheNativeMenus() {
        JPopupMenu popup = new JPopupMenu();
        JMenu waypoint = new JMenu("Waypoint 1 - 1313");
        waypoint.add(new JMenuItem("Remove waypoint"));
        waypoint.putClientProperty(MapMenu.SWING_ONLY_PROPERTY, true);
        popup.add(waypoint);
        popup.add(new JMenuItem("Center camera here"));

        List<BoardScene.Command> commands = new GpuMenuCommands(() -> false, () -> { })
              .capture(popup, () -> popup, () -> true);

        assertEquals(List.of("Center camera here"), commands.stream().map(BoardScene.Command::label).toList());
    }
}
