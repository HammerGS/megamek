/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.FloatArray;

/**
 * A half-resolution layer for soft volumes (fire, smoke, dust): they are drawn premultiplied into its buffer, a quarter
 * of the scene's pixels, and joined to the scene along the opaque depth's edges. The caller owns the blend state.
 * <p>
 * Only the rectangle round the volumes (#cover) is cleared and composited: the rest of the layer stays zero, cleared
 * once when the buffer is made and wherever a draw left something since, and the composite of zero leaves the scene's
 * pixel as it is. So a frame with a few small volumes neither clears nor composites the whole screen, and one without
 * any does neither.
 */
final class GpuEffectLayer implements Disposable {
    /** Texels round a volume's rectangle: the composite reads a 2x2 block of the layer's texels per pixel. */
    private static final int MARGIN = 2;
    private FrameBuffer buffer;
    private GpuShaderManager.Shared composite;
    private Mesh quad;
    /**
     * The rectangle this draw covers and the one the buffer may still hold something in from the last draw, in layer
     * texels (x0, y0, x1, y1, the ends exclusive; empty while x0 >= x1).
     */
    private final int[] covered = new int[4], dirty = new int[4];
    /** The coming draw's volumes: the eight world corners (x, y, z) of each proxy as its vertex program places it. */
    private final FloatArray corners = new FloatArray();
    private final Vector3 corner = new Vector3();

    /** Links its program now, not at the first effect in play. */
    void prepare() {
        if (composite != null) { return; }
        // One for the view's layers (burning hexes, explosions).
        composite = GpuShaderManager.shared("atmosphere.vert+terrain-effects-composite.frag",
              () -> GpuAtmosphere.shader("terrain-effects-composite.frag"));
        quad = GpuAtmosphere.screenQuad();
    }

    int width() { return buffer.getWidth(); }
    int height() { return buffer.getHeight(); }
    Texture texture() { return buffer == null ? null : buffer.getColorBufferTexture(); }

    /** Before #begin: one volume of the coming draw, its proxy's eight world corners (x, y, z: 24 values). */
    void cover(float[] box) {
        corners.addAll(box, 0, 24);
    }

    /**
     * Grows the covered rectangle by the one on the layer, {@code width} by {@code height}, of the proxy whose corners
     * start at {@code offset}. A proxy reaching the eye covers it all.
     */
    private void cover(Camera camera, int width, int height, int offset) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            corner.set(corners.get(offset + i * 3), corners.get(offset + i * 3 + 1), corners.get(offset + i * 3 + 2));
            // A perspective projection mirrors points behind the eye: such a volume covers the whole layer.
            float ahead = (corner.x - camera.position.x) * camera.direction.x
                  + (corner.y - camera.position.y) * camera.direction.y
                  + (corner.z - camera.position.z) * camera.direction.z;
            if (ahead <= camera.near) {
                add(covered, 0, 0, width, height);
                return;
            }
            corner.prj(camera.combined);
            minX = Math.min(minX, corner.x);
            maxX = Math.max(maxX, corner.x);
            minY = Math.min(minY, corner.y);
            maxY = Math.max(maxY, corner.y);
        }
        add(covered, Math.max(0, (int) Math.floor((minX + 1) * .5f * width) - MARGIN),
              Math.max(0, (int) Math.floor((minY + 1) * .5f * height) - MARGIN),
              Math.min(width, (int) Math.ceil((maxX + 1) * .5f * width) + MARGIN),
              Math.min(height, (int) Math.ceil((maxY + 1) * .5f * height) + MARGIN));
    }

    /**
     * Binds its buffer, half the size of the target {@code depth} was captured from, cleared where the volumes #cover
     * gave reach in {@code camera}'s view.
     */
    void begin(GpuEffectDepth depth, Camera camera) {
        prepare();
        int width = Math.max(1, (depth.width + 1) / 2), height = Math.max(1, (depth.height + 1) / 2);
        if (buffer == null || buffer.getWidth() != width || buffer.getHeight() != height) {
            if (buffer != null) { buffer.dispose(); }
            // Integrate and upsample premultiplied linear radiance without clipping emissive flame.
            buffer = GpuHeatGlow.buffer(width, height);
            buffer.getColorBufferTexture().setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            // A new buffer holds anything: it is cleared whole.
            add(dirty, 0, 0, width, height);
        }
        for (int i = 0; i < corners.size; i += 24) { cover(camera, width, height, i); }
        corners.clear();
        buffer.begin();
        Gdx.gl.glClearColor(0, 0, 0, 0);
        // The last draw's rectangle and this one's, in one clear: outside them the layer is zero already.
        add(dirty, covered[0], covered[1], covered[2], covered[3]);
        if (dirty[0] < dirty[2]) {
            GpuAtmosphere.clearWithin(GL20.GL_COLOR_BUFFER_BIT, dirty[0], dirty[1], dirty[2], dirty[3], width, height);
        }
        System.arraycopy(covered, 0, dirty, 0, 4);
    }

    /** Back on the scene's target, draws the layer over it; texture units 0 and 1 are left bound to its inputs. */
    void end(GpuEffectDepth depth, Texture opaqueDepth, Camera camera) {
        depth.restoreTarget();
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        buffer.getColorBufferTexture().bind(1);
        opaqueDepth.bind(0);
        ShaderProgram composite = this.composite.program();
        composite.bind();
        composite.setUniformi("u_depth", 0);
        composite.setUniformi("u_effect", 1);
        composite.setUniformf("u_size", buffer.getWidth(), buffer.getHeight());
        composite.setUniformf("u_viewport", depth.x, depth.y, depth.width, depth.height);
        composite.setUniformMatrix("u_inverseProjView", camera.invProjectionView);
        if (covered[0] < covered[2]) {
            // A layer texel spans two of the target's pixels each way; the margin holds every pixel that reads a drawn
            // one.
            int x0 = depth.x + 2 * covered[0], y0 = depth.y + 2 * covered[1];
            int x1 = Math.min(depth.x + depth.width, depth.x + 2 * covered[2]);
            int y1 = Math.min(depth.y + depth.height, depth.y + 2 * covered[3]);
            Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
            Gdx.gl.glScissor(x0, y0, x1 - x0, y1 - y0);
            quad.render(composite, GL20.GL_TRIANGLES);
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        }
        Arrays.fill(covered, 0);
    }

    /** Grows {@code rectangle} to hold (x0, y0, x1, y1), the ends exclusive; an empty one adds nothing. */
    private static void add(int[] rectangle, int x0, int y0, int x1, int y1) {
        if (x0 >= x1 || y0 >= y1) { return; }
        boolean empty = rectangle[0] >= rectangle[2];
        rectangle[0] = empty ? x0 : Math.min(rectangle[0], x0);
        rectangle[1] = empty ? y0 : Math.min(rectangle[1], y0);
        rectangle[2] = empty ? x1 : Math.max(rectangle[2], x1);
        rectangle[3] = empty ? y1 : Math.max(rectangle[3], y1);
    }

    @Override
    public void dispose() {
        if (quad != null) { quad.dispose(); quad = null; }
        if (composite != null) { composite.dispose(); composite = null; }
        if (buffer != null) { buffer.dispose(); buffer = null; }
        Arrays.fill(covered, 0);
        Arrays.fill(dirty, 0);
        corners.clear();
    }
}
