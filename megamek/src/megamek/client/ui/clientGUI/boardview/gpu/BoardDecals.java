/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

import megamek.common.board.BoardDecalArt;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.math.Vector3;

/** Artwork on the first solid support, clipped at drops; shared by both terrain presentations. */
final class BoardDecals {
    static final float LIFT = .08f;
    private static final float EPSILON = .0001f;
    /** Each decal image's alpha ({@link Opacity}), read once per id on any thread, headless too. */
    private static final Map<String, BoardKit<Alpha>> ALPHA = new ConcurrentHashMap<>();

    private record Receiver(BoardSurface.Face face, Vector3 normal, Area footprint, Rectangle2D bounds) {
        float height(Vector3 point) {
            Vector3 a = face.a();
            return a.z - (normal.x * (point.x - a.x) + normal.y * (point.y - a.y)) / normal.z;
        }
    }

    /** Weld coincident corners across material/normal seams, without joining vertically separated levels. */
    private record Corner(int x, int y, int z) {
        Corner(Vector3 point) {
            this(Math.round(point.x * 1000), Math.round(point.y * 1000), Math.round(point.z * 1000));
        }
    }

    private BoardDecals() { }

    /** A decal has one owner and one transform, even when several chunks receive its paint. */
    record Stamp(Coords owner, BoardDecoration object) { }

    static final Comparator<Stamp> ORDER = Comparator.comparingInt((Stamp stamp) -> stamp.object().drawOrder())
          .thenComparing(stamp -> stamp.object().id());

    private static void addStamp(Map<Coords, List<Stamp>> targets, BoardScene scene, Stamp stamp) {
        for (Coords at : footprint(stamp.owner(), stamp.object(), scene.width(), scene.height())) {
            targets.computeIfAbsent(at, key -> new ArrayList<>()).add(stamp);
        }
    }

    /** Built once per scene update on the terrain worker, then borrowed by every chunk and camera. */
    static Map<Coords, List<Stamp>> index(BoardScene scene) {
        Map<Coords, List<Stamp>> result = new HashMap<>();
        for (var tile : scene.tiles()) {
            if (tile.features().isEmpty()) { continue; }
            // A composition may repeat one decoration on several features; index the logical object only once.
            Set<String> seen = new HashSet<>();
            for (var feature : tile.features()) {
                BoardDecoration object = feature.decoration();
                if (object == null || !object.kind().equals("decal") || !seen.add(object.id())) { continue; }
                addStamp(result, scene, new Stamp(tile.coords(), object));
            }
        }
        if (result.isEmpty()) { return Map.of(); }
        result.replaceAll((at, values) -> values.stream().sorted(ORDER).toList());
        // Keep HashMap's buckets for the clustered coordinate hashes. No mutable reference escapes.
        return Collections.unmodifiableMap(result);
    }

    /** Untouched owners keep their footprint lists; a terrain edit need not reproject every decal on the map. */
    static Map<Coords, List<Stamp>> update(BoardScene before, BoardScene after, Map<Coords, List<Stamp>> previous) {
        if (before.tiles() == after.tiles()) { return previous; }
        Set<Coords> owners = new HashSet<>();
        Map<Coords, List<Stamp>> affected = new HashMap<>();
        for (int i = 0; i < after.tiles().size(); i++) {
            var old = before.tiles().get(i);
            var next = after.tiles().get(i);
            if (old == next || old.features() == next.features()) { continue; }
            var removed = paint(old);
            var added = paint(next);
            if (removed.equals(added)) { continue; }
            owners.add(next.coords());
            for (var object : removed) {
                for (Coords at : footprint(old.coords(), object, before.width(), before.height())) {
                    affected.computeIfAbsent(at, key -> new ArrayList<>());
                }
            }
            for (var object : added) { addStamp(affected, after, new Stamp(next.coords(), object)); }
        }
        if (affected.isEmpty()) { return previous; }
        Map<Coords, List<Stamp>> result = new HashMap<>(previous);
        affected.forEach((at, stamps) -> {
            for (Stamp prior : previous.getOrDefault(at, List.of())) {
                if (!owners.contains(prior.owner())) { stamps.add(prior); }
            }
            if (stamps.isEmpty()) { result.remove(at); }
            else { result.put(at, stamps.stream().sorted(ORDER).toList()); }
        });
        return result.isEmpty() ? Map.of() : Collections.unmodifiableMap(result);
    }

