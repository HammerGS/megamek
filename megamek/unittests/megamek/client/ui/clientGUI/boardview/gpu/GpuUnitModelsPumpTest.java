/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.scenes.scene2d.ui.SelectBox;
import megamek.common.board.Coords;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** A shown board's unit models stream in (GpuUnitModels#pump): the meeple stands until the model is ready. */
@Tag("on-demand")
class GpuUnitModelsPumpTest {
    @Test
    void aPendingModelShowsTheMeepleAndThenTheModel() throws Exception {
        var failure = new AtomicReference<Throwable>();
        try (var fixture = GpuBoardFixture.create()) {
            // No asset of the Warwolf's body is made by the loading stage's warm-up, which draws the Atlas.
            SwingUtilities.invokeAndWait(() -> {
                try {
                    Entity warwolf = new MekFileParser(new File("testresources/megamek/common/units/Warwolf A.mtf"))
                          .getEntity();
                    warwolf.setId(2);
                    warwolf.setOwner(fixture.player);
                    warwolf.setPosition(new Coords(3, 3));
                    warwolf.setDeployed(true);
                    fixture.game.addEntity(warwolf, false);
                    fixture.source.refresh();
                } catch (Exception error) { throw new IllegalStateException(error); }
            });
            var configuration = GpuBoardWindow.configuration(false);
            configuration.setWindowedMode(640, 480);
            configuration.setInitialVisible(false);
            new Lwjgl3Application(new ApplicationAdapter() {
                @Override public void create() {
                    GpuBattleView view = null;
                    try {
                        view = new GpuBattleView(fixture.source);
                        view.create();
                        GpuBoardTestUi.present(view);
                        SelectBox<UnitDisplayMode> display = GpuTestSupport.field(GpuBoardTestUi.tuning(view),
                              "unitDisplayMode");
                        GpuUnitModels library = GpuTestSupport.field(view, "unitModels");
                        Map<String, ModelInstance> shown = GpuTestSupport.field(view, "unitInstances");
                        BoardScene.Unit warwolf = GpuTestSupport.<BoardScene>field(view, "scene").units().stream()
                              .filter(unit -> unit.id() == 2).findFirst().orElseThrow();
                        String key = warwolf.id() + ":" + warwolf.part();
                        display.setSelected(UnitDisplayMode.MODELS);
                        view.render();
                        assertTrue(library.pending(warwolf.id(), warwolf.part()),
                              "The Warwolf's model waits for its assets");
                        assertTrue(MeepleVisual.isMeeple(shown.get(key)), "and its meeple stands meanwhile");
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                        while (library.pending(warwolf.id(), warwolf.part())) {
                            assertTrue(System.nanoTime() < deadline, "The Warwolf's model is ready within 30 s");
                            view.render();
                        }
                        view.render();
                        assertFalse(MeepleVisual.isMeeple(shown.get(key)), "Then the Warwolf stands as its model");
                    } catch (Throwable error) {
                        failure.set(error);
                    } finally {
                        if (view != null) { view.dispose(); }
                        Gdx.app.exit();
                    }
                }
            }, configuration);
        }
        assertNull(failure.get(), () -> String.valueOf(failure.get()));
    }
}
