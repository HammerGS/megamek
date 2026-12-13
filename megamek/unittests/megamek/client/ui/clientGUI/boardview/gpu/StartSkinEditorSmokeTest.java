/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import com.badlogic.gdx.scenes.scene2d.ui.Button;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener.ChangeEvent;
import megamek.client.ui.gdx.UiDialog;
import megamek.client.ui.gdx.UiSelect;
import megamek.client.ui.gdx.UiTestStage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("on-demand")
class StartSkinEditorSmokeTest {
    @Test
    void editsComponentsAndProtectsChangesOnResetAndWindowClose() {
        UiTestStage.run(ui -> {
            LobbyNativeDialogs dialogs = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            StartSkinEditor editor = new StartSkinEditor(ui.kit, ui.stage, false, dialogs);
            try {
                editor.load(Path.of("mmconf", "skins", "plainSkin.xml"));
                ui.draw();
                Button remove = ui.stage.getRoot().findActor("skin-remove");
                assertTrue(remove.isDisabled());
                press(ui, "skin-add");
                press(ui, "skin-add-ok");
                press(ui, "skin-background-add");
                assertNotNull(ui.stage.getRoot().findActor("skin-path-background-0"));
                press(ui, "skin-color-add");
                press(ui, "skin-color-0");
                press(ui, "skin-color-ok");
                UiSelect components = ui.stage.getRoot().findActor("skin-component");
                components.select(components.count() - 1);
                components.fire(new ChangeEvent());
                ui.draw();
                assertNotNull(ui.stage.getRoot().findActor("skin-path-tab_general_idle"));
                assertNotNull(ui.stage.getRoot().findActor("skin-path-mek_outline"));
                press(ui, "skin-reset");
                press(ui, "confirm-cancel");
                assertTrue(editor.requestClose());
                press(ui, "confirm-ok");
                assertFalse(editor.requestClose());
            } finally {
                editor.close();
                dialogs.dispose();
            }
        });
    }

    private static void press(UiTestStage ui, String name) {
        Button button = ui.stage.getRoot().findActor(name);
        assertNotNull(button, name);
        assertTrue(UiDialog.press(button), name);
        ui.draw();
    }
}
