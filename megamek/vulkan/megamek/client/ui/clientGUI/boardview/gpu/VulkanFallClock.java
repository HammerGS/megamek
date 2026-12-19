/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import megamek.common.NuclearDetonation;
import megamek.common.board.Coords;
import megamek.common.board.RailRoute;

/** Contact times belong to the playback, independent of which terrain revision the loader is preparing. */
final class VulkanFallClock {
    /** A null tree identifies the structure at this address. A grove can lose only some of its trees. */
    record Key(Coords at, BoardScene.Feature tree) { }

    record Start(double time, BoardScene.TileTransition.Collapse collapse, Coords from, float strength,
          float slowness, boolean burst, double cleared) {
        Start clearedAt(double now) { return new Start(time, collapse, from, strength, slowness, burst, now); }

        /** Supply the shared closed-form motion with a local origin in time to retain sub-frame precision. */
        void fill(float[] slot, Key key, float floor, float roof, float gravity) {
            var middle = BoardGeometry.center(key.at(), 0);
            var push = new Vector2();
            int flags = 0;
            if (collapse != null) {
                flags = FallForm.push(collapse, middle, roof, strength, push);
            } else if (from != null) {
                push.set(middle.x - BoardGeometry.centerX(from), middle.y - BoardGeometry.centerY(from));
                if (push.isZero(.001f)) { push.set(1, 0); }
                push.nor();
            }
            boolean shatter = burst || key.tree() != null && !BoardWind.sways(key.tree().asset());
            if (shatter) { flags |= FallForm.BURST; }
            if (slowness > 0) {
                flags |= FallForm.BLAST;
                slot[9] = BoardGeometry.centerX(from);
                slot[10] = BoardGeometry.centerY(from);
                slot[11] = slowness;
                slot[0] = -slowness * Vector2.dst(middle.x, middle.y, slot[9], slot[10]);
            }
            slot[1] = flags;
            slot[2] = push.x;
            slot[3] = push.y;
            slot[4] = middle.x;
            slot[5] = middle.y;
            slot[6] = floor;
            slot[7] = roof;
            float span = BoardGeometry.height() * slowness;
            float settle = key.tree() != null && !shatter ? FallForm.TREE_FALL_SECONDS
                  : FallForm.settleTime(roof - floor, gravity, shatter);
            slot[8] = Math.max(span + settle, (float) (cleared - time)) + FallForm.REST_SECONDS;
        }
    }

    private final Map<Key, Start> started = new HashMap<>();
    private final Set<Coords> condemned = new HashSet<>();
    private BoardScene.TileTransition transition;
    private List<BoardScene.Tile> source, hidden;
    private double clock, prune;

    double seconds() { return clock; }
    Start get(Key key) { return started.get(key); }

    void clear() {
        clock = prune = 0;
        transition = null;
        source = hidden = null;
        started.clear();
        condemned.clear();
    }

    void advance(double seconds, BoardScene.TileTransition change, float progress) {
        if (seconds > 0 && (change == null || progress > 0 || change.collapses().isEmpty())) {
            clock += seconds;
            if (!started.isEmpty() && clock >= prune) {
                started.values().removeIf(start -> clock - Math.max(start.time(), start.cleared()) > FallForm.MAX_DURATION);
                prune = clock + 1;
            }
        }
        if (change == transition) { return; }
        transition = change;
        if (change == null || change.collapses().isEmpty()) { return; }
        var first = FallForm.first(change);
        for (var fall : change.collapses()) {
            if (!condemned.contains(fall.coords())) {
                started.putIfAbsent(new Key(fall.coords(), null),
                      new Start(clock + FallForm.delay(first, fall.coords()), fall, null, 0, 0, false, clock));
            }
        }
    }

    void broken(BoardScene.SceneUpdate hit) {
        if (hit.hit() == null || hit.hit().from() == null) { return; }
        var origin = hit.hit().from().coords();
        var event = new Start(clock, null, origin, 0, 0, true, clock);
        for (var grove : hit.broken()) {
            for (var tree : grove.trees()) { started.putIfAbsent(new Key(grove.coords(), tree), event); }
        }
    }

    void strike(BoardScene.Detonation event) {
        if (event.collapses().isEmpty() && event.felled().isEmpty()) { return; }
        var result = event.result();
        float radius = GpuArtilleryBlast.nuclearRadius(result.stats());
        for (var fall : event.collapses()) {
            if (condemned.add(fall.coords())) {
                source = hidden = null;
                started.putIfAbsent(new Key(fall.coords(), null), front(result, fall.coords(), radius, fall));
            }
        }
        for (var grove : event.felled()) {
            var start = front(result, grove.coords(), radius, null);
            for (var tree : grove.trees()) { started.putIfAbsent(new Key(grove.coords(), tree), start); }
        }
    }

    private Start front(NuclearDetonation strike, Coords at, float radius, BoardScene.TileTransition.Collapse fall) {
        Coords origin = strike.coords();
        float distance = Vector2.dst(BoardGeometry.centerX(origin), BoardGeometry.centerY(origin),
              BoardGeometry.centerX(at), BoardGeometry.centerY(at));
        float speed = GpuArtilleryBlast.SECONDS_PER_PLAYBACK;
        float near = 1 - MathUtils.clamp(distance / radius, 0, 1);
        boolean explosion = strike.kind() == NuclearDetonation.Kind.EXPLOSION;
        boolean burst = explosion && fall != null && fall.before().cover().structure() == BoardScene.Cover.FUEL_TANK;
        return new Start(clock + GpuArtilleryBlast.shockArrival(distance, radius) / speed, fall, origin,
              explosion ? 0 : 1 + 3 * near * near, GpuArtilleryBlast.shockSlowness(distance, radius) / speed, burst,
              fall == null ? clock : Double.POSITIVE_INFINITY);
    }

    /** A strike can condemn a building before its rules checkpoint at phase end. Retain its original footing. */
    BoardScene present(BoardScene scene) {
        if (condemned.isEmpty()) { return scene; }
        if (source != scene.tiles()) {
            source = scene.tiles();
            var tiles = new ArrayList<>(source);
            condemned.removeIf(at -> {
                var tile = scene.tile(at);
                if (tile == null || !BoardScene.TileTransition.structure(tile)) {
                    // Keep settled fragments at rest until the gameplay checkpoint supplies real rubble.
                    started.computeIfPresent(new Key(at, null), (key, start) -> start.clearedAt(clock));
                    return true;
                }
                var standing = tile.features().stream().filter(f -> f.kind() != BoardScene.FeatureKind.BUILDING
                      && f.kind() != BoardScene.FeatureKind.FUEL_TANK && !"bridge".equals(f.asset())
                      && !(BoardRail.route(f) && RailRoute.onDeck(f.decoration()))).toList();
                tiles.set(VulkanScene.id(scene, at) - 1, tile.withStanding(standing));
                return false;
            });
            hidden = condemned.isEmpty() ? source : List.copyOf(tiles);
        }
        return scene.withTerrain(hidden, scene.ground());
    }
}
