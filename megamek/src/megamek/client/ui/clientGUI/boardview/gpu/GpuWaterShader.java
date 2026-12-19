/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.util.List;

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
import com.badlogic.gdx.utils.BufferUtils;
import com.badlogic.gdx.utils.Disposable;

/**
 * Water material: palette, falling sheet and the receiving pool's impacts. Everything that varies across a hex
 * (depth, bank distance, current, rapids) comes from continuous inputs instead, so neighbouring hexes of any depth
 * or current share one seamless surface: the chunk's {@link Field}, per-vertex agitation and the shared detail map.
 */
final class GpuWaterShader extends Attribute {
    /** True derives water color from each pixel's depth; false restores the authored Saxarba GIF colors. */
    static final boolean USE_PROCEDURAL_WATER = true;
    static final long TYPE = GpuAttributeTypes.BOARD_WATER_SURFACE;
    /** Separate programs; palette and colour source remain material parameters within each mode. */
    enum Mode { SURFACE, FALL, SPRAY, CUT, BEYOND, DEPTH }

    private final int palette;
    final Mode mode;
    private final boolean procedural;
    private final Field field;
    final List<WaterField.Impact> impacts;

    GpuWaterShader(BoardScene scene, BoardSurface surface, boolean procedural, boolean falling, Field field) {
        super(TYPE);
        BoardScene.Tile tile = surface.tile;
        palette = WaterField.palette(tile.liquid());
        mode = falling ? Mode.FALL : Mode.SURFACE;
        this.procedural = procedural;
        this.field = field;
        impacts = falling || field == null ? List.of() : WaterField.impacts(scene, tile, field.pools);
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
        for (int index = 0; index < WaterField.MAX_IMPACTS; index++) {
            final int impactIndex = index;
            shader.register("u_splashLines[" + index + "]", new BaseShader.LocalSetter() {
                @Override
                public void set(BaseShader target, int id, Renderable renderable, Attributes attributes) {
                    var water = attributes.get(GpuWaterShader.class, TYPE);
                    if (water != null && impactIndex < water.impacts.size()) {
                        WaterField.Impact impact = water.impacts.get(impactIndex);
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
            WaterField.Impact a = impacts.get(i), b = water.impacts.get(i);
            comparison = Float.compare(a.from().x, b.from().x);
            if (comparison == 0) { comparison = Float.compare(a.from().y, b.from().y); }
            if (comparison == 0) { comparison = Float.compare(a.to().x, b.to().x); }
            if (comparison == 0) { comparison = Float.compare(a.to().y, b.to().y); }
            if (comparison == 0) { comparison = Float.compare(a.radius(), b.radius()); }
        }
        return comparison;
    }

    /**
     * The detail maps and the rain noise as the layers of one array (surface-noise.glsl), so a surface that reads both
     * keeps within its texture units. The detail maps: RG ripple slope, B foam noise, A caustic network; every channel
     * repeats seamlessly, and mipmaps average the slopes, so distant water calms into a clean reflection instead of
     * aliasing. The noise repeats four times across its layer: read at a quarter of the coordinates, its texels and its mip
     * levels are those of a 64-texel texture.
     */
    static TextureArray surfaceNoise() {
        int size = WaterDetail.DETAIL_SIZE;
        ByteBuffer layers = BufferUtils.newByteBuffer(size * size * 4 * 2);
        layers.put(GpuAssets.joined(WaterDetail.prepareDetail()));
        byte[] noise = WaterDetail.rainNoisePixels().bytes();
        int stride = WaterDetail.RAIN_NOISE_SIZE * 4;
        for (int y = 0; y < size; y++) {
            int row = (y % WaterDetail.RAIN_NOISE_SIZE) * stride;
            for (int x = 0; x < size; x += WaterDetail.RAIN_NOISE_SIZE) { layers.put(noise, row, stride); }
        }
        layers.flip();
        var array = new TextureArray(new TextureArrayData() {
            @Override public boolean isPrepared() { return true; }
            @Override public void prepare() { }
            @Override public int getWidth() { return size; }
            @Override public int getHeight() { return size; }
            @Override public int getDepth() { return 2; }
            @Override public boolean isManaged() { return false; }
            @Override public int getInternalFormat() { return GL20.GL_RGBA; }
            @Override public int getGLType() { return GL20.GL_UNSIGNED_BYTE; }
            @Override public void consumeTextureArrayData() {
                Gdx.gl30.glTexImage3D(GL30.GL_TEXTURE_2D_ARRAY, 0, GL30.GL_RGBA8, size, size, 2, 0, GL20.GL_RGBA,
                      GL20.GL_UNSIGNED_BYTE, layers);
                org.lwjgl.opengl.GL30C.glGenerateMipmap(GL30.GL_TEXTURE_2D_ARRAY);
            }
        });
        array.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
        array.setWrap(Texture.TextureWrap.Repeat, Texture.TextureWrap.Repeat);
        return array;
    }

    /** GL owns the upload and releases the pool geometry once the chunk's meshes are complete. */
    static final class Field implements Disposable {
        final Texture texture;
        final float scaleX, scaleY, offsetX, offsetY;
        final WaterField image;
        private WaterField.Pools pools;

        private Field(Texture texture, WaterField source, boolean retainPixels) {
            this.texture = texture;
            scaleX = 1 / (source.spacing() * source.width());
            scaleY = 1 / (source.spacing() * source.height());
            offsetX = -source.firstX() / (float) source.width();
            offsetY = -source.firstY() / (float) source.height();
            pools = source.pools();
            image = retainPixels ? source.withoutPools() : null;
        }

        static Field upload(WaterField source, boolean retainPixels) {
            Pixmap image = new Pixmap(source.width(), source.height(), Pixmap.Format.RGBA8888);
            try {
                image.getPixels().put(source.pixels()).flip();
                Texture texture = new Texture(image);
                texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                texture.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
                return new Field(texture, source, retainPixels);
            } finally {
                image.dispose();
            }
        }

        WaterField.Pools pools() { return pools; }

        /** Mesh construction has consumed these samples; rendering needs only the texture and its transform. */
        void finish() { pools = null; }

        @Override
        public void dispose() { texture.dispose(); }
    }
}
