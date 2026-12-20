/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI;

import megamek.client.Client;
import megamek.client.ui.util.MegaMekController;

/** Keep the real phase handlers isolated from the desktop, audio prompts and user settings in the Vulkan integration test. */
public final class VulkanTestClientGUI extends ClientGUI {
    public VulkanTestClientGUI(Client client, MegaMekController controller) {
        super(client, controller);
        setDisconnectQuietly(true);
    }

    @Override
    void showDefaultBoard(String panel) { }

    @Override
    void saveSettings() { }

    @Override
    public void bingMyTurn() { }

    @Override
    public void bingOthersTurn() { }
}
