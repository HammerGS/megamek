/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardRoad.paved;

import java.awt.BasicStroke;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.NumberUtils;
import megamek.common.board.BoardEditorBlueprint;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.board.HexTile;
import megamek.common.board.RailRoute;
import megamek.common.board.SingleLane;

/** Road material masks on terrain or bridge decks; the supporting surfaces own their physical shape. */
final class GpuRoads {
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
    record MaskData(BoardScene.Pixels pixels, float x, float y, float width, float height) { }

    /** Renderer-owned exact sharing across chunks/workers; only live materials keep masks in memory. */
    static final class Masks {
        private final Map<MaskData, WeakReference<MaskData>> masks = new WeakHashMap<>();
        /**
         * Recently built masks by what tells them apart ({@link #mask}): roads alike across a board want the same masks,
         * and an edit rebuilds a whole chunk, most of whose roads it did not touch. Least recently used go first, past
         * {@link #RECENT_STORED} values in memory (most masks are compacted) or {@link #RECENT_MASKS}.
         */
        private final LinkedHashMap<Object, MaskData> recent = new LinkedHashMap<>(64, .75f, true);
        private final Map<Object, CompletableFuture<MaskData>> pending = new HashMap<>();
        private long recentStored;
        private static final long RECENT_STORED = 16L << 20;
        private static final int RECENT_MASKS = 1024;
        /** Counts {@link #forget}s: a mask built across one is never kept. */
        private int epoch;

        /**
         * The mask {@code key} names, built once even when neighbouring terrain workers request it together. Waiters
         * join outside the lock; the fork-join pool can keep working. The key tells masks apart, so a completed mask is
         * reusable even if its first requester became stale. Each requester still checks its own job before using it.
         */
        MaskData mask(Object key, Supplier<MaskData> build, Runnable check) {
            check.run();
            int started;
            CompletableFuture<MaskData> future;
            boolean owner;
            synchronized (this) {
                MaskData hit = recent.get(key);
                if (hit != null) { return hit; }
                started = epoch;
                future = pending.get(key);
                owner = future == null;
                if (owner) { future = new CompletableFuture<>(); pending.put(key, future); }
            }
            if (owner) {
                try {
                    MaskData built = share(build.get());
                    synchronized (this) {
                        if (epoch == started && recent.putIfAbsent(key, built) == null) { recentStored += stored(built); }
                        for (var masks = recent.values().iterator(); (recentStored > RECENT_STORED || recent.size() > RECENT_MASKS)
                              && masks.hasNext(); ) {
                            recentStored -= stored(masks.next());
                            masks.remove();
                        }
                    }
                    future.complete(built);
                } catch (RuntimeException | Error failure) {
                    future.completeExceptionally(failure);
                    throw failure;
                } finally {
                    synchronized (this) { pending.remove(key, future); }
                }
            }
            MaskData built = future.join();
            check.run();
            return built;
        }

        /** Forgets the recent masks: something outside their keys that they depend on changed. */
        synchronized void forget() {
            recent.clear();
            pending.clear();
            recentStored = 0;
            epoch++;
        }

        private static long stored(MaskData mask) { return mask.pixels().stored(); }

        synchronized MaskData share(MaskData mask) {
            WeakReference<MaskData> reference = masks.get(mask);
            MaskData shared = reference == null ? null : reference.get();
            if (shared != null) { return shared; }
            masks.put(mask, new WeakReference<>(mask));
            return mask;
        }
    }

    /**
     * A coat's mask: its place in the board's mask array (GpuRoadMaskAtlas), retained per tile range so an edit can
     * relocate unchanged road vertices. The texture it carries only names the array (GpuRoadMaskAtlas#array); the
     * U offset holds the layer in its integer part.
     */
    static final class Mask extends TextureAttribute {
        static final long TYPE = GpuAttributeTypes.ROAD_MASK;
        static { TextureAttribute.Mask |= TYPE; }
        final MaskData data;

