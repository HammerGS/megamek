/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** Sculpted terrain faces and their material boundaries, prepared before either renderer packs the vertices. */
final class TerrainSculpt {
    private TerrainSculpt() { }

    /**
     * Sculpted tops, cliffs and rock formations share a material per surface family; {@code ground} are the volcanic
     * tops, which keep their magma material. Shared vertices carry the canonical normal, occlusion and material masks
     * across mesh boundaries. {@code supports} are each blended face's final triangles, after water clipping and
     * material subdivision, as vertex triples.
     */
    record Plan(List<BoardSurface.Face> walls, List<BoardSurface.Face> ground,
          List<BoardSurface.Face> formed, List<BoardSurface.Face> bed,
          Map<Vector3, Vector3> bedNormals,
          Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blended,
          Map<BoardSurface.Face, List<TerrainVertex>> supports) { }

    static Plan prepare(BoardScene scene, BoardScene.Tile tile, BoardSurface surface, float floor,
          TerrainLod lod, Map<Coords, BoardSurface> surfaces, boolean curvedCoats) {
        List<BoardSurface.Face> walls = surface.walls(scene, floor);
        boolean liquid = tile.liquid().present();
        List<BoardSurface.Face> ground = new ArrayList<>();
        List<BoardSurface.Face> formed = new ArrayList<>(walls);
        List<BoardSurface.Face> bed = new ArrayList<>();
        for (BoardSurface.Face face : surface.faces) {
            // A water hex's banks are sculpted ground whatever its artwork; its ice keeps the artwork.
            if (face.scatter()) { continue; }
            // Rough cover and dug ground are drawn by their models.
            if (face.finish() == BoardSurface.Finish.ROUGH || face.finish() == BoardSurface.Finish.DUG) { continue; }
            if (face.finish() == BoardSurface.Finish.ICE) { continue; }
            boolean volcanic = face.finish() == BoardSurface.Finish.TOP && tile.liquid().volcanic() && !liquid;
            (face.finish() == BoardSurface.Finish.BED ? bed : volcanic ? ground : formed).add(face);
        }
        // Keep canonical lighting across LoDs and material splits, including exposed bars at bank junctions.
        Map<Vector3, Vector3> bedNormals = BoardSurface.vertexNormals(bed);
        bed = surface.renderBed(bed);
        Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups = new LinkedHashMap<>();
        // Only curved road coats need the subdivided triangles indexed by original face.
        Map<BoardSurface.Face, List<TerrainVertex>> supports = curvedCoats ? new HashMap<>() : null;
        float spacing = GpuSurfaceBlend.spacing(lod);
        // Open-water banks belong to their adjacent land. Process them with the shared water field below,
        // before a water hex's authored mixture can consume these faces and repaint the shore with its nominal theme.
        boolean water = TerrainShore.openWater(tile) != null;
        if (!water && BoardSurfaceBlend.cliffBoundary(scene, tile)) {
            if (tile.liquid().volcanic()) {
                formed.addAll(ground);
                ground.clear();
            }
            List<BoardSurface.Face> blended = new ArrayList<>();
            formed.removeIf(face -> {
                var a = surface.relief.shade(face.a());
                var b = surface.relief.shade(face.b());
                var c = surface.relief.shade(face.c());
                boolean cover = a != null && b != null && c != null
                      && (a.kind() == BoardRelief.Kind.GROUND || a.kind().cliff()
                            || a.kind() == BoardRelief.Kind.SUBMERGED_CLIFF)
                      && a.kind() == b.kind() && a.kind() == c.kind();
                if (cover) { blended.add(face); }
                return cover;
            });
            var sampler = new BoardSurfaceBlend.Sampler(scene, tile);
            var waters = GpuWaterCover.coveringWaters(scene, surface, surfaces);
            for (var face : blended) {
                boolean cliff = surface.relief.shade(face.a()).kind() != BoardRelief.Kind.GROUND;
                blendFace(groups, supports, face, pieces -> GpuWaterCover.coveredPolygons(surface, face, waters,
                      polygon -> GpuSurfaceBlend.appendPolygon(pieces, BoardSurfaceBlend.family(tile), polygon,
                            p -> cliff ? sampler.sampleCliff(p.x, p.y, p.z) : sampler.sample(p.x, p.y, p.z), spacing)));
            }
        } else if (water) {
            // Every natural bank and bed triangle queries one shared field. Processing only the sectors facing
            // mixed land leaves radial wedges with the water hex's material, including at water-to-water edges.
            List<BoardSurface.Face> blended = new ArrayList<>();
            formed.removeIf(face -> {
                var land = face.landEdge() < 0 ? null
                      : scene.neighbor(tile, BoardGeometry.edgeDirection(face.landEdge()));
                if (land != null && !land.liquid().present() && !BoardSurfaceBlend.natural(land)) { return false; }
                var a = surface.relief.shade(face.a());
                var b = surface.relief.shade(face.b());
                var c = surface.relief.shade(face.c());
                boolean cover = a != null && b != null && c != null
                      && (a.kind() == BoardRelief.Kind.GROUND || a.kind() == BoardRelief.Kind.SUBMERGED_CLIFF)
                      && b.kind() == a.kind() && c.kind() == a.kind();
                if (cover) { blended.add(face); }
                return cover;
            });
            var sampler = new BoardSurfaceBlend.Sampler(scene, tile);
            var waters = GpuWaterCover.coveringWaters(scene, surface, surfaces);
            for (var face : blended) {
                blendFace(groups, supports, face, pieces -> GpuWaterCover.coveredPolygons(surface, face,
                      waters, polygon -> GpuSurfaceBlend.appendPolygon(pieces, surface.family(face), polygon,
                            p -> sampler.sample(p.x, p.y, p.z), spacing)));
            }
            float shore = surface.bedUnderLevelWater() ? GpuWaterShader.palette(tile.liquid()) : Float.NaN;
            Function<Vector3, TerrainVertex> vertices = p -> bedVertex(p, surface, bedNormals, shore);
            for (var face : bed) {
                Consumer<List<TerrainVertex>> blend = polygon -> {
                    if (tile.waterDepth() == 0) {
                        // An exposed bar still belongs to this shallow pool. Keep its water reference across the
                        // clipping boundary so sediment fades into dry cover instead of stopping at a triangle edge.
                        for (var vertex : polygon) {
                            if (vertex.color.a < .25f) { continue; }
                            var p = vertex.position;
                            vertex.color.set(TerrainShore.waterColor(vertex.color.r, surface.waterHeight(p.x, p.y),
                                  TerrainShore.shoreTint(GpuWaterShader.palette(tile.liquid()), (vertex.color.a - .3f) / .1f)));
                            vertex.uv.set(vertex.uv.y, TerrainShore.shoreRim(vertex.uv.x, tile));
                        }
                    }
                    GpuSurfaceBlend.appendPolygon(groups, surface.family(face), polygon,
                          p -> sampler.sample(p.x, p.y, p.z), spacing);
                };
                // The entire bed shares one water plane. Its surface's internal diagonals add no information
                // here; clipping against them would turn a six-triangle floor into hundreds of slivers. So does a
                // shallow pool's face that only level water at its own height reaches: wet or dry, the stamp
                // above gives its ground that one height.
                var corners = List.of(vertices.apply(face.a()), vertices.apply(face.b()), vertices.apply(face.c()));
                if (!Float.isNaN(shore) || tile.waterDepth() == 0
                      && corners.stream().allMatch(v -> v.color.b < .125f && v.color.a >= .25f)
                      && waters.oneLevel(face, corners, surface)) {
                    blend.accept(corners);
                } else { GpuWaterCover.coveredPolygons(surface, face, waters, Integer.MAX_VALUE, vertices, blend); }
            }
            bed.clear();
        }
        return new Plan(walls, ground, formed, bed, bedNormals, groups, supports == null ? Map.of() : supports);
    }

