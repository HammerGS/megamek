/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntPredicate;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.profiling.GLProfiler;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.ScreenUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The draw buckets with a material chosen per chunk:
 * pixels against the parts drawn alone, the draws issued, the sources and the pool across a change of selection, an
 * edited chunk, and a part outside the pool.
 */
@Tag("on-demand")
class GpuBucketBridgeSmokeTest {
    private static final VertexAttributes LAYOUT = new VertexAttributes(VertexAttribute.Position(),
          VertexAttribute.Normal());

    @Test
    void bucketsPreservePixelsDrawsAndSourcesAcrossAMaterialSelection() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var config = GpuBoardWindow.configuration(false);
        config.setWindowedMode(640, 480);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                try { check(); }
                catch (Throwable error) { failure.set(error); }
                finally { Gdx.app.exit(); }
            }
        }, config);
        if (failure.get() != null) { throw new AssertionError("Draw bucket lifecycle", failure.get()); }
    }

    private record Source(Model owner, Array<Renderable> parts) { }

    /** One quad of a chunk: in {@code pool}, as the terrain uploads its ground, or (null) in buffers of its own. */
    private static Source source(GpuGeometryPool pool, int index, float elevation) {
        float x = index * 240 - 800;
        float[] vertices = {
              x, -120, elevation, 0, 0, 1, x + 180, -120, elevation, 0, 0, 1,
              x + 180, 120, elevation, 0, 0, 1, x, 120, elevation, 0, 0, 1 };
        GpuUploadedMesh mesh = pool == null ? new GpuUploadedMesh(LAYOUT, 4, 6)
              : GpuUploadedMesh.pooled(pool, LAYOUT, 4, 6);
        mesh.setVertices(vertices);
        mesh.setIndices(new short[] { 0, 1, 2, 2, 3, 0 });
        ModelBuilder builder = new ModelBuilder();
        builder.begin();
        builder.manage(mesh);
        builder.part("ground", mesh, GL20.GL_TRIANGLES, 0, 6,
              new Material("ground", ColorAttribute.createDiffuse(Color.YELLOW)));
        Model model = builder.end();
        return new Source(model, GpuTerrainDepth.snapshot(List.of(new ModelInstance(model))));
    }

    /** The chunks and their rows, made again when a chunk's source or its selection changed. */
    private static final class Chunks {
        final List<Source> sources = new ArrayList<>();
        final Material other = new Material("ground#other", ColorAttribute.createDiffuse(Color.GREEN));
        private final GpuBucketBridge.Parts[] parts = new GpuBucketBridge.Parts[8];
        private final Source[] partsOf = new Source[8];
        private final boolean[] partsSelected = new boolean[8];

        GpuBucketBridge.Parts parts(GpuBucketBridge bridge, int chunk, boolean selected) {
            Source source = sources.get(chunk);
            if (!bridge.current(parts[chunk]) || partsOf[chunk] != source || partsSelected[chunk] != selected) {
                parts[chunk] = bridge.parts(selected ? inOther(source.parts()) : source.parts());
                partsOf[chunk] = source;
                partsSelected[chunk] = selected;
            }
            return parts[chunk];
        }

        /** Copies of {@code parts} in the other material: their sources keep their own. */
        private Array<Renderable> inOther(Array<Renderable> parts) {
            Array<Renderable> copies = new Array<>();
            for (Renderable part : parts) {
                Renderable copy = new Renderable().set(part);
                copy.material = other;
                copies.add(copy);
            }
            return copies;
        }
    }

    private static void check() {
        var camera = new BoardCamera();
        camera.resize(640, 480);
        camera.setIsometric(false);
        camera.orbit(45, 54.73561f);
        camera.camera.zoom = 5;
        camera.center(new Vector3());
        ModelBatch batch = new ModelBatch();
        GpuGeometryPool pool = new GpuGeometryPool();
        GpuBucketBridge bridge = new GpuBucketBridge();
        Chunks chunks = new Chunks();
        List<Source> owned = new ArrayList<>();
        GLProfiler profiler = new GLProfiler(Gdx.graphics);
        IntPredicate none = chunk -> false, mixed = chunk -> chunk < 2, all = chunk -> true;
        try {
            for (int i = 0; i < 8; i++) { chunks.sources.add(source(pool, i, 0)); }
            owned.addAll(chunks.sources);
            GpuGeometryPool.Usage loaded = pool.usage();
            assertEquals(1, loaded.slabs(), "Eight small meshes of one layout share one slab");

            byte[] full = parity(batch, bridge, camera, chunks, -1, none);
            int lit = 0;
            for (int i = 0; i < full.length; i += 4) {
                if (Byte.toUnsignedInt(full[i]) > 100) { lit++; }
            }
            assertTrue(lit > 500, "The parity image must contain actual geometry");
            draws(batch, bridge, camera, chunks, -1, none, profiler, 1, 8, 0);
            parity(batch, bridge, camera, chunks, 1, none);
            parity(batch, bridge, camera, chunks, 0, none);
            parity(batch, bridge, camera, chunks, 0b10101110, none);
            draws(batch, bridge, camera, chunks, 0b00001110, none, profiler, 1, 3, 0);

            // A material chosen per chunk: one bucket a material, whichever chunks take it.
            draws(batch, bridge, camera, chunks, -1, mixed, profiler, 2, 8, 0);
            draws(batch, bridge, camera, chunks, -1, all, profiler, 1, 8, 0);
            draws(batch, bridge, camera, chunks, 0b00001011, mixed, profiler, 2, 3, 0);
            assertEquals(loaded, pool.usage(), "A selection changes rows, never the pool's buffers");

            // An edited chunk: its new mesh's rows, at once.
            Source replacement = source(pool, 0, 12);
            owned.add(replacement);
            chunks.sources.set(0, replacement);
            parity(batch, bridge, camera, chunks, -1, none);
            draws(batch, bridge, camera, chunks, -1, mixed, profiler, 2, 8, 0);

            // A part outside the pool draws alone, in the material chosen for its chunk.
            Source unpooled = source(null, 1, 0);
            owned.add(unpooled);
            chunks.sources.set(1, unpooled);
            draws(batch, bridge, camera, chunks, -1, mixed, profiler, 2, 7, 1);

            // Without rows every part draws alone, the pooled ones as draws a profiler counts.
            bridge.setEnabled(false);
            GL20 originalGl = Gdx.gl20;
            profiler.enable();
            profiler.reset();
            long multiDraws = GpuDrawBuckets.multiDraws;
            try {
                draw(batch, bridge, camera, chunks, -1, mixed);
                assertEquals(8, profiler.getDrawCalls(), "Every part draws alone");
                assertEquals(multiDraws, GpuDrawBuckets.multiDraws, "and no bucket draws");
            } finally {
                GpuStageTimings.stopCounting(profiler, originalGl);
                bridge.setEnabled(true);
            }
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            if (profiler.isEnabled()) { profiler.disable(); }
            bridge.dispose();
            batch.dispose();
            owned.forEach(value -> value.owner().dispose());
            assertEquals(0, pool.usage().slabs(), "A slab is freed when its last mesh leaves");
            pool.dispose();
        }
    }

    /** The frame with the buckets against the frame with every part drawn alone: the same pixels. */
    private static byte[] parity(ModelBatch batch, GpuBucketBridge bridge, BoardCamera camera, Chunks chunks,
          int visible, IntPredicate selected) {
        bridge.setEnabled(false);
        draw(batch, bridge, camera, chunks, visible, selected);
        byte[] alone = ScreenUtils.getFrameBufferPixels(0, 0, 640, 480, false);
        bridge.setEnabled(true);
        draw(batch, bridge, camera, chunks, visible, selected);
        assertArrayEquals(alone, ScreenUtils.getFrameBufferPixels(0, 0, 640, 480, false),
              "The buckets draw the pixels their parts draw alone");
        return alone;
    }

    private static void draw(ModelBatch batch, GpuBucketBridge bridge, BoardCamera camera, Chunks chunks, int visible,
          IntPredicate selected) {
        Gdx.gl.glDepthMask(true);
        ScreenUtils.clear(.05f, .05f, .05f, 1, true);
        bridge.begin();
        for (int i = 0; i < chunks.sources.size(); i++) {
            if (visible < 0 || (visible & (1 << i)) != 0) { bridge.show(chunks.parts(bridge, i, selected.test(i))); }
        }
        batch.begin(GdxCamera.of(camera.camera));
        bridge.render(batch, null, true);
        batch.end();
    }

    /**
     * After the parity check: the frame issues {@code multiDraws} bucket draws of {@code rows} parts in all, and
     * {@code alone} draws a profiler counts (the parts outside the pool).
     */
    private static void draws(ModelBatch batch, GpuBucketBridge bridge, BoardCamera camera, Chunks chunks, int visible,
          IntPredicate selected, GLProfiler profiler, int multiDraws, int rows, int alone) {
        parity(batch, bridge, camera, chunks, visible, selected);
        GL20 originalGl = Gdx.gl20;
        profiler.enable();
        profiler.reset();
        long drawsBefore = GpuDrawBuckets.multiDraws, partsBefore = GpuDrawBuckets.partsDrawn;
        try {
            draw(batch, bridge, camera, chunks, visible, selected);
            assertEquals(multiDraws, GpuDrawBuckets.multiDraws - drawsBefore, "One multi-draw a bucket with rows");
            assertEquals(rows, GpuDrawBuckets.partsDrawn - partsBefore, "Every visible part in the pool is a row");
            assertEquals(alone, profiler.getDrawCalls(), "Only parts outside the pool draw alone");
        } finally { GpuStageTimings.stopCounting(profiler, originalGl); }
    }
}
