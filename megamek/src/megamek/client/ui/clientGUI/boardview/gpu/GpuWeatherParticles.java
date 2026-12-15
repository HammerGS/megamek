/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Disposable;

/** A bounded, GPU-animated particle pool. Blends linear light into the scene and shares its opaque depth. */
final class GpuWeatherParticles implements Disposable {
    private static final int BASE_PARTICLES = 768;
    private static final int PARTICLES = BASE_PARTICLES * 6;
    enum Kind {
        RAIN("weather-rain.glsl", 6), SNOW("weather-snow.glsl", 6), HAIL("weather-hail.glsl", 4);

        final String source;
        final int density;

        Kind(String source, int density) { this.source = source; this.density = density; }

        int count(BoardAtmosphere.Effects effects) {
            float strength = switch (this) {
                case RAIN -> effects.rain();
                case SNOW -> effects.snow();
                case HAIL -> effects.hail();
            };
            if (strength <= 0) { return 0; }
            float share = strength * (1 + (density - 1) * strength * strength);
            return Math.max(1, Math.round(BASE_PARTICLES * share));
        }
    }

    private static final Kind[] KINDS = Kind.values();
    private final ShaderProgram[] shaders = new ShaderProgram[KINDS.length];
    private final Mesh mesh;
    private final Volume volume = new Volume();

    /** Both renderers use the same stable prefix as each weather condition changes intensity. */
    static float[] seeds() {
        float[] seeds = new float[3 * PARTICLES];
        Random random = new Random(20260918);
        for (int i = 0; i < seeds.length; i++) { seeds[i] = random.nextFloat(); }
        return seeds;
    }

    GpuWeatherParticles() {
        float[] vertices = new float[PARTICLES * 4 * 5];
        short[] indices = new short[PARTICLES * 6];
        float[] seeds = seeds();
        int[] corners = { 0, 1, 2, 2, 3, 0 };
        for (int particle = 0; particle < PARTICLES; particle++) {
            float x = seeds[3 * particle], y = seeds[3 * particle + 1], z = seeds[3 * particle + 2];
            for (int corner = 0; corner < 4; corner++) {
                int index = (particle * 4 + corner) * 5;
                vertices[index] = x;
                vertices[index + 1] = y;
                vertices[index + 2] = z;
                vertices[index + 3] = corner == 1 || corner == 2 ? 1 : -1;
                vertices[index + 4] = corner >= 2 ? 1 : -1;
            }
            for (int index = 0; index < 6; index++) {
                indices[particle * 6 + index] = (short) (particle * 4 + corners[index]);
            }
        }
        mesh = new Mesh(true, PARTICLES * 4, indices.length, VertexAttribute.Position(), VertexAttribute.TexCoords(0));
        mesh.setVertices(vertices);
        mesh.setIndices(indices);
    }

    static ShaderProgram shader(Kind kind) {
        return GpuGlsl.compile("GPU precipitation " + kind, source("weather-particles.vert", kind.source),
              source("weather-particles.frag", kind.source));
    }

    static String source(String stage, String condition) {
        String source = GpuShaderSource.read(stage, java.util.Map.of("WEATHER_CONDITION", condition));
        return stage.endsWith(".frag") ? GpuSceneRadiance.fragment(source) : source;
    }

    void render(Camera camera, BoardScene scene, BoardAtmosphere.Effects effects, Color light, float clock) {
        render(camera, scene, effects, light, clock, (int) camera.viewportHeight, null, BoardAtmosphere.TACTICAL);
    }

