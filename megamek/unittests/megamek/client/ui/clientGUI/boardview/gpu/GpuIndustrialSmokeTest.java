/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.Hex;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Procedural industrial geometry, shared picking, native ownership and non-occupiable terrain semantics. */
@Tag("on-demand")
class GpuIndustrialSmokeTest {
    private static final List<Coords> SITES = List.of(new Coords(2, 2), new Coords(3, 2),
          new Coords(4, 4), new Coords(6, 4));

    private static String asset(int index) { return "buildings/saxarba/misc/heavy_industrial_" + (char) ('a' + index); }

    @Test
    void industrialKitsKeepGroundAccessAndNeverBecomeBuildingCutaways() {
        var failure = new AtomicReference<Throwable>();
        var config = GpuBoardWindow.configuration(false);
        config.setWindowedMode(1280, 960);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try {
                    checkKits();
                    checkPipesInSlices();
                    checkScarModels();
                    checkTerrain();
                    assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
                } catch (Throwable error) {
                    failure.set(error);
                } finally { Gdx.app.exit(); }
            }
        }, config);
        if (failure.get() != null) { throw new AssertionError("Industrial terrain review", failure.get()); }
    }

    /**
     * Pipework past one 16-bit mesh (BoardIndustrialTest#pipeworkPastOneMeshKeepsItsMaterialsInSlices's data) as its
     * model draws it (GpuAssets#industrialPipes): more than one mesh, every slice's triangles drawn, each in the kit's
     * material.
     */
    private static void checkPipesInSlices() {
        var mesh = new GeneratedMesh();
        String material = "structures/industrial/plant-pipes";
        for (int i = 0; i < 30_000; i++) {
            float x = i % 200, y = i / 200f;
            mesh.polygon(material, List.of(BoardIndustrialTest.corner(x, y), BoardIndustrialTest.corner(x + .5f, y),
                  BoardIndustrialTest.corner(x + .5f, y + .5f), BoardIndustrialTest.corner(x, y + .5f)));
        }
        var data = BoardIndustrial.welded(mesh, "plant-pipes");
        var partIds = new java.util.HashSet<String>();
        int indices = 0;
        for (var slice : data.meshes) {
            for (var part : slice.parts) {
                partIds.add(part.id);
                indices += part.indices.length;
            }
        }
        var assets = new GpuAssets();
        var model = assets.industrialPipes(new GpuAssets.Pipework(new BoardIndustrial.Drawn(0), new BoardIndustrial.Drawn(0), data, 0));
        try {
            assertTrue(model.meshes.size > 1, "Past 65,536 vertices the pipework draws from more than one mesh");
            int drawn = 0;
            for (var node : model.nodes) {
                if (!partIds.contains(node.id)) { continue; }
                for (var part : node.parts) {
                    assertNotNull(part.meshPart, node.id);
                    assertTrue(model.meshes.contains(part.meshPart.mesh, true), "Its slice's own mesh");
                    assertTrue(part.meshPart.offset + part.meshPart.size <= part.meshPart.mesh.getNumIndices());
                    assertEquals(material, part.material.id, "A slice keeps the kit's material");
                    drawn += part.meshPart.size;
                }
            }
            assertEquals(indices, drawn, "Every slice's triangles are drawn");
        } finally {
            model.dispose();
            assets.dispose();
        }
    }

    /**
     * Scars on more plants than a small cache would hold (a board of 81 plants, every one scarred): two passes ask every
     * plant for its scar sources in turn, as GpuSurfaceScars#prepare asks every scarred owner. The second pass makes no
     * model again: each plant's sources come from the same model (the same mesh, so its scar geometry holds).
     */
    private static void checkScarModels() throws Exception {
        Map<Coords, Integer> sites = new java.util.HashMap<>();
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) { sites.put(new Coords(x, y), (x + y) % 4); }
        }
        BoardScene scene = BoardIndustrialTest.scene(sites, 3, 0);
        var terrain = new GpuTerrain();
        var camera = new BoardCamera();
        camera.resize(1280, 960);
        camera.setIsometric(true);
        camera.fit(scene);
        try {
            terrain.update(scene);
            GpuReviewFrame.settle(terrain, null, scene, camera);
            var sources = GpuTerrain.class.getDeclaredMethod("scarSources", GpuSurfaceScars.Receiver.class);
            sources.setAccessible(true);
            Map<?, ?> models = (Map<?, ?>) GpuTestSupport.field(terrain, "plantScarModels");
            List<Object> first = new java.util.ArrayList<>(), second = new java.util.ArrayList<>();
            for (List<Object> pass : List.of(first, second)) {
                for (Coords coords : sites.keySet()) {
                    List<?> chunks = GpuTestSupport.field(terrain, "chunks");
                    int rows = GpuTestSupport.field(terrain, "chunkRows");
                    Map<?, ?> meshes = GpuTestSupport.field(chunks.get(coords.getX() / GpuTerrain.CHUNK_SIZE * rows
                          + coords.getY() / GpuTerrain.CHUNK_SIZE), "tileMeshes");
                    List<?> props = GpuTestSupport.field(meshes.get(coords), "props");
                    for (int index = 0; index < props.size(); index++) {
                        if (GpuTestSupport.field(props.get(index), "plantLayout") == null) { continue; }
                        List<?> found = (List<?>) sources.invoke(terrain, new GpuSurfaceScars.Receiver(coords, -1, index, -1));
                        assertFalse(found.isEmpty(), "A plant's near model gives its scars sources: " + coords);
                        pass.add(GpuTestSupport.field(models.get(coords), "model"));
                    }
                }
            }
            assertTrue(first.size() >= 70, "Scars on more than 70 plants: " + first.size());
            assertEquals(first.size(), models.size(), "One scar model a scarred plant");
            for (int i = 0; i < first.size(); i++) {
                assertSame(first.get(i), second.get(i), "The second pass makes no model again");
            }
        } finally {
            terrain.dispose();
        }
    }

    /** Every plant draws its pipework over the kit's pieces in the kit's materials, at every level. */
    private static void checkKits() {
        var assets = new GpuAssets();
        // A plant material's texture: one object for every part of every plant drawn in it (the kit's, held once).
        var shared = new java.util.HashMap<String, com.badlogic.gdx.graphics.Texture>();
        try {
            for (int family = 0; family < 4; family++) {
                for (int height : new int[] { 1, 7, 10 }) {
                    var scene = BoardIndustrialTest.scene(Map.of(BoardIndustrialTest.CENTER, family), height, 0);
                    var layout = BoardIndustrialTest.layout(scene, BoardIndustrialTest.CENTER);
                    // Its box (culling, roof bounds) holds everything its near level draws above its ground.
                    var box = assets.industrialBounds(layout);
                    var held = new BoundingBox(new Vector3(box.min).sub(.01f), new Vector3(box.max).add(.01f));
                    for (var mesh : BoardIndustrial.model(layout, 0).meshes) {
                        for (int i = 0; i < mesh.vertices.length; i += RigidGlb.STRIDE) {
                            if (mesh.vertices[i + 2] < 0) { continue; }
                            assertTrue(held.contains(new Vector3(mesh.vertices[i], mesh.vertices[i + 1], mesh.vertices[i + 2])),
                                  "Family " + family + ", height " + height + ": its box holds what it draws");
                        }
                    }
                    for (int lod = 0; lod < BoardIndustrial.LODS; lod++) {
                        var model = assets.industrialPipes(GpuAssets.pipework(new GpuAssets.PlantLevel(layout, lod)));
                        try {
                            assertFalse(model.nodes.isEmpty(), "Family " + family + ", height " + height + ", level " + lod);
                            // The GPU model's exact height: its tallest machine tops out at the hex's level, nothing higher.
                            assertEquals(height * BoardGeometry.MODEL_LEVEL_HEIGHT, model.calculateBoundingBox(new BoundingBox()).max.z, .001f,
                                  "Family " + family + ", height " + height + ", level " + lod + ": the model's height");
                            for (var node : model.nodes) {
                                for (var part : node.parts) {
                                    var diffuse = part.material.get(TextureAttribute.class, TextureAttribute.Diffuse);
                                    assertNotNull(diffuse, "The kit's material resolves: " + part.material.id);
                                    assertTrue(GeneratedMesh.boardName(part.material.id).startsWith("structures/industrial/plant-"),
                                          part.material.id);
                                    assertSame(shared.computeIfAbsent(GeneratedMesh.boardName(part.material.id),
                                          material -> diffuse.textureDescription.texture), diffuse.textureDescription.texture, part.material.id);
                                    assertFalse(part.material.has(BlendingAttribute.Type), "Plants are opaque: " + part.material.id);
                                }
                            }
                        } finally {
                            model.dispose();
                        }
                    }
                }
            }
        } finally { assets.dispose(); }
    }

    /** A drawn machine of a plant: where its first base piece stands in its hex (model units). */
    private static Vector3 machine(BoardIndustrial.Layout layout) {
        return BoardIndustrial.machines(layout, 0).pieces.stream().filter(piece -> piece.name().endsWith("-base")).findFirst()
              .orElseThrow().frame().getTranslation(new Vector3());
    }

    private static BoardScene scene(int height) {
        return scene(height, true);
    }

    private static BoardScene scene(int height, boolean neighbor) {
        return BoardScenes.scene(coords -> {
            var tile = BoardScenes.tile(coords, BoardScene.Surface.CONCRETE, 0, -1, 0);
            int index = SITES.indexOf(coords);
            if (!neighbor && index == 1) { index = -1; }
            Hex hex = new Hex(0);
            hex.addTerrain(new Terrain(Terrains.INDUSTRIAL, height + Math.max(0, index)));
            return BoardScenes.newTile(coords, 0, -1, false, 0, tile.surface(),
                  index < 0 ? List.of() : BoardFeatures.capture(hex, coords, Map.of(Terrains.INDUSTRIAL, asset(index))),
                  List.of(), BoardLiquid.NONE, null);
        });
    }

    private static void checkTerrain() throws Exception {
        var terrain = new GpuTerrain();
        var settings = new BoardAtmosphere.Settings(13, 0, 0, BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT,
              0, 0, new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 0, 0));
        var frame = new GpuReviewFrame(settings);
        var camera = new BoardCamera();
        camera.resize(1280, 960);
        var marker = new ModelBuilder().createBox(8, 8, 12, new Material(),
              VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal);
        File output = new File(System.getProperty("megamek.gpu.screenshots"), "heavy-industrial");
        assertTrue(output.isDirectory() || output.mkdirs());
        try {
            for (int height : new int[] { 4, 7 }) {
                BoardScene scene = scene(height);
                terrain.update(scene);
                saveGeometry(scene, output);
                camera.setIsometric(true);
                camera.fit(scene);
                camera.zoom(.55f);
                camera.center(BoardGeometry.center(new Coords(4, 3), 2));
                for (boolean tactical : new boolean[] { false, true }) {
                    // The Classic graphics build the tileset columns and keep the industrial structures.
                    terrain.setColumns(tactical);
                    terrain.update(scene);
                    frame.prepare(terrain, camera, scene);
                    GpuReviewFrame.settle(terrain, null, scene, camera);
                    assertTrue(terrain.ready(scene));
                    for (Coords coords : SITES) {
                        var center = BoardGeometry.center(coords, 0);
                        var machine = machine(BoardIndustrialTest.layout(scene, coords));
                        var unit = new ModelInstance(marker, new Vector3(center).add(0, 0, 6));
                        // The Tactical View never hides an industrial site a unit stands in: it has no storeys.
                        terrain.animate(0, List.of(unit), true);
                        var ray = new Ray(new Vector3(center).add(machine.x * BoardGeometry.hexScale(),
                              machine.y * BoardGeometry.hexScale(), 400),
                              new Vector3(0, 0, -1));
                        var selection = terrain.selectionHit(scene, ray);
                        assertNotNull(selection);
                        assertEquals(coords, selection.coords());
                        assertEquals(400, Math.sqrt(selection.distance()), .15f, "Hover passes through machinery to ground");
                        var physical = terrain.hit(scene, ray);
                        assertNotNull(physical);
                        assertTrue(physical.distance() < selection.distance() - 1, "Effects still hit the physical equipment");
                        // A pick job made to fail: the pick meets the machines' boxes, now and after, and never throws.
                        @SuppressWarnings("unchecked")
                        var picks = (Map<Coords, java.util.concurrent.CompletableFuture<?>>) GpuTestSupport.field(terrain, "plantTriangles");
                        picks.put(coords, java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("made to fail")));
                        assertNotNull(terrain.hit(scene, ray), "A failed pick job meets the machines' boxes");
                        assertNotNull(terrain.hit(scene, ray), "Later picks meet them too");
                        picks.remove(coords);
                    }
                    checkFailedJobs(terrain, scene);
                    checkNothingHidden(terrain);
                    frame.render(terrain, camera, scene);
                    GpuReviewFrame.save(new File(output, "height-" + height + (tactical ? "-tactical" : "-3d") + ".png"));
                    if (!tactical && height == 4) {
                        float zoom = camera.camera.zoom;
                        camera.camera.zoom = .11f;
                        camera.center(BoardGeometry.center(SITES.get(1), 2));
                        frame.render(terrain, camera, scene);
                        GpuReviewFrame.save(new File(output, "materials-close.png"));
                        checkOneByOne(terrain, frame, camera, scene);
                        for (int family : new int[] { 0, 1, 3 }) {
                            var layout = BoardIndustrialTest.layout(scene, SITES.get(family));
                            var machine = machine(layout);
                            camera.camera.zoom = .055f;
                            camera.center(BoardGeometry.center(SITES.get(family), layout.levels())
                                  .add(machine.x * BoardGeometry.hexScale(), machine.y * BoardGeometry.hexScale(), 0));
                            for (int angle = 0; angle < 4; angle++) {
                                frame.render(terrain, camera, scene);
                                GpuReviewFrame.save(new File(output, "machine-" + family + "-orbit-" + angle + ".png"));
                                camera.orbit(90, 0);
                            }
                        }
                        camera.camera.zoom = zoom;
                        camera.center(BoardGeometry.center(new Coords(4, 3), 2));
                    }
                    camera.zoom(5);
                    frame.render(terrain, camera, scene);
                    checkNothingHidden(terrain);
                    camera.zoom(.2f);
                }
            }
            terrain.setColumns(false);
            BoardScene connected = scene(4);
            terrain.update(connected);
            // Until the 3D terrain is installed again a pick finds nothing.
            GpuReviewFrame.settle(terrain, null, connected, camera);
            var port = BoardIndustrialTest.layout(connected, SITES.getFirst()).ports().getFirst();
            var joint = BoardGeometry.center(SITES.getFirst(), 0).add(port.x(), port.y(), 0);
            var ray = new Ray(joint.add(0, 0, 400), new Vector3(0, 0, -1));
            float before = terrain.hit(connected, ray).distance();
            BoardScene isolated = scene(4, false);
            terrain.update(isolated);
            GpuReviewFrame.settle(terrain, null, isolated, camera);
            assertTrue(terrain.hit(isolated, ray).distance() > before + 1,
                  "Removing a neighbor rebuilds the surviving installation without its connecting pipe");
        } finally {
            marker.dispose();
            frame.dispose();
            terrain.dispose();
        }
    }

    /**
     * A pipework job made to fail: its list takes the plants' machines alone (no pipework) and the job goes; the wait at a
     * commit or a dispose (endPlantJobs) drops a failed job without throwing.
     */
    @SuppressWarnings("unchecked")
    private static void checkFailedJobs(GpuTerrain terrain, BoardScene scene) throws Exception {
        var failed = java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("made to fail"));
        var pipework = GpuTerrain.class.getDeclaredMethod("pipework", java.util.concurrent.CompletableFuture.class, List.class, List.class);
        pipework.setAccessible(true);
        var layout = BoardIndustrialTest.layout(scene, SITES.get(0));
        var made = (List<GpuAssets.Pipework>) pipework.invoke(null, failed, List.of(new GpuAssets.PlantLevel(layout, 0)), List.of(SITES.get(0)));
        assertNull(made.getFirst().mesh(), "A failed job's plant has no pipework");
        assertFalse(made.getFirst().machines().pieces.isEmpty(), "A failed job's plant keeps its machines");
        var jobs = (Map<Object, java.util.concurrent.CompletableFuture<?>>) GpuTestSupport.field(terrain, "plantJobs");
        jobs.put(List.of("made to fail"), failed);
        var end = GpuTerrain.class.getDeclaredMethod("endPlantJobs");
        end.setAccessible(true);
        end.invoke(terrain);
        assertTrue(jobs.isEmpty(), "A commit's wait drops a failed job");
    }

    /**
     * A chunk that draws its props one by one (an editor preview, a dragged building: GpuTerrain#hidden) still draws
     * its plants, in colour, depth and shadow: the frame stays the same. A plant receives decals (its faces) and is a
     * scar's source.
     */
    @SuppressWarnings("unchecked")
    private static void checkOneByOne(GpuTerrain terrain, GpuReviewFrame frame, BoardCamera camera, BoardScene scene) throws Exception {
        byte[] packed = frameBytes();
        List<?> chunks = (List<?>) GpuTestSupport.field(terrain, "chunks");
        for (Object chunk : chunks) { ((java.util.Set<Coords>) GpuTestSupport.field(chunk, "hiddenInteriors")).add(new Coords(-9, -9)); }
        frame.render(terrain, camera, scene);
        byte[] oneByOne = frameBytes();
        for (Object chunk : chunks) { ((java.util.Set<Coords>) GpuTestSupport.field(chunk, "hiddenInteriors")).clear(); }
        int differ = 0;
        for (int i = 0; i < packed.length; i += 4) {
            for (int c = 0; c < 3; c++) {
                if (Math.abs((packed[i + c] & 255) - (oneByOne[i + c] & 255)) > 8) { differ++; break; }
            }
        }
        assertTrue(differ < packed.length / 4 / 200, "Plants draw when a chunk draws its props one by one: " + differ + " px differ");
        var receiverFaces = GpuTerrain.class.getDeclaredMethod("receiverFaces", Class.forName(GpuTerrain.class.getName() + "$Prop"), BoardScene.class);
        receiverFaces.setAccessible(true);
        var scarSources = GpuTerrain.class.getDeclaredMethod("scarSources", Vector3.class, float.class);
        scarSources.setAccessible(true);
        int plants = 0;
        for (Object chunk : chunks) {
            for (Object prop : (List<?>) GpuTestSupport.field(chunk, "cutaways")) {
                if (GpuTestSupport.field(prop, "plantLayout") == null) { continue; }
                plants++;
                assertFalse(((List<?>) receiverFaces.invoke(terrain, prop, scene)).isEmpty(), "A plant receives decals");
                Coords at = (Coords) GpuTestSupport.field(prop, "coords");
                var sources = (List<GpuSurfaceScars.Source>) scarSources.invoke(terrain, BoardGeometry.center(at, 1), 12f);
                assertTrue(sources.stream().anyMatch(source -> source.receiver().prop() >= 0), "A plant is a scar's source at " + at);
            }
        }
        assertTrue(plants > 0);
    }

    private static byte[] frameBytes() {
        int width = Gdx.graphics.getBackBufferWidth(), height = Gdx.graphics.getBackBufferHeight();
        var image = com.badlogic.gdx.graphics.Pixmap.createFromFrameBuffer(0, 0, width, height);
        try {
            byte[] out = new byte[image.getPixels().limit()];
            image.getPixels().get(out);
            return out;
        } finally {
            image.dispose();
        }
    }

    private static void checkNothingHidden(GpuTerrain terrain) throws Exception {
        int count = 0;
        assertTrue(((java.util.Set<?>) GpuTestSupport.field(terrain, "hiddenBuildings")).isEmpty());
        for (Object chunk : (List<?>) GpuTestSupport.field(terrain, "chunks")) {
            for (Object prop : (List<?>) GpuTestSupport.field(chunk, "cutaways")) {
                count++;
                // A plant's prop holds an empty stub; its kit's opacity is checked with the kits (#checkKits).
                assertTrue((boolean) GpuTestSupport.field(prop, "industrial"));
                assertNull(GpuTestSupport.field(prop, "building"));
            }
        }
        assertEquals(4, count, "Only the four industrial shells, without generated interior floors");
    }

    private static void saveGeometry(BoardScene scene, File output) throws java.io.IOException {
        var json = new StringBuilder("{\"models\":[");
        for (int i = 0; i < SITES.size(); i++) {
            if (i > 0) { json.append(','); }
            var data = BoardIndustrial.model(BoardIndustrialTest.layout(scene, SITES.get(i)));
            var position = BoardGeometry.center(SITES.get(i), 0);
            json.append("{\"name\":\"").append((char) ('a' + i)).append("\",\"vertices\":")
                  .append(java.util.Arrays.toString(data.meshes.first().vertices))
                  .append(",\"position\":").append(java.util.Arrays.toString(new float[] { position.x, position.y, position.z }))
                  .append('}');
        }
        java.nio.file.Files.writeString(new File(output, "geometry.json").toPath(), json.append("]}").toString());
    }
}
