/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.Texture3D;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.g3d.shaders.DefaultShader;
import com.badlogic.gdx.graphics.glutils.CustomTexture3DData;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.Disposable;

/**
 * How much of the sky each point above the board sees past the board's own relief, for the sky light of every lit
 * surface (sky-visibility.glsl): a canyon's floor and the feet of its walls see a strip of sky, a plateau all of it.
 * A volume over the board from its tops, the hexes' surfaces and the bodies of the structures standing on them: sampled
 * and its horizons searched on a worker when they change, uploaded on the render thread. It rides on
 * the environment's lighting (GpuEnvironmentLighting), which every lit program with that lighting compiles it for, with
 * a neutral volume until the first arrives: no program changes when a volume does. Render state, never game state.
 */
final class GpuSkyVisibility implements Disposable {
    /**
     * The threads of a search that replaces a board's volume in play (a collapse, a strike, an edit): a quarter of the
     * cores. On all of them it took the frame's own for a second and a half, every stage of every frame slower. A
     * board's first search, behind its loading stage, takes the common pool.
     */
    private static final ForkJoinPool IN_PLAY =
          new ForkJoinPool(Math.max(1, Runtime.getRuntime().availableProcessors() / 4));

    /** The neutral volume until the first board's, owned; made when first bound, on the render thread. */
    private Texture3D texture;
    private float originX;
    private float originY;
    private float originZ;
    private float sizeX = 1;
    private float sizeY = 1;
    private float sizeZ = 1;
    private float cell;
    private float strength;
    /** The last tiles seen, and the signature of the surface heights searched or due for a search. */
    private List<BoardScene.Tile> tiles;
    private long heights;
    /** The scene whose heights changed since the search under way began; null when none waits. */
    private BoardScene waiting;
    private CompletableFuture<Volume> pending;

    /** A searched volume: its frame and its values. */
    private record Volume(BoardSkyVisibility.Field field, byte[] values) { }

    /**
     * Puts this on the lighting of the board's {@code environment} with the sky occlusion at {@code strength} (0 to 1,
     * 0 off) times {@link BoardSkyVisibility#STRENGTH}. A change to the surface heights starts a search.
     * Searches run one at a time and each completed volume replaces its predecessor. A new tile list with
     * unchanged heights, such as when weather settles on hexes, needs no search. Render thread.
     */
    void update(Environment environment, BoardScene scene, float strength) {
        if (BoardSkyVisibility.STRENGTH <= 0) { return; }
        this.strength = MathUtils.clamp(strength, 0, 1) * BoardSkyVisibility.STRENGTH;
        texture();
        var lighting = environment.get(GpuEnvironmentLighting.class, GpuEnvironmentLighting.TYPE);
        if (lighting != null) { lighting.setSkyVisibility(this); }
        if (scene.tiles() != tiles && !scene.tiles().isEmpty()) {
            tiles = scene.tiles();
            long signature = BoardSkyVisibility.signature(scene);
            if (signature != heights) {
                heights = signature;
                waiting = scene;
            }
        }
        if (pending != null && pending.isDone()) { install(); }
        if (pending == null && waiting != null) { startSearch(waiting); }
    }

    /** Whether the volume of the heights the last update saw is in place: no search runs or waits. */
    boolean current() { return pending == null && waiting == null; }

    /** Installs the volume of the latest heights at once, waiting for its search: reviews that capture the next frame. */
    void finish() {
        if (pending != null) { install(); }
        if (waiting != null) {
            startSearch(waiting);
            install();
        }
    }

    private void startSearch(BoardScene scene) {
        waiting = null;
        // On the worker: the structures' footprints may read their kits from disk. Its parallel rows run in its pool.
        pending = CompletableFuture.supplyAsync(() -> {
            var field = BoardSkyVisibility.field(scene);
            return new Volume(field, search(field));
        }, cell > 0 ? IN_PLAY : ForkJoinPool.commonPool());
    }

    private void install() {
        CompletableFuture<Volume> search = pending;
        // Cleared first: a failed search throws once and leaves the last volume in place.
        pending = null;
        Volume volume = search.join();
        var field = volume.field();
        if (texture != null) { texture.dispose(); }
        texture = upload(field.width(), field.height(), field.layers(), volume.values());
        originX = field.x() - field.cell() / 2;
        originY = field.y() - field.cell() / 2;
        originZ = field.z() - field.layer() / 2;
        sizeX = field.width() * field.cell();
        sizeY = field.height() * field.cell();
        sizeZ = field.layers() * field.layer();
        cell = field.cell();
    }

