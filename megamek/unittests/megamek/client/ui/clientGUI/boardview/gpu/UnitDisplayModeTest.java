/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;

import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.client.ui.tileset.MekTileset;
import megamek.common.Configuration;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Mek;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UnitDisplayModeTest {
    @ParameterizedTest
    @ValueSource(strings = { "Atlas AS7-D.mtf", "Bulldog Medium Tank.blk", "Chippewa CHP-W7.blk",
          "Elemental BA [Laser] (Sqd5).blk", "Foot Platoon (AFFS) (Laser 3067+).blk" })
    void modesUseCapturedIdentityEvenWhenNoModelIsAvailable(String file) throws Exception {
        var entity = new MekFileParser(new File("testresources/megamek/common/units", file)).getEntity();
        var tileset = mock(MekTileset.class);
        when(tileset.genericModelFor(entity, -1)).thenReturn("unused-fallback.json");
        var selection = UnitModelSelection.capture(entity, -1, false, tileset);
        assertNotNull(selection);
        assertNull(selection.asset());
        assertNull(selection.fallback(), "An absent tileset entry must not invent a model path");
        assertTrue(UnitDisplayMode.ALL_MEEPLES.meeple(selection));
        assertEquals(entity instanceof Mek, UnitDisplayMode.MEK_MEEPLES.meeple(selection));
        assertFalse(UnitDisplayMode.MODELS.meeple(selection));
    }

    @Test
    void missingPrimaryUsesCapturedGenericModelAndMeepleModesKeepTheirTokens() throws Exception {
        GdxNativesLoader.load();
        var entity = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        var tileset = new MekTileset(Configuration.unitImagesDir());
        tileset.loadFromFile("mekset.txt");
        var atlas = UnitModelSelection.capture(entity, -1, false, tileset);
        assertNotNull(atlas.fallback());
        var missing = new BoardScene.UnitModel("missing-primary.json", atlas.fallback(), atlas.variant(),
              atlas.figures(), atlas.twist(), atlas.damage(), atlas.state());
        var library = GpuUnitModels.cpu();
        try {
            library.setDisplayMode(UnitDisplayMode.MODELS, false);
            var generic = library.get(missing, 1);
            assertNotNull(generic);
            assertFalse(generic.rigs().isEmpty());
            library.setDisplayMode(UnitDisplayMode.ALL_MEEPLES, false);
            assertNull(library.get(missing, 1));
            library.setDisplayMode(UnitDisplayMode.MEK_MEEPLES, false);
            assertNull(library.get(missing, 1));
            library.setDisplayMode(UnitDisplayMode.MODELS, false);
            assertEquals(generic, library.get(missing, 1));
        } finally {
            library.dispose();
        }
    }
}
