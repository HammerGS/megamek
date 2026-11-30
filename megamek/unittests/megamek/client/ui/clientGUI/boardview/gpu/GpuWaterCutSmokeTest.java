/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.ScreenUtils;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * GpuWaterCut through the units' outline programs (GpuUnitVisibility#renderCut): a unit's cross-section at the water is
 * filled inside it and empty outside, also over a second closed part that overlaps it below the water, whose top the
 * nearest surface alone would read as outside; a part wholly under the water leaves no cut.
 */
@Tag("on-demand")
class GpuWaterCutSmokeTest {
    @Test
    void cutFillsTheCrossSectionAlsoOverOverlappingParts() {
        var failure = new AtomicReference<Throwable>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setWindowedMode(320, 240);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                var manager = new GpuShaderManager();
                try { manager.run(GpuWaterCutSmokeTest::checkCut); }
                catch (Throwable error) { failure.set(error); }
                finally { manager.close(); Gdx.app.exit(); }
            }
        }, configuration);
        if (failure.get() != null) { throw new AssertionError("Water cut", failure.get()); }
    }

    private static void checkCut() {
        // A tall box through the water (its plane at z 0) and a low one wholly under it, overlapping the tall one's
        // east half and reaching beyond it; one level a side, so the tile camera's depth holds both.
        float size = BoardGeometry.level();
        long attributes = VertexAttributes.Usage.Position | VertexAttributes.Usage.Normal;
        var builder = new ModelBuilder();
        builder.begin();
        builder.part("tall", GL20.GL_TRIANGLES, attributes, new Material()).box(0, 0, 0, size, size, 2 * size);
        builder.part("low", GL20.GL_TRIANGLES, attributes, new Material())
              .box(size * .5f, 0, -size * .6f, size, size * .5f, size * .5f);
        Model model = builder.end();
        var visibility = new GpuUnitVisibility();
        var cut = new GpuWaterCut();
        try {
            var waders = new GpuWaders();
            waders.count = 1;
            waders.bodies[2] = size / 2;
            waders.shapes[0] = size / 2;
            waders.shapes[1] = size / 2;
            waders.shapes[2] = 1;
            waders.instances[0] = new ModelInstance(model);
            cut.render(waders, 0, 1, 0, 0, visibility::renderCut);
            FrameBuffer atlas = GpuTestSupport.field(cut, "atlas");
            byte[] pixels;
            atlas.begin();
            try {
                pixels = ScreenUtils.getFrameBufferPixels(0, 0, GpuWaterCut.TILE, GpuWaterCut.TILE, false);
            } finally { atlas.end(); }
            // Tile 0 spans 2 x HALF x size/2 world units, centred on the unit: a world x to its texel column.
            float texels = GpuWaterCut.TILE / (GpuWaterCut.HALF * size);
            int middle = GpuWaterCut.TILE / 2;
            assertEquals(255, alpha(pixels, middle, middle), "Inside the tall box");
            assertEquals(255, alpha(pixels, middle + Math.round(.3f * size * texels), middle),
                  "Inside the tall box over the low one's top");
            assertEquals(0, alpha(pixels, middle + Math.round(.8f * size * texels), middle),
                  "Over the low box alone, wholly under the water");
            assertEquals(0, alpha(pixels, 4, 4), "Open water");
            // A part posed apart from the unit (as an idle animation does) moves its cut: the atlas is drawn again.
            var node = waders.instances[0].nodes.first();
            node.translation.add(size, 0, 0);
            waders.instances[0].calculateTransforms();
            cut.render(waders, 0, 1, 0, 0, visibility::renderCut);
            atlas.begin();
            try {
                pixels = ScreenUtils.getFrameBufferPixels(0, 0, GpuWaterCut.TILE, GpuWaterCut.TILE, false);
            } finally { atlas.end(); }
            assertEquals(0, alpha(pixels, middle, middle), "Where the tall box stood before it moved");
            assertEquals(255, alpha(pixels, middle + Math.round(size * texels), middle), "Where it stands now");
            assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError());
        } finally {
            cut.dispose();
            visibility.dispose();
            model.dispose();
        }
    }

    private static int alpha(byte[] pixels, int x, int y) {
        return Byte.toUnsignedInt(pixels[(y * GpuWaterCut.TILE + x) * 4 + 3]);
    }
}
