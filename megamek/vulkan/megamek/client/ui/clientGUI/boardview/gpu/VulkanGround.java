/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder.VertexInfo;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanWireframe;

/** Emits an Enhanced chunk's opaque terrain from the same CPU preparation as drawing and picking. */
final class VulkanGround {
    // Several families borrow the same cliff texture but retain different surface properties.
    record Layer(String name, int family, boolean stone) { }

    private static final BoardScene.Surface[] FAMILIES = BoardScene.Surface.values();
    private static final Layer[] GROUND = new Layer[BoardSurfaceBlend.FAMILIES];
    private static final Layer[] WALL = new Layer[GROUND.length];
    private static final Layer[] STONE = new Layer[GROUND.length];
    static {
        for (int i = 0; i < GROUND.length; i++) {
            var family = i < FAMILIES.length ? FAMILIES[i] : BoardScene.Surface.VOLCANO;
            GROUND[i] = new Layer("terrain/surfaces/" + GpuTerrain.groundMaterial(family), i, false);
            WALL[i] = new Layer("terrain/surfaces/" + GpuTerrain.wallMaterial(family), i, false);
            STONE[i] = new Layer(VulkanStone.material(family), i, true);
        }
    }
    static final Layer CONCRETE_WALL = WALL[BoardScene.Surface.CONCRETE.ordinal()];
    private static final Layer TREE_MULCH = new Layer("terrain/surfaces/concrete-mulch",
          BoardScene.Surface.CONCRETE.ordinal(), false);

    private VulkanGround() { }

    /** Consume borrowed coordinates immediately. Null normals request a flat face normal. */
    interface Sink {
        void plane(BoardScene.Tile tile, BoardSurface surface);

        void triangle(Coords owner, Layer material, Vector3 a, Vector3 b, Vector3 c,
              Vector3 na, Vector3 nb, Vector3 nc, BoardSurface surface);

        void ground(Coords owner, Layer material, VertexInfo a, VertexInfo b, VertexInfo c, BoardSurface shore);

        void blended(Coords owner, GpuSurfaceBlend.Palette palette, GpuSurfaceBlend.Triangle t);

        void textured(Coords owner, String material, VertexInfo a, VertexInfo b, VertexInfo c);

        void stone(Coords owner, BoardScene.Surface family, BoardRelief.Stone stone);

        /** Editor previews replace the deck independently of the ground or water beneath it. */
        void bridge(boolean active);

        /** A positive diameter finishes the dry grass drawn separately from its supporting ground. */
        void endHex(float stoneDiameter);
    }

    // Rebase wire indices before sorting. Within a page, only the index slice, owner,
    // culling mask and sphere need to move. Keep the shared indirect and instance slots ordered.
    static int[] clusterTops(VulkanWireframe wire, BitSet levelDraws, int end, int[] commands, int[] jobs,
          float[] bounds, float[] instances) {
        if (levelDraws.isEmpty()) { return new int[0]; }
        if (levelDraws.nextClearBit(0) >= end) { return new int[] { 0, end }; }
        var ranges = new IntArray();
        int[] target = new int[end];
        for (int page = 0; page < wire.pages() && wire.first(page) < end; page++) {
            int start = wire.first(page), last = Math.min(end, wire.end(page));
            int next = start;
            for (int i = start; i < last; i++) {
                if (levelDraws.get(i)) { target[i] = next++; }
            }
            if (next == start) { continue; }
            ranges.add(start, next);
            for (int i = start; i < last; i++) {
                if (!levelDraws.get(i)) { target[i] = next++; }
            }
            for (int i = start; i < last; i++) {
                while (target[i] != i) {
                    int j = target[i];
                    swap(commands, i * InstancePass.COMMAND_WORDS, j * InstancePass.COMMAND_WORDS);
                    swap(commands, i * InstancePass.COMMAND_WORDS + 2, j * InstancePass.COMMAND_WORDS + 2);
                    swap(jobs, i * InstancePass.JOB_WORDS + 3, j * InstancePass.JOB_WORDS + 3);
                    swap(bounds, i, j, 4);
                    swap(instances, i, j, InstancePass.INSTANCE_FLOATS);
                    swap(target, i, j);
                }
            }
        }
        return ranges.toArray();
    }

