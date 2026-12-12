/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.board.TilesetScenery;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Plant roots follow terrain edits, independently of camera-driven terrain tessellation. */
@Tag("on-demand")
class GpuPlantPlacementSmokeTest {
    private static final Coords AT = new Coords(3, 3);

    @Test
    void fullMartianPackingUsesTheDrawnRootWidth() {
        var failure = new AtomicReference<Throwable>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setInitialVisible(false);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                var terrain = new GpuTerrain();
                try {
                    var seed = new Coords(19, 14);
                    var hex = new Hex(0, "woods:3;foliage_elev:2", "mars", seed);
                    var plants = BoardFeatures.capture(hex, seed, Map.of(), c -> null,
                          TilesetScenery.Scenery.EMPTY, true).stream()
                          .filter(f -> f.kind() == BoardScene.FeatureKind.TREE).toList();
                    assertTrue(plants.stream().anyMatch(p -> p.stretch().x() < 1), "Exercise reduced-width colonies");
                    var tiles = new ArrayList<BoardScene.Tile>();
                    for (int x = 0; x < 7; x++) {
                        for (int y = 0; y < 7; y++) {
                            var at = new Coords(x, y);
                            tiles.add(BoardScenes.newTile(at, 0, -1, false, 0, BoardScene.Surface.MARS, at.equals(AT) ? plants : List.of(), List.of(), BoardLiquid.NONE, null));
                        }
                    }
                    var scene = new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
                    terrain.update(scene);
                    var camera = new BoardCamera();
                    camera.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                    camera.center(BoardGeometry.center(AT, 0));
                    var lods = new HashSet<String>();
                    List<String> original = null;
                    for (float zoom : new float[] { .08f, 3, 48, .08f }) {
                        camera.camera.zoom = zoom;
                        camera.camera.update();
                        GpuReviewFrame.settle(terrain, null, scene, camera);
                        var current = placements(terrain, lods);
                        assertEquals(plants.size(), current.size(), "Supported packed roots must not displace another colony");
                        if (original == null) { original = current; }
                        assertEquals(original, current, "LOD must preserve the complete packing");
                    }
                } catch (Throwable error) {
                    failure.set(error);
                } finally {
                    terrain.dispose();
                    Gdx.app.exit();
                }
            }
        }, configuration);
        assertNull(failure.get(), String.valueOf(failure.get()));
    }

    @Test
    void cameraCannotMovePlantsButTerrainEditsCan() {
        var failure = new AtomicReference<Throwable>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setInitialVisible(false);
        configuration.setWindowedMode(1536, 1536);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                var terrain = new GpuTerrain();
                // Terrain edits are the editor's: in a game a height change uproots the hex's plants (BoardPlanting).
                terrain.setEditable(true);
                // Every level at Medium's detail scale: MEDIUM holds down to FAR's size (TerrainLod.DEFAULTS), so at
                // High's scale of 1 no zoom selects COARSE or DISTANT.
                terrain.setSwitches(terrain.switches().with(BoardSwitch.DETAIL_SCALE,
                      BoardSwitches.of(BoardSwitches.Preset.MEDIUM).get(BoardSwitch.DETAIL_SCALE)));
                var frame = new GpuReviewFrame(new BoardAtmosphere.Settings(13, 0, 0,
                      BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 0));
                try {
                    for (String asset : List.of("vegetation/tree-broad", "vegetation/cactus-old", "fungus/cup-forked",
                          "fungus/spore-round", "fungus/spore-pear", "fungus/spore-cluster",
                          BoardFeatures.MARS_CORALS.getFirst())) {
                        boolean captured = false;
                        var camera = new BoardCamera();
                        camera.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                        camera.setIsometric(true);
                        float[] zooms = levelZooms(camera, terrain.switches().get(BoardSwitch.DETAIL_SCALE));
                        List<String> previous = List.of();
                        for (int elevation : new int[] { 1, 3, 1 }) {
                            var scene = scene(asset, elevation);
                            terrain.update(scene);
                            camera.center(BoardGeometry.center(AT, elevation));
                            var lods = new HashSet<String>();
                            List<String> original = null;
                            for (float zoom : zooms) {
                                camera.camera.zoom = zoom;
                                camera.camera.update();
                                GpuReviewFrame.settle(terrain, null, scene, camera);
                                var current = placements(terrain, lods);
                                assertTrue(!current.isEmpty(), "The supported plant must remain present");
                                if (BoardFungus.COVER.contains(asset)) {
                                    assertEquals(BoardFungus.vents(asset).size() + 2, current.size(),
                                          "One plant, its authored emitters and one hex cloud");
                                }
                                if (original == null) { original = current; }
                                assertEquals(original, current, asset + ": camera/LOD must preserve every transform");
                                if (!captured && BoardFungus.COVER.contains(asset) && elevation == 1
                                      && zoom == zooms[0]) {
                                    frame.prepare(terrain, camera, scene);
                                    for (int step = 0; step < 4; step++) {
                                        frame.render(terrain, camera, scene);
                                        GpuReviewFrame.save(new java.io.File(System.getProperty("megamek.gpu.screenshots"),
                                              "fungal-" + asset.substring("fungus/".length()) + "-" + step + ".png"));
                                        terrain.animate(2, List.of());
                                    }
                                    captured = true;
                                }
                            }
                            assertEquals(TerrainLod.values().length, lods.size(), "Exercise every LOD: " + lods);
                            assertNotEquals(previous, original, "A changed terrain height must update root support");
                            previous = original;
                        }
                    }
                } catch (Throwable error) {
                    failure.set(error);
                } finally {
                    frame.dispose();
                    terrain.dispose();
                    Gdx.app.exit();
                }
            }
        }, configuration);
        assertNull(failure.get(), String.valueOf(failure.get()));
    }

    /**
     * Zooms that put a hex in the middle of each level's range at this detail scale, from TerrainLod's tuning (as
     * TerrainLod#select reads it, FAR by the hex's own size): FULL, MEDIUM, COARSE, DISTANT, FAR, and FULL again.
     */
    private static float[] levelZooms(BoardCamera camera, float scale) {
        var tuning = TerrainLod.tuning();
        // A threshold in detail pixels as a hex's width on screen (TerrainLod#detailPixels).
        float width = 1 / TerrainLod.detailPixels(1, scale);
        float full = tuning.threshold(0) * width, medium = tuning.threshold(1) * width;
        float coarse = tuning.threshold(2) * width, far = tuning.farPixels();
        float[] widths = { 2 * full, (float) Math.sqrt(full * medium), (float) Math.sqrt(medium * coarse),
              (float) Math.sqrt(coarse * far), far / 2, 2 * full };
        camera.camera.zoom = 1;
        camera.camera.update();
        float perUnit = BoardCamera.pixelsPerUnit(camera.camera);
        float[] zooms = new float[widths.length];
        for (int i = 0; i < widths.length; i++) { zooms[i] = perUnit * BoardGeometry.width() / widths[i]; }
        return zooms;
    }

    private static BoardScene scene(String asset, int elevation) {
        var plant = new BoardScene.Feature(asset, 27, 8, 37, 1, BoardFungus.SPORES.contains(asset) ? 1.1f : 2,
              0, BoardScene.FeatureKind.TREE);
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 7; x++) {
            for (int y = 0; y < 7; y++) {
                var at = new Coords(x, y);
                tiles.add(BoardScenes.newTile(at, at.equals(AT) ? elevation : 0, -1, false, 0,
                      asset.startsWith("fungus/") ? BoardScene.Surface.FUNGUS : BoardScene.Surface.GRASS, at.equals(AT) ? List.of(plant) : List.of(),
                      List.of(), BoardLiquid.NONE, null));
            }
        }
        return new BoardScene(0, 7, 7, tiles, List.of(), List.of(), -1, "", List.of());
    }

    private static List<String> placements(GpuTerrain terrain, Set<String> lods) throws Exception {
        var result = new ArrayList<String>();
        for (Object chunk : (List<?>) GpuTestSupport.field(terrain, "chunks")) {
            for (Object prop : (List<?>) GpuTestSupport.field(chunk, "props")) {
                // The plant itself: a tree of the stand, not the hex's scatter.
                if (!AT.equals(GpuTestSupport.field(prop, "coords")) || GpuTestSupport.field(prop, "treeAsset") == null
                      || (boolean) GpuTestSupport.field(prop, "scatter")) { continue; }
                result.add(java.util.Arrays.toString(((ModelInstance) GpuTestSupport.field(prop, "instance")).transform.val));
                lods.add(String.valueOf((Object) GpuTestSupport.field(chunk, "lod")));
            }
            for (Object emitter : (List<?>) GpuTestSupport.field(chunk, "spores")) { result.add(emitter.toString()); }
        }
        result.sort(String::compareTo);
        return result;
    }
}