    private static List<BoardDecoration> paint(BoardScene.Tile tile) {
        return tile.features().stream().map(BoardScene.Feature::decoration).filter(java.util.Objects::nonNull)
              .filter(d -> d.kind().equals("decal")).distinct().toList();
    }

    /** Symmetric difference of paint contents includes removed, moved, resized, reordered and replaced decals. */
    static Set<Coords> changed(Map<Coords, List<Stamp>> before, Map<Coords, List<Stamp>> after) {
        if (before == after) { return Set.of(); }
        Set<Coords> result = new HashSet<>(before.keySet()); result.addAll(after.keySet());
        result.removeIf(at -> java.util.Objects.equals(before.get(at), after.get(at)));
        return result;
    }

    static Set<Coords> footprint(Coords owner, BoardDecoration object, int width, int height) {
        Area paint = footprint(owner, object);
        Rectangle2D bounds = paint.getBounds2D();
        // Bound the search by the rotated rectangle, not by every hex or a guessed fixed neighbour radius.
        int minX = (int) Math.max(0, Math.floor((bounds.getMinX() / BoardGeometry.width() - 1) / .75));
        int maxX = (int) Math.min(width - 1, Math.ceil(bounds.getMaxX() / BoardGeometry.width() / .75));
        int minY = (int) Math.max(0, Math.floor(-bounds.getMaxY() / BoardGeometry.height() - 1.5));
        int maxY = (int) Math.min(height - 1, Math.ceil(-bounds.getMinY() / BoardGeometry.height()));
        Set<Coords> result = new HashSet<>();
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                Coords at = new Coords(x, y);
                Area intersection = hex(at); intersection.intersect(paint);
                if (!intersection.isEmpty()) { result.add(at); }
            }
        }
        return result;
    }

    private static Area hex(Coords coords) {
        List<Vector3> corners = new ArrayList<>();
        for (int i = 0; i < 6; i++) { corners.add(BoardGeometry.corner(coords, 0, i)); }
        return area(corners);
    }

    private static Area footprint(Coords owner, BoardDecoration object) {
        Area result = area(paintRectangle(owner, object));
        if (object.clipToHex()) { result.intersect(hex(owner)); }
        return result;
    }

    /** A tilted decal is a rotated stamp projected onto its receiving surface, not a floating quad. */
    static List<Vector3> paintRectangle(Coords owner, BoardDecoration object) {
        Vector3 anchor = anchor(owner, object);
        double[] size = size(object);
        List<Vector3> corners = new ArrayList<>();
        for (int[] corner : new int[][] { {-1, -1}, {1, -1}, {1, 1}, {-1, 1} }) {
            double[] point = object.rotateVector(corner[0] * size[0] / 2, corner[1] * size[1] / 2, 0);
            corners.add(new Vector3((float) point[0], (float) point[1], 0).add(anchor));
        }
        Vector3 a = corners.get(0), b = corners.get(1), c = corners.get(2);
        float cross = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
        if (Math.abs(cross) < .0001f) { return List.of(); }
        if (cross < 0) { Collections.reverse(corners); }
        return corners;
    }

    /** Inverse of the stamp's projected XY basis; shared by rendering and footprint clipping. */
    static PaintUv paintUv(BoardDecoration object) {
        double[] size = size(object);
        double[] x = object.rotateVector(size[0], 0, 0);
        double[] y = object.rotateVector(0, size[1], 0);
        double determinant = x[0] * y[1] - x[1] * y[0];
        double mirror = object.mirror() ? -1 : 1;
        return new PaintUv(y[1] / determinant * mirror, -y[0] / determinant * mirror,
              x[1] / determinant, -x[0] / determinant);
    }

    /** The stamp's width and length in world units: its art's footprint ({@link BoardDecalArt}) times scale and stretch. */
    private static double[] size(BoardDecoration object) {
        var art = BoardDecalArt.footprint(object.asset());
        return new double[] { art.width() * BoardGeometry.hexScale() * object.scale() * object.stretch().x(),
              art.height() * BoardGeometry.hexScale() * object.scale() * object.stretch().y() };
    }

    record PaintUv(double ux, double uy, double vx, double vy) {
        float u(double x, double y) { return (float) (.5 + ux * x + uy * y); }
        float v(double x, double y) { return (float) (.5 + vx * x + vy * y); }
    }

    private static Vector3 anchor(Coords coords, BoardDecoration object) {
        return BoardGeometry.center(coords, 0).add((float) object.x() * BoardGeometry.width(),
              (float) object.y() * BoardGeometry.height(), 0);
    }

    /** Drop the decal images' alpha with the other board kits on an asset reload. */
    static void reload() { ALPHA.clear(); }

    /** An image's alpha by texel, row 0 at the top as the paint texture samples it; empty for a missing image. */
    private record Alpha(int width, int height, byte[] values) {
        static final Alpha NONE = new Alpha(0, 0, new byte[0]);
        /** A decal on a fill of its own (BoardDecalArt.Footprint#fill) covers its whole rectangle. */
        static final Alpha SOLID = new Alpha(1, 1, new byte[] { -1 });

        static Alpha of(String id) {
            if (BoardDecalArt.footprint(id).material() != null) {
                var ink = DecalInk.read(id);
                byte[] values = new byte[ink.width() * ink.height()];
                for (int i = 0; i < values.length; i++) { values[i] = ink.bytes()[4 * i + 3]; }
                return new Alpha(ink.width(), ink.height(), values);
            }
            File file = BoardDecalArt.image(id);
            try {
                BufferedImage image = file.isFile() ? ImageIO.read(file) : null;
                if (image == null) { return NONE; }
                int width = image.getWidth(), height = image.getHeight();
                int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
                byte[] values = new byte[argb.length];
                for (int i = 0; i < argb.length; i++) { values[i] = (byte) (argb[i] >>> 24); }
                return new Alpha(width, height, values);
            } catch (IOException error) {
                // Paint that cannot be read draws nothing (GpuAssets.decorationPaint), so it clears no cover either.
                return NONE;
            }
        }

        /** The nearest texel's alpha (0..1) at texture coordinates (u, v); 0 outside the image. */
        float at(float u, float v) {
            if (!(u >= 0 && u < 1 && v >= 0 && v < 1)) { return 0; }
            return (values[(int) (v * height) * width + (int) (u * width)] & 255) / 255f;
        }
    }

    /**
     * How opaque the paint on one hex's ground is at a world point: the placed decals that paint its ground (each
     * image's alpha at its drawn transform, so a round emblem leaves no square patch), composited. Every 3D view's
     * ground cover grows by one minus this ({@link BoardPlants}), so nothing grows through
     * paint. Each paint counts with its largest alpha within one model px of the point, the margin cover keeps from a
     * road's shoulder. Built once per hex on the terrain worker; roofs, decks, industrial tops, fuel tanks and ice grow
     * no cover, so only paint on the ground counts.
     */
    static final class Opacity {
        /** A placed decal at its drawn transform ({@link #paintUv}); {@code du}, {@code dv} are the margin in u and v. */
        private record Placed(BoardDecoration object, Coords owner, float x, float y, PaintUv uv, float du, float dv,
              Alpha image) {
            boolean near(float px, float py) {
                float u = uv.u(px - x, py - y), v = uv.v(px - x, py - y);
                return u >= -du && u <= 1 + du && v >= -dv && v <= 1 + dv;
            }

            float alpha(float px, float py) {
                if (object.clipToHex() && !BoardGeometry.contains(owner, px, py)) { return 0; }
                return image.at(uv.u(px - x, py - y), uv.v(px - x, py - y));
            }
        }

        private final List<Placed> paints;

        private Opacity(List<Placed> paints) { this.paints = paints; }

        /** Ground paint from the receiving hex's stamps ({@link #index}), or null when nothing paints it. */
        static Opacity of(List<Stamp> stamps) {
            float margin = BoardGeometry.hexScale();
            List<Placed> paints = new ArrayList<>();
            for (Stamp stamp : stamps) {
                var object = stamp.object();
                var receiver = object.placement().receiver();
                if (receiver == null || !receiver.terrain().equals("ground")) { continue; }
                Alpha image = BoardDecalArt.footprint(object.asset()).fill() != null ? Alpha.SOLID
                      : ALPHA.computeIfAbsent(object.asset(), id -> new BoardKit<>(() -> Alpha.of(id))).get();
                if (image.width() == 0) { continue; }
                PaintUv uv = paintUv(object);
                Vector3 anchor = anchor(stamp.owner(), object);
                paints.add(new Placed(object, stamp.owner(), anchor.x, anchor.y, uv,
                      (float) Math.hypot(uv.ux(), uv.uy()) * margin, (float) Math.hypot(uv.vx(), uv.vy()) * margin, image));
            }
            return paints.isEmpty() ? null : new Opacity(List.copyOf(paints));
        }

        /** The paint's opacity (0..1) at world (x, y): each paint's largest alpha within the margin, composited. */
        float at(float x, float y) {
            float margin = BoardGeometry.hexScale(), clear = 1;
            for (Placed paint : paints) {
                // Most roots lie outside a decal and its margin: one transform and a bounds test.
                if (!paint.near(x, y)) { continue; }
                float largest = paint.alpha(x, y);
                for (int i = 0; i < 4 && largest < 1; i++) {
                    largest = Math.max(largest, paint.alpha(x + (i == 0 ? margin : i == 1 ? -margin : 0),
                          y + (i == 2 ? margin : i == 3 ? -margin : 0)));
                }
                clear *= 1 - largest;
            }
            return 1 - clear;
        }
    }

    /** Paint follows the same receiver and depth offset in both renderers and in editor picking. */
    static float paintLift() { return (LIFT + .02f) * BoardGeometry.hexScale(); }

    static List<BoardSurface.Face> receivers(String receiver, List<BoardSurface.Face> ground, BoardBridge.Shape bridge,
          java.util.function.Consumer<List<BoardSurface.Face>> structures) {
        if (receiver.equals("ground") || receiver.equals("ice")) {
            boolean ice = receiver.equals("ice");
            return ground.stream().filter(f -> (f.finish() == BoardSurface.Finish.ICE) == ice && upward(f)).toList();
        }
        var faces = new ArrayList<BoardSurface.Face>();
        if (receiver.equals("bridge") && bridge != null) {
            for (var facet : bridge.facets()) {
                if (facet.part() == BoardBridge.Part.TOP) {
                    faces.add(new BoardSurface.Face(facet.a(), facet.b(), facet.c(), BoardSurface.Finish.TOP));
                }
            }
        }
        structures.accept(faces);
        return faces;
    }

    /** Each recipient owns its triangles. UVs still use the owner's transform, so chunk seams stay continuous. */
    static List<BoardSurface.Face> project(Coords owner, Coords recipient, List<BoardSurface.Face> raised,
          BoardDecoration object) {
        if (!object.clipToHex() && object.placement().receiver().terrain().equals("ground")) {
            return projectGround(owner, recipient, raised, object);
        }
        Area clip = footprint(owner, object); clip.intersect(hex(recipient));
        Vector3 placed = anchor(owner, object);
        // A clipped piece of a larger emblem (a 7-hex set missing a piece) centres beyond its hex: it lies on its hex's support.
        Vector3 anchor = !object.clipToHex() || BoardGeometry.contains(owner, placed.x, placed.y) ? placed
              : BoardGeometry.center(owner, 0);
        if (object.clipToHex() && raised.stream().noneMatch(face -> Float.isFinite(face.height(anchor.x, anchor.y)))) {
            return List.of();
        }
        // Unbounded paint drapes on the explicitly chosen surface in every recipient, including lower ground.
        return project(object.clipToHex() ? anchor : null, clip, raised);
    }

    /** Ground is a height field: its triangles do not occlude each other. Clip each once, without pairwise Areas. */
    private static List<BoardSurface.Face> projectGround(Coords owner, Coords recipient, List<BoardSurface.Face> faces,
          BoardDecoration object) {
        List<Vector3> rectangle = paintRectangle(owner, object), hex = new ArrayList<>();
        if (rectangle.isEmpty()) { return List.of(); }
        for (int i = 0; i < 6; i++) { hex.add(BoardGeometry.corner(recipient, 0, i)); }
        List<BoardSurface.Face> result = new ArrayList<>();
        for (var face : faces) {
            if (!upward(face)) { continue; }
            List<Vector3> polygon = BoardTacticalGeometry.clip(
                  BoardTacticalGeometry.clip(List.of(face.a(), face.b(), face.c()), rectangle), hex);
            for (int i = 1; i + 1 < polygon.size(); i++) {
                var triangle = new BoardSurface.Face(polygon.getFirst(), polygon.get(i), polygon.get(i + 1), BoardSurface.Finish.TOP);
                if (upward(triangle)) { result.add(triangle); }
            }
        }
        return result;
    }

    private static List<BoardSurface.Face> project(Vector3 anchor, Area hex, List<BoardSurface.Face> faces) {
        List<Receiver> receivers = new ArrayList<>();
        var reach = hex.getBounds2D();
        for (var face : faces) {
            Vector3 normal = new Vector3(face.b()).sub(face.a()).crs(new Vector3(face.c()).sub(face.a()));
            if (normal.z <= EPSILON) { continue; }
            // A face whose bounds lie apart from the clip's shares no area with it: most of a roof, under a small decal.
            Vector3 a = face.a(), b = face.b(), c = face.c();
            if (Math.max(a.x, Math.max(b.x, c.x)) < reach.getMinX() || Math.min(a.x, Math.min(b.x, c.x)) > reach.getMaxX()
                  || Math.max(a.y, Math.max(b.y, c.y)) < reach.getMinY() || Math.min(a.y, Math.min(b.y, c.y)) > reach.getMaxY()) {
                continue;
            }
            Area footprint = area(List.of(face.a(), face.b(), face.c()));
            footprint.intersect(hex);
            if (!footprint.isEmpty()) {
                receivers.add(new Receiver(face, normal, footprint, footprint.getBounds2D()));
            }
        }
        if (anchor != null) { receivers = supportLevel(anchor, receivers); }
        List<BoardSurface.Face> result = new ArrayList<>();
        for (int i = 0; i < receivers.size(); i++) {
            Receiver receiver = receivers.get(i);
            Area visible = new Area(receiver.footprint());
            for (int j = 0; j < receivers.size() && !visible.isEmpty(); j++) {
                Receiver other = receivers.get(j);
                if (i == j || !receiver.bounds().intersects(other.bounds())
                      || separated(receiver.face(), other.face()) || separated(other.face(), receiver.face())) { continue; }
                // Clip at the planes' intersection too: sorting by average height fails on sloped roofs/decks.
                List<Vector3> above = above(other.face(), receiver, j < i ? -EPSILON : EPSILON);
                if (above.size() >= 3) { visible.subtract(area(above)); }
            }
            for (var triangle : BoardTacticalGeometry.flat(visible, -1)) {
                Vector3 a = triangle.a(), b = triangle.b(), c = triangle.c();
                a.z = receiver.height(a); b.z = receiver.height(b); c.z = receiver.height(c);
                result.add(new BoardSurface.Face(a, b, c, BoardSurface.Finish.TOP));
            }
        }
        return result;
    }

    /**
     * Upward triangles are counter-clockwise in XY. A triangle wholly outside one edge shares no interior with it,
     * even when their bounding boxes overlap. Neighbouring roof triangles must not enter the expensive Area boolean
     * operations merely because they share an edge; coincident and crossing faces still need the height test.
     */
    private static boolean separated(BoardSurface.Face a, BoardSurface.Face b) {
        return outside(a.a(), a.b(), b) || outside(a.b(), a.c(), b) || outside(a.c(), a.a(), b);
    }

    private static boolean outside(Vector3 from, Vector3 to, BoardSurface.Face face) {
        double x = (double) to.x - from.x, y = (double) to.y - from.y;
        return x * ((double) face.a().y - from.y) - y * ((double) face.a().x - from.x) <= 0
              && x * ((double) face.b().y - from.y) - y * ((double) face.b().x - from.x) <= 0
              && x * ((double) face.c().y - from.y) - y * ((double) face.c().x - from.x) <= 0;
    }

    /**
     * Never resume artwork on a lower roof, terrace or the ground below its anchor. Keep connected slopes whole:
     * clipping every vertex below the anchor's Z would cut a pitched roof in half. Vertical risers are not receivers,
     * so their upper and lower surfaces remain separate components.
     */
    private static List<Receiver> supportLevel(Vector3 anchor, List<Receiver> receivers) {
        int[] parents = new int[receivers.size()];
        Map<Corner, Integer> corners = new HashMap<>();
        float height = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < receivers.size(); i++) {
            parents[i] = i;
            var face = receivers.get(i).face();
            height = Math.max(height, face.height(anchor.x, anchor.y));
            for (Vector3 point : List.of(face.a(), face.b(), face.c())) {
                Integer previous = corners.putIfAbsent(new Corner(point), i);
                if (previous != null) { parents[root(parents, i)] = root(parents, previous); }
            }
        }
        float[] highest = new float[parents.length];
        Arrays.fill(highest, Float.NEGATIVE_INFINITY);
        for (int i = 0; i < receivers.size(); i++) {
            var face = receivers.get(i).face();
            int root = root(parents, i);
            highest[root] = Math.max(highest[root], Math.max(face.a().z, Math.max(face.b().z, face.c().z)));
        }
        List<Receiver> result = new ArrayList<>();
        for (int i = 0; i < receivers.size(); i++) {
            if (highest[root(parents, i)] >= height - EPSILON) { result.add(receivers.get(i)); }
        }
        return result;
    }

    private static int root(int[] parents, int index) {
        while (parents[index] != index) {
            parents[index] = parents[parents[index]];
            index = parents[index];
        }
        return index;
    }

    static boolean upward(BoardSurface.Face face) {
        return upward(face.a(), face.b(), face.c());
    }

    static boolean upward(Vector3 a, Vector3 b, Vector3 c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) > EPSILON;
    }

    private static List<Vector3> above(BoardSurface.Face face, Receiver receiver, float threshold) {
        List<Vector3> result = new ArrayList<>(4);
        Vector3 previous = face.c();
        float before = previous.z - receiver.height(previous) - threshold;
        for (Vector3 point : List.of(face.a(), face.b(), face.c())) {
            float after = point.z - receiver.height(point) - threshold;
            if ((before >= 0) != (after >= 0)) {
                result.add(new Vector3(previous).lerp(point, before / (before - after)));
            }
            if (after >= 0) { result.add(point); }
            previous = point;
            before = after;
        }
        return result;
    }

    private static Area area(List<Vector3> points) {
        if (points.isEmpty()) { return new Area(); }
        Path2D.Float path = new Path2D.Float();
        path.moveTo(points.getFirst().x, points.getFirst().y);
        for (int i = 1; i < points.size(); i++) { path.lineTo(points.get(i).x, points.get(i).y); }
        path.closePath();
        return new Area(path);
    }
}
