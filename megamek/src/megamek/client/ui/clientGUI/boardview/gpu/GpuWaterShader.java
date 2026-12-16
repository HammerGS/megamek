/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.GL30;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureArray;
import com.badlogic.gdx.graphics.TextureArrayData;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.shaders.BaseShader;
import com.badlogic.gdx.graphics.g3d.shaders.DefaultShader;
import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.board.Coords;

/**
 * Water material: palette, falling sheet and the receiving pool's impacts. Everything that varies across a hex
 * (depth, bank distance, current, rapids) comes from continuous inputs instead, so neighbouring hexes of any depth
 * or current share one seamless surface: the chunk's {@link Field}, per-vertex agitation and the shared detail map.
 */
final class GpuWaterShader extends Attribute {
    /** True derives water color from each pixel's depth; false restores the authored Saxarba GIF colors. */
    static final boolean USE_PROCEDURAL_WATER = true;
    /** Opacity of the authored GIF color; procedural water derives its opacity from the depth of each pixel. */
    static final float SURFACE_OPACITY = 0.48f;
    static final long TYPE = GpuAttributeTypes.BOARD_WATER_SURFACE;
    /** Separate programs; palette and colour source remain material parameters within each mode. */
    enum Mode { SURFACE, FALL, SPRAY, CUT, BEYOND, DEPTH }
    /** Palette indices shared with water-optics.glsl and the submerged bed's vertex color. */
    static final int CLEAR = 0, MARS = 1, VOLCANO = 2, HAZARDOUS = 3;
    /** Depth encoded by the field and by the bed's vertex color, in levels; deeper water is uniformly deep. */
    static final float DEPTH_RANGE = 4;
    /** Signed bank distance encoded by the field, in hex widths; banks further away no longer shape the surface. */
    private static final float SHORE_RANGE = 0.4f;
    /** Currents are encoded in hex widths per second; the fastest approach to a fall stays well inside it. */
    private static final float CURRENT_RANGE = 1;
    // Lava moves much more slowly. Use the available signed bytes for speeds up to 1/16 hex per second.
    private static final float LAVA_CURRENT_RANGE = 1f / 16;
    /** Radius of the kernel that blends neighbouring currents and rapids, in hex widths. */
    private static final float BLEND_RADIUS = 0.9f;
    /** A river's surface disturbance fades through connected still water over this many hexes. */
    private static final int RIPPLE_REACH = 4;
    static final int DETAIL_SIZE = 256;
    private static final int RAIN_NOISE_SIZE = 64;

    /**
     * A stretch of the line where a fall lands, the water it spreads into lying to the right of {@code from} to
     * {@code to}, and the radius of the boil it churns up.
     */
    record Impact(GpuWaterfall.Landing start, GpuWaterfall.Landing end, float radius, float rate) {
        Vector3 from() { return start.point(); }
        Vector3 to() { return end.point(); }
    }
    /** Most landing stretches one pool churns with; the shader's arrays hold this many. */
    static final int MAX_IMPACTS = 12;
    /** Farthest a boil reaches from its landing, in radii: 2.4 past a band of 0.7 behind the curtain. */
    static final float BOIL_REACH = 3.1f;

    private final int palette;
    final Mode mode;
    private final boolean procedural;
    private final Field field;
    final List<Impact> impacts;

    GpuWaterShader(BoardScene scene, BoardSurface surface, boolean procedural, boolean falling, Field field) {
        super(TYPE);
        BoardScene.Tile tile = surface.tile;
        palette = palette(tile.liquid());
        mode = falling ? Mode.FALL : Mode.SURFACE;
        this.procedural = procedural;
        this.field = field;
        impacts = falling || field == null ? List.of() : impacts(scene, tile, field.pools);
    }