    private static void swap(int[] data, int i, int j) {
        int value = data[i];
        data[i] = data[j];
        data[j] = value;
    }

    private static void swap(float[] data, int i, int j, int width) {
        for (int k = 0; k < width; k++) {
            float value = data[i * width + k];
            data[i * width + k] = data[j * width + k];
            data[j * width + k] = value;
        }
    }

    static Layer material(int family, boolean wall) {
        return (wall ? WALL : GROUND)[family];
    }

    static void emit(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners, Sink sink,
          VulkanProps.Planting planting) {
        var waters = new IdentityHashMap<BoardSurface, GpuWaterCover>();
        for (Coords owner : owners) {
            var tile = scene.tile(owner);
            var surface = prepared.surfaces().get(owner);
            if (prepared.reused().contains(owner) || surface == null) { continue; }
            if (tile.backdrop().present() || tile.ultraSublevel()) {
                sink.plane(tile, surface);
            } else if (BoardFeatures.shaft(tile)) {
                // The solid hex is retained for picking. Draw only the platform and the lift beneath it.
                var lift = GpuTerrain.elevator(scene, prepared, tile);
                lift.parts().forEach((part, faces) -> {
                    for (var face : faces) {
                        var corners = GpuTerrain.liftPanel(lift, part, face);
                        sink.textured(owner, part.material, corners[0], corners[1], corners[2]);
                    }
                });
            } else {
                var plan = prepared.sculpts().get(owner);
                if (plan == null) {
                    plain(scene, prepared, sink, surface);
                } else {
                    blends(sink, owner, plan.blended());
                    // The sculpt plan already partitions the walls among its formed and blended faces.
                    for (var face : plan.formed()) {
                        formed(scene, prepared, waters, sink, surface, face);
                    }
                    for (var face : plan.ground()) { sculpt(sink, surface, face, Map.of()); }
                    for (var face : plan.bed()) { sculpt(sink, surface, face, plan.bedNormals()); }
                }
                for (var face : surface.containmentWalls) {
                    var corners = GpuTerrain.precastPanel(face);
                    sink.textured(owner, GpuTerrain.RETAINING_CONCRETE, corners[0], corners[1], corners[2]);
                }
                for (var face : surface.pouredWalls) {
                    sink.triangle(owner, CONCRETE_WALL, face.a(), face.b(), face.c(), null, null, null, surface);
                }
            }
            var shape = prepared.bridgeShapes().get(owner);
            if (shape != null) {
                sink.bridge(true);
                bridge(sink, tile, shape, prepared.bridges().get(owner), false);
                sink.bridge(false);
            }
            if (!surface.relief.stones().isEmpty() && planting.field(tile)) {
                // Match the sculpted bed, including the adjacent land adopted by shallow water.
                var family = FAMILIES[surface.relief.family()];
                for (var stone : surface.relief.stones()) { sink.stone(owner, family, stone); }
            } else if (!tile.liquid().present() && surface.ramps == 0) {
                List<BoardSurface.Face> terrain = null;
                float largest = 0;
                for (var feature : planting.features(tile)) {
                    if (feature.kind() != BoardScene.FeatureKind.SCATTER) { continue; }
                    if (BoardScatter.stone(feature.asset())) {
                        if (terrain == null) { terrain = surface.foundation(); }
                        var stone = VulkanStone.scatter(surface, terrain, feature);
                        if (stone != null) { sink.stone(owner, FAMILIES[surface.relief.family()], stone); }
                        continue;
                    }
                    if (!feature.asset().equals("scatter-dry-grass")) { continue; }
                    if (largest == 0) { sink.endHex(0); }
                    largest = Math.max(largest, GpuScatter.diameter(feature));
                    GpuScatter.emit((material, a, b, c) -> sink.textured(owner, GpuScatter.material(material), a, b, c),
                          tile, surface, feature);
                }
                if (largest > 0) { sink.endHex(largest); }
            }
        }
    }

