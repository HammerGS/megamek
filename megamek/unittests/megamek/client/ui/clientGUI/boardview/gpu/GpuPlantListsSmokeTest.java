/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.board.Coords;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A live view's plant lists (levels dissolve, pipework made on the workers): what zooms across the plants' levels place
 * in the instance pools is freed again, the idle lists stay within their budget, the jobs end, and a pick meets the
 * machines' boxes while its triangles are made, the triangles once they are.
 */
@Tag("on-demand")
class GpuPlantListsSmokeTest {
    /** Frames a zoom step may take to settle (its detail, its plants' jobs and installs, the levels' dissolve). */
    private static final int SETTLE_FRAMES = 1200;

    @Test
    void zoomsAcrossLevelsFreeWhatTheyPlace() throws Exception {
        Map<Coords, Integer> sites = new HashMap<>();
        for (int x = 1; x <= 7; x++) {
            for (int y = 1; y <= 7; y++) {
                if (BoardIndustrialTest.CENTER.distance(x, y) <= 3) { sites.put(new Coords(x, y), (x + y) % 4); }
            }
        }
        BoardScene scene = BoardIndustrialTest.scene(sites, 3, 0);
        var near = new GpuAssets.PlantLevel(BoardIndustrialTest.layout(scene, BoardIndustrialTest.CENTER), 0);
        var limited = GpuAssets.pipework(near, false);
        assertEquals(0, limited.machines().lod, "A pan beyond the pipework budget keeps the near machines");
        assertEquals(1, limited.drawn().lod, "Only the pipework switches to strips");
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var config = GpuBoardWindow.configuration(false);
        config.setWindowedMode(1280, 720);
        config.setInitialVisible(false);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                GpuTerrain terrain = new GpuTerrain();
                GpuReviewFrame frame = new GpuReviewFrame(new BoardAtmosphere.Settings(10, 0, 0, BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 0));
                try {
                    BoardCamera camera = new BoardCamera();
                    camera.resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
                    camera.setIsometric(true);
                    terrain.update(scene);
                    terrain.dissolveLevels = true;
                    Coords at = BoardIndustrialTest.CENTER;
                    camera.camera.zoom = 1;
                    camera.center(BoardGeometry.center(at, 2));
                    float pxAtOne = BoardGeometry.width() * BoardCamera.pixelsPerUnit(camera.camera);
                    Map<?, ?> jobs = (Map<?, ?>) GpuTestSupport.field(terrain, "plantJobs");
                    Map<?, ?> installs = (Map<?, ?>) GpuTestSupport.field(terrain, "installs");
                    long[] used = new long[7];
                    for (int cycle = 1; cycle <= 6; cycle++) {
                        for (float px : new float[] { 500, 160, 50, 20, 12, 50 }) {
                            camera.camera.zoom = pxAtOne / px;
                            camera.center(BoardGeometry.center(at, 2));
                            int overlapping = settle(terrain, frame, camera, scene, jobs, installs);
                            if (px <= 50) {
                                assertTrue(overlapping >= 2, "A new level must overlap the old one at " + px + " px per hex");
                            }
                        }
                        // A whole cycle, every job ended: the same state every run.
                        used[cycle] = used(terrain);
                        assertTrue(jobs.isEmpty() && installs.isEmpty(), "No plant job or install is left open");
                        assertTrue((Long) GpuTestSupport.field(terrain, "idleBytes") <= BoardIndustrial.NEAR_PIPEWORK_BYTES,
                              "The idle lists stay within their budget");
                        for (String cache : List.of("detailCache", "farCache")) {
                            Map<Integer, GpuTerrain.Chunk> held = GpuTestSupport.field(terrain, cache);
                            for (GpuTerrain.Chunk chunk : held.values()) {
                                assertNull(chunk.plantCache, "An inactive terrain version must not pin a plant list");
                            }
                        }
                    }
                    // Each zoom lists the plants at other levels and the lists left go idle within their budget: the first
                    // cycle makes every level's list, and every later cycle takes the pools to the same bytes.
                    System.out.println("PLANT LISTS pools by cycle " + java.util.Arrays.toString(used));
                    for (int cycle = 3; cycle <= 6; cycle++) {
                        assertTrue(Math.abs(used[cycle] - used[2]) <= 4096,
                              "The pools' taken bytes hold from cycle to cycle: " + java.util.Arrays.toString(used));
                    }
                    // A pick whose triangles are still being made (an unfinished job) meets the machines' boxes; once the
                    // worker has made them, the pick meets the triangles and the boxes are not asked again.
                    GpuReviewFrame.settle(terrain, null, scene, camera);
                    assertTrue(terrain.ready(scene), "The view picks once it is ready");
                    @SuppressWarnings("unchecked")
                    var picks = (Map<Coords, CompletableFuture<?>>) GpuTestSupport.field(terrain, "plantTriangles");
                    var boxes = (Map<?, ?>) GpuTestSupport.field(terrain, "plantBoxes");
                    var machine = BoardIndustrial.machines(BoardIndustrialTest.layout(scene, at), 0).pieces.stream()
                          .filter(piece -> piece.name().endsWith("-base")).findFirst().orElseThrow().frame().getTranslation(new Vector3());
                    Vector3 ground = BoardGeometry.center(at, 0);
                    var ray = new Ray(new Vector3(ground).add(machine.x * BoardGeometry.hexScale(), machine.y * BoardGeometry.hexScale(), 400),
                          new Vector3(0, 0, -1));
                    picks.clear();
                    boxes.clear();
                    picks.put(at, new CompletableFuture<>());
                    var first = terrain.hit(scene, ray);
                    assertTrue(boxes.containsKey(at), "A pick while the triangles are made meets the machines' boxes");
                    assertTrue(first != null && Math.sqrt(first.distance()) < 399, "The boxes stand above the ground");
                    picks.clear();
                    boxes.clear();
                    terrain.hit(scene, ray);
                    assertTrue(picks.containsKey(at), "A pick of a plant asks a worker for its triangles");
                    long deadline = System.nanoTime() + 30_000_000_000L;
                    while (!picks.get(at).isDone() && System.nanoTime() < deadline) { Thread.sleep(5); }
                    assertTrue(picks.get(at).isDone() && !picks.get(at).isCompletedExceptionally(), "The worker makes them");
                    boxes.clear();
                    var second = terrain.hit(scene, ray);
                    assertFalse(boxes.containsKey(at), "Once made, the pick meets the triangles, not the boxes");
                    assertTrue(second != null && Math.sqrt(second.distance()) < 399, "The plant's triangles stand above the ground");
                } catch (Throwable error) {
                    failure.set(error);
                } finally {
                    frame.dispose();
                    terrain.dispose();
                    Gdx.app.exit();
                }
            }
        }, config);
        if (failure.get() != null) { throw new AssertionError("Plant lists", failure.get()); }
    }

    /**
     * Count the frames drawing both levels. A job can finish long after the zoom. Its dissolve must still run, and
     * release its instances before the pool measurement.
     */
    private static int settle(GpuTerrain terrain, GpuReviewFrame frame, BoardCamera camera, BoardScene scene,
          Map<?, ?> jobs, Map<?, ?> installs) throws Exception {
        GpuReviewFrame.settle(terrain, null, scene, camera);
        long deadline = System.nanoTime() + 60_000_000_000L;
        int quiet = 0, overlapping = 0;
        List<GpuTerrain.Chunk> chunks = GpuTestSupport.field(terrain, "chunks");
        for (int f = 0; f < SETTLE_FRAMES && quiet < 30; f++) {
            terrain.animate(1 / 60f, List.of());
            frame.render(terrain, camera, scene);
            boolean changing = chunks.stream().anyMatch(chunk -> chunk.plantDissolve != null);
            if (changing) { overlapping++; }
            quiet = !changing && jobs.isEmpty() && installs.isEmpty() ? quiet + 1 : 0;
            if (!jobs.isEmpty()) { Thread.sleep(2); }
            assertTrue(System.nanoTime() < deadline, "The plants' jobs settle");
        }
        assertEquals(30, quiet, "The plants' jobs and installs end within " + SETTLE_FRAMES + " frames");
        return overlapping;
    }

    /** The instance pools' taken bytes: instances, vertices and indices, read from their stores. */
    private static long used(GpuTerrain terrain) throws ReflectiveOperationException {
        Object indirect = GpuTestSupport.field(terrain, "indirect");
        long total = taken(GpuTestSupport.field(indirect, "instances"));
        for (Object blocks : ((Map<?, ?>) GpuTestSupport.field(indirect, "pools")).values()) {
            for (Object pool : (List<?>) blocks) {
                total += taken(GpuTestSupport.field(pool, "vertices")) + taken(GpuTestSupport.field(pool, "indices"));
            }
        }
        return total;
    }

    private static long taken(Object store) throws ReflectiveOperationException {
        int capacity = (Integer) GpuTestSupport.field(store, "capacity"), bytes = (Integer) GpuTestSupport.field(store, "bytes");
        long free = 0;
        for (Object size : ((Map<?, ?>) GpuTestSupport.field(store, "free")).values()) { free += (Integer) size; }
        return (capacity - free) * bytes;
    }
}