    /**
     * Each cell's sky visibility towards each quarter of the compass (RGBA: north-east, north-west, south-west,
     * south-east), for the shader to weigh by the quarters a surface faces: a wall must not count the sky that it hides
     * itself. Over its azimuths, a quarter keeps the mean cos² of the horizon's elevation
     * (1 / (1 + tan²)), the share of a uniform sky's light that reaches a level receiver past the relief. A cell inside
     * the ground or a structure searches from the lowest floor around it, its own or a neighbour's: inside a plateau, a
     * plain or a roof (away from its edge) it holds the surface's values, so filtering towards the surface never reads
     * rock; behind a wall's foot it holds the foot's shade rather than the open sky on top; and in an alley the tops'
     * reach fills, its floor's shade rather than the roofs' open sky. Worker thread.
     */
    static byte[] search(BoardSkyVisibility.Field field) {
        int width = field.width(), height = field.height(), layers = field.layers();
        float[] heights = field.heights(), floors = field.floors();
        float[] lowest = new float[width * height];
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                float low = floors[j * width + i];
                for (int y = Math.max(0, j - 1); y <= Math.min(height - 1, j + 1); y++) {
                    for (int x = Math.max(0, i - 1); x <= Math.min(width - 1, i + 1); x++) {
                        // NaN, off the board, never wins a comparison.
                        if (floors[y * width + x] < low) { low = floors[y * width + x]; }
                    }
                }
                lowest[j * width + i] = low;
            }
        }
        byte[] values = new byte[width * height * layers * 4];
        float[] rays = field.rays();
        int stride = rays.length / BoardSkyVisibility.DIRECTIONS;
        int perQuarter = BoardSkyVisibility.DIRECTIONS / 4;
        IntStream.range(0, height * layers).parallel().forEach(row -> {
            int j = row % height, k = row / height;
            for (int i = 0; i < width; i++) {
                float ground = lowest[j * width + i];
                float z = field.z() + k * field.layer();
                if (!Float.isNaN(ground)) { z = Math.max(z, ground); }
                int at = ((k * height + j) * width + i) * 4;
                for (int quarter = 0; quarter < 4; quarter++) {
                    float sum = 0;
                    for (int d = quarter * perQuarter; d < (quarter + 1) * perQuarter; d++) {
                        float steepest = 0;
                        int start = d * stride;
                        for (int sample = start; sample < start + stride; sample += 3) {
                            int x = Math.round(i + rays[sample]), y = Math.round(j + rays[sample + 1]);
                            if (x < 0 || y < 0 || x >= width || y >= height) { break; }
                            float rise = heights[y * width + x] - z;
                            if (rise > 0) { steepest = Math.max(steepest, rise / rays[sample + 2]); }
                        }
                        sum += 1 / (1 + steepest * steepest);
                    }
                    values[at + quarter] = (byte) Math.round(sum / perQuarter * 255);
                }
            }
        });
        return values;
    }

    private static Texture3D upload(int width, int height, int layers, byte[] values) {
        var data = new CustomTexture3DData(width, height, layers, 0, GL20.GL_RGBA, GL30.GL_RGBA8, GL20.GL_UNSIGNED_BYTE);
        ByteBuffer pixels = data.getPixels();
        pixels.clear();
        pixels.put(values);
        pixels.flip();
        Texture3D result = new Texture3D(data);
        result.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
        result.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        return result;
    }

    /**
     * The volume to bind: the board's, or the neutral one (everything sees the whole sky) until it arrives. Made before
     * any draw binds its textures (update, GpuEnvironmentLighting.texture): creating a texture binds it on the active
     * unit, outside the draws' texture binder.
     */
    Texture3D texture() {
        if (texture == null) { texture = upload(1, 1, 1, new byte[] { (byte) 255, (byte) 255, (byte) 255, (byte) 255 }); }
        return texture;
    }

    /**
     * The define that compiles the sky occlusion into a lit program with the environment's lighting.
     */
    static String prefix(Renderable renderable) {
        return BoardSkyVisibility.STRENGTH > 0 && renderable.environment != null
              && renderable.environment.has(GpuEnvironmentLighting.TYPE)
              ? "#define skyVisibilityFlag\n" : "";
    }

    /**
     * The lit programs' inputs (sky-visibility.glsl), from the environment lighting's sky visibility; a program without
     * skyVisibilityFlag has none of them.
     */
    static void register(DefaultShader shader) {
        shader.register("u_skyVisibility", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var sky = of(attributes);
                if (sky != null) { target.set(id, sky.texture()); }
            }
        });
        shader.register("u_skyVisibilityOrigin", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var sky = of(attributes);
                if (sky != null) { target.set(id, sky.originX, sky.originY, sky.originZ); }
            }
        });
        shader.register("u_skyVisibilityScale", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var sky = of(attributes);
                if (sky != null) { target.set(id, 1 / sky.sizeX, 1 / sky.sizeY, 1 / sky.sizeZ, sky.cell); }
            }
        });
        shader.register("u_skyVisibilityStrength", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var sky = of(attributes);
                target.set(id, sky == null ? 0f : sky.strength);
            }
        });
    }

    private static GpuSkyVisibility of(Attributes attributes) {
        var lighting = attributes.get(GpuEnvironmentLighting.class, GpuEnvironmentLighting.TYPE);
        return lighting == null ? null : lighting.skyVisibility();
    }

    @Override
    public void dispose() {
        if (texture != null) { texture.dispose(); texture = null; }
        tiles = null;
        waiting = null;
        pending = null;
    }
}
