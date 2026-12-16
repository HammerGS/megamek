/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.badlogic.gdx.math.Intersector;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** Projects an impact once onto nearby receivers. Each signed projection owns one mask per occupied world cell. */
final class GpuScarPainter {
    record Key(GpuSurfaceScars.Receiver receiver, int axis, int x, int y, int z) { }

    interface Triangles {
        GpuSurfaceScars.Receiver receiver();
        int size();
        Vector3 point(int index, Vector3 out);
        default void painted(Key key) { }
    }

    private static final int MAX_PENDING = 64;
    private final GpuGroundDamage damage;
    private final ArrayDeque<GpuGroundDamage.Impact> pending = new ArrayDeque<>();
    private final Map<Key, GpuGroundDamage.Tile> tiles = new HashMap<>();

    GpuScarPainter(GpuGroundDamage damage) { this.damage = damage; }

    Map<Key, GpuGroundDamage.Tile> tiles() { return tiles; }
    boolean pending() { return !pending.isEmpty(); }
    void clear() { pending.clear(); tiles.clear(); }

    void add(GpuGroundDamage.Impact impact) {
        if (pending.size() == MAX_PENDING) { pending.removeFirst(); }
        // The effects pass reuses both vectors before this queue is drained.
        pending.addLast(new GpuGroundDamage.Impact(impact.attack(), impact.key(), impact.origin().cpy(),
              impact.point().cpy(), impact.effect(), impact.shot()));
    }

    void prepare(BiFunction<Vector3, Float, List<? extends Triangles>> sources) {
        for (int i = 0; i < 2 && !pending.isEmpty(); i++) {
            var impact = pending.removeFirst();
            paint(impact, sources.apply(impact.point(), impact.radius()));
        }
    }