    void render(Camera camera, BoardScene scene, BoardAtmosphere.Effects effects, Color light, float clock,
          int height, Texture waterDepth, BoardAtmosphere.Lighting lighting) {
        if (!effects.hasParticles() || !volume.update(camera, scene, effects, clock)) {
            return;
        }
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        Gdx.gl.glDepthMask(false);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFuncSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA,
              GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA);
        try {
            if (waterDepth != null) { waterDepth.bind(0); }
            for (Kind kind : KINDS) {
                int count = kind.count(effects);
                if (count > 0) {
                    // A kind links when its weather first falls: the board's own behind the loading stage, a change later.
                    int index = kind.ordinal();
                    if (shaders[index] == null) {
                        shaders[index] = GpuShaderManager.program(() -> shader(kind), next -> shaders[index] = next);
                    }
                    ShaderProgram shader = shaders[index];
                    shader.bind();
                    shader.setUniformi("u_waterDepth", 0);
                    shader.setUniformi("u_checkWater", waterDepth == null ? 0 : 1);
                    shader.setUniformMatrix("u_projView", camera.combined);
                    shader.setUniformf("u_origin", volume.origin);
                    shader.setUniformf("u_extent", volume.extent);
                    shader.setUniformf("u_clock", clock);
                    shader.setUniformf("u_level", BoardGeometry.level());
                    shader.setUniformf("u_light", light.r, light.g, light.b);
                    if (kind != Kind.RAIN) {
                        Vector3 ray = lighting.direction();
                        shader.setUniformf("u_incident", -ray.x, -ray.y, -ray.z, lighting.directShare());
                    }
                    shader.setUniformf("u_wind", volume.velocity);
                    shader.setUniformf("u_travel", volume.travel);
                    shader.setUniformf("u_pixelHeight", 2f / height);
                    mesh.render(shader, GL20.GL_TRIANGLES, 0, count * 6);
                }
            }
        } finally {
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    /** Bound precipitation to the scene and to the view at both ends of the weather layer. */
    static final class Volume {
        final Vector3 origin = new Vector3(), extent = new Vector3();
        final Vector2 velocity = new Vector2(), travel = new Vector2();
        private final Vector3 prevailing = new Vector3(), breeze = new Vector3();
        private final BoardWind.Motion motion = new BoardWind.Motion();
        private WeakReference<List<BoardScene.Tile>> tiles = new WeakReference<>(null);
        private final float[] pose = new float[16];
        private float level, bottom, top;

        // Particle coordinates use terrain levels, with five levels per second at full wind.
        void wind(BoardAtmosphere.Effects effects, float seconds) {
            motion.update(effects.windVector(prevailing), seconds, breeze);
            velocity.set(breeze.x, breeze.y).scl(5 * breeze.z);
            travel.set(motion.travel).scl(5);
        }

        boolean update(Camera camera, BoardScene scene, BoardAtmosphere.Effects effects, float seconds) {
            wind(effects, seconds);
            // A long-lived renderer may see multiple boards without any intervening precipitation.
            boolean changed = tiles.get() != scene.tiles() || level != BoardGeometry.level();
            if (changed) {
                tiles = new WeakReference<>(scene.tiles());
                level = BoardGeometry.level();
                bottom = BoardGeometry.weatherBase(scene);
                top = Float.NEGATIVE_INFINITY;
                for (BoardScene.Tile tile : scene.tiles()) {
                    float roof = tile.elevation();
                    for (BoardScene.Feature feature : tile.features()) {
                        roof = Math.max(roof, tile.elevation() + feature.elevation() + feature.height());
                    }
                    top = Math.max(top, (roof + 12) * level);
                }
            }
            if (changed || !Arrays.equals(pose, camera.invProjectionView.val)) {
                System.arraycopy(camera.invProjectionView.val, 0, pose, 0, pose.length);
                BoundingBox visible = BoardCamera.viewportBounds(camera, new BoundingBox(
                      new Vector3(-BoardGeometry.width(), -(scene.height() + 1) * BoardGeometry.height(), bottom),
                      new Vector3((scene.width() + 1) * BoardGeometry.width() * .75f, BoardGeometry.height(), top)));
                origin.set(visible.min);
                visible.getDimensions(extent);
            }
            return extent.x > 0 && extent.y > 0 && extent.z > 0;
        }
    }

    @Override
    public void dispose() {
        mesh.dispose();
        for (ShaderProgram shader : shaders) { GpuShaderManager.dispose(shader); }
    }
}
