/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** The Classic tileset occupies the same material array as props. Share a padded atlas slot across identical hexes. */
final class VulkanClassic {
    private static final int SIZE = VulkanTextures.SIZE;
    // One 512px layer holds every frame of a 32-frame Classic liquid, including the gutters.
    private static final int CELL = SIZE / 6;
    private static final int ACROSS = SIZE / CELL;
    private static final int PER_PAGE = ACROSS * ACROSS;

    private record Art(BoardScene.Pixels ground, BoardScene.Pixels scenery, BoardLiquid.Tone tone) { }
    private record Liquid(BoardLiquid.Textures source, boolean hazardous) { }
    private record Pool(BoardScene.Tile tile, BoardTacticalGeometry.Surface column, BoardFlow.Current current,
          Region art) { }
    private record Shore(BoardScene.Tile tile, BoardSurface.Face face, VulkanModel.Material sand) { }
    record Style(int index, float roughness, float finish, float r, float g, float b, float a) { }
    record Region(VulkanModel.Material material, float u, float v, float duration) {
        static final float SCALE = (CELL - 6f) / SIZE * BoardRim.GROUND_UV_SCALE;
        static final float STEP = (float) CELL / SIZE;
        static final int FRAMES = 32;
    }

    private final Map<Coords, Region> regions = new HashMap<>();
    private final Map<Coords, Region> caps = new HashMap<>();
    private final Map<String, Style> finishes = new HashMap<>();
    private final List<Pool> pools = new ArrayList<>();
    private final List<Shore> shores = new ArrayList<>();
    int blendedVertices;
    int blendedIndices;

    VulkanClassic(BoardScene scene, GpuAssets assets) {
        var rims = new BoardRim();
        var liquids = new HashMap<Liquid, Region>();
        var slots = new LinkedHashMap<Art, Integer>();
        var indices = new HashMap<Coords, Integer>();
        var capIndices = new HashMap<Coords, Integer>();
        for (var tile : scene.tiles()) {
            if (tile.backdrop().present()) { continue; }
            var cap = GpuTilesetTerrain.naturalBridgeArt(scene, tile, BoardBridge.deck(scene, tile));
            if (cap != null) {
                capIndices.put(tile.coords(), slots.computeIfAbsent(new Art(cap, null, null), key -> slots.size()));
            }
            var base = tile.tileset();
            if (tile.liquid().present()) {
                var key = new Liquid(tile.liquid().textures(tile.waterDepth()),
                      tile.liquid().kind() == BoardLiquid.Kind.HAZARDOUS);
                var region = liquids.computeIfAbsent(key, source -> liquid(source, liquids.size()));
                regions.put(tile.coords(), tile.frozen() ? new Region(region.material(), region.u(), region.v(), 0) : region);
                continue;
            }
            if (base == null) { continue; }
            var rimmed = rims.column(scene, tile, base, assets.inclineMask(), assets.highInclineMask());
            var art = new Art(rimmed, tile.tilesetScenery(), null);
            indices.put(tile.coords(), slots.computeIfAbsent(art, key -> slots.size()));
        }
        var artwork = List.copyOf(slots.keySet());
        var pages = new ArrayList<VulkanModel.Material>();
        for (int start = 0; start < artwork.size(); start += PER_PAGE) {
            pages.add(page(artwork.subList(start, Math.min(start + PER_PAGE, artwork.size())),
                  liquids.size() + pages.size(), false));
        }
        List<Region> slotsByIndex = new ArrayList<>();
        for (int i = 0; i < artwork.size(); i++) {
            float u = ((i % ACROSS + .5f) * CELL) / SIZE;
            float v = ((i % PER_PAGE / ACROSS + .5f) * CELL) / SIZE;
            slotsByIndex.add(new Region(pages.get(i / PER_PAGE), u, v, 0));
        }
        indices.forEach((at, index) -> regions.put(at, slotsByIndex.get(index)));
        capIndices.forEach((at, index) -> caps.put(at, slotsByIndex.get(index)));
    }

    private static Region liquid(Liquid key, int page) {
        var source = key.source();
        var base = GpuAssets.readWater(GpuAssets.tilesetFile(source.base()));
        var foam = source.foam().isEmpty() ? null : GpuAssets.readAnimation(GpuAssets.tilesetFile(source.foam()), false);
        var frames = new ArrayList<Art>(Region.FRAMES);
        for (int i = 0; i < Region.FRAMES; i++) {
            float time = base.duration() * (i + .5f) / Region.FRAMES;
            frames.add(new Art(base.at(time), foam == null ? null : foam.at(time), source.tone()));
        }
        return new Region(page(frames, page, key.hazardous()), Region.STEP / 2, Region.STEP / 2, base.duration());
    }