    private static Vector3 normal(GpuGroundDamage.Impact impact, List<? extends Triangles> receivers) {
        var contact = impact.attack().landscapeContact(impact.point());
        if (contact != null && contact.surface().face() != null) {
            var face = contact.surface().face();
            return face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a())).nor();
        }
        var a = new Vector3(); var b = new Vector3(); var c = new Vector3();
        var candidate = new Vector3(); var delta = new Vector3(); var normal = new Vector3();
        float nearest = Float.POSITIVE_INFINITY;
        for (var mesh : receivers) {
            for (int i = 0; i < mesh.size(); i += 3) {
                mesh.point(i, a); mesh.point(i + 1, b); mesh.point(i + 2, c);
                candidate.set(b).sub(a).crs(c.x - a.x, c.y - a.y, c.z - a.z).nor();
                if (candidate.isZero()) { continue; }
                float distance = Math.abs(candidate.dot(delta.set(impact.point()).sub(a)));
                if (distance < nearest && Intersector.isPointInTriangle(impact.point(), a, b, c)) {
                    nearest = distance;
                    normal.set(candidate);
                }
            }
        }
        return normal;
    }

    private void paint(GpuGroundDamage.Impact impact, List<? extends Triangles> receivers) {
        var normal = normal(impact, receivers);
        if (normal.isZero()) { return; }
        var style = impact.style(normal);
        float radius = impact.radius(style);
        var brush = damage.brush(style, radius, impact.strength(), impact.key().hashCode());
        if (brush == null) { return; }
        Vector3 along = impact.incoming();
        along.mulAdd(normal, -along.dot(normal));
        if (along.len2() < .000001f) { along = new Vector3(0, 0, 1).crs(normal); }
        if (along.len2() < .000001f) { along.set(1, 0, 0); }
        along.nor();
        Vector3 across = normal.cpy().crs(along).nor();
        float size = damage.tileWorldSize();
        Map<Key, BitSet> painted = new HashMap<>();
        var a = new Vector3(); var b = new Vector3(); var c = new Vector3(); var facing = new Vector3();
        var bounds = new BoundingBox();
        for (var mesh : receivers) {
            var owner = mesh.receiver().owner();
            for (int i = 0; i < mesh.size(); i += 3) {
                mesh.point(i, a); mesh.point(i + 1, b); mesh.point(i + 2, c);
                bounds.inf().ext(a).ext(b).ext(c);
                var center = impact.point();
                if (bounds.min.x > center.x + radius || bounds.max.x < center.x - radius
                      || bounds.min.y > center.y + radius || bounds.max.y < center.y - radius
                      || bounds.min.z > center.z + radius || bounds.max.z < center.z - radius) { continue; }
                facing.set(b).sub(a).crs(c.x - a.x, c.y - a.y, c.z - a.z).nor();
                if (facing.dot(normal) < .15f) { continue; }
                int axis = axis(facing);
                for (int x = cell(Math.max(bounds.min.x, center.x - radius), size); x <= cell(Math.min(bounds.max.x, center.x + radius), size); x++) {
                    for (int y = cell(Math.max(bounds.min.y, center.y - radius), size); y <= cell(Math.min(bounds.max.y, center.y + radius), size); y++) {
                        for (int z = cell(Math.max(bounds.min.z, center.z - radius), size); z <= cell(Math.min(bounds.max.z, center.z + radius), size); z++) {
                            var key = new Key(owner, axis, x, y, z);
                            BitSet written = painted.computeIfAbsent(key, ignored -> new BitSet());
                            raster(key, a, b, c, center, along, across, normal, radius, brush, written);
                            if (tiles.containsKey(key)) { mesh.painted(key); }
                        }
                    }
                }
            }
        }
        painted.forEach((key, written) -> { if (!written.isEmpty()) { damage.changed(tiles.get(key)); } });
    }

    private void raster(Key key, Vector3 a, Vector3 b, Vector3 c, Vector3 center, Vector3 along, Vector3 across,
          Vector3 normal, float radius, GpuGroundDamage.Brush brush, BitSet written) {
        int axis = key.axis() % 3;
        float size = damage.tileWorldSize(), density = GpuGroundDamage.TILE_INTERIOR / size;
        Vector3 base = new Vector3(key.x() * size, key.y() * size, key.z() * size);
        float au = u(a, axis), av = v(a, axis), bu = u(b, axis), bv = v(b, axis), cu = u(c, axis), cv = v(c, axis);
        float determinant = (bv - cv) * (au - cu) + (cu - bu) * (av - cv);
        if (Math.abs(determinant) < .000001f) { return; }
        int border = GpuGroundDamage.TILE_BORDER, maximum = GpuGroundDamage.TILE_SIZE - 1;
        // The neighbouring projection needs valid filter samples beyond the shared triangle edge too.
        float padding = 2 / density / Math.abs(determinant);
        float padA = padding * (float) Math.hypot(bu - cu, bv - cv);
        float padB = padding * (float) Math.hypot(cu - au, cv - av);
        float padC = padding * (float) Math.hypot(au - bu, av - bv);
        int x0 = Math.max(0, (int) Math.floor((Math.min(au, Math.min(bu, cu)) - u(base, axis)) * density) + border - 2);
        int x1 = Math.min(maximum, (int) Math.ceil((Math.max(au, Math.max(bu, cu)) - u(base, axis)) * density) + border + 2);
        int y0 = Math.max(0, (int) Math.floor((Math.min(av, Math.min(bv, cv)) - v(base, axis)) * density) + border - 2);
        int y1 = Math.min(maximum, (int) Math.ceil((Math.max(av, Math.max(bv, cv)) - v(base, axis)) * density) + border + 2);
        var image = tiles.get(key);
        Vector3 world = new Vector3(), delta = new Vector3();
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
            int index = y * GpuGroundDamage.TILE_SIZE + x;
            if (written.get(index)) { continue; }
            float pu = u(base, axis) + (x - border + .5f) / density, pv = v(base, axis) + (y - border + .5f) / density;
            float wa = ((bv - cv) * (pu - cu) + (cu - bu) * (pv - cv)) / determinant;
            float wb = ((cv - av) * (pu - cu) + (au - cu) * (pv - cv)) / determinant, wc = 1 - wa - wb;
            if (wa < -padA || wb < -padB || wc < -padC) { continue; }
            world.set(a).scl(wa).mulAdd(b, wb).mulAdd(c, wc);
            float depth = component(world, axis) - component(base, axis);
            // The normal-axis cell also needs a filtering border where a deformed wall crosses it.
            if (depth < -border / density || depth > size + border / density) { continue; }
            delta.set(world).sub(center);
            if (Math.abs(delta.dot(normal)) > radius) { continue; }
            int sample = brush.sample(delta.dot(along) / radius, delta.dot(across) / (radius * brush.aspect()));
            if ((sample >>> 24) * brush.strength() < 1) { continue; }
            if (image == null) {
                image = damage.surfaceTile();
                if (image == null) { return; }
                tiles.put(key, image);
            }
            GpuGroundDamage.blend(image, x, y, sample, brush.strength());
            written.set(index);
        }
    }

    static int axis(Vector3 normal) {
        int axis = Math.abs(normal.x) >= Math.abs(normal.y) && Math.abs(normal.x) >= Math.abs(normal.z) ? 0
              : Math.abs(normal.y) >= Math.abs(normal.z) ? 1 : 2;
        return axis + (component(normal, axis) < 0 ? 3 : 0);
    }
    private static int cell(float coordinate, float size) { return (int) Math.floor(coordinate / size); }
    static float component(Vector3 point, int axis) { return axis == 0 ? point.x : axis == 1 ? point.y : point.z; }
    static float u(Vector3 point, int axis) { return axis == 0 ? point.y : point.x; }
    static float v(Vector3 point, int axis) { return axis == 2 ? point.y : point.z; }
}