    private static void formed(BoardScene scene, GpuTerrain.Prepared prepared, Map<BoardSurface, GpuWaterCover> waters,
          Sink sink, BoardSurface surface, BoardSurface.Face face) {
        var water = GpuWaterCover.clippingWater(surface, face, scene, prepared.surfaces());
        if (water == null) {
            sculpt(sink, surface, face, Map.of());
        } else {
            var cover = waters.computeIfAbsent(water,
                  key -> GpuWaterCover.coveringWaters(scene, key, prepared.surfaces()));
            var layer = faceMaterial(surface, face);
            // Clipping supplies the wet side. Keep a reference for the dry fringe too, except on
            // waterfall shoulders where the upper pool would wet an entire cliff below its lip.
            var shore = layer.stone() && !surface.fallRock(face) && GpuTerrain.clearWater(water.tile) ? water : null;
            GpuWaterCover.coveredPolygons(surface, face, cover, polygon -> GpuWaterCover.fan(polygon,
                  t -> sink.ground(surface.tile.coords(), layer, t.get(0), t.get(1), t.get(2), shore)));
        }
    }

    private static void blends(Sink sink, Coords owner,
          Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups) {
        groups.forEach((palette, triangles) -> {
            for (var triangle : triangles) { sink.blended(owner, palette, triangle); }
        });
    }

    private static Layer faceMaterial(BoardSurface surface, BoardSurface.Face face) {
        var shade = surface.relief.shade(face.a());
        // The pit shares the pavement's family. Only the soil inside its concrete kerb carries a low tint.
        if (shade != null && shade.kind() == BoardRelief.Kind.PIT && shade.tint() < .5f) { return TREE_MULCH; }
        // Sculpted volcanic tops and walls use crust or bank. Exposed bed faces keep their local ground.
        int family = surface.tile.liquid().volcanic() && face.finish() != BoardSurface.Finish.BED
              ? BoardSurfaceBlend.family(surface.tile) : surface.family(face).ordinal();
        if (shade != null && shade.kind() == BoardRelief.Kind.ROCK) { return STONE[family]; }
        boolean wall = shade == null ? face.finish() == BoardSurface.Finish.WALL
              : shade.kind().cliff() || shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
        return material(family, wall);
    }

    private static Vector3 normal(BoardSurface surface, Vector3 point, Map<Vector3, Vector3> fallback) {
        var shade = surface.relief.shade(point);
        return shade == null ? fallback.get(point) : shade.normal();
    }

    private static void sculpt(Sink sink, BoardSurface surface, BoardSurface.Face f, Map<Vector3, Vector3> fallback) {
        Vector3 a = normal(surface, f.a(), fallback);
        Vector3 b = normal(surface, f.b(), fallback);
        Vector3 c = normal(surface, f.c(), fallback);
        if (a == null || b == null || c == null) { a = b = c = null; }
        sink.triangle(surface.tile.coords(), faceMaterial(surface, f), f.a(), f.b(), f.c(), a, b, c, surface);
    }

    private static void concrete(Sink sink, Coords owner, BoardSurface.Face face) {
        sink.triangle(owner, CONCRETE_WALL, face.a(), face.b(), face.c(), null, null, null, null);
    }