    private static VulkanModel.Material page(List<Art> cells, int page, boolean hazardous) {
        var atlas = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var tint = hazardous ? GpuColor.linear(BoardLiquid.HAZARDOUS_TINT) : null;
        float[] rgb = new float[3];
        for (int i = 0; i < cells.size(); i++) {
            var art = cells.get(i);
            for (int y = 0; y < CELL; y++) {
                for (int x = 0; x < CELL; x++) {
                    int color = sample(art.ground(), x, y);
                    if (art.tone() != null) {
                        for (int c = 0; c < 3; c++) { rgb[c] = GpuColor.linear((color >>> (24 - c * 8) & 255) / 255f); }
                        GpuAssets.tone(rgb, 0, art.tone());
                        color = 255;
                        for (int c = 0; c < 3; c++) { color |= Math.round(GpuColor.display(rgb[c]) * 255) << (24 - c * 8); }
                    }
                    if (art.scenery() != null) {
                        int over = sample(art.scenery(), x, y);
                        int a = over & 255;
                        if (a == 255) { color = over; }
                        else if (a > 0) {
                            int mixed = 0;
                            for (int shift = 8; shift <= 24; shift += 8) {
                                int foreground = (over >>> shift) & 255, background = (color >>> shift) & 255;
                                mixed |= (foreground * a + background * (255 - a) + 127) / 255 << shift;
                            }
                            color = mixed;
                        }
                    }
                    if (tint != null) {
                        color = tinted(color, 24, tint.r) | tinted(color, 16, tint.g) | tinted(color, 8, tint.b);
                    }
                    atlas.setRGB(i % ACROSS * CELL + x, i / ACROSS * CELL + y, color >>> 8);
                }
            }
        }
        String key = "classic/" + page;
        var bytes = new ByteArrayOutputStream();
        try {
            ImageIO.write(atlas, "png", bytes);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        var image = new RigidGlb.Image(key, bytes.toByteArray(), null, 0, 0, 0, 0);
        return new VulkanModel.Material(key, new float[] { 1, 1, 1, 1 }, .95f, 0, 0,
              image, null, null, null, 0, false, false);
    }

    private static int tinted(int rgba, int shift, float factor) {
        float linear = GpuColor.linear(((rgba >>> shift) & 255) / 255f);
        return Math.round(GpuColor.display(linear * factor) * 255) << shift;
    }

    private static int sample(BoardScene.Pixels image, int x, int y) {
        int u = Math.clamp((x - 3) * image.width() / (CELL - 6), 0, image.width() - 1);
        int v = Math.clamp((y - 3) * image.height() / (CELL - 6), 0, image.height() - 1);
        return image.rgba(v * image.width() + u);
    }

    void emit(BoardScene scene, GpuTerrain.Prepared prepared, List<Coords> owners, VulkanScene sink) {
        for (var at : owners) {
            var tile = scene.tile(at);
            var column = prepared.topography().get(at);
            if (tile.backdrop().present() || !tile.features().isEmpty()) {
                prepared.surfaces().computeIfAbsent(at, key -> BoardSurface.columns(scene, tile, TerrainLod.FULL));
            }
            if (tile.backdrop().present()) {
                sink.plane(tile, prepared.surfaces().get(at));
                continue;
            }
            var normals = BoardSurface.vertexNormals(column.top());
            boolean molten = tile.liquid().molten();
            for (var face : column.faces()) {
                if (face.finish() == BoardSurface.Finish.BED || face.finish() == BoardSurface.Finish.BANK) {
                    material(sink, at, face, molten ? "terrain/classic/rock" : "terrain/classic/water-bed", false);
                    continue;
                }
                var source = face.landEdge() < 0 ? at : at.translated(BoardGeometry.edgeDirection(face.landEdge()));
                Region art = regions.get(source);
                if (art != null) { tile(sink, at, art, face, normals, tile.frozen() && tile.water()); }
                else { material(sink, at, face, tile.surface().classicWall, false); }
                if (face.finish() == BoardSurface.Finish.SHORE) {
                    var sand = sink.sharedMaterial(molten ? "terrain/classic/rock" : "terrain/classic/sand");
                    sink.classicLayer(sand);
                    shores.add(new Shore(tile, face, sand));
                    blendedVertices += 3;
                    blendedIndices += 3;
                }
            }
            for (var face : column.walls()) {
                material(sink, at, face, GpuTilesetTerrain.side(tile.surface(), face.finish()), true);
            }
            if (!column.water().isEmpty()) {
                var current = prepared.currents().getOrDefault(at, BoardFlow.Current.STILL);
                var pool = new Pool(tile, column, current, regions.get(at));
                int layer = sink.classicLayer(pool.art().material());
                if (molten) { liquid(sink, pool, layer); }
                else {
                    pools.add(pool);
                    int falls = column.waterfalls().size();
                    blendedVertices += 1 + column.water().size() + 2 * falls * GpuTilesetTerrain.FALL_ROWS;
                    blendedIndices += 3 * column.water().size() + 6 * falls * (GpuTilesetTerrain.FALL_ROWS - 1);
                }
            }
            var shape = prepared.bridgeShapes().get(at);
            if (shape != null) {
                var cap = caps.get(at);
                sink.bridge(true);
                VulkanGround.bridge(sink, tile, shape, prepared.bridges().get(at), cap != null);
                if (cap != null) {
                    for (var f : shape.facets()) {
                        if (f.part() == BoardBridge.Part.TOP) {
                            var face = new BoardSurface.Face(f.a(), f.b(), f.c(), BoardSurface.Finish.TOP);
                            tile(sink, at, cap, face, Map.of(), false);
                        }
                    }
                }
                sink.bridge(false);
            }
        }
    }

    /** The translucent pass follows all solid receivers, including submerged terrain and bridge supports. */
    void blend(VulkanScene sink, VulkanTextures textures) {
        for (var shore : shores) {
            var face = shore.face();
            var n = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a())).nor();
            int index = textures.layer(shore.sand());
            float scale = BoardGeometry.hexScale(), repeat = GpuTilesetTerrain.WALL_REPEAT * scale;
            for (var p : List.of(face.a(), face.b(), face.c())) {
                float wet = Math.clamp((shore.tile().elevation() * BoardGeometry.level() - p.z) / scale, 0, 1);
                float shade = 1 - .12f * wet;
                var style = new Style(index, shore.sand().roughness(), 1.25f, shade, shade, shade, wet);
                sink.classicPoint(shore.tile().coords(), new Vector3(p).add(0, 0, .035f * scale), n,
                      p.x / repeat, p.y / repeat, style);
            }
        }
        for (var pool : pools) { liquid(sink, pool, textures.layer(pool.art().material())); }
    }

    private static void liquid(VulkanScene sink, Pool pool, int index) {
        var at = pool.tile().coords();
        boolean molten = pool.tile().liquid().molten();
        float lift = GpuTilesetTerrain.LIQUID_LIFT * BoardGeometry.hexScale();
        // Atlas cell step is an exact binary fraction. mesh.vert advances the frame and current on the gravity clock.
        float atlas = Region.FRAMES + Region.STEP;
        float rate = 1 / pool.art().duration();
        var style = new Style(index, atlas, -11, pool.current().u(), pool.current().v(), rate,
              molten ? 1 : GpuWaterShader.SURFACE_OPACITY);
        for (var face : pool.column().water()) {
            for (var p : List.of(face.a(), face.b(), face.c())) {
                float u = .5f + (p.x - BoardGeometry.centerX(at)) / BoardGeometry.width() * BoardRim.GROUND_UV_SCALE;
                float v = .5f - (p.y - BoardGeometry.centerY(at)) / BoardGeometry.height() * BoardRim.GROUND_UV_SCALE;
                sink.classicPoint(at, new Vector3(p).add(0, 0, lift), Vector3.Z, u, v, style);
            }
        }
        if (pool.column().waterfalls().isEmpty()) { return; }
        var fall = new Style(index, atlas, -11, 0, molten ? .25f : 1, rate, molten ? 1 : .8f);
        for (var side : pool.column().waterfalls()) {
            var rows = GpuTilesetTerrain.fall(pool.tile(), side);
            for (int i = 1; i < rows.size(); i++) {
                var a = rows.get(i - 1);
                var b = rows.get(i);
                sink.classicPoint(at, a.a(), a.normal(), 0, a.v(), fall);
                sink.classicPoint(at, b.a(), b.normal(), 0, b.v(), fall);
                sink.classicPoint(at, b.b(), b.normal(), b.u(), b.v(), fall);
                sink.classicPoint(at, a.a(), a.normal(), 0, a.v(), fall);
                sink.classicPoint(at, b.b(), b.normal(), b.u(), b.v(), fall);
                sink.classicPoint(at, a.b(), a.normal(), a.u(), a.v(), fall);
            }
        }
    }

    private static void tile(VulkanScene sink, Coords at, Region art, BoardSurface.Face face,
          Map<Vector3, Vector3> normals, boolean liquid) {
        int index = sink.classicLayer(art.material());
        var style = new Style(index, art.material().roughness(), liquid ? 0 : 1.25f, 1, 1, 1, 1);
        for (var p : List.of(face.a(), face.b(), face.c())) {
            float u = (p.x - BoardGeometry.centerX(at)) / BoardGeometry.width();
            float v = (BoardGeometry.centerY(at) - p.y) / BoardGeometry.height();
            sink.classicPoint(at, p, normals.getOrDefault(p, Vector3.Z), art.u() + Region.SCALE * u,
                  art.v() + Region.SCALE * v, style);
        }
    }

    /** World-aligned repeats join neighbouring walls. Upright faces run along the edge and up the wall. */
    private void material(VulkanScene sink, Coords at, BoardSurface.Face face, String name, boolean wall) {
        var style = finishes.computeIfAbsent(name, key -> {
            var material = sink.sharedMaterial(key);
            return new Style(sink.classicLayer(material), material.roughness(), 1.25f, 1, 1, 1, 1);
        });
        var n = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
        if (wall) { n.z = 0; }
        n.nor();
        float repeat = GpuTilesetTerrain.WALL_REPEAT * BoardGeometry.hexScale();
        for (var p : List.of(face.a(), face.b(), face.c())) {
            float u = wall ? p.y * n.x - p.x * n.y : p.x;
            sink.classicPoint(at, p, n, u / repeat, (wall ? -p.z : p.y) / repeat, style);
        }
    }
}
