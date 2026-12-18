/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.profiling.GLProfiler;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.Array;
import megamek.common.Configuration;
import megamek.common.board.Coords;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * What the board tests share: Swing-thread calls, reflective access to the view's fields, draws through the terrain's
 * GPU-driven path, and the staged data.
 */
final class GpuTestSupport {
    private GpuTestSupport() { }

    /** Runs an action on the Swing thread and returns its result. */
    static <T> T onSwing(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }

    /** Reads a private field, declared on the owner's class or a superclass. */
    @SuppressWarnings("unchecked")
    static <T> T field(Object owner, String name) {
        try {
            return (T) declared(owner, name).get(owner);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(name, e);
        }
    }

    /** Writes a private field, declared on the owner's class or a superclass. */
    static void set(Object owner, String name, Object value) {
        try {
            declared(owner, name).set(owner, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(name, e);
        }
    }

    /** A world point on the window, in place: the camera's viewport is the whole window, y up from its lower edge. */
    static Vector3 windowPoint(Camera camera, Vector3 point) {
        return camera.project(point, 0, 0, Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
    }

    /** The camera's ray through a point of a viewport of this size, y down from the window's top edge. */
    static Ray windowRay(Camera camera, float x, float y, float width, float height) {
        return camera.pickRay(x, Gdx.graphics.getHeight() - y, width, height);
    }

    /** The terrain's GPU-driven path (GpuIndirectInstances): its passes draw every instanced part and tree with it. */
    static GpuIndirectInstances indirect(GpuTerrain terrain) { return field(terrain, "indirect"); }

    /**
     * The vertices {@code draw} submits: the profiler's count of its draw calls, and the indices the GPU-driven path's
     * commands name (GpuIndirectInstances#indicesDrawn), which the profiler never sees. Resets the profiler first.
     */
    static int vertices(GLProfiler profiler, Runnable draw) {
        profiler.reset();
        long indirect = GpuIndirectInstances.indicesDrawn;
        draw.run();
        // The path's share first, as whole numbers: the profiler's total is a float, too coarse for the running count.
        return (int) profiler.getVertexCount().total + (int) (GpuIndirectInstances.indicesDrawn - indirect);
    }

    /**
     * The draws of {@code list} alone in {@code pass} of the terrain's GPU-driven path, gathered as its frame gathers
     * them (GpuTerrain#renderIndirect): render them with a batch begun on {@code camera}; release the list after its end.
     */
    static Array<Renderable> draws(GpuIndirectInstances indirect, GpuIndirectInstances.Pass pass,
          GpuIndirectInstances.Instances list, Camera camera, Environment environment) {
        indirect.begin(pass);
        indirect.add(pass, list);
        Array<Renderable> draws = indirect.renderables(pass, pass.standing() ? camera : null);
        for (Renderable part : draws) {
            part.shader = null;
            part.environment = environment;
        }
        return draws;
    }

    /**
     * Draws the stand, every tree at {@code level}, with {@code trees}' models through the terrain's GPU-driven path, as
     * its colour pass draws trees, with {@code batch} from {@code camera}.
     */
    static void drawTrees(GpuTerrain terrain, GpuTreeInstances trees, GpuTreeInstances.Stand stand, int level,
          ModelBatch batch, Camera camera, Environment environment) {
        GpuIndirectInstances indirect = indirect(terrain);
        var list = trees.list(indirect, null, stand, level, false);
        batch.begin(GdxCamera.of(camera));
        for (Renderable part : draws(indirect, GpuIndirectInstances.Pass.TREE_COLOUR, list, camera, environment)) {
            batch.render(part);
        }
        batch.end();
        GpuIndirectInstances.release(list);
    }

    /**
     * A unit's stand-in on the ground of a hex at level 0, for {@link GpuTerrain#animate}: the Tactical View hides a
     * building around it. The caller disposes its model.
     */
    static ModelInstance occupant(Coords at) {
        var box = new ModelBuilder().createBox(4, 4, 12, new Material(), VertexAttributes.Usage.Position);
        return new ModelInstance(box, BoardGeometry.center(at, 0).add(0, 0, 6));
    }

    private static Field declared(Object owner, String name) throws NoSuchFieldException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                // Declared further up.
            }
        }
        throw new NoSuchFieldException(name);
    }

    /**
     * Runs a test class against the staged data and restores the data folder afterwards: earlier test classes can
     * leave it on testresources.
     */
    static final class StagedData implements BeforeAllCallback, AfterAllCallback {
        private File original;

        @Override
        public void beforeAll(ExtensionContext context) {
            original = Configuration.dataDir();
            Configuration.setDataDir(null);
        }

        @Override
        public void afterAll(ExtensionContext context) {
            Configuration.setDataDir(original);
        }
    }
}
