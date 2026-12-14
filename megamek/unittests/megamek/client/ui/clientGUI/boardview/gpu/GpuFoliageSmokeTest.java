/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.utils.BufferUtils;
import megamek.common.Hex;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Render every tree species, including the independently textured snow-covered geometry and the desert plants. */
@Tag("on-demand")
class GpuFoliageSmokeTest {
    @Test
    void rendersSummerAndWinterTreeMaterials() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                GpuTerrain terrain = new GpuTerrain();
                GpuAssets assets = new GpuAssets();
                GpuSceneTestOutput outputFrame = new GpuSceneTestOutput();
                try {
                    BoardCamera camera = new BoardCamera();
                    camera.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                    camera.setIsometric(true);
                    camera.orbit(-45, 0);
                    // GpuAssets' one texture per image file, which every model naming that file draws with.
                    java.util.Map<String, Texture> files = GpuTestSupport.field(assets, "materials");
                    var shared = new java.util.HashMap<String, Texture>();
                    for (boolean snow : new boolean[] { false, true }) {
                        BoardScene scene = treeScene(snow);
                        for (BoardScene.Tile tile : scene.tiles()) {
                            if (tile.features().isEmpty()) { continue; }
                            String name = tile.features().getFirst().asset();
                            var model = assets.model(name);
                            assertEquals(snow, model.getMaterial("snow") != null
                                  || model.getMaterial("canopy-snow-cutout") != null, name);
                            for (var material : model.materials) {
                                var map = material.get(TextureAttribute.class, TextureAttribute.Diffuse);
                                assertNotNull(map, name + ": " + material.id);
                                // The impostor carries its own rendered atlas, not a shared detail map.
                                if (material.id.equals("impostor")) { continue; }
                                if (material.id.endsWith("-cutout")) {
                                    assertEquals(512, map.textureDescription.texture.getWidth());
                                    assertEquals(512, map.textureDescription.texture.getHeight());
                                    assertEquals(Texture.TextureWrap.ClampToEdge, map.textureDescription.texture.getVWrap());
                                    continue;
                                }
                                if (material.id.equals("cactus")) {
                                    assertEquals(512, map.textureDescription.texture.getWidth());
                                    var normal = material.get(TextureAttribute.class, TextureAttribute.Normal);
                                    assertNotNull(normal, "Cactus ribs use the authored normal map");
                                    // The cactus skin's own files, each one (compressed) texture.
                                    assertSame(file(files, "cactus-skin_normal.png"),
                                          normal.textureDescription.texture);
                                    assertSame(file(files, "cactus-skin_albedo.png"), map.textureDescription.texture);
                                    continue;
                                }
                                // Board maps stay within 512 px (only multi-hex terrain takes 1024).
                                assertTrue(map.textureDescription.texture.getWidth() <= 512
                                      && map.textureDescription.texture.getHeight() <= 512, material.id);
                                assertEquals(Texture.TextureWrap.Repeat, map.textureDescription.texture.getVWrap());
                                // Foliage shares its textures: a variant's map is its image file's one texture, not a
                                // copy of its own, and a species' variants (tree, birch, willow, pine; summer and snow)
                                // use one per material id. Species differ in bark: broadleaf, birch, pine, dead wood.
                                Texture texture = map.textureDescription.texture;
                                assertTrue(files.containsValue(texture), name + ": " + material.id + " is shared");
                                String base = name.replace("-snow", "");
                                String species = BoardTreeDistributionTest.BASIC_TREES.contains(base)
                                      ? base.split("-")[0] : base;
                                assertSame(shared.computeIfAbsent(species + " " + material.id, key -> texture), texture,
                                      name + ": tree variants share the small texture maps");
                            }
                        }
                        terrain.update(scene);
                        camera.fit(scene);
                        terrain.animate(0, List.of());
                        terrain.renderShadows(List.of());
                        outputFrame.begin(0.035f, 0.055f, 0.075f, 1);
                        terrain.render(camera.camera);
                        outputFrame.display();
                        GpuBoardTestUi.capture(new File(System.getProperty("megamek.gpu.screenshots"),
                              "trees-" + (snow ? "snow" : "summer") + ".png"));
                        if (!snow) { checkWind(terrain, camera, outputFrame); }
                        assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                    }
                    outputFrame.pixels().end();
                    var frame = new GpuReviewFrame(new BoardAtmosphere.Settings(13, 0, 0,
                          BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 0));
                    try {
                        for (boolean natural : new boolean[] { false, true }) {
                            BoardScene forest = forest(natural);
                            terrain.update(forest);
                            for (boolean overhead : new boolean[] { false, true }) {
                                camera = new BoardCamera();
                                camera.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                                camera.setIsometric(!overhead);
                                camera.fit(forest);
                                GpuReviewFrame.settle(terrain, null, forest, camera);
                                frame.render(terrain, camera, forest);
                                GpuReviewFrame.save(new File(System.getProperty("megamek.gpu.screenshots"),
                                      "forest-" + (natural ? "stands" : "mixed") + (overhead ? "-top" : "") + ".png"));
                            }
                            camera.setIsometric(true);
                            camera.center(BoardGeometry.center(new Coords(5, 4), 0).add(0, 0, 18));
                            camera.camera.zoom = .32f;
                            camera.update();
                            GpuReviewFrame.settle(terrain, null, forest, camera);
                            frame.render(terrain, camera, forest);
                            GpuReviewFrame.save(new File(System.getProperty("megamek.gpu.screenshots"),
                                  "forest-" + (natural ? "stands" : "mixed") + "-close.png"));
                        }
                    } finally { frame.dispose(); }
                    assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                } catch (Throwable error) {
                    failure.set(error);
                } finally {
                    outputFrame.close();
                    terrain.dispose();
                    assets.dispose();
                    Gdx.app.exit();
                }
            }
        }, GpuBoardWindow.configuration(false));
        assertNull(failure.get(), () -> String.valueOf(failure.get()));
    }

    /** With the ground cover hidden, only the trees in this dry fixture can move. */
    private static void checkWind(GpuTerrain terrain, BoardCamera camera, GpuSceneTestOutput frame) {
        terrain.setGrass(false);
        try {
            FloatBuffer calm = depth(terrain, camera, frame, 0);
            assertEquals(calm, depth(terrain, camera, frame, 1), "Calm trees stay still");
            terrain.setWind(new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .8f, 90));
            FloatBuffer start = depth(terrain, camera, frame, 0);
            FloatBuffer later = depth(terrain, camera, frame, 2);
            assertEquals(later, depth(terrain, camera, frame, 0), "Paused crowns stay still");
            int changed = 0;
            for (int i = 0; i < later.capacity(); i++) {
                if (Math.abs(start.get(i) - later.get(i)) > 1e-6f) { changed++; }
            }
            assertTrue(changed > 100, "Tree crowns should follow gusts, changed pixels " + changed);
        } finally {
            terrain.setWind(BoardAtmosphere.DEFAULTS.effects());
            terrain.setGrass(true);
        }
    }

    private static FloatBuffer depth(GpuTerrain terrain, BoardCamera camera, GpuSceneTestOutput frame, float delta) {
        terrain.animate(delta, List.of());
        frame.begin(0, 0, 0, 1);
        terrain.render(camera.camera);
        int width = frame.scene().getWidth(), height = frame.scene().getHeight();
        FloatBuffer result = BufferUtils.newFloatBuffer(width * height);
        Gdx.gl.glReadPixels(0, 0, width, height, GL20.GL_DEPTH_COMPONENT, GL20.GL_FLOAT, result);
        return result;
    }

    /** The one texture GpuAssets holds for an image file of this name. */
    private static Texture file(java.util.Map<String, Texture> files, String name) {
        return files.entrySet().stream().filter(entry -> entry.getKey().endsWith(java.io.File.separator + name))
              .map(java.util.Map.Entry::getValue).findFirst().orElse(null);
    }

    private static BoardScene treeScene(boolean snow) throws Exception {
        List<String> names = new ArrayList<>(BoardTreeDistributionTest.BASIC_TREES);
        names.add("vegetation/tree-dead");
        if (!snow) {
            names.addAll(List.of("vegetation/palm", "vegetation/palm-bent", "vegetation/cactus",
                  "vegetation/cactus-flowers"));
        }
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int index = 0; index < 25; index++) {
            List<BoardScene.Feature> tree = index < names.size()
                  ? List.of(new BoardScene.Feature(names.get(index) + (snow ? "-snow" : ""), 0, 0, 20, 1.1f, 2, 0,
                        BoardScene.FeatureKind.TREE))
                  : List.of();
            tiles.add(BoardScenes.newTile(new Coords(index / 5, index % 5), 0, -1, false, 0,
                  snow ? BoardScene.Surface.SNOW : BoardScene.Surface.GRASS, tree, List.of()));
        }
        return new BoardScene(0, 5, 5, tiles, List.of(), List.of(), -1, "", List.of(), new BoardScene.Light(-24, -30));
    }

    private static BoardScene forest(boolean natural) {
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 12; x++) {
            for (int y = 0; y < 10; y++) {
                var coords = new Coords(x, y);
                String cover = x == 0 || x == 11 || y == 0 || y == 9 || x == 6 ? ""
                      : "woods:" + (y < 5 ? 1 : 2) + ";foliage_elev:2";
                var hex = new Hex(0, cover + (x == 6 ? ";road:1:9" : ""), "", coords);
                tiles.add(BoardScenes.newTile(coords, 0, -1, false, x == 6 ? 9 : 0, BoardScene.Surface.GRASS, BoardTreeDistributionTest.capture(hex, coords, natural),
                      List.of(), BoardLiquid.NONE, null, BoardRoad.capture(hex)));
            }
        }
        return new BoardScene(0, 12, 10, tiles, List.of(), List.of(), -1, "", List.of(), new BoardScene.Light(-24, -30));
    }
}
