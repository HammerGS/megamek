/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.NumberUtils;
import megamek.common.board.Coords;

/** OpenGL road layouts, atlas attributes and tessellation controls. */
final class GpuRoadMaterial {
    private GpuRoadMaterial() { }

    static final VertexAttributes VERTICES = attributes(false);
    static final VertexAttributes TESSELLATED_VERTICES = attributes(true);

    private static VertexAttributes attributes(boolean tessellated) {
        var attributes = new ArrayList<>(List.of(VertexAttribute.Position(), VertexAttribute.Normal(),
              VertexAttribute.ColorPacked(), VertexAttribute.TexCoords(0),
              new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_roadMaskUV"),
              new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_roadMaskRegion", 1)));
        if (tessellated) {
            attributes.add(new VertexAttribute(VertexAttributes.Usage.Generic, 4, GL20.GL_UNSIGNED_BYTE, true, "a_tessColor", 2));
            attributes.add(new VertexAttribute(VertexAttributes.Usage.Generic, 2, "a_tessUV", 3));
            attributes.add(new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_tessLift", 4));
            // Whether the support stays where its mesh puts it (BoardSurface#fixedTessellation), as the ground's own.
            attributes.add(new VertexAttribute(VertexAttributes.Usage.Generic, 1, "a_tessFixed", 5));
        }
        return new VertexAttributes(attributes.toArray(VertexAttribute[]::new));
    }

    /**
     * A coat's mask: its place in the board's mask array (GpuRoadMaskAtlas), retained per tile range so an edit can
     * relocate unchanged road vertices. The texture it carries only names the array (GpuRoadMaskAtlas#array); the
     * U offset holds the layer in its integer part.
     */
    static final class Mask extends TextureAttribute {
        static final long TYPE = GpuAttributeTypes.ROAD_MASK;
        static { TextureAttribute.Mask |= TYPE; }
        final GpuRoads.MaskData data;

        Mask(GpuRoadMaskAtlas.Place place, GpuRoads.MaskData data) {
            super(TYPE, place.texture());
            offsetU = place.u();
            offsetV = place.v();
            scaleU = place.width();
            scaleV = place.height();
            this.data = data;
        }

        Mask withPlace(GpuRoadMaskAtlas.Place place) { return new Mask(place, data); }

        @Override
        public Mask copy() {
            var copy = new Mask(new GpuRoadMaskAtlas.Place(textureDescription.texture, offsetU, offsetV, scaleU, scaleV), data);
            copy.textureDescription.set(textureDescription);
            return copy;
        }
    }
    private static final class Surface extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.ROAD_SURFACE;
        final float lift;
        /** Whether the coat is lines and symbols ({@link GpuRoads#linesShown}). */
        final boolean lines;
        Surface(float transition, float lift, boolean lines) {
            super(TYPE, transition);
            this.lift = lift;
            this.lines = lines;
        }
        @Override public Surface copy() { return new Surface(value, lift, lines); }
        @Override public int hashCode() {
            return 31 * (31 * super.hashCode() + Float.floatToIntBits(lift)) + Boolean.hashCode(lines);
        }
        @Override public int compareTo(Attribute other) {
            if (type != other.type) { return Long.compare(type, other.type); }
            Surface surface = (Surface) other;
            int transition = Float.compare(value, surface.value), height = Float.compare(lift, surface.lift);
            return transition != 0 ? transition : height != 0 ? height : Boolean.compare(lines, surface.lines);
        }
    }
    /** A road material's own draw: its surface map, and its place in {@link GpuRoads#MATERIALS}, which finds its finish. */
    static final class Maps extends TextureAttribute {
        static final long TYPE = GpuAttributeTypes.ROAD_MATERIAL_MAPS;
        static { TextureAttribute.Mask |= TYPE; }
        final int material;
        Maps(Texture texture, int material) {
            super(TYPE, texture);
            this.material = material;
        }
        @Override
        public Maps copy() { return new Maps(textureDescription.texture, material); }
        @Override public int hashCode() { return 31 * super.hashCode() + material; }
        @Override
        public int compareTo(Attribute other) {
            int order = super.compareTo(other);
            return order != 0 || type != other.type ? order : Integer.compare(material, ((Maps) other).material);
        }
    }
    static final class Soil extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.ROAD_SOIL;
        Soil() { super(TYPE, 1); }
    }

    /**
     * The road and sculpt map arrays that merged coats sample. Each coat's own maps, finish and wet response travel in
     * its vertices ({@link #coat}), so all coats of a chunk share one material and one draw.
     */
    static final class Coats extends Attribute {
        static final long TYPE = GpuAttributeTypes.ROAD_COATS;
        final GpuAssets.MaterialArrays roads, sculpt;

        Coats(GpuAssets.MaterialArrays roads, GpuAssets.MaterialArrays sculpt) {
            super(TYPE);
            this.roads = roads;
            this.sculpt = sculpt;
        }

        @Override
        public Coats copy() { return new Coats(roads, sculpt); }

        @Override
        public int compareTo(Attribute other) {
            if (type != other.type) { return Long.compare(type, other.type); }
            int result = Integer.compare(System.identityHashCode(roads), System.identityHashCode(((Coats) other).roads));
            return result != 0 ? result : Integer.compare(System.identityHashCode(sculpt), System.identityHashCode(((Coats) other).sculpt));
        }

        @Override
        public int hashCode() { return java.util.Objects.hash(super.hashCode(), roads, sculpt); }
    }
    static final long TYPE = Surface.TYPE;

    static String vertex(String source) {
        return source.replace("void main() {",
              GpuShaderSource.read("road-mask.vert") + "\nvoid main() {\nroadMaskCoordinates();\n");
    }

    static FloatAttribute attribute(GpuRoads.Patch patch) {
        return new Surface(GpuRoads.finish(patch), patch.lift(), patch.lines());
    }

    /** Whether a coat's material paints a road's lines and symbols ({@link GpuRoads#linesShown}). */
    static boolean lines(Material coat) {
        Surface surface = coat.get(Surface.class, TYPE);
        return surface != null && surface.lines;
    }

    /**
     * A merged coat's vertex colour: its maps (a {@link GpuRoads#MATERIALS} index, or their count plus a sculpt material's index), its
     * finish offset by 8, and its wet response in 255ths. Unmerged coats keep white.
     */
    static float coat(int maps, GpuRoads.Patch patch, float response) {
        return Color.toFloatBits(maps, GpuRoads.finish(patch) + 8, Math.round(response * 255), 255);
    }

    /** Region placement is vertex data; only the atlas page and actual surface state split draw calls. */
    static Material batchMaterial(Material material) {
        Mask mask = material.get(Mask.class, Mask.TYPE);
        if (mask == null) { return material; }
        Material shared = new Material(material);
        shared.set(new TextureAttribute(Mask.TYPE, mask.textureDescription));
        // A merged coat's finish is in its vertices, and its lift orders it within the chunk's one draw.
        if (shared.has(Coats.TYPE)) { shared.set(new Surface(0, 0, false)); }
        return shared;
    }

    /** A merged draw's continuation in another mesh starts at the given coat's lift, which orders it after the first. */
    static Material lifted(Material batch, Material coat) {
        Material continued = new Material(batch);
        continued.set(new Surface(0, layer(coat), false));
        return continued;
    }

    static float layer(Material material) { return material.get(Surface.class, TYPE).lift; }

    /** Atlas replacements must update every reused vertex, even when different masks now share a draw. */
    static void relocate(float[] vertices, Mask mask, VertexAttributes attributes) {
        int stride = attributes.vertexSize / Float.BYTES;
        int region = VERTICES.get(VERTICES.size() - 1).offset / Float.BYTES;
        for (int i = region; i < vertices.length; i += stride) {
            vertices[i] = mask.offsetU; vertices[i + 1] = mask.offsetV;
            vertices[i + 2] = mask.scaleU; vertices[i + 3] = mask.scaleV;
        }
    }

    /** GL coats carry the packed material color and atlas placement, plus an optional curved support. */
    static void write(Supplier<BoardMeshWriter> meshes, List<BoardTacticalGeometry.Triangle> triangles,
          GpuRoads.Patch patch, Mask mask, BoardSurface surface, Coords source, boolean flat, float coat, float coverage,
          boolean tessellated, Function<BoardSurface.Face, List<TerrainVertex>> supports) {
        float[] vertex = new float[(tessellated ? TESSELLATED_VERTICES : VERTICES).vertexSize / Float.BYTES];
        vertex[11] = mask.offsetU;
        vertex[12] = mask.offsetV;
        vertex[13] = mask.scaleU;
        vertex[14] = mask.scaleV;
        float repeat = patch.textureRepeat(coverage);
        var normals = flat || tessellated ? null : new GpuRoads.Normals();
        GpuRoads.write(meshes, triangles, patch, surface, source, normals, tessellated, supports,
              (mesh, p, sample, normal, ground) -> {
                  // Lift curved control points in the evaluation stage, after choosing the same splits as the terrain.
                  GpuRoads.corner(vertex, 7, p, sample, ground == null ? normal : ground.normal, repeat, mask.data,
                        surface.tile.coords());
                  if (ground != null) { vertex[2] = ground.position.z; }
                  vertex[6] = underWater(coat, p.x, p.y, vertex[2], surface);
                  if (tessellated) {
                      if (ground == null) {
                          Arrays.fill(vertex, 15, 19, 0);
                          vertex[19] = 1;
                      } else {
                          vertex[15] = ground.color.toFloatBits();
                          vertex[16] = ground.uv.x;
                          vertex[17] = ground.uv.y;
                          vertex[18] = patch.lift() * BoardGeometry.hexScale();
                          vertex[19] = surface.fixedTessellation(ground.position) ? 1 : 0;
                      }
                  }
                  return mesh.vertex(vertex);
              });
    }

    /**
     * A coat's colour at a point of a water hex's ground: its alpha packs the water's palette and the levels over the
     * point, which tint the coat as they tint the bed (terrain-road.frag). A packed colour keeps only even alpha bytes,
     * so each palette has 31 steps: tenths of a level up to three, past which the tint hardly changes. They stay linear,
     * as the mesh interpolates them. A deck's ramp can leave the water it crosses: none lies over it there.
     */
    static float underWater(float coat, float x, float y, float z, BoardSurface surface) {
        var liquid = surface.tile.liquid();
        if (!liquid.present() || liquid.molten()) { return coat; }
        float levels = surface.overBank(x, y) ? 0 : (surface.waterHeight(x, y) - z) / BoardGeometry.level();
        int alpha = 2 * (31 * Math.round(GpuWaterShader.palette(liquid)) + Math.round(Math.clamp(levels, 0, 3) * 10));
        return NumberUtils.intToFloatColor(NumberUtils.floatToIntColor(coat) & 0x00ffffff | alpha << 24);
    }
}
