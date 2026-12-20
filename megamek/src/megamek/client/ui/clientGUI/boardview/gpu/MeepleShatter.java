/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.megamek.render.FloatArray;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * Break a rigid unit into closed fragments, keeping its original surfaces and painted cross sections.
 * All slicing, support point generation and vertex packing run on a worker.
 */
final class MeepleShatter {
    static final String PIECE = "piece-";
    /** The surface's support points lie in a grid of this many cells along each of the piece's bounds. */
    private static final int SURFACE_CELLS = 4;
    /** The 13 directions of a 26-sided bounding volume. */
    private static final List<Vector3> AXES = axes();

    private MeepleShatter() { }

    private static List<Vector3> axes() {
        List<Vector3> result = new ArrayList<>();
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    int first = x != 0 ? x : y != 0 ? y : z;
                    if (first > 0) { result.add(new Vector3(x, y, z).nor()); }
                }
            }
        }
        return List.copyOf(result);
    }

    private static final class Channel {
        final UnitGeometry.Material material;
        final UnitGeometry layout;
        final int stride, position, normal;

        Channel(UnitPose.Part part) {
            material = part.surface();
            layout = part.geometry();
            stride = layout.stride();
            position = layout.position();
            normal = layout.normal();
        }

        boolean sameLayout(UnitGeometry mesh) {
            return stride == mesh.stride() && position == mesh.position() && normal == mesh.normal()
                  && layout.color() == mesh.color() && layout.uv() == mesh.uv();
        }

        float[] lerp(float[] a, float[] b, float t) {
            float[] result = new float[stride];
            for (int i = 0; i < stride; i++) { result[i] = a[i] + (b[i] - a[i]) * t; }
            if (normal >= 0) { normalize(result, normal); }
            return result;
        }

        Vector3 position(float[] vertex, Vector3 result) {
            return position(vertex, 0, result);
        }

        /** The position of the vertex record at {@code at} in {@code records}. */
        Vector3 position(float[] records, int at, Vector3 result) {
            return result.set(records[at + position], records[at + position + 1], records[at + position + 2]);
        }

        /** Adds the triangle unless it has no area. */
        void add(FloatArray triangles, float[] a, float[] b, float[] c) {
            var ab = position(b, new Vector3()).sub(a[position], a[position + 1], a[position + 2]);
            var ac = position(c, new Vector3()).sub(a[position], a[position + 1], a[position + 2]);
            if (ab.crs(ac).len2() < 1e-10f) { return; }
            triangles.addAll(a);
            triangles.addAll(b);
            triangles.addAll(c);
        }
    }

    /** One piece: per channel its unindexed triangles, as vertex records, and the normals of the planes it was cut by. */
    private record Piece(FloatArray[] triangles, List<Vector3> cuts) {
        static Piece empty(int channels, List<Vector3> cuts) {
            var triangles = new FloatArray[channels];
            for (int index = 0; index < channels; index++) { triangles[index] = new FloatArray(); }
            return new Piece(triangles, cuts);
        }

        boolean drawn() { return Arrays.stream(triangles).anyMatch(list -> list.size > 0); }
    }

    private static void normalize(float[] vertex, int at) {
        float length = (float) Math.sqrt(vertex[at] * vertex[at] + vertex[at + 1] * vertex[at + 1] + vertex[at + 2] * vertex[at + 2]);
        if (length > 0) { for (int i = 0; i < 3; i++) { vertex[at + i] /= length; } }
    }

    /** One independent piece hierarchy, with contact points in the same order as its children. */
    record Cut(UnitPose.Joint pieces, List<List<Vector3>> supports, List<UnitGeometry.Range> read) {
        /** LOD or damage can change while the cut is pending. Never replace a different silhouette. */
        boolean matches(UnitPose.Joint source) {
            int index = 0;
            for (var part : source.parts) {
                if (part.enabled() && (index == read.size() || part.range != read.get(index++))) { return false; }
            }
            return index == read.size();
        }
    }

    /** Snapshot only visible ranges and finishes. A queued cut never retains its source pose or roster. */
    static Supplier<Cut> cutter(UnitPose.Joint source, Vector3 up, int cuts, int seed) {
        var parts = source.parts.stream().filter(UnitPose.Part::enabled).map(UnitPose.Part::copy).toList();
        var id = source.id;
        var axis = new Vector3(up).nor();
        return () -> cut(id, parts, axis, cuts, seed);
    }

    private static Cut cut(String id, List<UnitPose.Part> parts, Vector3 axis, int cuts, int seed) {
        List<Channel> channels = new ArrayList<>();
        List<FloatArray> triangles = new ArrayList<>();
        for (var part : parts) {
            var mesh = part.geometry();
            int index = 0;
            while (index < channels.size() && (channels.get(index).material != part.surface()
                  || !channels.get(index).sameLayout(mesh))) { index++; }
            if (index == channels.size()) {
                channels.add(new Channel(part));
                triangles.add(new FloatArray(part.count() * mesh.stride()));
            }
            var result = triangles.get(index);
            for (int i = part.first(), end = i + part.count(); i < end; i++) {
                result.addAll(mesh.vertices(), mesh.offset(i), mesh.stride());
            }
        }
        var records = triangles.toArray(FloatArray[]::new);
        var bounds = bounds(channels, records);
        if (!bounds.isValid()) { return null; }
        var across = new Vector3(axis).crs(Math.abs(axis.x) < .9f ? Vector3.X : Vector3.Y).nor();
        var beside = new Vector3(axis).crs(across).nor();
        var center = bounds.getCenter(new Vector3());
        var planes = burst(bounds, center, axis, across, beside, cuts, UnitAttack.noise(seed) * 360, seed);
        var pieces = slice(channels, records, axis, bounds, planes);
        return new Cut(model(id, channels, pieces), pieces.stream().map(piece -> supports(channels, piece)).toList(),
              parts.stream().map(part -> part.range).toList());
    }

    /** The bounds of every channel's triangles. */
    private static BoundingBox bounds(List<Channel> channels, FloatArray[] triangles) {
        var bounds = new BoundingBox().inf();
        var point = new Vector3();
        for (int index = 0; index < channels.size(); index++) {
            Channel channel = channels.get(index);
            for (int at = 0; at < triangles[index].size; at += channel.stride) {
                bounds.ext(channel.position(triangles[index].items, at, point));
            }
        }
        return bounds;
    }

    /**
     * The channels' triangles, one whole piece, broken along each plane in turn ({@code planes}: a normal and its offset
     * each), every section closed in the meeple's painted walls ({@code "paint"}) or its first.
     */
    private static List<Piece> slice(List<Channel> channels, FloatArray[] triangles, Vector3 axis, BoundingBox bounds,
          List<float[]> planes) {
        var whole = Piece.empty(channels.size(), List.of(axis));
        System.arraycopy(triangles, 0, whole.triangles(), 0, channels.size());
        List<Piece> pieces = new ArrayList<>(List.of(whole));
        Channel faces = channels.stream()
              .filter(channel -> "paint".equals(channel.material.id())).findFirst().orElse(channels.getFirst());
        // Section ends further apart than rounding meet: two triangles' crossings of one line, where a cap made by an
        // earlier cut only touches the middle of the other's edge.
        float tolerance = Math.max(bounds.getDimensions(new Vector3()).len() * 1e-5f, 1e-6f);
        for (float[] plane : planes) {
            var normal = new Vector3(plane[0], plane[1], plane[2]);
            List<Piece> next = new ArrayList<>();
            for (Piece piece : pieces) { split(channels, faces, piece, normal, plane[3], tolerance, next); }
            pieces = next;
        }
        return pieces;
    }

    /** The first break runs across the axis; the others turn about it by the golden angle, steep and oblique. */
    private static List<float[]> burst(BoundingBox bounds, Vector3 center, Vector3 axis, Vector3 across, Vector3 beside,
          int cuts, float heading, int seed) {
        List<float[]> result = new ArrayList<>();
        for (int cut = 0; cut < cuts; cut++) {
            float tilt = (cut == 0 ? 15 : cut % 3 == 0 ? 35 : 60) + 25 * UnitAttack.noise(seed + 31 * cut + 7);
            var normal = tilted(axis, across, beside, tilt, heading + cut * 137.5f);
            float offset = normal.dot(center) + (UnitAttack.noise(seed + 31 * cut + 13) - .5f) * .3f * extent(bounds, normal);
            result.add(new float[] { normal.x, normal.y, normal.z, offset });
        }
        return result;
    }

    /** {@code tilt} degrees from the axis toward the level direction {@code turn} degrees about it. */
    private static Vector3 tilted(Vector3 axis, Vector3 across, Vector3 beside, float tilt, float turn) {
        float radians = turn * MathUtils.degreesToRadians;
        var level = new Vector3(across).scl(MathUtils.cos(radians)).mulAdd(beside, MathUtils.sin(radians));
        return new Vector3(axis).scl(MathUtils.cosDeg(tilt)).mulAdd(level, MathUtils.sinDeg(tilt)).nor();
    }

    /**
     * Cuts the piece by the plane into what lies in front of it and behind it, closing both where the plane crossed it:
     * the section's edges run with the solid on their left seen from the front, a chain that never closes (the cut
     * through a shell with no floor, or open where it was sliced from its neighbours) is closed by its chord, and what
     * any outline wraps is filled once.
     */
    private static void split(List<Channel> channels, Channel faces, Piece piece, Vector3 normal, float offset,
          float tolerance, List<Piece> result) {
        // A plane that misses the piece, or only touches it, leaves it whole.
        float nearest = Float.POSITIVE_INFINITY, furthest = Float.NEGATIVE_INFINITY;
        var point = new Vector3();
        for (int index = 0; index < channels.size(); index++) {
            Channel channel = channels.get(index);
            FloatArray triangles = piece.triangles()[index];
            for (int at = 0; at < triangles.size; at += channel.stride) {
                float distance = channel.position(triangles.items, at, point).dot(normal) - offset;
                nearest = Math.min(nearest, distance);
                furthest = Math.max(furthest, distance);
            }
        }
        if (nearest >= -tolerance || furthest <= tolerance) {
            result.add(piece);
            return;
        }
        List<Vector3> cuts = new ArrayList<>(piece.cuts());
        cuts.add(normal);
        var front = Piece.empty(channels.size(), cuts);
        var back = Piece.empty(channels.size(), cuts);
        // The plane's own coordinates, in which its section is filled.
        var u = new Vector3(normal).crs(Math.abs(normal.x) < .9f ? Vector3.X : Vector3.Y).nor();
        var v = new Vector3(normal).crs(u);
        List<GpuCutout.Edge> section = new ArrayList<>();
        float[] sample = null;
        float[][] corners = new float[3][];
        float[] distance = new float[3];
        var a = new Vector3();
        var b = new Vector3();
        var face = new Vector3();
        var side = new Vector3();
        for (int index = 0; index < channels.size(); index++) {
            Channel channel = channels.get(index);
            FloatArray triangles = piece.triangles()[index];
            for (int at = 0; at + 3 * channel.stride <= triangles.size; at += 3 * channel.stride) {
                for (int corner = 0; corner < 3; corner++) {
                    corners[corner] = Arrays.copyOfRange(triangles.items, at + corner * channel.stride,
                          at + (corner + 1) * channel.stride);
                    distance[corner] = channel.position(corners[corner], a).dot(normal) - offset;
                }
                clip(channel, corners, distance, 1, front.triangles()[index]);
                clip(channel, corners, distance, -1, back.triangles()[index]);
                List<float[]> crossing = new ArrayList<>(2);
                for (int corner = 0; corner < 3; corner++) {
                    int other = (corner + 1) % 3;
                    if (distance[corner] == 0) { crossing.add(corners[corner]); }
                    if (distance[corner] * distance[other] < 0) {
                        crossing.add(cross(channel, corners[corner], distance[corner], corners[other], distance[other]));
                    }
                }
                if (crossing.size() == 2) {
                    channel.position(crossing.get(0), a);
                    channel.position(crossing.get(1), b);
                    // Its face points out of the solid: the section runs along the plane's normal across it.
                    channel.position(corners[1], face).sub(corners[0][channel.position], corners[0][channel.position + 1],
                          corners[0][channel.position + 2]);
                    face.crs(channel.position(corners[2], side).sub(corners[0][channel.position],
                          corners[0][channel.position + 1], corners[0][channel.position + 2]));
                    side.set(normal).crs(face);
                    var start = new Vector3(a.dot(u), a.dot(v), 0);
                    var end = new Vector3(b.dot(u), b.dot(v), 0);
                    if ((end.x - start.x) * side.dot(u) + (end.y - start.y) * side.dot(v) < 0) {
                        section.add(new GpuCutout.Edge(end, start));
                    } else {
                        section.add(new GpuCutout.Edge(start, end));
                    }
                    if (sample == null && faces.sameLayout(channel.layout)) { sample = crossing.getFirst(); }
                }
            }
        }
        if (sample != null) {
            int index = channels.indexOf(faces);
            var origin = new Vector3(normal).scl(offset);
            var inward = new Vector3(normal).scl(-1);
            List<GpuCutout.Edge> closed = new ArrayList<>();
            for (List<Vector3> loop : GpuCutout.outlines(section, tolerance, true)) {
                for (int corner = 0; corner < loop.size(); corner++) {
                    closed.add(new GpuCutout.Edge(loop.get(corner), loop.get((corner + 1) % loop.size())));
                }
            }
            for (Vector3[] span : GpuCutout.fillNonZero(closed)) {
                var at = new Vector3[4];
                for (int corner = 0; corner < 4; corner++) {
                    at[corner] = new Vector3(origin).mulAdd(u, span[corner].x).mulAdd(v, span[corner].y);
                }
                FloatArray frontCaps = front.triangles()[index], backCaps = back.triangles()[index];
                cap(faces, sample, at[0], at[1], at[2], inward, frontCaps);
                cap(faces, sample, at[0], at[2], at[3], inward, frontCaps);
                cap(faces, sample, at[0], at[1], at[2], normal, backCaps);
                cap(faces, sample, at[0], at[2], at[3], normal, backCaps);
            }
        }
        if (front.drawn()) { result.add(front); }
        if (back.drawn()) { result.add(back); }
    }

    /**
     * Where the edge from {@code a} to {@code b} crosses the plane, always worked out from its end behind the plane,
     * so the two triangles sharing the edge agree exactly and the pieces stay closed for the next cut.
     */
    private static float[] cross(Channel channel, float[] a, float aDistance, float[] b, float bDistance) {
        return aDistance < bDistance ? channel.lerp(a, b, aDistance / (aDistance - bDistance))
              : channel.lerp(b, a, bDistance / (bDistance - aDistance));
    }

    /** Sutherland-Hodgman against one side of the plane ({@code sign} 1 its front, -1 its back), as a triangle fan. */
    private static void clip(Channel channel, float[][] corners, float[] distance, float sign, FloatArray result) {
        List<float[]> polygon = new ArrayList<>(4);
        for (int corner = 0; corner < 3; corner++) {
            int other = (corner + 1) % 3;
            if (distance[corner] * sign >= 0) { polygon.add(corners[corner]); }
            if (distance[corner] * distance[other] < 0) {
                polygon.add(cross(channel, corners[corner], distance[corner], corners[other], distance[other]));
            }
        }
        for (int corner = 1; corner + 1 < polygon.size(); corner++) {
            channel.add(result, polygon.getFirst(), polygon.get(corner), polygon.get(corner + 1));
        }
    }

    /** Cross sections keep the sampled wall colour, with new normals facing away from each piece. */
    private static void cap(Channel channel, float[] sample, Vector3 a, Vector3 b, Vector3 c, Vector3 facing,
          FloatArray result) {
        var corners = new float[3][];
        Vector3[] points = new Vector3(b).sub(a).crs(new Vector3(c).sub(a)).dot(facing) >= 0
              ? new Vector3[] { a, b, c } : new Vector3[] { a, c, b };
        for (int corner = 0; corner < 3; corner++) {
            float[] vertex = corners[corner] = sample.clone();
            vertex[channel.position] = points[corner].x;
            vertex[channel.position + 1] = points[corner].y;
            vertex[channel.position + 2] = points[corner].z;
            if (channel.normal >= 0) {
                vertex[channel.normal] = facing.x;
                vertex[channel.normal + 1] = facing.y;
                vertex[channel.normal + 2] = facing.z;
            }
        }
        channel.add(result, corners[0], corners[1], corners[2]);
    }

    /** Pack every piece of a channel into one stream. Each child draws its own range. */
    private static UnitPose.Joint model(String id, List<Channel> channels, List<Piece> pieces) {
        var root = new UnitPose.Joint(id);
        for (int index = 0; index < pieces.size(); index++) {
            var node = new UnitPose.Joint(PIECE + index);
            root.addChild(node);
        }
        for (int index = 0; index < channels.size(); index++) {
            Channel channel = channels.get(index);
            int size = 0;
            for (Piece piece : pieces) { size += piece.triangles()[index].size; }
            if (size == 0) { continue; }
            float[] vertices = new float[size];
            int offset = 0;
            for (Piece piece : pieces) {
                var part = piece.triangles()[index];
                System.arraycopy(part.items, 0, vertices, offset, part.size);
                offset += part.size;
            }
            var mesh = new UnitGeometry(vertices, new short[0], channel.stride, channel.position, channel.normal,
                  channel.layout.uv(), channel.layout.color());
            int first = 0;
            for (int piece = 0; piece < pieces.size(); piece++) {
                int length = pieces.get(piece).triangles()[index].size / channel.stride;
                if (length > 0) {
                    var range = new UnitGeometry.Range(mesh, first, length);
                    root.children.get(piece).parts.add(new UnitPose.Part(range, channel.material));
                }
                first += length;
            }
        }
        return root;
    }

    /**
     * The piece's outermost points along the volume's directions and its cuts, and one point of its surface in each cell
     * of a {@link #SURFACE_CELLS}-cubed grid over its bounds that the surface crosses: a rock under the middle of a face
     * holds the piece up rather than pass through it.
     */
    private static List<Vector3> supports(List<Channel> channels, Piece piece) {
        List<Vector3> directions = new ArrayList<>(AXES);
        directions.addAll(piece.cuts());
        Set<Vector3> supports = new LinkedHashSet<>();
        var point = new Vector3();
        var bounds = new BoundingBox().inf();
        // One pass over the vertices for every direction: where each one's lowest and highest vertex lies.
        int count = directions.size();
        float[] x = new float[count], y = new float[count], z = new float[count];
        for (int direction = 0; direction < count; direction++) {
            x[direction] = directions.get(direction).x;
            y[direction] = directions.get(direction).y;
            z[direction] = directions.get(direction).z;
        }
        float[] low = new float[count], high = new float[count];
        int[] lowChannel = new int[count], lowAt = new int[count], highChannel = new int[count], highAt = new int[count];
        Arrays.fill(low, Float.POSITIVE_INFINITY);
        Arrays.fill(high, Float.NEGATIVE_INFINITY);
        for (int index = 0; index < channels.size(); index++) {
            var channel = channels.get(index);
            FloatArray triangles = piece.triangles()[index];
            for (int at = 0; at < triangles.size; at += channel.stride) {
                channel.position(triangles.items, at, point);
                for (int direction = 0; direction < count; direction++) {
                    float along = point.x * x[direction] + point.y * y[direction] + point.z * z[direction];
                    if (along < low[direction]) {
                        low[direction] = along;
                        lowChannel[direction] = index;
                        lowAt[direction] = at;
                    }
                    if (along > high[direction]) {
                        high[direction] = along;
                        highChannel[direction] = index;
                        highAt[direction] = at;
                    }
                }
            }
        }
        if (low[0] == Float.POSITIVE_INFINITY) { return List.of(); }
        for (int direction = 0; direction < count; direction++) {
            var lowest = channels.get(lowChannel[direction])
                  .position(piece.triangles()[lowChannel[direction]].items, lowAt[direction], new Vector3());
            var highest = channels.get(highChannel[direction])
                  .position(piece.triangles()[highChannel[direction]].items, highAt[direction], new Vector3());
            supports.add(lowest);
            supports.add(highest);
            bounds.ext(lowest).ext(highest);
        }
        var size = bounds.getDimensions(new Vector3());
        boolean[] cells = new boolean[SURFACE_CELLS * SURFACE_CELLS * SURFACE_CELLS];
        var a = new Vector3();
        var b = new Vector3();
        var c = new Vector3();
        for (int index = 0; index < channels.size(); index++) {
            var channel = channels.get(index);
            FloatArray triangles = piece.triangles()[index];
            for (int at = 0; at + 3 * channel.stride <= triangles.size; at += 3 * channel.stride) {
                channel.position(triangles.items, at, a);
                channel.position(triangles.items, at + channel.stride, b);
                channel.position(triangles.items, at + 2 * channel.stride, c);
                b.sub(a);
                c.sub(a);
                // Samples at most a cell apart across the triangle.
                int steps = Math.max(1, (int) Math.ceil(Math.max(span(b, size), Math.max(span(c, size),
                      span(point.set(c).sub(b), size))) * SURFACE_CELLS));
                for (int i = 0; i <= steps; i++) {
                    for (int j = 0; i + j <= steps; j++) {
                        point.set(a).mulAdd(b, (float) i / steps).mulAdd(c, (float) j / steps);
                        int cell = cell(point, bounds.min, size);
                        if (!cells[cell]) {
                            cells[cell] = true;
                            supports.add(new Vector3(point));
                        }
                    }
                }
            }
        }
        return List.copyOf(supports);
    }

    /** The largest share of the piece's bounds {@code size} that {@code edge} spans along any axis. */
    private static float span(Vector3 edge, Vector3 size) {
        return Math.max(share(edge.x, size.x), Math.max(share(edge.y, size.y), share(edge.z, size.z)));
    }

    private static float share(float length, float size) {
        return size > 0 ? Math.abs(length) / size : 0;
    }

    /** The {@link #SURFACE_CELLS}-cubed grid cell over bounds from {@code min} of {@code size} that holds {@code point}. */
    private static int cell(Vector3 point, Vector3 min, Vector3 size) {
        return (column(point.x - min.x, size.x) * SURFACE_CELLS + column(point.y - min.y, size.y)) * SURFACE_CELLS
              + column(point.z - min.z, size.z);
    }

    private static int column(float offset, float size) {
        return size > 0 ? Math.clamp((int) (offset / size * SURFACE_CELLS), 0, SURFACE_CELLS - 1) : 0;
    }

    /** The box's size along a direction. */
    private static float extent(BoundingBox box, Vector3 direction) {
        return Math.abs(direction.x) * box.getWidth() + Math.abs(direction.y) * box.getHeight()
              + Math.abs(direction.z) * box.getDepth();
    }
}