    private static void plain(BoardScene scene, GpuTerrain.Prepared prepared, Sink sink, BoardSurface surface) {
        var tile = surface.tile;
        Coords owner = tile.coords();
        boolean volcanic = tile.liquid().volcanic();
        var tops = new ArrayList<BoardSurface.Face>();
        var banks = new ArrayList<BoardSurface.Face>();
        for (var f : surface.faces) {
            if (f.scatter() || f.finish() == BoardSurface.Finish.ROUGH || f.finish() == BoardSurface.Finish.DUG
                  || f.finish() == BoardSurface.Finish.ICE) { continue; }
            if (surface.bridgeSupport(f)) {
                concrete(sink, owner, f);
            } else if (surface.farHex() && f.finish() == BoardSurface.Finish.CAP) {
                banks.add(f);
            } else if (!volcanic && (f.finish() == BoardSurface.Finish.OUTCROP
                  || surface.farHex() && f.finish() != BoardSurface.Finish.TOP)) {
                sculpt(sink, surface, f, Map.of());
            } else { tops.add(f); }
        }
        if (!banks.isEmpty()) { blends(sink, owner, GpuTerrain.blendBank(surface.lod(), scene, surface, banks)); }
        if (!tops.isEmpty()) {
            var normals = BoardSurface.vertexNormals(tops);
            float spacing = GpuSurfaceBlend.spacing(surface.farHex() ? TerrainLod.FAR : TerrainLod.FULL);
            blends(sink, owner, GpuSurfaceBlend.prepare(scene, tile, tops, p -> new VertexInfo()
                  .setPos(p).setNor(normals.get(p)).setUV(99, 99)
                  .setCol(1, (tile.elevation() + 64) / 255f, 0, 1), spacing));
        }
        List<BoardSurface.Face> supports = surface.ramps == 0 ? List.of() : new ArrayList<>();
        if (!surface.retainingWalls.isEmpty()) {
            var walls = GpuTerrain.collectBridgeSupports(surface, surface.retainingWalls, supports);
            if (!walls.isEmpty()) { blends(sink, owner, GpuTerrain.blendBank(surface.lod(), scene, surface, walls)); }
        }
        for (var side : prepared.walls().getOrDefault(owner, Map.of()).entrySet()) {
            var walls = volcanic ? side.getValue() : GpuTerrain.collectBridgeSupports(surface, side.getValue(), supports);
            if (walls.isEmpty()) { continue; }
            if (volcanic || surface.relief.naturalEdge(side.getKey().edge())) {
                blends(sink, owner, GpuTerrain.blendBank(surface.lod(), scene, surface, walls));
            } else {
                for (var face : walls) { sculpt(sink, surface, face, Map.of()); }
            }
        }
        for (var face : supports) { concrete(sink, owner, face); }
    }

    private static VertexInfo muddyCorner(Vector3 p, Map<Vector3, Vector3> normals, Map<Vector3, Float> drop) {
        // Negative blue distinguishes deck mud from the water profiles carried by clipped terrain.
        return new VertexInfo().setPos(p).setNor(normals.get(p)).setCol(1, 1, -1, 1)
              .setUV(Math.min(8, drop.getOrDefault(p, 0f)), 0);
    }

    static void bridge(Sink sink, BoardScene.Tile tile, BoardBridge.Shape shape, BoardBridge.Deck deck, boolean tileCap) {
        var owner = tile.coords();
        boolean guideway = BoardBridge.guideway(tile);
        boolean mud = deck.natural() && tile.deckMud();
        var drop = mud ? GpuTerrain.naturalMudDepth(shape) : Map.<Vector3, Float>of();
        int family = deck.natural() ? shape.surface().ordinal() : BoardScene.Surface.CONCRETE.ordinal();
        var normals = deck.natural() ? BoardSurface.vertexNormals(shape.facets().stream()
              .map(f -> new BoardSurface.Face(f.a(), f.b(), f.c(), BoardSurface.Finish.WALL)).toList()) : null;
        for (var f : shape.facets()) {
            if (tileCap && f.part() == BoardBridge.Part.TOP) { continue; }
            // The route mesh includes its own elevated guideway. Only the supports are concrete.
            if (guideway && f.part() != BoardBridge.Part.PIER) { continue; }
            if (f.part() == BoardBridge.Part.STEEL) {
                var corners = GpuTerrain.steelPanel(f);
                sink.textured(owner, GpuTerrain.BRIDGE_STEEL, corners[0], corners[1], corners[2]);
                continue;
            }
            // Use the cast finish on the whole parapet, including its cap. The deck's directional paving
            // grooves otherwise catch the sun on a different face as the time of day changes.
            var layer = material(family, f.part() != BoardBridge.Part.TOP);
            if (mud && (f.part() == BoardBridge.Part.TOP || f.part() == BoardBridge.Part.RIM
                  || f.part() == BoardBridge.Part.SIDE)) {
                sink.ground(owner, layer, muddyCorner(f.a(), normals, drop), muddyCorner(f.b(), normals, drop),
                      muddyCorner(f.c(), normals, drop), null);
                continue;
            }
            sink.triangle(owner, layer, f.a(), f.b(), f.c(),
                  normals == null ? f.normal() : normals.get(f.a()), normals == null ? f.normal() : normals.get(f.b()),
                  normals == null ? f.normal() : normals.get(f.c()), null);
        }
    }
}
