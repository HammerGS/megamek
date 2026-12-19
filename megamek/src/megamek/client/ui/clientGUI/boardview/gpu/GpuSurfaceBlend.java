/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.Map;

import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;

/** Extra data only on material boundaries. Palettes are shared by a chunk, never unique to individual hexes. */
final class GpuSurfaceBlend extends Attribute {
    static final long TYPE = GpuAttributeTypes.BOARD_SURFACE_BLEND;
    static final VertexAttributes VERTICES = new VertexAttributes(VertexAttribute.Position(), VertexAttribute.Normal(),
          VertexAttribute.ColorPacked(), VertexAttribute.TexCoords(0),
          new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_coverWeights"),
          new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_coverInterpolation", 1),
          new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_coverFoot", 2));
    final GpuAssets.MaterialArrays texture;
    final float[] families, responses;
    final float[][] tiles, layers;

    GpuSurfaceBlend(GpuAssets.MaterialArrays texture, float[] families, float[] responses, float[][] tiles, float[][] layers) {
        super(TYPE);
        this.texture = texture;
        this.families = families.clone();
        this.responses = responses.clone();
        this.tiles = Arrays.stream(tiles).map(float[]::clone).toArray(float[][]::new);
        this.layers = Arrays.stream(layers).map(float[]::clone).toArray(float[][]::new);
    }

    @Override
    public GpuSurfaceBlend copy() {
        return new GpuSurfaceBlend(texture, families, responses, tiles, layers);
    }

    @Override
    public int compareTo(Attribute other) {
        if (type != other.type) { return Long.compare(type, other.type); }
        var blend = (GpuSurfaceBlend) other;
        int result = Integer.compare(System.identityHashCode(texture), System.identityHashCode(blend.texture));
        if (result == 0) { result = Arrays.compare(families, blend.families); }
        if (result == 0) { result = Arrays.compare(responses, blend.responses); }
        for (int i = 0; i < tiles.length && result == 0; i++) {
            result = Arrays.compare(tiles[i], blend.tiles[i]);
            if (result == 0) { result = Arrays.compare(layers[i], blend.layers[i]); }
        }
        return result;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(super.hashCode(), texture, Arrays.hashCode(families), Arrays.hashCode(responses),
              Arrays.deepHashCode(tiles), Arrays.deepHashCode(layers));
    }

    /**
     * The sole ordinary family in a volcanic palette, -2 for all-volcanic, or -1 for generic dispatch.
     * A family can share one evaluator only when every effective slot has identical maps and scales.
     * Derive from the owned uniforms each time; ordinary palettes and missing magma assets stay generic.
     */
    static int ordinaryFamily(Material material) {
        var blend = material.get(GpuSurfaceBlend.class, TYPE);
        if (blend == null || !material.has(GpuMagmaShader.TYPE)) { return -1; }
        int ordinary = -1;
        for (int slot = 0; slot < 4; slot++) {
            float family = blend.families[slot];
            if (family != (int) family || family < 0 || family >= BoardSurfaceBlend.FAMILIES
                  || family == BoardScene.Surface.CONCRETE.ordinal()) { return -1; }
            if (family >= BoardSurfaceBlend.CRUST) { continue; }
            // The fourth slot historically borrows the base by family alone, even with a map override.
            int source = slot == 3 && family == blend.families[0] ? 0 : slot;
            if (ordinary < 0) { ordinary = source; }
            else if (family != blend.families[ordinary]
                  || !sameVector(blend.tiles[source], blend.tiles[ordinary])
                  || !sameVector(blend.layers[source], blend.layers[ordinary])) { return -1; }
        }
        return ordinary < 0 ? -2 : (int) blend.families[ordinary];
    }

    /** Bits 0/1 prove that slots B/C reuse the base's complete material; concrete's base is constructed separately. */
    int baseAliases() {
        if (Math.abs(families[0] - BoardScene.Surface.CONCRETE.ordinal()) < .5f) { return 0; }
        int aliases = 0;
        for (int slot = 1; slot <= 2; slot++) {
            if (families[slot] == families[0] && sameVector(tiles[slot], tiles[0]) && sameVector(layers[slot], layers[0])) {
                aliases |= 1 << (slot - 1);
            }
        }
        return aliases;
    }

    /** GLSL vector equality, including signed zero, for the four map/scale uniforms. */
    private static boolean sameVector(float[] a, float[] b) {
        return a[0] == b[0] && a[1] == b[1] && a[2] == b[2] && a[3] == b[3];
    }

    static String vertex(String source) {
        return source.replace("void main() {",
              GpuShaderSource.read("terrain-blend.vert") + "\nvoid main() {\nterrainBlendWeights();\n");
    }

    /** Write a GL blend with the same tessellation contacts as its support. */
    static void write(MeshPartBuilder mesh, TerrainBlend.Triangle triangle, TerrainBlend.Palette palette,
          BoardSurface surface, Map<GpuTessellation.Values, Short> written) {
        mesh.triangle(write(mesh, triangle.a(), palette, surface, written),
              write(mesh, triangle.b(), palette, surface, written),
              write(mesh, triangle.c(), palette, surface, written));
    }

    private static short write(MeshPartBuilder mesh, TerrainBlend.Point point, TerrainBlend.Palette palette,
          BoardSurface surface, Map<GpuTessellation.Values, Short> written) {
        var v = point.vertex();
        var cover = point.cover();
        var foot = point.foot();
        float[] values = { v.position.x, v.position.y, v.position.z, v.normal.x, v.normal.y, v.normal.z,
              v.color.toFloatBits(), v.uv.x, v.uv.y, cover.weight(palette.base()), palette.slot(cover, palette.first()),
              palette.slot(cover, palette.second()), palette.slot(cover, palette.third()), cover.interpolation(),
              foot.weight(palette.base()), palette.slot(foot, palette.first()), palette.slot(foot, palette.second()),
              palette.slot(foot, palette.third()) };
        boolean fixed = surface != null && surface.fixedTessellation(v.position);
        return GpuTessellation.vertex(mesh, fixed, written, values);
    }
}