    /** Keep a per-face index of the final triangles only when a curved road coat will use it. */
    private static void blendFace(Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> groups,
          Map<BoardSurface.Face, List<TerrainVertex>> supports, BoardSurface.Face face,
          Consumer<Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>>> append) {
        if (supports == null) {
            append.accept(groups);
            return;
        }
        Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> pieces = new LinkedHashMap<>();
        append.accept(pieces);
        List<TerrainVertex> triangles = new ArrayList<>();
        pieces.forEach((palette, part) -> {
            groups.computeIfAbsent(palette, key -> new ArrayList<>()).addAll(part);
            for (var t : part) {
                triangles.add(t.a().vertex());
                triangles.add(t.b().vertex());
                triangles.add(t.c().vertex());
            }
        });
        supports.put(face, triangles);
    }

    /** Only the far level keeps the original fan triangles. Closer levels share full spacing. */
    private static Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blend(TerrainLod lod, BoardScene scene,
          BoardScene.Tile tile, List<BoardSurface.Face> faces, Function<Vector3, TerrainVertex> vertices) {
        return GpuSurfaceBlend.prepare(scene, tile, faces, vertices,
              GpuSurfaceBlend.spacing(lod == TerrainLod.FAR ? lod : TerrainLod.FULL));
    }

    static Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blendTop(TerrainLod lod, BoardScene scene,
          BoardScene.Tile tile, List<BoardSurface.Face> faces) {
        var normals = BoardSurface.vertexNormals(faces);
        return blend(lod, scene, tile, faces, p -> new TerrainVertex(p, normals.get(p), 99, 99,
              new Color(1, (tile.elevation() + 64) / 255f, 0, 1)));
    }

