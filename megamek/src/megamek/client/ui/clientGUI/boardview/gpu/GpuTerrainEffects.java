/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardPlumes.*;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;

/** Persistent board fire/smoke: one half-resolution pass, sorted batches and three projected-size LODs. */
final class GpuTerrainEffects implements Disposable {
    private static final int BATCH_SIZE = 256;
    private static final int STRIDE = 13;
    final BoardPlumes plumes = new BoardPlumes();
    private final float[] vertices = new float[BATCH_SIZE * 8 * STRIDE];
    /** A volume's proxy corners for the layer (#box). */
    private final float[] box = new float[24];
    private final Vector3 sun = new Vector3();
    private final GpuEffectLayer layer = new GpuEffectLayer();
    private Mesh mesh;
    private ShaderProgram shader;
    private Texture noise;
    private int drawCalls;

    void update(BoardScene scene, BoardSurface.Cache surfaces, BoardAtmosphere.Effects wind, float seconds) {
        update(scene, surfaces, wind, seconds, 0);
    }

    /** Playback controls smoke motion. Its target wind follows the same clock as the ground. */
    void update(BoardScene scene, BoardSurface.Cache surfaces, BoardAtmosphere.Effects wind, float seconds,
          float windSeconds) {
        plumes.install(scene, surfaces);
        plumes.motion.advance(wind, seconds, windSeconds);
    }

    int size() { return plumes.size(); }
    int visibleCount() { return plumes.visibleCount(); }
    int lodCount(int level) { return plumes.lodCount(level); }
    int drawCalls() { return drawCalls; }

    /** Borrow only this frame's clipped opacity; an empty/offscreen field must not outline units using stale smoke. */
    Texture opacityTexture() { return drawCalls == 0 ? null : layer.texture(); }

    void render(Camera camera, GpuEffectDepth depth, Color light, Vector3 lightDirection) {
        drawCalls = 0;
        plumes.collect(camera);
        var visible = plumes.visible;
        if (visible.isEmpty()) { return; }
        for (Volume volume : visible) { layer.cover(box(volume)); }
        var motion = plumes.motion;
        prepare();
        Texture opaqueDepth = depth.capture();
        try {
            layer.begin(depth, camera);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthMask(false);
            Gdx.gl.glEnable(GL20.GL_BLEND);
            Gdx.gl.glBlendFunc(GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA);
            Gdx.gl.glEnable(GL20.GL_CULL_FACE);
            Gdx.gl.glCullFace(GL20.GL_FRONT);
            opaqueDepth.bind(0);
            noise.bind(1);
            shader.bind();
            shader.setUniformi("u_depth", 0);
            shader.setUniformi("u_noise", 1);
            shader.setUniformMatrix("u_projView", camera.combined);
            shader.setUniformMatrix("u_inverseProjView", camera.invProjectionView);
            shader.setUniformf("u_size", layer.width(), layer.height());
            shader.setUniformf("u_wind", motion.wind);
            shader.setUniformf("u_drift", motion.drift);
            shader.setUniformf("u_offset", motion.offset);
            shader.setUniformf("u_light", light.r, light.g, light.b);
            shader.setUniformf("u_sun", sun.set(lightDirection).scl(-1));
            shader.setUniformf("u_heights", FLAME_LEVELS * BoardGeometry.level(), SMOKE_LEVELS * BoardGeometry.level());
            shader.setUniformf("u_spread", SPREAD);
            for (int start = 0; start < visible.size(); start += BATCH_SIZE) {
                int count = Math.min(BATCH_SIZE, visible.size() - start);
                upload(start, count);
                mesh.render(shader, GL20.GL_TRIANGLES, 0, count * 36);
                drawCalls++;
            }
            layer.end(depth, opaqueDepth, camera);
            drawCalls++;
        } finally {
            depth.restoreTarget();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            Gdx.gl.glCullFace(GL20.GL_BACK);
            Gdx.gl.glDisable(GL20.GL_CULL_FACE);
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
        }
    }

    /** The eight world corners of a volume's proxy, as terrain-effects.vert places them, into {@link #box}. */
    private float[] box(Volume volume) {
        var wind = plumes.motion.wind;
        var drift = plumes.motion.drift;
        for (int i = 0; i < 8; i++) {
            float z = (i & 4) == 0 ? 0 : 1, height = z * volume.height, spread = volume.radius * (1 + SPREAD * z);
            float radiusX = spread + Math.abs(wind.x - drift.x) * volume.height * .25f;
            float radiusY = spread + Math.abs(wind.y - drift.y) * volume.height * .25f;
            box[i * 3] = volume.origin.x + ((i & 1) == 0 ? -radiusX : radiusX) + drift.x * height;
            box[i * 3 + 1] = volume.origin.y + ((i & 2) == 0 ? -radiusY : radiusY) + drift.y * height;
            box[i * 3 + 2] = volume.origin.z + height;
        }
        return box;
    }

    private void upload(int start, int count) {
        int offset = 0;
        for (int i = start; i < start + count; i++) {
            Volume volume = plumes.visible.get(i);
            for (int corner = 0; corner < 8; corner++) {
                vertices[offset++] = (corner == 1 || corner == 2 || corner == 5 || corner == 6) ? 1 : -1;
                vertices[offset++] = corner % 4 >= 2 ? 1 : -1;
                vertices[offset++] = corner >= 4 ? 1 : 0;
                vertices[offset++] = volume.origin.x;
                vertices[offset++] = volume.origin.y;
                vertices[offset++] = volume.origin.z;
                vertices[offset++] = volume.radius;
                vertices[offset++] = volume.height;
                vertices[offset++] = volume.effect.flame();
                vertices[offset++] = volume.effect.density();
                vertices[offset++] = volume.effect.palette();
                vertices[offset++] = volume.lod;
                vertices[offset++] = volume.pixels;
            }
        }
        mesh.setVertices(vertices, 0, offset);
    }

    /** Links its programs now (GpuBattleView's warm-up), not at the first fire or smoke in play. */
    void prepare() {
        if (shader != null) { return; }
        try {
            shader = GpuShaderManager.program(() -> GpuGlsl.compile("GPU terrain fire/smoke",
                  GpuShaderSource.read("terrain-effects.vert"), GpuEffectBatch.fragment("terrain-effects.frag")), next -> shader = next);
            layer.prepare();
            noise = GpuAtmosphere.noise();
            mesh = new Mesh(false, BATCH_SIZE * 8, BATCH_SIZE * 36, VertexAttribute.Position(),
                  new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_origin"),
                  new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_shape"),
                  new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_detail"));
            short[] indices = new short[BATCH_SIZE * 36];
            int[] cube = { 0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
                  0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7 };
            for (int i = 0; i < indices.length; i++) { indices[i] = (short) (i / 36 * 8 + cube[i % 36]); }
            mesh.setIndices(indices);
        } catch (RuntimeException failure) { dispose(); throw failure; }
    }

    @Override
    public void dispose() {
        if (mesh != null) { mesh.dispose(); mesh = null; }
        if (shader != null) { GpuShaderManager.dispose(shader); shader = null; }
        if (noise != null) { noise.dispose(); noise = null; }
        layer.dispose();
        plumes.clear();
    }
}