        Mask(GpuRoadMaskAtlas.Place place, MaskData data) {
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
        /** Whether the coat is lines and symbols ({@link #linesShown}). */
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
    /** A road material's own draw: its surface map, and its place in {@link #MATERIALS}, which finds its finish. */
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
    /** Road materials, in the order of their maps in {@link GpuAssets#roadArray}. */
    static final List<String> MATERIALS = List.of("asphalt", "dirt", "gravel", "colony-slabs", "markings");
    static final String MARKINGS = "roads/markings";
    /** A paved road laid in a colony's precast slabs (#material), whose maps follow its course (BoardRoad#slab). */
    static final String SLABS = "roads/colony-slabs";
    /**
     * How far a colony slab road stands on the ground, in tile pixels: its deck is that much above it, on sides of its
     * own (#sides). Units on it stand on the ground, so it stays a slab's thickness.
     */
    static final float SLAB_RISE = 1.8f;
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
    /** Pavement and bridge decks share this small clearance above their supporting elevation. */
    static final float SURFACE_LIFT = .04f;
    /** Additional offset of the base road layer above the structural bridge surface, in model pixels. */
    static final float DECK_COAT = .01f;
    static final float WHEEL_TINT = .92f;
    /** The paved carriageway's edge fades out over this width inside its half width (car parks meet its middle). */
    static final float FEATHER = .45f;
    private static final float LOOSE_FEATHER = 3;

    enum Deposit { NONE, CARRIED, SPILL, PRINTS }

    record Fade(float outer, float inner, float end, boolean wheels, BoardRoad.Join join, float setback, boolean landing,
          Deposit deposit, int cuts) {

        Fade withCuts(int damage) { return new Fade(outer, inner, end, wheels, join, setback, landing, deposit, damage); }
        Fade(float outer, float inner, float end) { this(outer, inner, end, false, null); }
        Fade(float outer, float inner, float end, boolean wheels, BoardRoad.Join join) {
            this(outer, inner, end, wheels, join, 0, false, Deposit.NONE, 0);
        }

        /** A grounded apron's fade (#bare). */
        static Fade landing(float outer, float inner, float end, boolean wheels, BoardRoad.Join join, float setback) {
            return new Fade(outer, inner, end, wheels, join, setback, true, Deposit.NONE, 0);
        }

        /** A road's wheel paths, worn out over {@code end} at a loose road's end. */
        static Fade track(float end) { return new Fade(0, 0, end, true, null); }

        /** A gravel track spread on over the dirt road it joins, thinning out as the join's cover does. */
        static Fade spread(BoardRoad.Join join) { return new Fade(0, 0, 0, true, join); }

        /** A loose road's grit carried on along the wheel paths of the paved road it meets. */
        static Fade carrying() { return new Fade(0, 0, 0, false, null, 0, false, Deposit.CARRIED, 0); }

        /** A gravel road's spill onto the paved road it meets. */
        static Fade spilled() { return new Fade(0, 0, 0, false, null, 0, false, Deposit.SPILL, 0); }
    }
    /** {@code repeat} is a multiple of its material's own repeat (GpuAssets.roadCoverage, GpuAssets.sculptCoverage). */
    record Patch(Area shape, String texture, Color tint, float repeat, float lift, Fade fade) {
        boolean blended() { return fade != null; }
        float endFade() { return fade == null ? 0 : fade.end(); }
    }

    private GpuRoads() { }

    static String vertex(String source) {
        return source.replace("void main() {",
              GpuShaderSource.read("road-mask.vert") + "\nvoid main() {\nroadMaskCoordinates();\n");
    }

    static FloatAttribute attribute(Patch patch) {
        return new Surface(finish(patch), patch.lift(), paint(patch) && !patch.tint().equals(CLEAR_BOX));
    }

    /** Whether a coat's material paints a road's lines and symbols ({@link #linesShown}). */
    static boolean lines(Material coat) {
        Surface surface = coat.get(Surface.class, TYPE);
        return surface != null && surface.lines;
    }

    static int finish(Patch patch) {
        if (prints(patch)) { return 0; }
        boolean transition = patch.fade() != null && patch.fade().join() != null && !track(patch);
        // Positive: material joins (1, 2) or paint (3). Negative: loose (-1), a paved carriageway's wear (-2), landing
        // asphalt (-3) or aggregate/soil (-4), a loose road's track (-5),
        // a loose road's grit carried onto a paved one (-7), colony slabs (-8).
        int finish = slab(patch) ? -8
              : track(patch) ? -5
              : carried(patch) || spill(patch) ? -7
              : patch.fade() != null && patch.fade().wheels() ? -2
              : patch.fade() != null && patch.fade().landing() ? asphalt(patch) ? -3 : -4
              : patch.texture().equals("roads/dirt") || patch.texture().equals("roads/gravel") ? -1
              : paint(patch) ? 3 : 0;
        return transition ? patch.texture().equals("roads/dirt") ? 2 : 1 : finish;
    }

    private static boolean asphalt(Patch patch) { return patch.texture().equals("roads/asphalt"); }

    /** A colony slab carriageway's coat (#patches): its mask carries where along and across the road it lies (#color). */
    private static boolean slab(Patch patch) { return patch.texture().equals(SLABS); }

    /** A loose road's coat carries a wheel profile for the shader (#color). */
    private static boolean track(Patch patch) {
        return patch.fade() != null && patch.fade().wheels() && !asphalt(patch) && !slab(patch);
    }

    /** A loose road's grit on the paved road it meets (#patches). */
    private static boolean carried(Patch patch) { return patch.fade() != null && patch.fade().deposit() == Deposit.CARRIED; }

    /** A gravel road's grit and dust spilled onto the paved road it meets (#patches). */
    private static boolean spill(Patch patch) { return patch.fade() != null && patch.fade().deposit() == Deposit.SPILL; }

    private static boolean prints(Patch patch) { return patch.fade() != null && patch.fade().deposit() == Deposit.PRINTS; }

    /** A thin transfer of soil over concrete or another road. The ordinary tinted coat reads a baked mask. */
    private static Patch tyrePrints(Area area, BoardRoad.Join join) {
        return new Patch(area, texture(BoardRoad.Kind.DIRT), new Color(.91f, .78f, .65f, 1), .35f, .085f,
              new Fade(0, 0, 0, false, join, 0, false, Deposit.PRINTS, 0));
    }

    /** Carried grit and spills lie over the asphalt and its paint. */
    private static final float CARRIED_LIFT = .07f;

    private static boolean paint(Patch patch) {
        return patch.texture().equals(MARKINGS);
    }

    /** Markings lie over the asphalt and its wear, under nothing. */
    private static final float PAINT_LIFT = .065f;
    /** A junction's keep-clear box's paint. */
    private static final Color CLEAR_BOX = new Color(1, .78f, .08f, 1);

    /**
     * A merged coat's vertex colour: its maps (a {@link #MATERIALS} index, or their count plus a sculpt material's index), its
     * finish offset by 8, and its wet response in 255ths. Unmerged coats keep white.
     */
    static float coat(int maps, Patch patch, float response) {
        return Color.toFloatBits(maps, finish(patch) + 8, Math.round(response * 255), 255);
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

    static String texture(BoardRoad.Kind kind) {
        return "roads/" + switch (kind) {
            case PAVED, ALLEY -> "asphalt";
            case GRAVEL -> "gravel";
            default -> "dirt";
        };
    }

    static List<Patch> patches(BoardScene.Tile tile, BoardRoad road) {
        return patches(tile, road, TerrainLod.FULL);
    }

    /** The detail scale (BoardSwitch#DETAIL_SCALE) by whose levels every preset drops its roads' lines: Medium's. */
    private static final float LINE_SCALE = BoardSwitches.of(BoardSwitches.Preset.MEDIUM).get(BoardSwitch.DETAIL_SCALE);

    /**
     * Whether a paved road's lines and symbols are drawn where a hex is {@code pixels} wide on screen, at every preset:
     * down to where Low and Medium leave MEDIUM for COARSE (TerrainLod#select; 21.6 px a hex), where a lane line is a
     * fifth of a pixel and an arrow three pixels long. COARSE builds none (#paint); where a hex keeps MEDIUM further
     * out, as at High, its chunk draws without them (GpuTerrain#overlayParts).
     */
    static boolean linesShown(float pixels) {
        return paint(TerrainLod.select(pixels, TerrainLod.MEDIUM, LINE_SCALE));
    }

    /** Whether this level builds a paved road's lines and symbols (#patches): full and medium detail. */
    static boolean paint(TerrainLod lod) { return lod != TerrainLod.COARSE && !lod.distant(); }

    /**
     * Whether a junction's yellow keep-clear box is built at this level: down to DISTANT, where it still reads as a
     * patch of colour (about 6 px across at Valencia's opening zoom); not at FAR, where it is about 3.
     */
    static boolean clearBox(TerrainLod lod) { return lod != TerrainLod.FAR; }

    private static List<Patch> patches(BoardScene.Tile tile, BoardRoad road, TerrainLod lod) {
        // A junction where nothing needs controls has none whatever is chosen, and a hub never has lights (BoardRoad#trafficControl).
        int exits = tile.roadExits();
        var control = road.trafficControl(exits, SingleLane.control(tile.appearance(), exits, road.single(), road.aprons(),
              road.junction(exits)));
        return patches(tile.coords(), tile.surface(), tile.road(), tile.roadExits(), road, false, slabs(tile, false), control,
              road.crossing(tile, false), lod);
    }

    /**
     * The authored material of this road layer's own paint; verges and neighbouring transition coats keep theirs. A
     * colony's precast slabs are one such finish, on any map; legacy lunar and Martian paved roads are given it when
     * converted (BoardSceneryLayouts#colonyRoads).
     */
    static String material(BoardScene.Tile tile, boolean deck, String texture) {
        if (!texture.startsWith("roads/")) { return null; }
        String base = texture.substring("roads/".length());
        BoardRoad.Kind kind = deck ? tile.deckRoad() : tile.road();
        if (!texture.equals(texture(kind))) { return base; }
        var style = tile.appearance().get(deck ? "bridgeRoad" : "road");
        if (style == null) { return base; }
        var variant = BoardEditorBlueprint.get().variant(style.variant());
        String authored = style.material() != null ? style.material() : variant == null ? "" : variant.material();
        return authored.isBlank() ? base : authored;
    }

    /** The hex in tile pixels, grown by {@code margin}. */
    private static Area hex(float margin) {
        Path2D.Float outline = new Path2D.Float();
        float grow = 1 + margin / (BoardGeometry.TILE_HEIGHT / 2);
        for (int corner = 0; corner < 6; corner++) {
            float x = HexTile.cornerOffsetX(corner, BoardGeometry.TILE_WIDTH) * grow;
            float y = HexTile.cornerOffsetY(corner, BoardGeometry.TILE_HEIGHT) * grow;
            if (corner == 0) { outline.moveTo(x, y); } else { outline.lineTo(x, y); }
        }
        outline.closePath();
        return new Area(outline);
    }

    /** Whether this road layer's carriageway is laid in colony slabs (#material). */
    static boolean slabs(BoardScene.Tile tile, boolean deck) {
        return SLABS.equals("roads/" + material(tile, deck, texture(deck ? tile.deckRoad() : tile.road())));
    }

    /**
     * A ground road normally runs past the border to cover a displaced bank. A built deck's landing covers
     * that gap at exactly the road's height. End the ground coats there so the concrete stays exposed or the
     * deck's own road draws its material transition and lane markings just once.
     */
    static void clipBridges(BoardScene scene, BoardScene.Tile source, List<Patch> patches,
          Function<BoardScene.Tile, BoardBridgeFooting> footings) {
        for (int d = 0; d < 6; d++) {
            if ((source.roadExits() & 1 << d) == 0) { continue; }
            var bridge = scene.neighbor(source, d);
            if (bridge == null || BoardSurface.connectingBridge(source, bridge, d) == null
                  || BoardBridge.family(bridge) == BoardBridge.Family.NATURAL || BoardBridge.guideway(bridge)) { continue; }

            float scale = BoardGeometry.hexScale();
            float x = BoardGeometry.centerX(source.coords()), y = BoardGeometry.centerY(source.coords());
            Area concrete = hex(0);
            concrete.transform(AffineTransform.getTranslateInstance((BoardGeometry.centerX(bridge.coords()) - x) / scale,
                  (BoardGeometry.centerY(bridge.coords()) - y) / scale));
            var footing = footings.apply(bridge);
            var landing = new Path2D.Float();
            for (var face : footing.shape().facets()) {
                if (face.part() != BoardBridge.Part.TOP) { continue; }
                landing.moveTo(face.a().x, face.a().y);
                landing.lineTo(face.b().x, face.b().y);
                landing.lineTo(face.c().x, face.c().y);
                landing.closePath();
            }
            landing.transform(new AffineTransform(1 / scale, 0, 0, 1 / scale, -x / scale, -y / scale));
            concrete.add(new Area(landing));
            // Let one filtered texel of the base coat run under the raised asphalt. Markings still meet edge to edge.
            Area base = concrete;
            int side = (d + 3) % 6;
            var deck = BoardBridge.deckRoad(bridge, side);
            if (paved(deck)) {
                base = new Area(concrete);
                base.subtract(new Area(new BasicStroke(2f / WEAR_DENSITY).createStrokedShape(concrete)));
            }
            for (var patch : patches) { patch.shape().subtract(patch.lift() == SURFACE_LIFT ? base : concrete); }
            if (BoardBridge.asphaltEndsAtBank(bridge, side, source.road())) {
                var curve = footing.bankCurves().get(side);
                float reach = footing.lengths().get(side);
                // On a curved ramp the paved bank runs between the terminal blocks (BoardBridgeFooting.ramp).
                if (curve != null && (footing.solidExits() & 1 << side) != 0) { reach -= BoardBridgeFooting.terminalLength(); }
                // Loose aggregate collects in the last 30 cm of asphalt before thinning to scattered stones.
                var join = BoardRoad.Join.landing(d, BoardRoad.Kind.GRAVEL, reach + BoardRelief.metres(.3f) / scale, curve);
                Area approach = join.approach(source.road().halfWidth);
                Area asphalt = new Area();
                for (var patch : patches) {
                    if (asphalt(patch)) { asphalt.add(patch.shape()); }
                    if (paint(patch)) { patch.shape().subtract(approach); }
                }
                float half = BoardRoad.trackHalf(deck);
                asphalt.intersect(join.approach(half));
                float outer = half - source.road().halfWidth;
                patches.add(new Patch(asphalt, texture(join.kind()), Color.WHITE, 1, CARRIED_LIFT,
                      new Fade(outer, outer - BoardRelief.metres(1.5f) / scale, 0, false, join)));
                if (deck == BoardRoad.Kind.DIRT) {
                    var dirt = BoardRoad.Join.landing(d, deck, reach, curve);
                    patches.add(tyrePrints(new Area(asphalt), dirt));
                }
            }
        }
    }

    /** The deck road's paint: its kind on its own sides ({@link BoardBridge.Deck#road}). */
    static List<Patch> deckPatches(BoardScene.Tile tile, BoardBridge.Deck deck, BoardRoad road) {
        return deckPatches(tile, deck, road, TerrainLod.FULL);
    }

    /** The deck road's paint at a level: its markings as that level builds them (#paint, #clearBox). */
    static List<Patch> deckPatches(BoardScene.Tile tile, BoardBridge.Deck deck, BoardRoad road, TerrainLod lod) {
        // A rock arch carries ordinary ground paint, including loose shoulders and worn ends. Only a built deck
        // clips them to its carriageway; the arch's own top facets already keep the paint off its sides.
        return patches(tile.coords(), tile.surface(), deck.kind(), deck.roadExits(), road, !deck.natural(),
              slabs(tile, true), HexAppearance.trafficControl(tile.appearance(), "bridgeRoad", deck.roadExits()),
              road.crossing(tile, true), lod);
    }

    /** Tile pixels a paved deck's asphalt stays solid past its footing on a bare bank, before fading over the apron. */
    static float landingSetback(BoardBridge.Deck deck) { return setback(paved(deck.kind())); }

    /** Tile pixels asphalt stays solid before a bare end, before fading over its apron; none for loose roads. */
    private static float setback(boolean paved) { return paved ? BoardRelief.metres(2.5f) / BoardGeometry.hexScale() : 0; }

    /**
     * Tile pixels a dirt track's ruts run on past the border where it meets a paved road: over the asphalt's broken end
     * and the gravel under it (#painted, #bare), as long as a bridge's landing apron.
     */
    static float runOn() { return BoardBridgeFooting.apronLength(); }

    /** Tile pixels a gravel road's spill reaches onto the paved road it meets (#patches). */
    static float spill() { return BoardRelief.metres(1.2f) / BoardGeometry.hexScale(); }

    /** Tile pixels past that border a loose road's wheels carry faint grit on along the paved road's wheel paths. */
    static float carry() { return BoardRelief.metres(14) / BoardGeometry.hexScale(); }

    /** A bare bank gets a grounded material apron after the solid deck and its tapered rails have ended. */
    static List<Patch> deckPatches(BoardScene.Tile tile, BoardBridge.Deck deck, BoardRoad road, BoardBridgeFooting footing) {
        return deckPatches(tile, deck, road, footing, TerrainLod.FULL);
    }

    /** A footing's deck paint at a level: its markings as that level builds them (#paint, #clearBox). */
    static List<Patch> deckPatches(BoardScene.Tile tile, BoardBridge.Deck deck, BoardRoad road,
          BoardBridgeFooting footing, TerrainLod lod) {
        var patches = deckPatches(tile, deck, road, lod);
        return footing.bareExits() == 0 ? patches : bare(patches, road, paved(deck.kind()), false);
    }

    /**
     * The road painting a hex's ground: one ending on a cliff's top (BoardRoadGrade#overDrop) runs on just past the rim,
     * so its paint wears out to gravel at the very edge, as if crumbling with the cliff's fall (#bare). A paved road ends
     * the same way on the border where it meets a dirt track (BoardRoad#meet), whose ruts run on over that end
     * (#runOn); against a gravel road it ends square, under the gravel's slight overlap (#overlap).
     */
    static BoardRoad painted(BoardScene scene, BoardScene.Tile tile, BoardRoad road) {
        return painted(scene, tile, road, false);
    }

    /** Destroyed edges apply to both terrain modes; Classic keeps its ordinary cliff edges unchanged. */
    static BoardRoad painted(BoardScene scene, BoardScene.Tile tile, BoardRoad road, boolean columns) {
        return painted(scene, tile, road, columns, tile.roadCuts());
    }

    /** Persistent streets shade the severed ends at draw time and keep the original paint up to the border. */
    static BoardRoad painted(BoardScene scene, BoardScene.Tile tile, BoardRoad road, boolean columns, int bakedCuts) {
        int ends = bakedCuts;
        List<Float> past = new ArrayList<>(List.of(0f, 0f, 0f, 0f, 0f, 0f));
        if (columns) { return ends == 0 ? road : road.extended(past, ends); }
        int drawn = BoardRoad.roadExits(scene, tile);
        for (int d = 0; d < 6; d++) {
            if ((tile.roadCuts() & 1 << d) == 0 && (drawn & 1 << d) != 0 && BoardRoadGrade.overDrop(tile, scene.neighbor(tile, d), d)) {
                ends |= 1 << d;
                past.set(d, BoardRelief.metres(CRUMBLE) / BoardGeometry.hexScale());
            }
        }
        if (paved(tile.road())) {
            for (var join : road.joins()) {
                if (road.meets(join) && join.kind() == BoardRoad.Kind.DIRT) { ends |= 1 << join.direction(); }
            }
        }
        return ends == 0 ? road : road.extended(past, ends);
    }

    /** How far, in metres, a road ending on a cliff's top runs on past its rim: its asphalt there is mostly gravel. */
    private static final float CRUMBLE = 3.5f;

    /**
     * The paint of a road, worn out towards the ends {@link #painted} gives it on cliff tops. A road built in concrete
     * (BoardRoadGrade#poured) stands on its cast base, whose top shows beside the paint.
     */
    static List<Patch> patches(BoardScene scene, BoardScene.Tile tile, BoardRoad painted, BoardRoad road) {
        return patches(scene, tile, painted, road, TerrainLod.FULL, tile.roadCuts());
    }

    /** A road's paint at a level: its markings as that level builds them (#paint, #clearBox). */
    static List<Patch> patches(BoardScene scene, BoardScene.Tile tile, BoardRoad painted, BoardRoad road,
          TerrainLod lod, int bakedCuts) {
        var patches = new ArrayList<>(patches(tile, painted, lod));
        var grade = BoardRoadGrade.of(scene, tile, true);
        if (grade != null && grade.poured()) {
            float scale = BoardGeometry.hexScale();
            Area base = grade.region().createTransformedArea(new AffineTransform(1 / scale, 0, 0, 1 / scale,
                  -BoardGeometry.centerX(tile.coords()) / scale, -BoardGeometry.centerY(tile.coords()) / scale));
            patches.add(new Patch(base, "concrete-ground", Color.WHITE, 1, CAST_LIFT, null));
        }
        boolean shore = painted == road && paved(tile.road()) && BoardRoad.shoreEnd(scene, tile) && !slabs(tile, false);
        var result = painted == road && !shore ? patches : bare(patches, painted, paved(tile.road()), shore);
        if (bakedCuts == 0) { return result; }
        result = result.stream().map(p -> p.fade() != null && p.fade().landing() && p.fade().join() == null
              ? new Patch(p.shape(), p.texture(), p.tint(), p.repeat(), p.lift(), p.fade().withCuts(bakedCuts)) : p).toList();
        Area scorch = painted.footprint(BoardRoad.SHOULDER * 2);
        scorch.intersect(painted.endZone(14));
        result = new ArrayList<>(result);
        result.add(new Patch(scorch, "ground-scorch", new Color(.22f, .19f, .17f, 1), 1,
              slabs(tile, false) ? SLAB_RISE + .01f : .08f,
              new Fade(0, 0, 14, false, null, 0, false, Deposit.NONE, bakedCuts)));
        return result;
    }

    /** A cast base's lift: over the loose verge, under the carriageway's own paint. */
    private static final float CAST_LIFT = .03f;

    /** A road carried on through the portal as far as its lining. */
    static BoardRoad through(BoardRoad road, BoardTunnel tunnel) {
        List<Float> lengths = new ArrayList<>(List.of(0f, 0f, 0f, 0f, 0f, 0f));
        lengths.set(tunnel.direction(), tunnel.bore().depth() - BoardTunnel.SETBACK);
        // Opposing coats meet here. A terminal would paint a stop line across the middle of the tunnel.
        return road.extended(lengths, tunnel.bore().open() ? 0 : 1 << tunnel.direction());
    }

    /**
     * The paint a road {@link #through} a portal carries on past its hex's edge: its verges and markings, on the
     * tunnel's floor, which carries the road's own surface.
     */
    static List<Patch> tunnelPatches(BoardScene.Tile tile, BoardRoad road, BoardTunnel tunnel,
          BoardBridge.Deck deck, TerrainLod lod) {
        float scale = BoardGeometry.hexScale(), cx = BoardGeometry.centerX(tile.coords()), cy = BoardGeometry.centerY(tile.coords());
        Path2D.Float outline = new Path2D.Float();
        for (Vector3 corner : tunnelFloor(tunnel)) {
            float x = (corner.x - cx) / scale, y = (corner.y - cy) / scale;
            if (outline.getCurrentPoint() == null) { outline.moveTo(x, y); } else { outline.lineTo(x, y); }
        }
        outline.closePath();
        Area floor = new Area(outline);
        String surface = slabs(tile, tunnel.bridge()) ? SLABS : texture(tunnel.kind());
        List<Patch> result = new ArrayList<>();
        for (var patch : deck == null ? patches(tile, road, lod) : deckPatches(tile, deck, road, lod)) {
            if (patch.texture().equals(surface)) { continue; }
            Area shape = new Area(patch.shape());
            shape.intersect(floor);
            if (!shape.isEmpty()) {
                result.add(new Patch(shape, patch.texture(), patch.tint(), patch.repeat(), patch.lift(), patch.fade()));
            }
        }
        return result;
    }

    /** The floor a tunnel's paint lies on, following the lining's grade and width from the hex edge inward. */
    static List<BoardTacticalGeometry.Triangle> tunnelFloor(BoardTunnel tunnel, Patch patch) {
        var corners = tunnelFloor(tunnel);
        float lift = patch.lift() * BoardGeometry.hexScale();
        for (var corner : corners) { corner.z += lift; }
        return List.of(new BoardTacticalGeometry.Triangle(corners.get(0), corners.get(1), corners.get(2), -1),
              new BoardTacticalGeometry.Triangle(corners.get(0), corners.get(2), corners.get(3), -1));
    }

    private static List<Vector3> tunnelFloor(BoardTunnel tunnel) {
        float scale = BoardGeometry.hexScale(), half = BoardTunnel.HALF_WIDTH * tunnel.widthScale() * scale;
        Vector3 along = tunnel.along(), across = new Vector3(along.y, -along.x, 0);
        List<Vector3> corners = new ArrayList<>();
        var bore = tunnel.bore();
        for (int i = 0; i < 4; i++) {
            boolean end = i >= 2;
            float side = i == 0 || i == 3 ? -half : half;
            corners.add(new Vector3(tunnel.origin()).mulAdd(across, side * (end ? bore.endWidth() : 1))
                  .mulAdd(along, (end ? bore.depth() : BoardTunnel.SETBACK) * scale)
                  .add(0, 0, end ? bore.rise() * scale : 0));
        }
        return corners;
    }

    /** A tunnel's paint mask, darkening into it as its floor does (BoardTunnel.Bore#light). */
    static MaskData tunnelMask(BoardScene.Tile tile, BoardRoad road, Patch patch, BoardTunnel tunnel) {
        float scale = BoardGeometry.hexScale(), cx = BoardGeometry.centerX(tile.coords()), cy = BoardGeometry.centerY(tile.coords());
        return mask(patch, () -> {
            var sampler = road.new MaskSampler();
            return (x, y, scratch) -> {
                Color tint = color(road, patch, x, y, scratch, sampler);
                // The shader reads a mask's tint as sRGB.
                float access = tunnel.bore().light(tunnel.depth(cx + x * scale, cy + y * scale));
                float light = (float) Math.pow(access, 1 / 2.2);
                // Even black paint reflects the sky. Fade the whole coat into the dark floor before the back wall.
                float opacity = tunnel.bore().open() ? tint.a : tint.a * BoardRelief.smooth((access - .05f) / .35f);
                return tint.set(tint.r * light, tint.g * light, tint.b * light, opacity);
            };
        }, 4);
    }

    /** Paint ending on bare ground: a grounded material apron, the road's own paint fading out over it. */
    private static List<Patch> bare(List<Patch> patches, BoardRoad road, boolean paved, boolean shore) {
        float apron = BoardBridgeFooting.apronLength();
        float setback = setback(paved);
        Area landing = road.endZone(apron);
        boolean dirtApproach = paved && road.joins().stream().anyMatch(j -> road.meets(j) && j.kind() == BoardRoad.Kind.DIRT);
        var result = new ArrayList<Patch>();
        if (paved) {
            float shoulder = BoardRoad.SHOULDER * 3;
            Area earth = road.footprint(shoulder + 1);
            earth.intersect(landing);
            result.add(new Patch(earth, "roads/dirt", Color.WHITE, 1, .02f, Fade.landing(shoulder + 1, -1, apron, false, null, 0)));
            Area gravel = road.footprint(shoulder);
            gravel.intersect(landing);
            result.add(new Patch(gravel, "roads/gravel", Color.WHITE, 1, .025f, Fade.landing(shoulder, -1, apron, false, null, 0)));
        }
        for (var patch : patches) {
            Area head = new Area(patch.shape());
            if (paint(patch) || patch.texture().equals("concrete-ground")) {
                head.subtract(shore ? landing : road.endZone(apron
                      + BoardBridgeFooting.terminalLength() + BoardRelief.metres(.3f) / BoardGeometry.hexScale()));
                result.add(new Patch(head, patch.texture(), patch.tint(), patch.repeat(), patch.lift(), patch.fade()));
                continue;
            }
            Area tail = new Area(patch.shape());
            tail.intersect(landing);
            var fade = patch.fade();
            // Keep tyre wear continuous across the start of the apron. Two separately antialiased
            // masks meeting there would leave a straight hairline of grass across the asphalt.
            if (dirtApproach && asphalt(patch) && fade != null && fade.wheels()) {
                fade = Fade.landing(0, -FEATHER, apron - setback, true, null, setback);
                tail.reset();
            } else if (shore && asphalt(patch) && fade != null && fade.wheels()) {
                float overlap = (apron - setback) / 2;
                fade = Fade.landing(0, -FEATHER, overlap, true, null, apron - overlap);
            } else { head.subtract(tail); }
            result.add(new Patch(head, patch.texture(), patch.tint(), patch.repeat(), patch.lift(), fade));
            if (tail.isEmpty()) { continue; }
            // The apron lies on the bank's ground: a dirt track opens there as on any ground.
            result.add(new Patch(tail, patch.texture(), prints(patch) ? Color.WHITE : patch.tint(), patch.repeat(), patch.lift(),
                  Fade.landing(0, paved ? -FEATHER : -LOOSE_FEATHER, apron - setback,
                        track(patch) || prints(patch), fade == null ? null : fade.join(), setback)));
        }
        return result;
    }

    /**
     * {@code deck}: clipped to a built deck's carriageway; {@code slabs}: a paved road laid in colony slabs (#material),
     * whose own maps carry its kerbs, joints and lamps, without verge or paint; {@code lod}: which markings a paved
     * road is given (#paint, #clearBox).
     */
    private static List<Patch> patches(Coords coords, BoardScene.Surface family, BoardRoad.Kind kind, int exits,
          BoardRoad road, boolean deck, boolean slabs, HexAppearance.TrafficControl control,
          BoardRoad.Crossing crossing, TerrainLod lod) {
        boolean sand = family == BoardScene.Surface.SAND;
        boolean snow = family == BoardScene.Surface.SNOW;
        boolean paved = paved(kind);
        // The route's compacted soil continues across biome borders; only its loose verge takes the local cover.
        String texture = slabs ? SLABS : texture(kind);
        Color tint = Color.WHITE;
        float repeat = 1;
        float endFade = deck || paved || Integer.bitCount(exits) > 1 ? 0 : kind == BoardRoad.Kind.DIRT ? 17 : 7;
        List<Patch> patches = new ArrayList<>();
        float feather = deck ? 0 : paved ? FEATHER : LOOSE_FEATHER;
        float outer = deck || paved ? 0 : BoardRoad.SHOULDER;
        // A ground track uses one coat. Its mask carries the wheel profile (#color).
        boolean track = !paved;
        // A slab road is one coat out to its edge, feathered there by its coverage: its maps carry the kerbs.
        Area core = road.footprint(track ? outer : slabs ? 0 : -feather);
        // A slab coat stays in its hex, a pixel over its borders: past them it would lay its own slabs over a bending
        // neighbour's.
        if (slabs) { core.intersect(hex(1)); }
        // A neighbouring loose road's own coat draws the track over its hex.
        if (track) { core.subtract(road.trackedHexes()); }
        // A gravel road's whole width, which its stone keeps where it spreads on over a dirt track (below).
        Area loose = new Area(core);
        // On a bridge the concrete shows through beyond the ruts' loose soil.
        boolean dirt = kind == BoardRoad.Kind.DIRT;
        if (dirt) { core.intersect(road.rutReach()); }
        Area tail = new Area(core);
        tail.intersect(road.endZone(track ? 0 : endFade));
        core.subtract(tail);
        // Paving runs up to the asphalt itself: loose stone gathers only where a road has soft ground beside it.
        if (paved && !deck && !slabs && family != BoardScene.Surface.CONCRETE) {
            Area verge = road.footprint(BoardRoad.SHOULDER);
            verge.subtract(road.footprint(-FEATHER));
            // Snow and sand verges fade into the same ground beside the road, so they keep its scale.
            patches.add(new Patch(verge, snow ? "snow-ground" : sand ? "sand-verge" : "roads/gravel", Color.WHITE,
                  1, .025f, new Fade(BoardRoad.SHOULDER, -.2f, endFade)));
        }
        // A paved core carries its traffic: the mask gives the shader the heading and lane its wear follows.
        // A slab road stands on the ground with sides of its own (#sides), its edge sharp; on a deck it lies flat.
        patches.add(deck && dirt ? tyrePrints(core, null) : new Patch(core, texture, tint, repeat,
              slabs && !deck ? SLAB_RISE : SURFACE_LIFT, Fade.track(endFade)));
        if (!tail.isEmpty()) {
            patches.add(new Patch(tail, texture, tint, repeat, SURFACE_LIFT, new Fade(0, 0, endFade)));
        }
        Area edge = new Area();
        if (!track && !slabs) {
            edge = road.footprint(outer);
            edge.subtract(road.footprint(-feather));
            patches.add(new Patch(edge, texture, tint, repeat, .045f, new Fade(outer, -feather, endFade)));
        }
        for (var join : road.joins()) {
            String next = slabs && paved(join.kind()) ? SLABS : texture(join.kind());
            if (texture.equals(next)) { continue; }
            // Where a loose road meets a paved one, the paved road ends square under the loose one's run-on (below).
            if (paved != paved(join.kind()) && road.meets(join)) { continue; }
            if (road.tracked(join)) {
                // Two loose roads on one ground each draw their own track up to their border; the gravel spreads on
                // over the dirt beyond it, thinning out, as graded stone is carried on.
                if (kind == BoardRoad.Kind.DIRT) {
                    Area spread = new Area(loose);
                    spread.intersect(join.area());
                    patches.add(new Patch(spread, next, tint, repeat, .075f, Fade.spread(join)));
                    patches.add(tyrePrints(join.approach(BoardRoad.trackHalf(kind)), join));
                }
                continue;
            }
            boolean looseJoin = track && !paved(join.kind());
            float joinOuter = !deck && looseJoin ? BoardRoad.SHOULDER : 0;
            float joinFeather = deck ? 0 : looseJoin ? LOOSE_FEATHER : FEATHER;
            // Let the gravel shader scatter stones past its graded strip, short of the concrete parapets.
            float half = looseJoin ? BoardRoad.trackHalf(BoardRoad.Kind.GRAVEL) + BoardRoad.SHOULDER : BoardRoad.trackHalf(kind);
            Area change = road.footprint(deck && track ? half - kind.halfWidth : joinOuter);
            change.intersect(join.area());
            if (deck && looseJoin) {
                // The gravel thins towards the dirt road, under the prints, whichever way the join faces.
                if (!dirt) {
                    core.subtract(join.area());
                    patches.add(tyrePrints(new Area(change), join));
                }
                patches.add(new Patch(change, texture(BoardRoad.Kind.GRAVEL), tint, repeat, .075f, Fade.spread(join)));
                continue;
            }
            if (deck && dirt) {
                patches.add(new Patch(change, next, tint, repeat, .075f, new Fade(0, 0, 0, false, join)));
                continue;
            }
            core.subtract(change);
            tail.subtract(change);
            edge.subtract(change);
            // Both tiles use the same layer order and world UVs. Transferred soil sits above graded gravel.
            // Replacing the base in this small region avoids two opposing blends with a seam at the hex edge.
            String base = texture.compareTo(next) < 0 ? texture : next;
            String cover = base.equals(texture) ? next : texture;
            Area baseCore = new Area(change);
            baseCore.intersect(road.footprint(-joinFeather));
            Area baseEdge = new Area(change);
            baseEdge.subtract(baseCore);
            if (!base.equals(texture(BoardRoad.Kind.DIRT))) {
                patches.add(new Patch(baseCore, base, tint, repeat, SURFACE_LIFT, null));
                patches.add(new Patch(baseEdge, base, tint, repeat, .045f, new Fade(joinOuter, -joinFeather, 0)));
            } else {
                patches.add(tyrePrints(change, join));
            }
            patches.add(new Patch(baseCore, cover, tint, repeat, .075f, new Fade(0, 0, 0, false, join)));
            patches.add(new Patch(baseEdge, cover, tint, repeat, .075f, new Fade(joinOuter, -joinFeather, 0, false, join)));
        }
        if (kind == BoardRoad.Kind.PAVED && !slabs && clearBox(lod)) {
            var approaches = road.stopApproaches(exits, crossing);
            if (control != HexAppearance.TrafficControl.STOPS) {
                Area box = keepClear(road, exits, approaches);
                box.subtract(crossing.clearance());
                if (!box.isEmpty()) {
                    patches.add(new Patch(box, MARKINGS, CLEAR_BOX, 1.5f, PAINT_LIFT, null));
                }
            }
        }
        if (kind == BoardRoad.Kind.PAVED && !slabs && paint(lod)) {
            var approaches = road.stopApproaches(exits, crossing);
            var divider = markings(road, coords, exits);
            divider.shape().add(road.approachLines(exits, crossing.approaches()));
            divider.shape().subtract(crossing.clearance());
            patches.add(divider);
            Area stops = road.stopLines(approaches);
            stops.add(road.flowMarkings());
            stops.add(road.arrows(exits));
            stops.add(road.approachArrows(exits));
            stops.subtract(crossing.clearance());
            if (!stops.isEmpty()) {
                patches.add(new Patch(stops, MARKINGS, new Color(.96f, .96f, .92f, 1), 1.5f, PAINT_LIFT, null));
            }
            Area median = road.medianLines();
            median.subtract(crossing.clearance());
            if (!median.isEmpty()) {
                patches.add(new Patch(median, MARKINGS, new Color(.96f, .96f, .92f, 1), 1.5f, PAINT_LIFT, null));
            }
        }
        // Past a crossing into the next hex's road of its kind, that hex's coats paint the road on (BoardRoad#onward).
        if (paved && !deck && !slabs) {
            Area onward = road.onward();
            for (var patch : onward.isEmpty() ? List.<Patch>of() : patches) { patch.shape().subtract(onward); }
        }
        // Past a dirt track's run-on the paved road is its own, but for the faint grit its wheels carry on (#coverage).
        Area meeting = road.pavedCarriageway(0);
        if (!meeting.isEmpty()) {
            // Along the paved arm only, not on over a junction it leads into.
            Area carried = road.pastMeetings(carry(), BoardRoad.Kind.PAVED.halfWidth + BoardRoad.SHOULDER);
            carried.intersect(meeting);
            // A gravel road's short, broken spill of grit and dust, most where wheels carry it (#coverage, #color).
            Area spill = road.footprint(outer);
            spill.intersect(meeting);
            spill.subtract(road.pavedCarriageway(-spill()));
            for (var patch : patches) { patch.shape().subtract(meeting); }
            if (dirt) {
                // Soil on the asphalt is a transfer, even where the two roads meet at an angle.
                for (var join : road.joins()) {
                    if (!road.meets(join)) { continue; }
                    Area prints = join.beyond(runOn(), BoardRoad.trackHalf(kind) + .6f * runOn());
                    prints.intersect(meeting);
                    patches.add(tyrePrints(prints, join));
                    // The asphalt is set back from the border. Keep the actual ruts until they reach its gravel lip.
                    Area lip = join.beyond(setback(true), BoardRoad.trackHalf(kind) + .6f * setback(true));
                    lip.intersect(meeting);
                    core.add(lip);
                }
            }
            if (track && !dirt) { patches.add(new Patch(spill, texture, tint, repeat, CARRIED_LIFT, Fade.spilled())); }
            patches.add(new Patch(carried, texture, tint, repeat, CARRIED_LIFT, Fade.carrying()));
        }
        Area concrete = road.concreteClearance();
        if (!concrete.isEmpty()) {
            for (var patch : patches) {
                if (paint(patch)) { patch.shape().subtract(concrete); }
            }
        }
        // Rails bound a deck: loose margins and wear must never float outside its carriageway.
        if (deck) {
            Area carriageway = road.footprint(0);
            for (var patch : patches) { patch.shape().intersect(carriageway); }
        }
        return patches;
    }

    /** The chosen box-junction convention: a hollow yellow lattice inside the four controlled stop planes. */
    static Area keepClear(BoardRoad road, int exits) {
        return keepClear(road, exits, road.stopApproaches(exits));
    }

    private static Area keepClear(BoardRoad road, int exits, List<BoardRoad.StopApproach> approaches) {
        if (Integer.bitCount(exits & 63) != 4) { return new Area(); }
        if (approaches.size() != 4) { return new Area(); }
        Area box = road.footprint(-1);
        for (var approach : approaches) {
            float x = approach.x() - approach.nx() * 3, y = approach.y() - approach.ny() * 3;
            Path2D.Float beyond = new Path2D.Float();
            beyond.moveTo(x - 128 * approach.ny(), y + 128 * approach.nx());
            beyond.lineTo(x + 128 * approach.ny(), y - 128 * approach.nx());
            beyond.lineTo(x + 128 * (approach.ny() + approach.nx()), y + 128 * (approach.ny() - approach.nx()));
            beyond.lineTo(x + 128 * (-approach.ny() + approach.nx()), y + 128 * (approach.nx() + approach.ny()));
            beyond.closePath();
            box.subtract(new Area(beyond));
        }
        if (box.isEmpty()) { return box; }
        Area paint = new Area(new BasicStroke(.8f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND).createStrokedShape(box));
        var first = approaches.getFirst();
        double angle = Math.atan2(first.ny(), first.nx()) + Math.PI / 4;
        var bounds = AffineTransform.getRotateInstance(-angle).createTransformedShape(box).getBounds2D();
        float margin = .65f / 2 + .001f;
        Path2D.Float grid = new Path2D.Float();
        // Keep the same lattice phase and endpoints, but omit strokes that cannot reach the box.
        for (int offset = -128; offset <= 128; offset += 8) {
            if (offset >= bounds.getMinX() - margin && offset <= bounds.getMaxX() + margin) {
                grid.moveTo(offset, -128); grid.lineTo(offset, 128);
            }
            if (offset >= bounds.getMinY() - margin && offset <= bounds.getMaxY() + margin) {
                grid.moveTo(-128, offset); grid.lineTo(128, offset);
            }
        }
        grid.transform(AffineTransform.getRotateInstance(angle));
        paint.add(new Area(new BasicStroke(.65f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER).createStrokedShape(grid)));
        paint.intersect(box);
        Area reserve = road.medianBand();
        // Leave a small paint-free margin so antialiasing cannot bleed yellow onto the ballast edge.
        reserve.add(new Area(new BasicStroke(.5f).createStrokedShape(reserve)));
        paint.subtract(reserve);
        return paint;
    }

    static Patch markings(BoardRoad road, Coords coords, int exits) {
        return new Patch(road.markings(coords, exits), MARKINGS, new Color(.96f, .96f, .92f, 1), 1.5f, PAINT_LIFT,
              null);
    }

    /** Flat carriers clip deck materials at the hex edges without draping them onto the riverbed. */
    static List<BoardTacticalGeometry.Triangle> deck(BoardScene.Tile tile, BoardScene.Feature bridge, Patch patch) {
        return deck(tile, bridge, patch, null);
    }

    static List<BoardTacticalGeometry.Triangle> deck(BoardScene.Tile tile, BoardScene.Feature bridge, Patch patch,
          BoardBridge.Shape footing) {
        List<BoardTacticalGeometry.Triangle> result = new ArrayList<>();
        float elevation = BoardBridge.deckLevel(tile, bridge);
        // Keep the base coat above the authored deck while preserving the ordinary road layer order.
        float lift = (patch.lift() + DECK_COAT) * BoardGeometry.hexScale();
        Vector3 center = BoardGeometry.center(tile.coords(), elevation).add(0, 0, lift);
        for (int i = 0; i < 6; i++) {
            result.add(new BoardTacticalGeometry.Triangle(center,
                  BoardGeometry.corner(tile.coords(), elevation, i).add(0, 0, lift),
                  BoardGeometry.corner(tile.coords(), elevation, i + 1).add(0, 0, lift), -1));
        }
        if (footing != null) {
            result.addAll(deck(patch, footing, SURFACE_LIFT));
        }
        return result;
    }

    /**
     * Every coat on the same triangles as the structural surface, the TOP facets of {@code shape}, whose top already
     * stands {@code lift} (model px) above the deck's plane: a built deck's slab and sloped decks at the road lift, a rock
     * arch's top at none.
     */
    static List<BoardTacticalGeometry.Triangle> deck(Patch patch, BoardBridge.Shape shape, float lift) {
        List<BoardTacticalGeometry.Triangle> result = new ArrayList<>();
        float offset = (patch.lift() + DECK_COAT - lift) * BoardGeometry.hexScale();
        for (var face : shape.facets()) {
            if (face.part() != BoardBridge.Part.TOP) { continue; }
            result.add(new BoardTacticalGeometry.Triangle(new Vector3(face.a()).add(0, 0, offset),
                  new Vector3(face.b()).add(0, 0, offset), new Vector3(face.c()).add(0, 0, offset), -1));
        }
        return result;
    }

    static List<BoardTacticalGeometry.Triangle> deck(BoardScene.Tile tile, BoardScene.Feature bridge, Patch patch,
          BoardBridgeFooting footing, Map<Coords, BoardSurface> surfaces, BoardBridge.Shape slope) {
        var result = slope == null ? deck(tile, bridge, patch, footing.shape()) : deck(patch, slope, SURFACE_LIFT);
        for (int d = 0; d < 6; d++) {
            if ((footing.bareExits() & (1 << d)) == 0) { continue; }
            // Only the existing dry bank carries the apron. Never drape it onto the surface under the span.
            result.addAll(drape(tile, surfaces.get(tile.coords().translated(d)), patch));
        }
        return result;
    }

    /**
     * Whole terrain triangles carry the splat. Road borders, paint and tyre wear do not split them. A neighbour's patch gets
     * none unless one reaches its shape: a whole-hex fan can span the patch's bounds without touching it, and paint nothing.
     */
    static List<BoardTacticalGeometry.Triangle> drape(BoardScene.Tile tile, BoardSurface surface, Patch patch) {
        List<BoardTacticalGeometry.Triangle> result = new ArrayList<>();
        float scale = BoardGeometry.hexScale();
        float cx = BoardGeometry.centerX(tile.coords()), cy = BoardGeometry.centerY(tile.coords());
        var bounds = patch.shape().getBounds2D();
        // A neighbour's ground road at another level paints only the road surface it reserves here; a bridge's deck
        // carries its apron onto the bank on purpose.
        boolean wet = surface.tile.liquid().present();
        // Water standing higher than a dry road beside it, over ground at the road's level, keeps its rim from that road.
        boolean apart = (tile.floor() != surface.tile.floor()
              || wet != tile.liquid().present() && tile.elevation() != surface.tile.elevation())
              && BoardBridge.feature(tile) == null;
        // Under water the ground a road lies on is the bed.
        boolean bed = wet;
        boolean reached = tile.coords().equals(surface.tile.coords());
        float[] outline = null;
        for (var face : surface.coatingFaces()) {
            boolean ground = bed || face.finish() != BoardSurface.Finish.BED && face.finish() != BoardSurface.Finish.SHORE;
            if (!ground || apart && !surface.carries(face, tile)) { continue; }
            float area = (face.b().x - face.a().x) * (face.c().y - face.a().y)
                  - (face.b().y - face.a().y) * (face.c().x - face.a().x);
            // Nearly vertical slivers can remain where terrain strips meet. They have no paintable footprint.
            if (area <= .0001f * scale * scale) { continue; }
            float minX = (Math.min(face.a().x, Math.min(face.b().x, face.c().x)) - cx) / scale;
            float maxX = (Math.max(face.a().x, Math.max(face.b().x, face.c().x)) - cx) / scale;
            float minY = (Math.min(face.a().y, Math.min(face.b().y, face.c().y)) - cy) / scale;
            float maxY = (Math.max(face.a().y, Math.max(face.b().y, face.c().y)) - cy) / scale;
            if (!bounds.intersects(minX, minY, maxX - minX, maxY - minY)) { continue; }
            result.add(lifted(face, patch.lift() * scale));
            if (!reached) {
                if (outline == null) { outline = outline(patch.shape()); }
                reached = reaches(outline, (face.a().x - cx) / scale, (face.a().y - cy) / scale, (face.b().x - cx) / scale,
                      (face.b().y - cy) / scale, (face.c().x - cx) / scale, (face.c().y - cy) / scale, minX, minY, maxX, maxY);
            }
        }
        return reached ? result : List.of();
    }

    /** A shape's outline as line segments, x1, y1, x2, y2 each, flattened as finely as {@link #sides} walks it. */
    private static float[] outline(Area shape) {
        var result = new FloatArray();
        float[] point = new float[6];
        float startX = 0, startY = 0, lastX = 0, lastY = 0;
        for (var path = shape.getPathIterator(null, .25); !path.isDone(); path.next()) {
            int type = path.currentSegment(point);
            if (type == java.awt.geom.PathIterator.SEG_MOVETO) {
                startX = lastX = point[0];
                startY = lastY = point[1];
                continue;
            }
            float x = type == java.awt.geom.PathIterator.SEG_CLOSE ? startX : point[0];
            float y = type == java.awt.geom.PathIterator.SEG_CLOSE ? startY : point[1];
            result.add(lastX, lastY, x, y);
            lastX = x;
            lastY = y;
        }
        return result.toArray();
    }

    /**
     * Whether a counter-clockwise triangle with these bounds touches the region inside {@code outline}: an outline segment
     * meets it, or none does and its corner a lies inside the region. One pass with no allocation: drape asks per ground face.
     */
    private static boolean reaches(float[] outline, float ax, float ay, float bx, float by, float cx, float cy,
          float minX, float minY, float maxX, float maxY) {
        boolean inside = false;
        for (int i = 0; i < outline.length; i += 4) {
            float x1 = outline[i], y1 = outline[i + 1], x2 = outline[i + 2], y2 = outline[i + 3];
            if (y1 > ay != y2 > ay && ax < x1 + (ay - y1) / (y2 - y1) * (x2 - x1)) { inside = !inside; }
            if (x1 < minX && x2 < minX || x1 > maxX && x2 > maxX || y1 < minY && y2 < minY || y1 > maxY && y2 > maxY) { continue; }
            if ((bx - ax) * (y1 - ay) >= (by - ay) * (x1 - ax) && (cx - bx) * (y1 - by) >= (cy - by) * (x1 - bx)
                  && (ax - cx) * (y1 - cy) >= (ay - cy) * (x1 - cx)
                  || Line2D.linesIntersect(x1, y1, x2, y2, ax, ay, bx, by) || Line2D.linesIntersect(x1, y1, x2, y2, bx, by, cx, cy)
                  || Line2D.linesIntersect(x1, y1, x2, y2, cx, cy, ax, ay)) { return true; }
        }
        return inside;
    }

    private static BoardTacticalGeometry.Triangle lifted(BoardSurface.Face face, float lift) {
        return new BoardTacticalGeometry.Triangle(new Vector3(face.a()).add(0, 0, lift),
              new Vector3(face.b()).add(0, 0, lift), new Vector3(face.c()).add(0, 0, lift), -1);
    }

    /** How many points across and down {@link #maskKey} samples a mask at: a constant cost per mask, whatever its size. */
    private static final int MASK_SAMPLES = 10;

    /**
     * What tells a patch's mask from every other before it is rendered: its outline, and exactly what {@link #color} gives
     * over a sparse grid of it. Nothing has to keep track of what a mask reads: roads alike anywhere on the board sample
     * alike and share one mask (Masks#mask), rendered once, and anything that shows at a point of the grid, the world's
     * noise in a worn end included, gives a mask of its own.
     */
    static Object maskKey(BoardRoad road, Patch patch, int density) {
        var bounds = patch.shape().getBounds2D();
        float[] samples = new float[4 * MASK_SAMPLES * MASK_SAMPLES];
        var sampler = road.new MaskSampler();
        Color tint = new Color();
        int i = 0;
        for (int row = 0; row < MASK_SAMPLES; row++) {
            float y = (float) (bounds.getMinY() + bounds.getHeight() * (row + .5f) / MASK_SAMPLES);
            for (int column = 0; column < MASK_SAMPLES; column++) {
                color(road, patch, (float) (bounds.getMinX() + bounds.getWidth() * (column + .5f) / MASK_SAMPLES), y, tint, sampler);
                samples[i++] = tint.r;
                samples[i++] = tint.g;
                samples[i++] = tint.b;
                samples[i++] = tint.a;
            }
        }
        return new MaskKey(segments(patch), samples, density);
    }

    /** A mask's inputs by value, hashed once: terrain workers look it up under the masks' lock. */
    private record MaskKey(Object[] inputs, int hash) {
        MaskKey(Object... inputs) { this(inputs, Arrays.deepHashCode(inputs)); }

        @Override
        public boolean equals(Object other) {
            return other instanceof MaskKey key && hash == key.hash && Arrays.deepEquals(inputs, key.inputs);
        }

        @Override
        public int hashCode() { return hash; }
    }

    /** A patch's outline as it is rasterised: each segment's type and six coordinates. */
    private static double[] segments(Patch patch) {
        double[] result = new double[7 * 32], segment = new double[6];
        int size = 0;
        for (var path = patch.shape().getPathIterator(null); !path.isDone(); path.next()) {
            if (size == result.length) { result = Arrays.copyOf(result, 2 * size); }
            Arrays.fill(segment, 0);
            result[size++] = path.currentSegment(segment);
            System.arraycopy(segment, 0, result, size, 6);
            size += 6;
        }
        return Arrays.copyOf(result, size);
    }

    /** Shape/coverage data only: repeating albedo, normals and roughness keep their original full resolution. */
    static MaskData mask(BoardRoad road, Patch patch) {
        return mask(road, patch, 4);
    }

    static MaskData mask(BoardRoad road, Patch patch, int density) {
        return mask(patch, () -> {
            var sampler = road.new MaskSampler();
            return (x, y, scratch) -> color(road, patch, x, y, scratch, sampler);
        }, density);
    }

    /**
     * Texels a tile unit of a coat's mask: 4 (8.9 cm), but the broad paved wear field, a smooth field, takes
     * {@link #WEAR_DENSITY}, and 1 at the coarse and distant levels. Paint (where a level builds it, #paint, #clearBox)
     * and the coats' edges keep 4.
     */
    static int maskDensity(Patch patch, TerrainLod lod) {
        if (!(asphalt(patch) && patch.fade() != null && patch.fade().wheels())) { return 4; }
        return lod == TerrainLod.COARSE || lod.distant() ? 1 : WEAR_DENSITY;
    }

    /** The paved wear field's mask density at full and medium detail: 2, as the user saw no difference from 4 (memory step 2). */
    private static final int WEAR_DENSITY = 2;

    /**
     * The mask texels this carrier can display. A neighbour's shared mask can change outside these triangles without
     * changing this hex. Keep a texel around the edges for linear filtering; discard wholly invisible patches.
     */
    static MaskData visibleMask(Coords at, MaskData mask, List<BoardTacticalGeometry.Triangle> triangles) {
        var pixels = mask.pixels();
        float density = pixels.width() / mask.width();
        var path = new Path2D.Float();
        for (var triangle : triangles) {
            var points = List.of(triangle.a(), triangle.b(), triangle.c());
            for (int i = 0; i < points.size(); i++) {
                var p = points.get(i);
                float x = maskU(at, mask, p) * pixels.width(), y = maskV(at, mask, p) * pixels.height();
                if (i == 0) { path.moveTo(x, y); } else { path.lineTo(x, y); }
            }
            path.closePath();
        }
        var image = new BufferedImage(pixels.width(), pixels.height(), BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fill(path);
            graphics.setStroke(new BasicStroke(2));
            graphics.draw(path);
        } finally { graphics.dispose(); }
        int[] visible = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        // Decode a compacted mask once, not by a search per texel.
        var decoded = java.nio.IntBuffer.allocate(visible.length);
        pixels.writeRgba(decoded, 0, visible.length);
        int minX = pixels.width(), minY = pixels.height(), maxX = -1, maxY = -1;
        for (int y = 0; y < pixels.height(); y++) {
            for (int x = 0; x < pixels.width(); x++) {
                int i = y * pixels.width() + x, rgba = decoded.get(i);
                if (visible[i] == 0 || (rgba & 255) == 0) { visible[i] = 0; continue; }
                visible[i] = Integer.rotateRight(rgba, 8);
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
        }
        if (maxX < minX) { return null; }
        return new MaskData(new BoardScene.Pixels(image.getSubimage(minX, minY, maxX - minX + 1, maxY - minY + 1)).compact(),
              Math.round(mask.x() * density + minX) / density, Math.round(mask.y() * density + minY) / density,
              (maxX - minX + 1) / density, (maxY - minY + 1) / density);
    }

    @FunctionalInterface
    interface MaskColor {
        Color at(float x, float y, Color scratch);
    }

    /** Ground treatments share the same soft mask carrier and original surface material maps as road coats. */
    static MaskData mask(Patch patch, MaskColor color) {
        return mask(patch, () -> color, 4);
    }

    private static MaskData mask(Patch patch, Supplier<MaskColor> worker, int density) {
        // The supporting terrain already clips the paint. Its fitted edge can extend beyond the original hex box.
        var bounds = patch.shape().getBounds2D();
        int x = (int) Math.floor(bounds.getMinX()) - 1;
        int y = (int) Math.floor(bounds.getMinY()) - 1;
        int w = Math.max(1, (int) Math.ceil(bounds.getMaxX()) - x + 1);
        int h = Math.max(1, (int) Math.ceil(bounds.getMaxY()) - y + 1);
        var image = new BufferedImage(w * density, h * density, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.scale(density, density);
        graphics.translate(-x, -y);
        graphics.setColor(java.awt.Color.WHITE);
        graphics.fill(patch.shape());
        graphics.dispose();
        // This newly allocated ARGB image owns a contiguous raster. Paint it in place; Pixels takes the final copy.
        int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        // A loose track's masks are data, which linear filtering blends with the texels around the covered ones: those
        // carry it too. The atlas has no mipmaps, so no texel farther out is ever read.
        int[] covered = track(patch) || spill(patch) || carried(patch) ? pixels.clone() : null;
        int width = image.getWidth(), height = image.getHeight();
        // Large shared masks can otherwise leave one worker rasterizing while its neighbours wait for the result.
        // Split independent rows within the existing terrain pool, carrying its settings and a private colour scratch.
        TerrainSettings settings = TerrainSettings.current();
        IntStream rows = IntStream.range(0, (height + 31) / 32);
        if (Thread.currentThread() instanceof TerrainSettings.Worker && (long) width * height >= 65536) {
            rows = rows.parallel();
        }
        rows.forEach(group -> {
            try (TerrainSettings.Scope ignored = TerrainSettings.use(settings)) {
                Color scratch = new Color();
                MaskColor color = worker.get();
                for (int py = group * 32; py < Math.min(height, (group + 1) * 32); py++) {
                    for (int px = 0; px < width; px++) {
                        int i = py * width + px;
                        float alpha = (pixels[i] >>> 24) / 255f;
                        boolean read = alpha > 0;
                        for (int ny = Math.max(0, py - 1); covered != null && !read && ny <= Math.min(height - 1, py + 1); ny++) {
                            for (int nx = Math.max(0, px - 1); !read && nx <= Math.min(width - 1, px + 1); nx++) {
                                read = covered[ny * width + nx] >>> 24 != 0;
                            }
                        }
                        Color tint = read ? color.at(x + (px + .5f) / density, y + (py + .5f) / density, scratch) : patch.tint();
                        pixels[i] = Math.round(alpha * tint.a * 255) << 24 | Math.round(tint.r * 255) << 16
                              | Math.round(tint.g * 255) << 8 | Math.round(tint.b * 255);
                    }
                }
            }
        });
        return new MaskData(new BoardScene.Pixels(image).compact(), x, y, w, h);
    }

    /**
     * {@code coverage} widens the patch's world-space texture repeat with its texture (GpuAssets.coverage); a
     * {@code tessellated} coat writes its support's control data (TESSELLATED_VERTICES), on the ground's own final
     * triangles where water clipping or material subdivision split its face ({@code supports}, GpuTerrain.coatSupports).
     */
    static void write(Supplier<BoardMeshWriter> meshes, List<BoardTacticalGeometry.Triangle> triangles,
          Patch patch, Mask mask, BoardSurface surface, Coords source, boolean flat, float coat, float coverage, boolean tessellated,
          Function<BoardSurface.Face, List<MeshPartBuilder.VertexInfo>> supports) {
        Map<Vector3, Vector3> normals = new HashMap<>();
        Map<BoardTacticalGeometry.Triangle, BoardSurface.Face> ground = new HashMap<>();
        float lift = patch.lift() * BoardGeometry.hexScale();
        for (var face : flat ? List.<BoardSurface.Face>of() : surface.coatingFaces()) {
            if (tessellated) {
                // A rim and its top can share a position with different normals. Preserve the source face and its
                // original corner identities, rather than choosing one normal for every occurrence of that position.
                ground.put(lifted(face, lift), face);
                continue;
            }
            if (face.finish() == BoardSurface.Finish.BED || face.finish() == BoardSurface.Finish.SHORE) { continue; }
            Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
            for (var p : List.of(face.a(), face.b(), face.c())) {
                normals.computeIfAbsent(normalKey(p, 0), unused -> new Vector3()).add(normal);
            }
        }
        float repeat = BoardRelief.detailMetres(patch.repeat()) * coverage;
        if (slab(patch) && patch.lift() >= SLAB_RISE) {
            sides(meshes, patch.shape(), source, triangles, mask, surface, coat, tessellated, lift, repeat);
        }
        for (var t : triangles) {
            Vector3 fallback = new Vector3(t.b()).sub(t.a()).crs(new Vector3(t.c()).sub(t.a())).nor();
            Vector3 a = flat ? fallback : new Vector3(normals.getOrDefault(normalKey(t.a(), lift), fallback)).nor();
            Vector3 b = flat ? fallback : new Vector3(normals.getOrDefault(normalKey(t.b(), lift), fallback)).nor();
            Vector3 c = flat ? fallback : new Vector3(normals.getOrDefault(normalKey(t.c(), lift), fallback)).nor();
            var support = ground.get(t);
            var pieces = support == null || supports == null ? null : supports.apply(support);
            if (pieces != null) {
                // The ground's midpoints may curve where this face's own edges would not; follow them exactly.
                for (int i = 0; i < pieces.size(); i += 3) {
                    var pa = pieces.get(i);
                    var pb = pieces.get(i + 1);
                    var pc = pieces.get(i + 2);
                    BoardMeshWriter mesh = meshes.get();
                    mesh.triangle(carrier(mesh, pa.position, fallback, repeat, mask, surface, coat, tessellated, lift, pa),
                          carrier(mesh, pb.position, fallback, repeat, mask, surface, coat, tessellated, lift, pb),
                          carrier(mesh, pc.position, fallback, repeat, mask, surface, coat, tessellated, lift, pc));
                }
                continue;
            }
            var ga = sculpted(support, 0, surface);
            var gb = sculpted(support, 1, surface);
            var gc = sculpted(support, 2, surface);
            BoardMeshWriter mesh = meshes.get();
            mesh.triangle(carrier(mesh, t.a(), a, repeat, mask, surface, coat, tessellated, lift, ga),
                  carrier(mesh, t.b(), b, repeat, mask, surface, coat, tessellated, lift, gb),
                  carrier(mesh, t.c(), c, repeat, mask, surface, coat, tessellated, lift, gc));
        }
    }

    /**
     * A raised slab road's sides: along its {@code shape}'s outline (tile pixels about the source hex centre), in short runs that
     * follow the coat's lifted terrain ({@code triangles}), from the deck down to below the ground, facing out, textured
     * as the coat's edge (its kerb's steel), its mask read just inside the edge. Where the coat runs on into a
     * neighbour's, a pixel past the hex, the side stands under that neighbour's deck. Clip original edges to this
     * receiving hex; shifting the whole outline here would duplicate distant end faces, while adding cut caps would
     * put a wall across the road at every hex boundary.
     */
    private static void sides(Supplier<BoardMeshWriter> meshes, Area shape, Coords source, List<BoardTacticalGeometry.Triangle> triangles,
          Mask mask, BoardSurface surface, float coat, boolean tessellated, float lift, float repeat) {
        if (triangles.isEmpty()) { return; }
        float scale = BoardGeometry.hexScale(), cx = BoardGeometry.centerX(source);
        float cy = BoardGeometry.centerY(source), depth = 1.6f * lift, inside = .4f;
        float[] point = new float[6], start = null, last = null;
        for (var outline = shape.getPathIterator(null, .25); !outline.isDone(); outline.next()) {
            int type = outline.currentSegment(point);
            float[] next = type == java.awt.geom.PathIterator.SEG_CLOSE ? start : new float[] { point[0], point[1] };
            if (type == java.awt.geom.PathIterator.SEG_MOVETO) {
                start = last = next;
                continue;
            }
            if (last == null || next == null) { continue; }
            float dx = next[0] - last[0], dy = next[1] - last[1], length = (float) Math.hypot(dx, dy);
            if (length > 1e-4f) {
                var interval = BoardGeometry.crossing(new Vector3(cx + last[0] * scale, cy + last[1] * scale, 0),
                      new Vector3(cx + next[0] * scale, cy + next[1] * scale, 0), surface.tile.coords());
                if (interval == null || interval[1] - interval[0] < 1e-6f) { last = next; continue; }
                float nx = dy / length, ny = -dx / length;
                // Out of the coat.
                if (shape.contains(last[0] + dx / 2 + nx * inside, last[1] + dy / 2 + ny * inside)) { nx = -nx; ny = -ny; }
                Vector3 normal = new Vector3(nx, ny, 0);
                int runs = Math.max(1, (int) Math.ceil(length * (interval[1] - interval[0]) / 3));
                for (int run = 0; run < runs; run++) {
                    float t0 = interval[0] + (interval[1] - interval[0]) * run / runs;
                    float t1 = interval[0] + (interval[1] - interval[0]) * (run + 1) / runs;
                    float ax = last[0] + dx * t0, ay = last[1] + dy * t0, bx = last[0] + dx * t1, by = last[1] + dy * t1;
                    Vector3 a = new Vector3(cx + ax * scale, cy + ay * scale, 0), b = new Vector3(cx + bx * scale, cy + by * scale, 0);
                    a.z = deck(triangles, a.x, a.y);
                    b.z = deck(triangles, b.x, b.y);
                    Vector3 inA = new Vector3(a.x - nx * inside * scale, a.y - ny * inside * scale, a.z);
                    Vector3 inB = new Vector3(b.x - nx * inside * scale, b.y - ny * inside * scale, b.z);
                    BoardMeshWriter mesh = meshes.get();
                    int topA = side(mesh, a, inA, normal, repeat, mask, surface, coat, tessellated);
                    int topB = side(mesh, b, inB, normal, repeat, mask, surface, coat, tessellated);
                    int footA = side(mesh, new Vector3(a.x, a.y, a.z - depth), inA, normal, repeat, mask, surface, coat, tessellated);
                    int footB = side(mesh, new Vector3(b.x, b.y, b.z - depth), inB, normal, repeat, mask, surface, coat, tessellated);
                    // Counter-clockwise seen from outside, whichever way the outline runs.
                    if (dx * ny - dy * nx < 0) {
                        mesh.triangle(footA, footB, topB);
                        mesh.triangle(footA, topB, topA);
                    } else {
                        mesh.triangle(footB, footA, topA);
                        mesh.triangle(footB, topA, topB);
                    }
                }
            }
            last = next;
        }
    }

    /** The lifted coat's height at (x, y): on the triangle under it, else on the plane of the nearest one. */
    private static float deck(List<BoardTacticalGeometry.Triangle> triangles, float x, float y) {
        BoardTacticalGeometry.Triangle nearest = null;
        float best = Float.POSITIVE_INFINITY;
        for (var t : triangles) {
            Vector3 a = t.a(), b = t.b(), c = t.c();
            float d = (b.y - c.y) * (a.x - c.x) + (c.x - b.x) * (a.y - c.y);
            if (Math.abs(d) < 1e-9f) { continue; }
            float u = ((b.y - c.y) * (x - c.x) + (c.x - b.x) * (y - c.y)) / d;
            float v = ((c.y - a.y) * (x - c.x) + (a.x - c.x) * (y - c.y)) / d, w = 1 - u - v;
            if (u >= -1e-4f && v >= -1e-4f && w >= -1e-4f) { return u * a.z + v * b.z + w * c.z; }
            float mx = (a.x + b.x + c.x) / 3 - x, my = (a.y + b.y + c.y) / 3 - y, away = mx * mx + my * my;
            if (away < best) { best = away; nearest = t; }
        }
        if (nearest == null) { return 0; }
        Vector3 a = nearest.a(), b = nearest.b(), c = nearest.c();
        Vector3 n = new Vector3(b).sub(a).crs(new Vector3(c).sub(a));
        return Math.abs(n.z) < 1e-9f ? a.z : a.z - (n.x * (x - a.x) + n.y * (y - a.y)) / n.z;
    }

    /** A side's vertex at {@code p}, its mask read at {@code sample} (#carrier, without a support). */
    private static int side(BoardMeshWriter mesh, Vector3 p, Vector3 sample, Vector3 normal, float repeat, Mask mask,
          BoardSurface surface, float coat, boolean tessellated) {
        var tile = surface.tile;
        float[] vertex = { p.x, p.y, p.z, normal.x, normal.y, normal.z, underWater(coat, p.x, p.y, p.z, surface),
              p.x / repeat, -p.y / repeat, maskU(tile.coords(), mask.data, sample), maskV(tile.coords(), mask.data, sample),
              mask.offsetU, mask.offsetV, mask.scaleU, mask.scaleV };
        if (tessellated) {
            // Flat (no support): it keeps its own positions.
            vertex = Arrays.copyOf(vertex, vertex.length + 5);
            vertex[vertex.length - 1] = 1;
        }
        return mesh.vertex(vertex);
    }

    /**
     * The ground vertex at a support face's corner, as its own mesh writes it (a water hex's ground carries its water's
     * palette); null without a support.
     */
    private static MeshPartBuilder.VertexInfo sculpted(BoardSurface.Face support, int corner, BoardSurface surface) {
        if (support == null) { return null; }
        Vector3 p = corner == 0 ? support.a() : corner == 1 ? support.b() : support.c();
        float shore = surface.tile.liquid().present() ? GpuWaterShader.palette(surface.tile.liquid()) : Float.NaN;
        return GpuTerrain.sculptVertex(p, surface.relief.shade(p), shore, surface);
    }

    private static Vector3 normalKey(Vector3 p, float lift) {
        return new Vector3(p.x, p.y, Math.round((p.z - lift) / (.001f * BoardGeometry.hexScale())));
    }

    /** {@code ground}: the ground vertex a tessellated coat stands on, null where it has none (it stays flat). */
    private static int carrier(BoardMeshWriter mesh, Vector3 p, Vector3 normal, float repeat, Mask mask,
          BoardSurface surface, float coat, boolean tessellated, float lift, MeshPartBuilder.VertexInfo ground) {
        // Tessellate the same control triangle as the ground, then lift the coating in the evaluation stage. Lifting
        // its control points first changes the screen-space split and can expose the ground between the two meshes.
        var tile = surface.tile;
        if (ground != null) { normal = ground.normal; }
        float z = ground == null ? p.z : ground.position.z;
        float[] vertex = { p.x, p.y, z, normal.x, normal.y, normal.z,
              underWater(coat, p.x, p.y, z, surface), p.x / repeat, -p.y / repeat,
              maskU(tile.coords(), mask.data, p), maskV(tile.coords(), mask.data, p),
              mask.offsetU, mask.offsetV, mask.scaleU, mask.scaleV };
        if (tessellated) {
            int shape = vertex.length;
            vertex = Arrays.copyOf(vertex, shape + 5);
            vertex[shape + 4] = 1;
            if (ground != null) {
                vertex[shape] = ground.color.toFloatBits();
                vertex[shape + 1] = ground.uv.x;
                vertex[shape + 2] = ground.uv.y;
                vertex[shape + 3] = lift;
                vertex[shape + 4] = surface.fixedTessellation(ground.position) ? 1 : 0;
            }
        }
        return mesh.vertex(vertex);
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

    /** Where the point {@code p} of the hex at {@code at} lies across {@code mask}: 0 at its left edge, 1 at its right. */
    static float maskU(Coords at, MaskData mask, Vector3 p) {
        return ((p.x - BoardGeometry.centerX(at)) / BoardGeometry.hexScale() - mask.x()) / mask.width();
    }

    /** Where the point {@code p} of the hex at {@code at} lies down {@code mask}: 0 at its first row, 1 past its last. */
    static float maskV(Coords at, MaskData mask, Vector3 p) {
        return ((p.y - BoardGeometry.centerY(at)) / BoardGeometry.hexScale() - mask.y()) / mask.height();
    }

    static float coverage(BoardRoad road, Patch patch, float x, float y) {
        return coverage(road, patch, x, y, road.new MaskSampler());
    }

    /** A chevron across a tyre in metres. Bake its impression into the existing mask on both soil and hard surfaces. */
    private static float tyreLug(float along, float off) {
        float phase = (along + .7f * off) / .33f;
        return 1 - BoardRelief.smooth((Math.abs(phase - Math.round(phase)) - .12f) / .23f);
    }

    /** Tyres shed soil caught between their lugs first, leaving dusty smears and scattered crumbs farther on. */
    private static float tyreSoil(BoardRoad road, BoardRoad.Join join, float x, float y) {
        float metre = BoardRelief.metres(1) / BoardGeometry.hexScale();
        var sample = road.ruts(x, y);
        float wx = (x + BoardGeometry.centerX(road.coords()) / BoardGeometry.hexScale()) / metre;
        float wy = (y + BoardGeometry.centerY(road.coords()) / BoardGeometry.hexScale()) / metre;
        float drift = BoardRelief.noise(wx * .56f, wy * .56f) - .5f;
        float off = Math.abs(sample.rut() + drift * .22f);
        if (off > 1.15f) { return 0; }

        float load, along;
        if (join != null) {
            // The through course stops at the border. Continue the tread along the approach past that point.
            float past = join.past(x, y);
            along = past / metre;
            if (paved(join.kind())) {
                load = 1 - BoardRelief.smooth((past - setback(true)) / (runOn() - setback(true)));
            } else if (join.kind() == BoardRoad.Kind.GRAVEL) {
                // Build up over the first third of the gravel spill, then wear off along the gravel road.
                float t = past / BoardRoad.JOIN_REACH;
                load = 1 - BoardRelief.smooth(Math.max(t, -3 * t - 2));
            } else {
                load = 1 - BoardRelief.smooth(-past / BoardRoad.JOIN_REACH);
            }
        } else {
            float station = road.throughStation(x, y);
            along = sample.along(station, x, y);
            load = Float.isFinite(station) ? 1 - .48f * BoardRelief.smooth(road.fromEnd(station) / (13 * metre)) : .75f;
            for (var edge : road.joins()) {
                if (edge.kind() == BoardRoad.Kind.GRAVEL) {
                    load *= 1 - BoardRelief.smooth(edge.past(x, y) / BoardRoad.JOIN_REACH);
                }
            }
        }
        float clump = BoardRelief.noise(wx * 2.1f, wy * 2.1f);
        float grain = BoardRelief.noise(wx * 8, wy * 8);
        float wet = BoardRelief.noise(wx * .87f + 11, wy * .87f + 7);
        // A broken chevron in a tyre print, over a wider film left by slightly offset passes.
        float lug = tyreLug(along + .055f * clump, off);
        float tread = (1 - BoardRelief.smooth((off - .13f) / .11f)) * (.18f + .82f * lug);
        float dust = 1 - BoardRelief.smooth((off - .08f) / (.32f + .35f * clump));
        float flecks = BoardRelief.smooth((grain + .48f * clump - .5f * off - .76f) / .31f);
        float print = tread * (.13f + .72f * wet) + dust * (.09f + .26f * clump) + .67f * flecks;
        return Math.min(.96f, print * load * (.53f + .83f * grain));
    }

    private static float coverage(BoardRoad road, Patch patch, float x, float y, BoardRoad.MaskSampler sampler) {
        Fade fade = patch.fade();
        if (fade == null) { return 1; }
        if (prints(patch)) { return tyreSoil(road, fade.join(), x, y); }
        if (fade.cuts() != 0 && patch.texture().equals("ground-scorch")) { return scorch(fade.cuts(), x, y); }
        // Faint, on the paved road's wheel paths, thinning out away from the loose road.
        if (carried(patch)) { return .55f * road.runOn(x, y, carry()) * road.pavedWheels(x, y); }
        if (spill(patch)) { return Math.clamp(1 - road.pavedDepth(x, y) / spill(), 0, 1); }
        // A gravel spread is whole at the border, as the gravel's own track is, and gone by the join's reach.
        if (track(patch) && fade.join() != null) { return Math.min(1, 2 * materialCoverage(patch, x, y)); }
        if (fade.landing()) {
            float t = Math.clamp((-road.endDistance(x, y) - fade.setback()) / fade.end(), 0, 1);
            float damaged = cutDepth(fade.cuts(), x, y);
            // Damage has a short, ragged break; a bridge's long gravel landing would hide the scorched asphalt.
            if (damaged < BoardBridgeFooting.apronLength() + 1) { t = Math.clamp(damaged / 6, 0, 1); }
            float metre = BoardRelief.metres(1) / BoardGeometry.hexScale();
            float wx = (x + BoardGeometry.centerX(road.coords()) / BoardGeometry.hexScale()) / metre;
            float wy = (y + BoardGeometry.centerY(road.coords()) / BoardGeometry.hexScale()) / metre;
            float wear = .7f * BoardRelief.noise(wx * 1.3f, wy * 1.3f)
                  + .3f * BoardRelief.noise(wx * 3.7f + 17, wy * 3.7f - 9) - .5f;
            t = Math.clamp(t + wear * .55f * t * (1 - t), 0, 1);
            // The landing fans out, then returns to the bank. The shader resolves actual chips and aggregate
            // from the surface's grain, instead of stretching a few large noise blobs into fingers.
            float fan = .35f + .65f * (float) Math.sin(Math.PI * t);
            float outer = fade.outer() * fan;
            boolean asphalt = asphalt(patch) || slab(patch);
            float inner = fade.inner() - (asphalt ? (1 - t) * 4 : 0);
            float edge = Math.clamp((outer - sampler.distance(x, y)) / (outer - inner), 0, 1);
            // Aggregate remains substantial beyond the last asphalt fragments, then separates into grains.
            if (!asphalt) { t = Math.min(1, t / .6f); }
            return t * t * (3 - 2 * t) * edge;
        }
        float alpha = fade.outer() > fade.inner()
              ? Math.clamp((fade.outer() - sampler.distance(x, y)) / (fade.outer() - fade.inner()), 0, 1) : 1;
        if (track(patch) && patch.texture().equals(texture(BoardRoad.Kind.DIRT))) {
            alpha *= Math.min(1, 2 * road.runOn(x, y, setback(true)));
        }
        return fade.end() > 0 ? alpha * road.endCoverage(x, y, fade.end()) : alpha;
    }

    static float materialCoverage(Patch patch, float x, float y) {
        BoardRoad.Join join = patch.fade().join();
        float cover = join.coverage(x, y);
        return patch.texture().equals(texture(join.kind())) ? cover : 1 - cover;
    }

    /** Persistent soot around a destroyed border, feathered into the remaining road and exposed ground. */
    private static float cutDepth(int cuts, float x, float y) {
        float depth = Float.POSITIVE_INFINITY;
        for (int d = 0; d < 6; d++) {
            if ((cuts & 1 << d) == 0) { continue; }
            float[] edge = RailRoute.border(d);
            float length = (float) Math.hypot(edge[0], edge[1]);
            float along = length - (x * edge[0] + y * edge[1]) / length;
            if (along >= 0 && Math.abs(x * edge[1] - y * edge[0]) / length < BoardRoad.Kind.PAVED.halfWidth + BoardRoad.SHOULDER * 2) {
                depth = Math.min(depth, along);
            }
        }
        return depth;
    }

    /** The same soot envelope tints the surviving asphalt and the ground coating beneath its chipped edge. */
    private static float scorch(int cuts, float x, float y) {
        float cover = 0;
        for (int d = 0; d < 6; d++) {
            if ((cuts & 1 << d) == 0) { continue; }
            float[] edge = RailRoute.border(d);
            float length = (float) Math.hypot(edge[0], edge[1]);
            float nx = edge[0] / length, ny = edge[1] / length;
            float depth = length - x * nx - y * ny;
            float across = Math.abs(x * ny - y * nx);
            float wear = .8f + .2f * BoardRelief.noise(x * .7f, y * .7f);
            float along = BoardRelief.smooth(depth / 1.2f) * (1 - BoardRelief.smooth((depth - 2) / (14 * wear - 2)));
            float side = 1 - BoardRelief.smooth((across - 4) / (BoardRoad.Kind.PAVED.halfWidth + BoardRoad.SHOULDER * 2 - 4));
            cover = Math.max(cover, along * side * wear);
        }
        return cover;
    }

    private static Color color(BoardRoad road, Patch patch, float x, float y, Color tint, BoardRoad.MaskSampler sampler) {
        tint.set(patch.tint());
        if (patch.blended()) {
            tint.a = coverage(road, patch, x, y, sampler);
        }
        if (prints(patch)) { return tint; }
        if (track(patch)) {
            // A dirt track's B is its ruts (BoardRoad#ruts); a gravel road's, where across the whole road the point lies.
            boolean dirt = patch.texture().equals(texture(BoardRoad.Kind.DIRT));
            var sample = dirt ? road.ruts(x, y) : road.track(x, y);
            tint.b = sample.across();
            if (dirt) {
                // Store the two directions' lug imprints in RG. Following the curve here avoids stretching the
                // tread around bends by projecting world coordinates onto a changing heading in the shader.
                float off = Math.abs(sample.rut());
                tint.r = tint.g = 0;
                if (off < .36f) {
                    float along = sample.along(road.throughStation(x, y), x, y);
                    tint.r = tyreLug(along, off);
                    tint.g = tyreLug(-along, off);
                }
            } else {
                // Gravel's heading shortens across a junction's hub. Road UVs point down in Y.
                float length = 1 - .5f * road.trackHub(x, y);
                tint.r = Math.round(128 + sample.heading().x * 127 * length) / 255f;
                tint.g = Math.round(128 - sample.heading().y * 127 * length) / 255f;
            }
        } else if (patch.fade() != null && patch.fade().join() != null) {
            // Transition masks carry along/across coordinates in RG, separately from edge coverage in A.
            // Their shader supplies white material tint. Neither coordinate can taper the road's footprint.
            tint.r = materialCoverage(patch, x, y);
            tint.g = Math.clamp(.5f + patch.fade().join().lateral(x, y) / (2 * BoardRoad.JOIN_REACH), 0, 1);
            tint.b = 0;
        } else if (spill(patch)) {
            // G: across the nearest arm, as transitions carry it, whose wheels carry most grit on; B 1 tells it from
            // carried grit, which shares its finish (terrain-road.frag).
            BoardRoad.Join arm = null;
            for (var join : road.joins()) {
                if (road.meets(join) && (arm == null || Math.abs(join.lateral(x, y)) < Math.abs(arm.lateral(x, y)))) {
                    arm = join;
                }
            }
            tint.g = Math.clamp(.5f + arm.lateral(x, y) / (2 * BoardRoad.JOIN_REACH), 0, 1);
            tint.b = 1;
        } else if (carried(patch)) {
            tint.b = 0;
        } else if (slab(patch)) {
            // RG: the phase along the course (BoardRoad#slab) as a unit vector, which filters smoothly where it wraps;
            // B: where across it, 0 at one edge and 1 at the other.
            float[] slab = road.slab(x, y);
            double phase = slab == null ? 0 : 2 * Math.PI * slab[0];
            tint.r = Math.round(128 + (float) Math.cos(phase) * 127) / 255f;
            tint.g = Math.round(128 + (float) Math.sin(phase) * 127) / 255f;
            tint.b = slab == null ? .5f : .5f + .5f * slab[1];
        } else if (patch.fade() != null && patch.fade().wheels()) {
            float across = sampler.pavedWear(x, y);
            var direction = sampler.heading;
            // Paved wear's heading, as a track's; B is its lane position (BoardRoad#wearHub, #wearLane).
            float length = 1 - .5f * road.wearHub(x, y);
            tint.r = Math.round(128 + direction.x * 127 * length) / 255f;
            tint.g = Math.round(128 - direction.y * 127 * length) / 255f;
            tint.b = across;
        }
        if (patch.fade() != null && patch.fade().landing() && patch.fade().cuts() != 0
              && !patch.fade().wheels() && patch.fade().join() == null && !slab(patch)) {
            float soot = 1 - .92f * scorch(patch.fade().cuts(), x, y);
            tint.mul(soot, soot, soot, 1);
        }
        return tint;
    }
}