    /** Natural sides, retaining walls and far bank bands use the same relief normals and cliff-foot samples. */
    static Map<GpuSurfaceBlend.Palette, List<GpuSurfaceBlend.Triangle>> blendBank(TerrainLod lod, BoardScene scene,
          BoardSurface surface, List<BoardSurface.Face> faces) {
        return blend(lod, scene, scene.tile(surface.tile.coords()), faces,
              p -> sculptVertex(p, surface.relief.shade(p), Float.NaN, surface));
    }

    static TerrainVertex bedVertex(Vector3 p, BoardSurface surface,
          Map<Vector3, Vector3> normals, float shore) {
        BoardRelief.Shade bank = surface.relief.shade(p);
        if (bank != null) { return sculptVertex(p, bank, shore, surface); }
        Color data = Float.isNaN(shore) ? new Color(1, (surface.tile.elevation() + 64) / 255f, 0, .3f)
              : TerrainShore.waterColor(1, surface.waterHeight(p.x, p.y), TerrainShore.shoreTint(shore, 0));
        // An interior bed has no rim (99 m). Only a drained channel carries fines beyond that range.
        return new TerrainVertex(p, normals.get(p), 99 + surface.drySediment(p),
              Float.isNaN(shore) ? 99 : TerrainShore.shoreRim(99, surface.tile), data);
    }

    static final float IMPACT = .03125f;

    static TerrainVertex sculptVertex(Vector3 p, BoardRelief.Shade shade, float shore, BoardSurface surface) {
        if (shade == null) {
            return new TerrainVertex(p, Vector3.Z, 0, 0, new Color(1, 64 / 255f, 1, 1));
        }
        if (shade.kind() == BoardRelief.Kind.ROCK && TerrainShore.openWater(surface.tile) != null && !Float.isNaN(shore)) {
            // Keep the rock projection and pack water optics in its spare kind range (blue bytes 224..254).
            // Alpha carries the water palette; the unused second UV retains pigment variation separately from AO.
            Color data = TerrainShore.waterColor(shade.occlusion(),
                  surface.waterHeight(p.x, p.y), TerrainShore.shoreTint(shore, 0));
            data.b = (224 + 240 * data.b) / 255f;
            return new TerrainVertex(p, shade.normal(), shade.rim(), shade.tint(), data);
        }
        boolean submergedCliff = shade.kind() == BoardRelief.Kind.SUBMERGED_CLIFF;
        boolean wet = !Float.isNaN(shore) && (shade.kind() == BoardRelief.Kind.GROUND || submergedCliff);
        float water = !wet ? 0 : submergedCliff ? surface.waterHeight(p.x, p.y) : surface.bankWaterHeight(p);
        Color data = wet ? TerrainShore.waterColor(shade.occlusion(), water, TerrainShore.shoreTint(shore, (shade.tint() - .3f) / .1f))
              : shadeColor(shade.kind(), shade.occlusion(), shade.level(), shade.tint(), shade.projection());
        // Preserve the impact marker when a lunar top goes through cover blending. This is still dry ground
        // in terrain-sculpt.frag, below the .05 mud threshold. Wet vertices use blue for fractional levels.
        if (!wet && shade.impact()) { data.b = IMPACT; }
        // Ordinary ground stores rim/foot distances; the shore shader reads foot/rim, as drowned walls do.
        // Drowned cliffs already carry that wall-oriented order and must not be swapped again.
        boolean wetGround = wet && shade.kind() == BoardRelief.Kind.GROUND;
        float rim = wetGround ? shade.rim() : shade.foot();
        return new TerrainVertex(p, shade.normal(), wetGround ? shade.foot() : shade.rim(),
              wet ? TerrainShore.shoreRim(rim, surface.tile) : rim, data);
    }

    /**
     * A dry vertex's packed data as {@link #sculptVertex} writes it: occlusion; a cliff's rockiness or else the integer
     * game level; the kind; the tint, or a cliff's fixed texture azimuth where it has one.
     */
    static Color shadeColor(BoardRelief.Kind shadeKind, float occlusion, float shadeLevel, float tint, float projection) {
        float kind = switch (shadeKind) {
            case GROUND, SUBMERGED_CLIFF -> 0;
            // .25 is the earlier shrub format; .3/.35 carry authored wood/leaf RGB in UV/alpha.
            case PLANT -> .3f;
            case LEAF -> .35f;
            case CLIFF -> Float.isFinite(projection) ? .45f : .5f;
            case PIT_WALL -> .6f;
            case PIT -> .75f;
            case ROCK -> 1;
        };
        // A cliff carries its rockiness here; everything else its integer game level.
        float level = shadeKind.cliff() ? Math.clamp(shadeLevel, 0, 1) : Math.clamp((Math.round(shadeLevel) + 64) / 255f, 0, 1);
        Color data = new Color(occlusion, level, kind, tint);
        if (shadeKind == BoardRelief.Kind.CLIFF && Float.isFinite(projection)) {
            data.a = .5f + projection / (2 * (float) Math.PI);
        }
        return data;
    }
}