    /**
     * Where falls land near this pool: into it and into its neighbours at its level, so the boil of a fall that lands
     * by a corner spreads on across every hex around it without a seam. Each landing follows its crest in two
     * stretches; the nearest are kept.
     */
    static List<Impact> impacts(BoardScene scene, BoardScene.Tile tile, Pools field) {
        List<Coords> pools = new ArrayList<>(List.of(tile.coords()));
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile beside = scene.tile(tile.coords().translated(direction));
            if (beside != null && beside.elevation() == tile.elevation()
                  && tile.joins(beside, direction)) {
                if (!beside.frozen() || field.get(beside.coords()) != null) { pools.add(beside.coords()); }
            }
        }
        Vector3 middle = BoardGeometry.center(tile.coords(), 0);
        List<Impact> hits = new ArrayList<>();
        for (Coords pool : pools) {
            for (int direction = 0; direction < 6; direction++) {
                var source = scene.tile(pool.translated(direction));
                if (source == null || source.frozen() || source.elevation() <= tile.elevation()
                      || !source.liquid().connects(tile.liquid())) { continue; }
                BoardSurface upper = field.get(source.coords()).surface;
                for (BoardSurface.Side fall : upper.waterfalls) {
                    Coords below = upper.tile.coords().translated(BoardGeometry.edgeDirection(fall.edge()));
                    if (!below.equals(pool)) { continue; }
                    float levels = (BoardGeometry.waterZ(upper.tile) - fall.lowA()) / BoardGeometry.level();
                    float radius = (0.12f + 0.05f * (float) Math.sqrt(Math.min(4, levels))) * BoardGeometry.width();
                    // A narrow stream cannot churn a lake-sized disk. Leave quieter water beside its impact.
                    radius = Math.min(radius, Math.max(2 * BoardGeometry.hexScale(), .3f * fall.a().dst(fall.b())));
                    var sheet = field.sheet(upper, fall);
                    radius *= (float) Math.sqrt(sheet.rate());
                    var from = sheet.at(sheet.start());
                    for (int k = 1; k <= 2; k++) {
                        var to = sheet.at(BoardRelief.lerp(sheet.start(), sheet.end(), k / 2f));
                        // The boil reaches 2.4 radii past a band of 0.7 radius behind the curtain.
                        if (distance(middle, from.point(), to.point()) < BoardGeometry.width() * .6f + BOIL_REACH * radius) {
                            hits.add(new Impact(from, to, radius, sheet.rate()));
                        }
                        from = to;
                    }
                }
            }
        }
        hits.sort((a, b) -> {
            int order = Float.compare(distance(middle, a.from(), a.to()), distance(middle, b.from(), b.to()));
            if (order == 0) { order = Float.compare(a.from().x, b.from().x); }
            return order != 0 ? order : Float.compare(a.from().y, b.from().y);
        });
        return List.copyOf(hits.subList(0, Math.min(MAX_IMPACTS, hits.size())));
    }

    /** Level distance from p to the segment from a to b. */
    private static float distance(Vector3 p, Vector3 a, Vector3 b) {
        float dx = b.x - a.x, dy = b.y - a.y, length2 = dx * dx + dy * dy;
        float t = length2 == 0 ? 0 : Math.clamp(((p.x - a.x) * dx + (p.y - a.y) * dy) / length2, 0, 1);
        return (float) Math.hypot(a.x + dx * t - p.x, a.y + dy * t - p.y);
    }

    private GpuWaterShader(GpuWaterShader original, Mode mode) {
        this(original, mode, original.field);
    }

    private GpuWaterShader(GpuWaterShader original, Mode mode, Field field) {
        super(TYPE);
        // The impacts are immutable and the chunk owns the field; copied materials share both.
        palette = original.palette;
        this.mode = mode;
        procedural = original.procedural;
        this.field = field;
        impacts = mode == Mode.SURFACE ? original.impacts : List.of();
    }

    /** Unchanged vertices in a replacement chunk must sample that chunk's newly owned field. */
    GpuWaterShader withField(Field field) { return new GpuWaterShader(this, mode, field); }

    /**
     * The field a water page's atlas carries for this water: a procedural surface's, or its board-edge section's,
     * which reads the same field. Authored animations and local waterfall impacts retain their individual materials.
     */
    Field batchField() {
        return procedural && (mode == Mode.SURFACE || mode == Mode.CUT) && impacts.isEmpty() ? field : null;
    }

    GpuWaterShader depth() { return new GpuWaterShader(this, Mode.DEPTH); }

    /** The same water's spray, thrown up where its falls land. */
    GpuWaterShader spray() { return new GpuWaterShader(this, Mode.SPRAY); }

    /** Optical section at the board edge: its top (colour G zero) follows the surface waves; authored frames are dropped. */
    GpuWaterShader cut() { return new GpuWaterShader(this, Mode.CUT); }

    /** What a view through the water meets beyond the board, drawn on a section's far side with the same displacement. */
    GpuWaterShader beyond() { return new GpuWaterShader(this, Mode.BEYOND); }

    static int palette(BoardLiquid liquid) {
        if (liquid.kind() == BoardLiquid.Kind.HAZARDOUS) { return HAZARDOUS; }
        return switch (liquid.theme()) {
            case "mars" -> MARS;
            case "volcano" -> VOLCANO;
            default -> CLEAR;
        };
    }

    static void register(DefaultShader shader) {
        shader.register("u_waterMaterial", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var water = attributes.get(GpuWaterShader.class, TYPE);
                if (water != null) {
                    target.set(id, (float) water.palette, water.procedural ? 1f : 0f);
                }
            }
        });
        shader.register("u_waterField", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var water = attributes.get(GpuWaterShader.class, TYPE);
                if (water != null && water.field != null) { target.set(id, water.field.texture); }
            }
        });
        shader.register("u_waterFieldMap", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var water = attributes.get(GpuWaterShader.class, TYPE);
                if (water != null && water.field != null) {
                    Field field = water.field;
                    target.set(id, field.scaleX, field.scaleY, field.offsetX, field.offsetY);
                }
            }
        });
        shader.register("u_splashCount", new BaseShader.LocalSetter() {
            @Override
            public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                var water = attributes.get(GpuWaterShader.class, TYPE);
                if (water != null) { target.set(id, water.impacts.size()); }
            }
        });
        for (int index = 0; index < MAX_IMPACTS; index++) {
            final int impactIndex = index;
            shader.register("u_splashLines[" + index + "]", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var water = attributes.get(GpuWaterShader.class, TYPE);
                    if (water != null && impactIndex < water.impacts.size()) {
                        Impact impact = water.impacts.get(impactIndex);
                        float scale = 1 / BoardGeometry.width();
                        target.set(id, impact.from().x * scale, impact.from().y * scale,
                              impact.to().x * scale, impact.to().y * scale);
                    }
                }
            });
            shader.register("u_splashFlow[" + index + "]", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var water = attributes.get(GpuWaterShader.class, TYPE);
                    if (water != null && impactIndex < water.impacts.size()) {
                        var impact = water.impacts.get(impactIndex);
                        target.set(id, impact.radius() / BoardGeometry.width(), impact.rate(),
                              impact.start().across(), impact.end().across());
                    }
                }
            });
            shader.register("u_splashDelay[" + index + "]", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var water = attributes.get(GpuWaterShader.class, TYPE);
                    if (water != null && impactIndex < water.impacts.size()) {
                        var impact = water.impacts.get(impactIndex);
                        target.set(id, impact.start().delay(), impact.end().delay());
                    }
                }
            });
        }
    }

    @Override
    public GpuWaterShader copy() { return new GpuWaterShader(this, mode); }

    @Override
    public int hashCode() {
        int result = 31 * super.hashCode() + palette;
        result = 31 * result + mode.ordinal();
        result = 31 * result + (procedural ? 1 : 0);
        result = 31 * result + System.identityHashCode(field);
        return 31 * result + impacts.hashCode();
    }

    @Override
    public int compareTo(Attribute other) {
        if (type != other.type) { return Long.compare(type, other.type); }
        GpuWaterShader water = (GpuWaterShader) other;
        int comparison = Integer.compare(palette, water.palette);
        if (comparison == 0) { comparison = mode.compareTo(water.mode); }
        if (comparison == 0) { comparison = Boolean.compare(procedural, water.procedural); }
        if (comparison == 0) {
            comparison = Integer.compare(System.identityHashCode(field), System.identityHashCode(water.field));
        }
        if (comparison == 0) { comparison = Integer.compare(impacts.size(), water.impacts.size()); }
        for (int i = 0; comparison == 0 && i < impacts.size(); i++) {
            Impact a = impacts.get(i), b = water.impacts.get(i);
            comparison = Float.compare(a.from().x, b.from().x);
            if (comparison == 0) { comparison = Float.compare(a.from().y, b.from().y); }
            if (comparison == 0) { comparison = Float.compare(a.to().x, b.to().x); }
            if (comparison == 0) { comparison = Float.compare(a.to().y, b.to().y); }
            if (comparison == 0) { comparison = Float.compare(a.radius(), b.radius()); }
        }
        return comparison;
    }

    /** The rain noise: the red channel is the puddle field; water borrows the independent green and blue noise. */
    static Pixmap rainNoisePixels() {
        Pixmap pixels = new Pixmap(RAIN_NOISE_SIZE, RAIN_NOISE_SIZE, Pixmap.Format.RGBA8888);
        Random random = new Random(0x7261696eL);
        Random waterRandom = new Random(0x7761746572L);
        for (int y = 0; y < RAIN_NOISE_SIZE; y++) {
            for (int x = 0; x < RAIN_NOISE_SIZE; x++) {
                int value = random.nextInt(256);
                pixels.drawPixel(x, y, (value << 24) | (waterRandom.nextInt(256) << 16) | (waterRandom.nextInt(256) << 8) | 255);
            }
        }
        return pixels;
    }

    /**
     * The detail maps and the rain noise as the layers of one array (surface-noise.glsl), so a surface that reads both
     * keeps within its texture units. The detail maps: RG ripple slope, B foam noise, A caustic network; every channel
     * repeats seamlessly, and mipmaps average the slopes, so distant water calms into a clean reflection instead of
     * aliasing. The noise repeats four times across its layer: read at a quarter of the coordinates, its texels and its mip
     * levels are those of a 64-texel texture.
     */
    static TextureArray surfaceNoise() {
        ByteBuffer layers = BufferUtils.newByteBuffer(DETAIL_SIZE * DETAIL_SIZE * 4 * 2);
        layers.put(GpuAssets.joined(prepareDetail()));
        Pixmap noise = rainNoisePixels();
        for (int y = 0; y < DETAIL_SIZE; y++) {
            for (int x = 0; x < DETAIL_SIZE; x++) {
                int at = (y % RAIN_NOISE_SIZE * RAIN_NOISE_SIZE + x % RAIN_NOISE_SIZE) * 4;
                for (int channel = 0; channel < 4; channel++) { layers.put(noise.getPixels().get(at + channel)); }
            }
        }
        noise.dispose();
        layers.flip();
        var array = new TextureArray(new TextureArrayData() {
            @Override public boolean isPrepared() { return true; }
            @Override public void prepare() { }
            @Override public int getWidth() { return DETAIL_SIZE; }
            @Override public int getHeight() { return DETAIL_SIZE; }
            @Override public int getDepth() { return 2; }
            @Override public boolean isManaged() { return false; }
            @Override public int getInternalFormat() { return GL20.GL_RGBA; }
            @Override public int getGLType() { return GL20.GL_UNSIGNED_BYTE; }
            @Override public void consumeTextureArrayData() {
                Gdx.gl30.glTexImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, GL30.GL_RGBA8, DETAIL_SIZE, DETAIL_SIZE, 2, 0, GL20.GL_RGBA,
                      GL20.GL_UNSIGNED_BYTE, layers);
                org.lwjgl.opengl.GL30C.glGenerateMipmap(GL30.GL_TEXTURE_2D_ARRAY);
            }
        });
        array.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
        array.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
        return array;
    }

    /** The detail maps' RGBA bytes, the same for every terrain: computed once per process, on the common pool. */
    private static CompletableFuture<byte[]> detailPixels;

    /**
     * Starts computing the detail maps on the common pool, once: a view calls it as it is made, before its window and
     * GL context; its terrains take them.
     */
    static synchronized CompletableFuture<byte[]> prepareDetail() {
        if (detailPixels == null) { detailPixels = GpuAssets.pooled(GpuWaterShader::detailBytes); }
        return detailPixels;
    }

    private static byte[] detailBytes() {
        int size = DETAIL_SIZE;
        float[] slopeX = new float[size * size], slopeY = new float[size * size];
        Random random = new Random(0x7761746572L);
        // Random-phase waves on integer wave vectors: a small wind-driven ripple spectrum that tiles in both
        // directions. Spread about one axis, the shader's downwind, crests run in short trains instead of bumps, yet
        // cross each other widely enough never to line up into ruled stripes.
        waves(random, 128, 3, 26, 2.2f, 1.3f, slopeX, slopeY);
        float[] foam = foam(random, size);
        float squared = 0;
        for (int i = 0; i < slopeX.length; i++) { squared += slopeX[i] * slopeX[i] + slopeY[i] * slopeY[i]; }
        // Three standard deviations fill the encoding; rarer, steeper facets saturate harmlessly.
        float range = 3 * (float) Math.sqrt(squared / (2 * slopeX.length));
        float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
        for (float value : foam) { low = Math.min(low, value); high = Math.max(high, value); }
        float[] caustics = caustics(random, size);
        byte[] rgba = new byte[size * size * 4];
        for (int i = 0; i < slopeX.length; i++) {
            rgba[i * 4] = unit(0.5f + 0.5f * slopeX[i] / range);
            rgba[i * 4 + 1] = unit(0.5f + 0.5f * slopeY[i] / range);
            // Contrast leaves foam free to break into patches instead of a uniform haze.
            float froth = (foam[i] - low) / (high - low);
            rgba[i * 4 + 2] = unit(froth * froth * (3 - 2 * froth));
            rgba[i * 4 + 3] = unit(caustics[i]);
        }
        return rgba;
    }

    /** Sums wave slopes as separable angle additions: two table lookups per wave and texel, no trigonometry. */
    private static void waves(Random random, int count, float shortest, float longest, float falloff, float spread,
          float[] slopeX, float[] slopeY) {
        int size = DETAIL_SIZE;
        float[] cosX = new float[size], sinX = new float[size], cosY = new float[size], sinY = new float[size];
        for (int wave = 0; wave < count; wave++) {
            // Log-uniform wave numbers, in cycles per tile, with amplitude falling off toward short ripples.
            double number = shortest * Math.pow(longest / shortest, random.nextDouble());
            // A wave and its opposite share one axis; spread is the half-angle around it, most waves near the axis.
            double angle = (random.nextDouble() + random.nextDouble() - 1) * spread;
            int kx = (int) Math.round(number * Math.cos(angle)), ky = (int) Math.round(number * Math.sin(angle));
            if (kx == 0 && ky == 0) { continue; }
            float amplitude = (float) Math.pow(Math.hypot(kx, ky), -falloff);
            double phase = random.nextDouble() * Math.PI * 2;
            for (int i = 0; i < size; i++) {
                double x = Math.PI * 2 * kx * i / size, y = Math.PI * 2 * ky * i / size + phase;
                cosX[i] = (float) Math.cos(x);
                sinX[i] = (float) Math.sin(x);
                cosY[i] = (float) Math.cos(y);
                sinY[i] = (float) Math.sin(y);
            }
            float gradientX = -amplitude * (float) (Math.PI * 2 * kx);
            float gradientY = -amplitude * (float) (Math.PI * 2 * ky);
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    float sine = sinX[x] * cosY[y] + cosX[x] * sinY[y];
                    slopeX[y * size + x] += gradientX * sine;
                    slopeY[y * size + x] += gradientY * sine;
                }
            }
        }
    }

    /**
     * Tiling gradient-noise fBm: soft, organic blobs with no preferred direction, so thresholded foam breaks into
     * rounded patches and strands instead of the diamonds that a few interfering plane waves would form.
     */
    private static float[] foam(Random random, int size) {
        float[] result = new float[size * size];
        float amplitude = 1;
        for (int cells = 8; cells <= 128; cells *= 2, amplitude *= 0.65f) {
            float[] gradientX = new float[cells * cells], gradientY = new float[cells * cells];
            for (int i = 0; i < gradientX.length; i++) {
                double angle = random.nextDouble() * Math.PI * 2;
                gradientX[i] = (float) Math.cos(angle);
                gradientY[i] = (float) Math.sin(angle);
            }
            float scale = cells / (float) size;
            for (int y = 0; y < size; y++) {
                int y0 = (int) (y * scale), y1 = (y0 + 1) % cells;
                float ty = y * scale - y0, sy = ty * ty * ty * (ty * (ty * 6 - 15) + 10);
                for (int x = 0; x < size; x++) {
                    int x0 = (int) (x * scale), x1 = (x0 + 1) % cells;
                    float tx = x * scale - x0, sx = tx * tx * tx * (tx * (tx * 6 - 15) + 10);
                    float a = gradientX[y0 * cells + x0] * tx + gradientY[y0 * cells + x0] * ty;
                    float b = gradientX[y0 * cells + x1] * (tx - 1) + gradientY[y0 * cells + x1] * ty;
                    float c = gradientX[y1 * cells + x0] * tx + gradientY[y1 * cells + x0] * (ty - 1);
                    float d = gradientX[y1 * cells + x1] * (tx - 1) + gradientY[y1 * cells + x1] * (ty - 1);
                    float top = a + (b - a) * sx, bottom = c + (d - c) * sx;
                    result[y * size + x] += amplitude * (top + (bottom - top) * sy);
                }
            }
        }
        return result;
    }

    /**
     * A tiling network of focused light: bright where two warped Voronoi cells meet. Two drifting copies are
     * combined by their minimum in the shader, so the web re-forms continuously like light under moving ripples.
     */
    private static float[] caustics(Random random, int size) {
        int cells = 8;
        float cell = size / (float) cells;
        float[] pointX = new float[cells * cells], pointY = new float[cells * cells];
        for (int i = 0; i < pointX.length; i++) {
            pointX[i] = (i % cells + 0.15f + 0.7f * random.nextFloat()) * cell;
            pointY[i] = (i / cells + 0.15f + 0.7f * random.nextFloat()) * cell;
        }
        float[] result = new float[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // A gentle periodic warp bends the straight cell borders into rounded filaments.
                float wx = x + 0.22f * cell * (float) Math.sin(Math.PI * 2 * (2 * y / (double) size + 0.13));
                float wy = y + 0.22f * cell * (float) Math.sin(Math.PI * 2 * (3 * x / (double) size + 0.61));
                int column = (int) Math.floor(wx / cell), row = (int) Math.floor(wy / cell);
                float first = Float.POSITIVE_INFINITY, second = Float.POSITIVE_INFINITY;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        int c = Math.floorMod(column + dx, cells), r = Math.floorMod(row + dy, cells);
                        float px = pointX[r * cells + c] + (column + dx - c) * cell;
                        float py = pointY[r * cells + c] + (row + dy - r) * cell;
                        float distance = (float) Math.hypot(wx - px, wy - py);
                        if (distance < first) {
                            second = first;
                            first = distance;
                        } else if (distance < second) {
                            second = distance;
                        }
                    }
                }
                float border = (second - first) / cell;
                float line = 1 - Math.clamp(border / 0.2f, 0, 1);
                result[y * size + x] = line * line * (3 - 2 * line);
            }
        }
        return result;
    }

    private static byte unit(float value) {
        return (byte) Math.round(Math.clamp(value, 0, 1) * 255);
    }

    /** A current's speed in hex widths a second, as the water surface and its bed's material (GpuTerrain) read it. */
    static float speed(BoardFlow.Current current) {
        return (float) Math.hypot(current.u(), current.v() * BoardGeometry.height() / BoardGeometry.width());
    }

    /**
     * Derived once per terrain update, before fields or meshes are built. Continue a river's small surface motion
     * into connected still water, then dissipate it; do not give the whole lake a current. The existing field kernel
     * blends these samples between hex centres. Routed currents and agitation stay intact, and no motion passes
     * through land, ice, lava or a different surface elevation. This map belongs only to the renderer.
     */
    static Map<Coords, BoardFlow.Current> surfaceCurrents(BoardScene scene, Map<Coords, BoardFlow.Current> routed) {
        var result = new HashMap<>(routed);
        Map<Coords, BoardFlow.Current> frontier = new HashMap<>();
        for (var entry : routed.entrySet()) {
            var tile = scene.tile(entry.getKey());
            if (tile == null || !tile.liquid().present() || tile.liquid().molten() || tile.frozen()) { continue; }
            var current = entry.getValue();
            float speed = speed(current);
            if (speed == 0) { continue; }
            // A falling approach may be fast, but it must not paint several lake tiles with rapids agitation.
            float scale = Math.min(1, .1f / speed);
            frontier.put(entry.getKey(), new BoardFlow.Current(current.u() * scale, current.v() * scale));
        }
        for (int distance = 1; distance < RIPPLE_REACH && !frontier.isEmpty(); distance++) {
            var incoming = new HashMap<Coords, Vector3>();
            for (var entry : frontier.entrySet()) {
                var from = scene.tile(entry.getKey());
                for (int direction = 0; direction < 6; direction++) {
                    Coords at = entry.getKey().translated(direction);
                    if (result.containsKey(at)) { continue; }
                    var to = scene.tile(at);
                    if (to == null || to.frozen() || to.elevation() != from.elevation()
                          || !from.joins(to, direction)) { continue; }
                    var current = entry.getValue();
                    incoming.computeIfAbsent(at, unused -> new Vector3()).add(current.u(), current.v(), 1);
                }
            }
            frontier = new HashMap<>();
            float t = distance / (float) RIPPLE_REACH;
            float fade = (1 - t) * (1 - t) * (1 + 2 * t);
            for (var entry : incoming.entrySet()) {
                Vector3 sum = entry.getValue();
                var carrier = new BoardFlow.Current(sum.x / sum.z, sum.y / sum.z);
                frontier.put(entry.getKey(), carrier);
                result.put(entry.getKey(), new BoardFlow.Current(carrier.u() * fade, carrier.v() * fade));
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * One chunk's surface inputs on a world-aligned lattice shared by every chunk, so bilinear samples agree exactly
     * along chunk borders: R signed distance to the nearest bank (positive over water), G optical depth, BA current.
     * Built with the chunk's terrain and owned by it; nothing here changes per frame.
     */
    static final class Field implements Disposable {
        private static final int LAVA_RADIUS = 6;

        static float spacing() { return BoardGeometry.height() / 16; }

        final Texture texture;
        final float scaleX, scaleY, offsetX, offsetY;
        final Prepared image;
        private Pools pools;

        private Field(Texture texture, float scaleX, float scaleY, float offsetX, float offsetY, Prepared source, boolean retainPixels) {
            this.texture = texture;
            this.scaleX = scaleX;
            this.scaleY = scaleY;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            pools = source.pools();
            // Retain only compact pixels for page atlases, never the sampled terrain graph.
            image = retainPixels ? new Prepared(source.width(), source.height(), source.spacing(), source.firstX(), source.firstY(),
                  source.pixels(), null) : null;
        }

        /** Null when the chunk has no open water; surfaces of the chunk's own tiles are reused, not rebuilt. */
        record Prepared(int width, int height, float spacing, int firstX, int firstY, byte[] pixels, Pools pools) {
            boolean samePixels(Prepared other) {
                return width == other.width && height == other.height && spacing == other.spacing
                      && firstX == other.firstX && firstY == other.firstY && Arrays.equals(pixels, other.pixels);
            }

            /** Only the small texture upload needs a GL context; field sampling is pure CPU work. */
            Field upload() {
                return upload(true);
            }

            Field upload(boolean retainPixels) {
                Pixmap image = new Pixmap(width, height, Pixmap.Format.RGBA8888);
                try {
                    image.getPixels().put(pixels).flip();
                    Texture texture = new Texture(image);
                    texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                    texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
                    return new Field(texture, 1 / (spacing * width), 1 / (spacing * height),
                          -firstX / (float) width, -firstY / (float) height, this, retainPixels);
                } finally {
                    image.dispose();
                }
            }
        }

        static Prepared prepare(BoardScene scene, Map<Coords, BoardFlow.Current> currents,
              Map<Coords, BoardSurface> surfaces) {
            return prepare(scene, currents, surfaces, false);
        }

        /** Stitch the existing world-aligned fields. Padding overlaps use the sample furthest inside its source. */
        static Prepared atlas(List<Prepared> sources) {
            if (sources.isEmpty()) { throw new IllegalArgumentException("Empty water atlas"); }
            int x = Integer.MAX_VALUE, y = Integer.MAX_VALUE, right = Integer.MIN_VALUE, top = Integer.MIN_VALUE;
            float spacing = sources.getFirst().spacing();
            for (Prepared source : sources) {
                if (source.spacing() != spacing) { throw new IllegalArgumentException("Mismatched water field spacing"); }
                x = Math.min(x, source.firstX()); y = Math.min(y, source.firstY());
                right = Math.max(right, source.firstX() + source.width());
                top = Math.max(top, source.firstY() + source.height());
            }
            int width = right - x, height = top - y;
            byte[] pixels = new byte[width * height * 4];
            short[] margins = new short[width * height];
            Arrays.fill(margins, (short) -1);
            for (Prepared source : sources) {
                for (int row = 0; row < source.height(); row++) {
                    for (int col = 0; col < source.width(); col++) {
                        int target = (source.firstY() - y + row) * width + source.firstX() - x + col;
                        int margin = Math.min(Math.min(row, source.height() - 1 - row),
                              Math.min(col, source.width() - 1 - col));
                        if (margin <= margins[target]) { continue; }
                        System.arraycopy(source.pixels(), (row * source.width() + col) * 4, pixels, target * 4, 4);
                        margins[target] = (short) margin;
                    }
                }
            }
            return new Prepared(width, height, spacing, x, y, pixels, null);
        }

        static Prepared prepare(BoardScene scene, Map<Coords, BoardFlow.Current> currents,
              Map<Coords, BoardSurface> surfaces, boolean molten) {
            Pools pools = new Pools(scene, currents, surfaces, molten);
            float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
            for (BoardSurface surface : surfaces.values()) {
                Pool pool = pools.get(surface.tile.coords());
                if (pool == null) { continue; }
                minX = Math.min(minX, pool.minX);
                minY = Math.min(minY, pool.minY);
                maxX = Math.max(maxX, pool.maxX);
                maxY = Math.max(maxY, pool.maxY);
            }
            if (minX > maxX) { return null; }
            float spacing = spacing();
            // The last of the two moving samples in magmaParcel can reach 3/4 of six seconds
            // at 3.6 m/s (ten texels). Keep another two for bilinear taps and bank gradients.
            // River foam looks .3 hex widths upstream (six texels); keep its bilinear taps on this page.
            boolean flowing = !molten && !currents.isEmpty();
            int padding = molten ? 12 + LAVA_RADIUS : flowing ? GpuWaterObstacles.REACH + 1 : 7;
            int firstX = (int) Math.floor(minX / spacing) - padding, firstY = (int) Math.floor(minY / spacing) - padding;
            int width = (int) Math.ceil(maxX / spacing) - firstX + padding + 1;
            int height = (int) Math.ceil(maxY / spacing) - firstY + padding + 1;
            float range = molten ? LAVA_CURRENT_RANGE : CURRENT_RANGE;
            // Texels carry a one-texel ring beyond the texture, so the depth blur agrees across chunk borders too.
            int span = width + 2;
            Pool[] owners = new Pool[span * (height + 2)];
            float[] levels = new float[owners.length];
            var obstacles = flowing ? new GpuWaterObstacles(width, height) : null;
            byte[] pixels = new byte[width * height * 4];
            ByteBuffer buffer = ByteBuffer.wrap(pixels);
            float[] sample = new float[4];
            for (int row = -1; row <= height; row++) {
                for (int column = -1; column <= width; column++) {
                    Pool owner = pools.sample((firstX + column + 0.5f) * spacing, (firstY + row + 0.5f) * spacing,
                          sample);
                    int i = (row + 1) * span + column + 1;
                    owners[i] = owner;
                    if (owner != null) { levels[i] = pools.point.z; } // Drawn surface height sampled with the current.
                    if (row < 0 || row == height || column < 0 || column == width) { continue; }
                    int index = (row * width + column) * 4;
                    if (obstacles != null) { obstacles.drain[index / 4] = pools.outletPull; }
                    buffer.put(index, unit(0.5f + 0.5f * sample[0] / SHORE_RANGE));
                    buffer.put(index + 2, unit(0.5f + 0.5f * sample[1] / range));
                    buffer.put(index + 3, unit(0.5f + 0.5f * sample[2] / range));
                }
            }
            float[] depth = depths(pools, owners, levels, span, firstX - 1, firstY - 1, spacing);
            // A 1-2-1 tent softens underwater steps into the few metres a real column blurs them over.
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width; column++) {
                    int center = (row + 1) * span + column + 1;
                    // A sand bar or rooted rock can stand above the surface inside the original outline.
                    // Its contour is a bank too, and its dry side must carry a negative shore distance.
                    if (depth[center] < 0) {
                        int red = Byte.toUnsignedInt(buffer.get((row * width + column) * 4));
                        buffer.put((row * width + column) * 4, (byte) Math.min(red, 255 - red));
                    }
                    int cell = row * width + column;
                    if (obstacles != null && owners[center] != null && Byte.toUnsignedInt(pixels[cell * 4]) < 128) {
                        obstacles.solids.set(cell);
                    }
                    float blurred = 0;
                    for (int dy = -1; dy <= 1; dy++) {
                        int line = center + dy * span;
                        float across = Math.max(0, depth[line - 1]) + 2 * Math.max(0, depth[line])
                              + Math.max(0, depth[line + 1]);
                        blurred += dy == 0 ? 2 * across : across;
                    }
                    buffer.put((row * width + column) * 4 + 1, unit(blurred / 16 / DEPTH_RANGE));
                }
            }
            if (obstacles != null) { obstacles.route(pixels); }
            guideCurrent(pixels, width, height, spacing, molten, owners, levels);
            if (molten) { diffuseLavaCurrent(pixels, width, height); }
            return new Prepared(width, height, spacing, firstX, firstY, pixels, pools);
        }

        /** Turn the flow downhill and along solid banks before either animation phase samples it.
         * Water slips along a wall more freely than a sliding crust. */
        private static void guideCurrent(byte[] pixels, int width, int height, float spacing, boolean molten,
              Pool[] owners, float[] levels) {
            int stride = width * 4, span = width + 2;
            float gradient = 255 * spacing / (SHORE_RANGE * BoardGeometry.width());
            float reach = molten ? .24f : .16f;
            float friction = molten ? .55f : .12f;
            Vector2 velocity = new Vector2();
            for (int y = 1; y < height - 1; y++) {
                for (int x = 1; x < width - 1; x++) {
                    int p = y * stride + 4 * x;
                    float shore = (Byte.toUnsignedInt(pixels[p]) / 255f * 2 - 1) * SHORE_RANGE;
                    int i = (y + 1) * span + x + 1;
                    boolean wet = !molten && owners[i] != null;
                    if (wet && shore < 0) {
                        // No current through a rock or pier. Keep the land-side filtering taps along ordinary banks.
                        pixels[p + 2] = pixels[p + 3] = (byte) 128;
                        continue;
                    }
                    if (!wet && shore >= reach) { continue; }
                    velocity.set(Byte.toUnsignedInt(pixels[p + 2]) - 128, Byte.toUnsignedInt(pixels[p + 3]) - 128);
                    if (wet) { descend(velocity, owners, levels, i, span, spacing); }
                    if (shore < reach) {
                        float wall = 1 - BoardRelief.smooth(shore / reach);
                        float nx = Byte.toUnsignedInt(pixels[p + 4]) - Byte.toUnsignedInt(pixels[p - 4]);
                        float ny = Byte.toUnsignedInt(pixels[p + stride]) - Byte.toUnsignedInt(pixels[p - stride]);
                        float cross = wall * velocity.dot(nx, ny) / Math.max(gradient * gradient, nx * nx + ny * ny);
                        velocity.sub(cross * nx, cross * ny).scl(1 - friction * wall);
                    }
                    pixels[p + 2] = (byte) (128 + Math.round(velocity.x));
                    pixels[p + 3] = (byte) (128 + Math.round(velocity.y));
                }
            }
        }

        /** The course between hex centres misses the steep shoulders of a chute. Keep the flow along
         * the contours, but require a downhill component on the actual mesh, even in a shallow margin. */
        private static void descend(Vector2 velocity, Pool[] owners, float[] levels, int i, int span, float spacing) {
            float dx = rise(owners, levels, i, i - 1) - rise(owners, levels, i, i + 1);
            float dy = rise(owners, levels, i, i - span) - rise(owners, levels, i, i + span);
            float length = (float) Math.sqrt(dx * dx + dy * dy);
            if (length < .02f * spacing) { return; }
            float grade = length / (2 * spacing);
            // At a steep pitch carry at least half the speed downhill, with a floor of .08 hex widths/s.
            float minimum = Math.max(.08f * 127, .5f * velocity.len()) * BoardRelief.smooth(grade / .5f);
            float needed = minimum - velocity.dot(dx, dy) / length;
            if (needed <= 0) { return; }
            float push = needed * BoardRelief.smooth(grade / .1f) / length;
            velocity.add(dx * push, dy * push).limit(127);
        }

        /** Dry banks and waterfalls separate different surfaces in the same field. */
        private static float rise(Pool[] owners, float[] levels, int i, int j) {
            if (levels[i] == levels[j] || owners[j] == null || owners[i] != owners[j]
                  && !BoardSurface.waterSlope(owners[i].surface.tile, owners[j].surface.tile)) { return 0; }
            return levels[j] - levels[i];
        }

        /** Spread shear over several metres so neighbouring crust travels together around a bend.
         * Filter only the current. The two passes leave bank position and optical depth sharp. */
        private static void diffuseLavaCurrent(byte[] pixels, int width, int height) {
            byte[] across = new byte[pixels.length];
            int margin = LAVA_RADIUS + 1;
            for (int y = 1; y < height - 1; y++) {
                for (int x = margin; x < width - margin; x++) {
                    int p = 4 * (y * width + x);
                    across[p + 2] = lavaAverage(pixels, p + 2, 4);
                    across[p + 3] = lavaAverage(pixels, p + 3, 4);
                }
            }
            for (int y = margin; y < height - margin; y++) {
                for (int x = margin; x < width - margin; x++) {
                    int p = 4 * (y * width + x);
                    pixels[p + 2] = lavaAverage(across, p + 2, 4 * width);
                    pixels[p + 3] = lavaAverage(across, p + 3, 4 * width);
                }
            }
        }

        private static byte lavaAverage(byte[] values, int center, int stride) {
            int peak = LAVA_RADIUS + 1;
            int sum = peak * Byte.toUnsignedInt(values[center]);
            for (int i = 1; i <= LAVA_RADIUS; i++) {
                sum += (peak - i) * (Byte.toUnsignedInt(values[center - i * stride])
                      + Byte.toUnsignedInt(values[center + i * stride]));
            }
            return (byte) ((sum + peak * peak / 2) / (peak * peak));
        }

        /**
         * Water depth in levels at every texel, over the bed of the pool that owns it. Each pool's bed triangles are
         * visited once and only over the texels they span, instead of searching every triangle for every texel.
         */
        private static float[] depths(Pools pools, Pool[] owners, float[] levels, int span, int firstX, int firstY, float spacing) {
            int rows = owners.length / span;
            float[] bed = new float[owners.length];
            Arrays.fill(bed, Float.NEGATIVE_INFINITY);
            for (Pool pool : pools.all()) {
                for (BoardSurface.Face face : pool.surface.faces) {
                    if (face.finish() == BoardSurface.Finish.ICE) { continue; }
                    Vector3 a = face.a(), b = face.b(), c = face.c();
                    float lowX = Math.min(a.x, Math.min(b.x, c.x)), highX = Math.max(a.x, Math.max(b.x, c.x));
                    float lowY = Math.min(a.y, Math.min(b.y, c.y)), highY = Math.max(a.y, Math.max(b.y, c.y));
                    int left = Math.max(0, (int) Math.ceil(lowX / spacing - 0.5f) - firstX);
                    int right = Math.min(span - 1, (int) Math.floor(highX / spacing - 0.5f) - firstX);
                    int top = Math.max(0, (int) Math.ceil(lowY / spacing - 0.5f) - firstY);
                    int bottom = Math.min(rows - 1, (int) Math.floor(highY / spacing - 0.5f) - firstY);
                    for (int row = top; row <= bottom; row++) {
                        for (int column = left; column <= right; column++) {
                            int index = row * span + column;
                            if (owners[index] != pool) { continue; }
                            bed[index] = Math.max(bed[index],
                                  face.height((firstX + column + 0.5f) * spacing, (firstY + row + 0.5f) * spacing));
                        }
                    }
                }
            }
            // Reuse the raster after resolving the highest bed under each sample.
            for (int i = 0; i < bed.length; i++) {
                Pool owner = owners[i];
                if (owner == null) { bed[i] = 0; continue; }
                BoardScene.Tile tile = owner.surface.tile;
                float floor = Float.isFinite(bed[i]) ? bed[i] : BoardGeometry.groundZ(tile);
                bed[i] = (levels[i] - floor) / BoardGeometry.level();
            }
            return bed;
        }

        Pools pools() { return pools; }

        /** Mesh construction has consumed these samples; rendering needs only the texture and its transform. */
        void finish() { pools = null; }

        @Override
        public void dispose() { texture.dispose(); }
    }

    /** One liquid family around a chunk; separate fields prevent water and lava currents crossing their banks. */
    static final class Pools {
        private final BoardScene scene;
        private final Map<Coords, BoardFlow.Current> currents;
        private final Map<Coords, BoardSurface> surfaces;
        private final Map<Coords, Pool> pools = new HashMap<>();
        private final Map<BoardSurface.Side, GpuWaterfall.Sheet> sheets = new HashMap<>();
        private final boolean molten;
        /** Open water of the hex nearest the last sample and of its neighbours; lattice rows revisit each hex often. */
        private final Pool[] candidates = new Pool[7];
        private int count, nearColumn, nearRow = Integer.MIN_VALUE;
        private final float[] scratch = new float[4];
        private final Vector3 point = new Vector3();
        private final Vector2 acceleration = new Vector2();
        private float outletPull;

        Pools(BoardScene scene, Map<Coords, BoardFlow.Current> currents, Map<Coords, BoardSurface> surfaces) {
            this(scene, currents, surfaces, false);
        }

        Pools(BoardScene scene, Map<Coords, BoardFlow.Current> currents, Map<Coords, BoardSurface> surfaces, boolean molten) {
            this.scene = scene;
            this.currents = currents;
            this.surfaces = surfaces;
            this.molten = molten;
        }

        /** Several receiving pools can see one landing. Build the same sheet once with this field's currents. */
        GpuWaterfall.Sheet sheet(BoardSurface surface, BoardSurface.Side drop) {
            return sheets.computeIfAbsent(drop, side -> GpuWaterfall.sheet(surface, side,
                  molten ? 0 : supply(surface, side)));
        }

        /** Visual discharge relative to a full, fast river. Use only connected approaches on or above
         * the lip. A deep plunge pool cannot feed its own waterfall. Share the inflow across outlets
         * in proportion to their width and the component of the current crossing each one. */
        private float supply(BoardSurface surface, BoardSurface.Side drop) {
            var tile = surface.tile;
            var at = tile.coords();
            var owner = get(at);
            float width = drop.a().dst(drop.b());
            float pouring = BoardSurface.pouring(tile.waterDepth(), width);
            float incoming = 0, wet = 0, feedX = 0, feedY = 0;
            for (int d = 0; d < 6; d++) {
                var other = scene.tile(at.translated(d));
                if (other == null || other.elevation() < tile.elevation() || other.frozen() || !tile.joins(other, d)) {
                    continue;
                }
                var flow = currents.get(other.coords());
                if (flow == null) { continue; }
                float dx = owner.centerX - BoardGeometry.centerX(other.coords());
                float dy = owner.centerY - BoardGeometry.centerY(other.coords());
                float along = -dx * flow.u() + dy * flow.v() * BoardGeometry.height() / BoardGeometry.width();
                if (along <= 0) { continue; }
                float speed = along / (float) Math.hypot(dx, dy);
                incoming += speed;
                feedX -= flow.u();
                feedY += flow.v() * BoardGeometry.height() / BoardGeometry.width();
                wet += speed * BoardSurface.pouring(other.waterDepth(), width);
            }
            if (incoming > 0) { pouring = Math.min(pouring, wet / incoming); }
            float pull = 0, total = 0;
            for (var outlet : surface.waterfalls) {
                var normal = surface.crest(outlet).outward();
                float share = .06f + Math.max(0, normal.x * feedX + normal.y * feedY);
                if (outlet.equals(drop)) { pull = share; }
                total += share * outlet.a().dst(outlet.b());
            }
            float speed = speed(currents.getOrDefault(at, BoardFlow.Current.STILL));
            float volume = .18f + speed + .62f * incoming;
            // The sheet uses this rate for both the opening and the launch speed. Share the
            // discharge once across those two factors, or a many-sided spill dries up twice.
            float share = width * pull / total;
            return Math.clamp(pouring / width * volume * (float) Math.sqrt(share), .08f, 1);
        }

        Pool get(Coords coords) {
            if (pools.containsKey(coords)) { return pools.get(coords); }
            BoardScene.Tile tile = scene.tile(coords);
            Pool pool = null;
            if (tile != null && tile.liquid().present() && tile.liquid().molten() == molten) {
                BoardSurface surface = surfaces.get(coords);
                if (surface == null) { surface = new BoardSurface(scene, tile); }
                // Only actual liquid openings participate in a frozen tile; the remaining slab stays a bank.
                if (!tile.frozen() || !surface.waterFaces.isEmpty()) {
                    pool = new Pool(scene, surface, currents.getOrDefault(coords, BoardFlow.Current.STILL));
                }
            }
            pools.put(coords, pool);
            return pool;
        }

        /** Every pool looked up so far: all that any sample can land in. */
        List<Pool> all() {
            return pools.values().stream().filter(Objects::nonNull).toList();
        }

        /**
         * Signed bank distance in hex widths, current in hex widths per second and agitation; returns the pool
         * whose water covers the point, or null over land.
         */
        Pool sample(float x, float y, float[] result) {
            gather(x, y);
            float range = SHORE_RANGE * BoardGeometry.width();
            Pool inside = null;
            float nearest = range * range;
            for (int i = 0; i < count; i++) {
                Pool pool = candidates[i];
                // Where a bowed crest reaches over its receiving pool the upper water owns the lip.
                if ((inside == null || !molten && pool.surface.tile.elevation() > inside.surface.tile.elevation())
                      && pool.contains(x, y)) { inside = pool; }
                nearest = pool.shoreDistance2(x, y, nearest);
            }
            // Beyond the board's edge the water runs on as if into the missing hex (BoardSurface.cut): a point there
            // belongs to the nearest open water around it, at that water's full depth, not to land.
            if (inside == null && count > 0 && scene.tile(new Coords(nearColumn, nearRow)) == null) {
                float closest = Float.POSITIVE_INFINITY;
                for (int i = 0; i < count; i++) {
                    Pool pool = candidates[i];
                    float dx = x - pool.centerX, dy = y - pool.centerY;
                    if (dx * dx + dy * dy < closest) {
                        closest = dx * dx + dy * dy;
                        inside = pool;
                    }
                }
            }
            float distance = (float) Math.sqrt(nearest);
            if (inside == null) { distance = -distance; }
            else if (!molten) { distance = inside.pierShore(x, y, distance); }
            result[0] = distance / BoardGeometry.width();
            blend(x, y, result);
            outletPull = inside != null ? draw(x, y, inside, result) : 0;
            if (inside != null || molten) {
                acceleration.setZero();
                if (inside != null) {
                    point.set(x, y, inside.surface.waterHeight(x, y));
                    for (int i = 0; i < count; i++) {
                        candidates[i].surface.slopeEffects(point, acceleration);
                    }
                    if (molten) { acceleration.scl(.065f); }
                    acceleration.limit(.5f);
                }
                // Limit the whole vector before quantisation and bank drag, including the taps
                // beyond the shore. Clipping its components separately turns fast currents.
                acceleration.add(result[1], result[2]).limit(molten ? 1.5f * BoardFlow.LAVA_SPEED : CURRENT_RANGE);
                result[1] = acceleration.x;
                result[2] = acceleration.y;
            }
            return inside;
        }

        /** Sum before normalising so opposite outlets form a slow divide instead of flipping a heading. */
        private float draw(float x, float y, Pool inside, float[] result) {
            float pullX = 0, pullY = 0, total = 0;
            for (int i = 0; i < count; i++) {
                var pool = candidates[i];
                if (pool.outlets.isEmpty()) { continue; }
                boolean level = pool == inside || (pool.surface.tile.elevation() == inside.surface.tile.elevation()
                      && pool.surface.tile.joins(inside.surface.tile));
                for (var outlet : pool.outlets) {
                    if (!level && !outlet.to.equals(inside.surface.tile.coords())) { continue; }
                    float w = outlet.influence(x, y);
                    pullX += w * outlet.nx * outlet.speed;
                    pullY += w * outlet.ny * outlet.speed;
                    total += w;
                }
            }
            if (total <= 0) { return 0; }
            // The compact mouth weights already approach zero smoothly. A second steep threshold
            // here would squeeze a turn into two or three samples and fold the advected texture.
            float fade = Math.min(1, total / (.25f + .75f * total));
            result[1] = BoardRelief.lerp(result[1], pullX / total, fade);
            result[2] = BoardRelief.lerp(result[2], pullY / total, fade);
            return fade;
        }

        float agitation(Vector3 point) {
            gather(point.x, point.y);
            blend(point.x, point.y, scratch);
            float agitation = scratch[3];
            for (int i = 0; i < count; i++) {
                agitation = Math.max(agitation, candidates[i].surface.slopeAgitation(point));
            }
            return agitation;
        }

        /** Finds the hex whose centre is nearest, then its open water and its neighbours'. */
        private void gather(float x, float y) {
            float width = BoardGeometry.width(), height = BoardGeometry.height();
            int column = Math.round((x - width / 2) / (width * .75f)), bestColumn = column, bestRow = 0;
            float nearest = Float.POSITIVE_INFINITY;
            for (int c = column - 1; c <= column + 1; c++) {
                float offset = (c & 1) * height / 2;
                int row = Math.round((-y - height / 2 - offset) / height);
                float dx = x - (c * width * .75f + width / 2), dy = y + row * height + offset + height / 2;
                if (dx * dx + dy * dy < nearest) {
                    nearest = dx * dx + dy * dy;
                    bestColumn = c;
                    bestRow = row;
                }
            }
            if (bestColumn == nearColumn && bestRow == nearRow) { return; }
            nearColumn = bestColumn;
            nearRow = bestRow;
            Coords hex = new Coords(bestColumn, bestRow);
            count = 0;
            Pool own = get(hex);
            if (own != null) { candidates[count++] = own; }
            for (int direction = 0; direction < 6; direction++) {
                Pool pool = get(hex.translated(direction));
                if (pool != null) { candidates[count++] = pool; }
            }
        }

        /** Current and agitation of the gathered pools, blended by a smooth kernel around each hex centre. */
        private void blend(float x, float y, float[] result) {
            float radius2 = BLEND_RADIUS * BoardGeometry.width() * BLEND_RADIUS * BoardGeometry.width();
            float weight = 0, currentX = 0, currentY = 0, agitation = 0;
            for (int i = 0; i < count; i++) {
                Pool pool = candidates[i];
                float dx = x - pool.centerX, dy = y - pool.centerY, distance2 = (dx * dx + dy * dy) / radius2;
                if (distance2 < 1) {
                    float w = (1 - distance2) * (1 - distance2);
                    weight += w;
                    currentX += w * pool.currentX;
                    currentY += w * pool.currentY;
                    agitation += w * pool.agitation;
                }
            }
            result[1] = weight > 0 ? currentX / weight : 0;
            result[2] = weight > 0 ? currentY / weight : 0;
            result[3] = weight > 0 ? agitation / weight : 0;
        }
    }

    /**
     * One open downhill edge. Distance to the finite mouth gives a smooth pull on its approach.
     * Follow a grade into its lower half, but release a waterfall just beyond the bowed lip.
     */
    private record Outlet(Coords to, float x, float y, float nx, float ny, float halfWidth, float speed, boolean fall) {
        float influence(float px, float py) {
            float dx = px - x, dy = py - y;
            float ahead = dx * nx + dy * ny;
            float pastEnd = Math.max(0, Math.abs(dx * ny - dy * nx) - halfWidth);
            if (ahead > 0) { ahead = fall ? 4 * Math.max(0, ahead - BoardGeometry.width() * .085f) : 1.6f * ahead; }
            float reach = BoardGeometry.width() * .72f;
            float w = Math.max(0, 1 - (ahead * ahead + pastEnd * pastEnd) / (reach * reach));
            return w * w * w * w;
        }
    }

    /** One hex of open water: its full outline, the bank segments of that outline, current and agitation. */
    private static final class Pool {
        final BoardSurface surface;
        final float[] outline;
        final float[] banks;
        final int firstPier;
        final float minX, minY, maxX, maxY, centerX, centerY;
        final float currentX, currentY, agitation;
        final List<Outlet> outlets = new ArrayList<>();

        Pool(BoardScene scene, BoardSurface surface, BoardFlow.Current current) {
            this.surface = surface;
            var tile = surface.tile;
            boolean water = !tile.liquid().molten() && !tile.frozen();
            List<Vector3> points = new ArrayList<>();
            List<Float> segments = new ArrayList<>();
            for (int edge = 0; edge < 6; edge++) {
                List<Vector3> boundary = surface.waterBoundary(edge, water);
                boolean cooling = tile.liquid().molten() && surface.quenches(edge);
                if (cooling || water && surface.mouth(edge)) {
                    var other = scene.neighbor(tile, BoardGeometry.edgeDirection(edge));
                    if (other != null && !other.frozen() && (cooling || other.elevation() < tile.elevation())) {
                        var a = boundary.getFirst();
                        var b = boundary.getLast();
                        var normal = BoardFlow.direction(tile.coords(), other.coords());
                        float span = (float) Math.hypot(b.x - a.x, b.y - a.y);
                        boolean fall = !cooling && !BoardSurface.waterSlope(tile, other);
                        float speed = BoardFlow.baseSpeed(tile);
                        // A single lip keeps its full approach speed. Share the kinetic energy at a fork.
                        if (fall) { speed = Math.max(speed, speed(current) / (float) Math.sqrt(surface.waterfalls.size())); }
                        outlets.add(new Outlet(other.coords(), (a.x + b.x) * .5f, (a.y + b.y) * .5f,
                              normal.x, normal.y, .5f * span, speed, fall));
                    }
                }
                for (int i = 0; i < boundary.size() - 1; i++) {
                    Vector3 a = boundary.get(i), b = boundary.get(i + 1);
                    points.add(a);
                    // Open mouths continue into the next pool and falling lips into their sheet; neither is a bank.
                    if (surface.bankAlong(edge, a, b)) { segments.addAll(List.of(a.x, a.y, b.x, b.y)); }
                }
            }
            outline = new float[points.size() * 2];
            float lowX = Float.POSITIVE_INFINITY, lowY = Float.POSITIVE_INFINITY;
            float highX = Float.NEGATIVE_INFINITY, highY = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < points.size(); i++) {
                Vector3 a = points.get(i);
                outline[i * 2] = a.x;
                outline[i * 2 + 1] = a.y;
                lowX = Math.min(lowX, a.x);
                lowY = Math.min(lowY, a.y);
                highX = Math.max(highX, a.x);
                highY = Math.max(highY, a.y);
            }
            for (BoardSurface.Face face : surface.faces) {
                if (face.finish() == BoardSurface.Finish.ICE || face.finish() == BoardSurface.Finish.DRESSING) { continue; }
                // The foot of the cliff crosses the lower pool on the open mouth. Its XY projection
                // would brake the river at the lip and cool the crust in a lava field.
                if (face.finish() == BoardSurface.Finish.WALL
                      && surface.mouth(face.landEdge())) { continue; }
                waterline(segments, surface, face);
            }
            if (surface.tile.frozen()) {
                // Existing cut-edge skirts intersect the opening's water level: reuse those real ice banks.
                for (BoardSurface.Face face : surface.iceBroken) { waterline(segments, surface, face); }
            }
            // Retain the four edges together so their interior can block the flow too. A submerged footing
            // and the elevated deck do not touch the stream. Still water keeps its existing wave exposure.
            firstPier = segments.size();
            for (int d = 0; d < 6 && !current.equals(BoardFlow.Current.STILL); d++) {
                if (!BoardBridgeFooting.pier(scene, surface.tile, d)) { continue; }
                BoardScene.Tile next = scene.tile(surface.tile.coords().translated(d));
                List<Vector3> shaft = BoardBridgeFooting.pierShaft(surface.tile, d,
                      BoardBridge.guideway(surface.tile) || BoardBridge.guideway(next));
                for (int i = 0; i < shaft.size(); i++) {
                    Vector3 a = shaft.get(i), b = shaft.get((i + 1) % shaft.size());
                    segments.addAll(List.of(a.x, a.y, b.x, b.y));
                }
            }
            for (BoardSurface.Face face : surface.cliffWater) {
                for (Vector3 p : List.of(face.a(), face.b(), face.c())) {
                    lowX = Math.min(lowX, p.x);
                    lowY = Math.min(lowY, p.y);
                    highX = Math.max(highX, p.x);
                    highY = Math.max(highY, p.y);
                }
            }
            banks = new float[segments.size()];
            for (int i = 0; i < banks.length; i++) { banks[i] = segments.get(i); }
            minX = lowX;
            minY = lowY;
            maxX = highX;
            maxY = highY;
            centerX = BoardGeometry.centerX(surface.tile.coords());
            centerY = BoardGeometry.centerY(surface.tile.coords());
            // The routing graph can name just one of several equal drops. Feeding its full velocity into
            // the approach makes the water turn across the river and then double back towards the other lips.
            // Blend the actual mouth velocities upstream. draw() resolves the individual branches near the rim.
            if (outlets.size() > 1) {
                float x = 0, y = 0, width = 0;
                for (var outlet : outlets) {
                    x += outlet.nx * outlet.speed * outlet.halfWidth;
                    y += outlet.ny * outlet.speed * outlet.halfWidth;
                    width += outlet.halfWidth;
                }
                currentX = x / width;
                currentY = y / width;
            } else {
                currentX = -current.u();
                currentY = current.v() * BoardGeometry.height() / BoardGeometry.width();
            }
            float rapids = switch (surface.tile.liquid().rapids()) {
                case 1 -> .5f;
                case 2 -> .9f;
                default -> 0;
            };
            // A pool pouring over a lip churns as it accelerates, and so does any fast current.
            float approach = Math.clamp((speed(current) - .12f) / .5f, 0, .6f);
            agitation = Math.max(rapids, Math.max(approach, surface.waterfalls.isEmpty() ? 0 : .2f));
        }

        boolean contains(float x, float y) {
            if (x < minX || x > maxX || y < minY || y > maxY) { return false; }
            if (surface.tile.frozen()) {
                return surface.waterFaces.stream().anyMatch(face -> Float.isFinite(face.height(x, y)));
            }
            boolean inside = false;
            for (int i = 0, j = outline.length - 2; i < outline.length; j = i, i += 2) {
                float xi = outline[i], yi = outline[i + 1], xj = outline[j], yj = outline[j + 1];
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) { inside = !inside; }
            }
            if (inside) { return true; }
            // The visible surface can reach into a cliff recess beyond the original shore contour.
            return surface.cliffWater.stream().anyMatch(face -> Float.isFinite(face.height(x, y)));
        }

        float pierShore(float x, float y, float distance) {
            for (int i = firstPier; i < banks.length; i += 16) {
                if (Intersector.isPointInPolygon(banks, i, 16, x, y)) { return -distance; }
                // A thin maglev shaft can fall entirely between samples. Cover the nearest texel centre
                // (at most half a diagonal away) without enlarging the footprint of a wider bridge pier.
                float cx = .5f * (banks[i] + banks[i + 8]), cy = .5f * (banks[i + 1] + banks[i + 9]);
                distance = Math.min(distance, Vector2.dst(x, y, cx, cy) - .71f * Field.spacing());
            }
            return distance;
        }

        /** Squared distance to the nearest bank segment, or the given bound when every bank is further away. */
        float shoreDistance2(float x, float y, float bound) {
            float reach = (float) Math.sqrt(bound);
            if (x < minX - reach || x > maxX + reach || y < minY - reach || y > maxY + reach) { return bound; }
            float result = bound;
            for (int i = 0; i < banks.length; i += 4) {
                float ax = banks[i], ay = banks[i + 1], dx = banks[i + 2] - ax, dy = banks[i + 3] - ay;
                float length2 = dx * dx + dy * dy;
                float t = length2 == 0 ? 0 : Math.clamp(((x - ax) * dx + (y - ay) * dy) / length2, 0, 1);
                float ex = ax + dx * t - x, ey = ay + dy * t - y;
                result = Math.min(result, ex * ex + ey * ey);
            }
            return result;
        }
    }

    /** The actual intersection of a ground triangle and the drawn water, including exposed bars and boulders. */
    static void waterline(List<Float> segments, BoardSurface surface, BoardSurface.Face face) {
        Vector3[] points = { face.a(), face.b(), face.c() };
        float[] depths = new float[3];
        for (int i = 0; i < 3; i++) { depths[i] = surface.waterHeight(points[i].x, points[i].y) - points[i].z; }
        // Fully submerged triangles do not create foam lines along the bed's mesh.
        if (Math.min(depths[0], Math.min(depths[1], depths[2])) >= 0
              || Math.max(depths[0], Math.max(depths[1], depths[2])) <= 0) { return; }
        for (int i = 0; i < 3; i++) {
            int j = (i + 1) % 3;
            if ((depths[i] > 0) == (depths[j] > 0)) { continue; }
            float t = depths[i] / (depths[i] - depths[j]);
            segments.add(BoardRelief.lerp(points[i].x, points[j].x, t));
            segments.add(BoardRelief.lerp(points[i].y, points[j].y, t));
        }
    }
}
