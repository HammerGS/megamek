/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.math.Vector2;

/** Visual currents inferred from connected surface elevations. Never supplies game movement or terrain rules. */
final class BoardFlow {
    private static final int WATERFALL_APPROACH_HEXES = 3;
    static final float LAVA_SPEED = .025f;

    /** Texture displacement per second; zero leaves the authored surface animation in place. */
    record Current(float u, float v) {
        static final Current STILL = new Current(0, 0);
    }

    private BoardFlow() { }

    static Map<Coords, Current> calculate(BoardScene scene) {
        Map<Coords, List<BoardScene.Tile>> neighbors = new HashMap<>();
        Set<Coords> lakes = new HashSet<>();
        Map<Coords, BoardScene.Tile> cooling = new HashMap<>();
        for (BoardScene.Tile tile : scene.tiles()) {
            if (!tile.liquid().present() || tile.frozen()) { continue; }
            List<BoardScene.Tile> adjacent = new ArrayList<>();
            for (int direction = 0; direction < 6; direction++) {
                BoardScene.Tile neighbor = scene.tile(tile.coords().translated(direction));
                if (neighbor != null && !neighbor.frozen() && tile.joins(neighbor, direction)) {
                    adjacent.add(neighbor);
                } else if (tile.liquid().molten() && BoardRelief.quenches(scene, tile, neighbor, direction)) {
                    // One sink per terminal tile here. The field resolves each exposed face independently.
                    cooling.putIfAbsent(tile.coords(), neighbor);
                }
            }
            neighbors.put(tile.coords(), adjacent);
        }
        // Water open on five or more sides at its own level is a lake's body, and so is the water beside it. A river
        // stays open on fewer sides, even where it widens to two hexes or runs through shallows: it keeps its current.
        for (var entry : neighbors.entrySet()) {
            int elevation = scene.tile(entry.getKey()).elevation();
            List<BoardScene.Tile> level = entry.getValue().stream()
                  .filter(other -> other.elevation() == elevation).toList();
            if (level.size() < 5) { continue; }
            lakes.add(entry.getKey());
            level.forEach(other -> lakes.add(other.coords()));
        }
        Map<Coords, Coords> downstream = new HashMap<>();
        Map<Coords, Vector2> balanced = new HashMap<>();
        Set<Coords> visited = new HashSet<>();
        for (BoardScene.Tile start : scene.tiles()) {
            if (!neighbors.containsKey(start.coords()) || !visited.add(start.coords())) { continue; }
            List<BoardScene.Tile> plateau = new ArrayList<>();
            ArrayDeque<BoardScene.Tile> pending = new ArrayDeque<>();
            pending.add(start);
            while (!pending.isEmpty()) {
                BoardScene.Tile tile = pending.removeFirst();
                plateau.add(tile);
                for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                    if (neighbor.elevation() == start.elevation() && visited.add(neighbor.coords())) { pending.add(neighbor); }
                }
            }
            Map<Coords, Integer> distance = new HashMap<>();
            List<BoardScene.Tile> inlets = new ArrayList<>();
            List<BoardScene.Tile> boundary = new ArrayList<>();
            boolean openEnd = false;
            for (BoardScene.Tile tile : plateau) {
                BoardScene.Tile lowest = null;
                boolean hasInlet = false;
                for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                    hasInlet |= neighbor.elevation() > tile.elevation();
                    if (neighbor.elevation() < tile.elevation() && (lowest == null || neighbor.elevation() < lowest.elevation())) {
                        lowest = neighbor;
                    }
                }
                if (hasInlet) { inlets.add(tile); }
                if (lowest == null) { lowest = cooling.get(tile.coords()); }
                if (lowest != null) {
                    downstream.put(tile.coords(), lowest.coords());
                    distance.put(tile.coords(), 0);
                    pending.add(tile);
                }
                if (edge(scene, tile.coords())) {
                    boundary.add(tile);
                    openEnd |= !hasInlet && lowest == null;
                }
            }
            List<List<BoardScene.Tile>> mouths = mouths(boundary);
            List<BoardScene.Tile> authored = authored(scene, plateau, mouths, neighbors);
            // A descent and a map opening are both ends of a river, even on a wide reach.
            // The open end supplies the approach or drains the pool below the fall.
            boolean openReach = openEnd && (!inlets.isEmpty() || !pending.isEmpty());
            if (openReach || authored != null || river(scene, plateau, mouths, neighbors)) {
                plateau.forEach(tile -> lakes.remove(tile.coords()));
            }
            // Height is the first source of direction. Carry an incoming descent along every branch of its flat
            // receiving reach; routing everything back from one outlet instead turns the other arms into sources.
            if (!inlets.isEmpty()) {
                distance.clear();
                spreadFromInlets(scene, plateau, inlets, neighbors, downstream, lakes, distance);
                balanceFlow(scene, plateau, neighbors, downstream, distance, true, balanced);
                continue;
            }
            // With no height evidence, a narrow river entering at the map edge feeds a wider lake/ocean, and the open
            // lake body keeps its local waves, not a drift. Only that river runs: the lake's other margins, a sea's
            // bays, stay still.
            Set<Coords> arms = pending.isEmpty() ? arms(mouths, neighbors, lakes) : Set.of();
            if (!arms.isEmpty()) {
                for (BoardScene.Tile tile : plateau) {
                    if (lakes.contains(tile.coords())) {
                        distance.put(tile.coords(), 0);
                        pending.add(tile);
                    } else if (!arms.contains(tile.coords())) {
                        distance.put(tile.coords(), 0);
                    }
                }
            }
            // A level river with nothing else to go by runs towards the mouth its author chose, or else the one on the
            // lowest ground.
            if (pending.isEmpty() && plateau.stream().noneMatch(tile -> lakes.contains(tile.coords()))) {
                for (BoardScene.Tile outlet : authored != null ? authored : outlet(scene, mouths)) {
                    distance.put(outlet.coords(), 0);
                    pending.add(outlet);
                    for (int direction = 0; direction < 6; direction++) {
                        Coords outside = outlet.coords().translated(direction);
                        if (scene.tile(outside) == null) { downstream.put(outlet.coords(), outside); break; }
                    }
                }
            }
            while (!pending.isEmpty()) {
                BoardScene.Tile tile = pending.removeFirst();
                for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                    if (neighbor.elevation() == tile.elevation() && !distance.containsKey(neighbor.coords())) {
                        distance.put(neighbor.coords(), distance.get(tile.coords()) + 1);
                        downstream.put(neighbor.coords(), tile.coords());
                        pending.add(neighbor);
                    }
                }
            }
            if (!boundary.isEmpty() && distance.size() == plateau.size()
                  && plateau.stream().noneMatch(tile -> lakes.contains(tile.coords()))) {
                balanceFlow(scene, plateau, neighbors, downstream, distance, false, balanced);
            }
        }
        Map<Coords, Current> result = new HashMap<>();
        for (var entry : neighbors.entrySet()) {
            Coords at = entry.getKey(), next = downstream.get(at);
            Vector2 flow = balanced.get(at);
            if (flow == null && next == null) { continue; }
            var tile = scene.tile(at);
            if (flow == null) {
                BoardScene.Tile target = scene.tile(next);
                if (lakes.contains(at) && (target == null || target.elevation() == tile.elevation())) { continue; }
                flow = direction(at, next);
                Vector2 incoming = new Vector2();
                for (var neighbor : entry.getValue()) {
                    if (at.equals(downstream.get(neighbor.coords()))) { incoming.add(direction(neighbor.coords(), at)); }
                }
                if (!incoming.isZero()) { flow.add(incoming.nor()).nor(); }
                // A closed river head runs slowly. An opening at the board edge runs into the hex beyond.
                if (entry.getValue().size() <= 1 && !edge(scene, at)) { flow.scl(.4f); }
            }
            float speed = baseSpeed(tile) * waterfallSpeed(scene, tile, downstream, lakes);
            // UV V points toward world -Y. Offsetting against the velocity moves the painted features downstream.
            result.put(at, new Current(-flow.x * speed, flow.y * speed * BoardGeometry.width() / BoardGeometry.height()));
        }
        return Collections.unmodifiableMap(result);
    }

    private static void spreadFromInlets(BoardScene scene, List<BoardScene.Tile> plateau,
          List<BoardScene.Tile> inlets, Map<Coords, List<BoardScene.Tile>> neighbors,
          Map<Coords, Coords> downstream, Set<Coords> lakes, Map<Coords, Integer> distance) {
        ArrayDeque<BoardScene.Tile> pending = new ArrayDeque<>(inlets);
        inlets.forEach(tile -> distance.put(tile.coords(), 0));
        while (!pending.isEmpty()) {
            BoardScene.Tile tile = pending.removeFirst();
            for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                if (neighbor.elevation() == tile.elevation() && !distance.containsKey(neighbor.coords())) {
                    distance.put(neighbor.coords(), distance.get(tile.coords()) + 1);
                    pending.add(neighbor);
                }
            }
        }
        for (BoardScene.Tile tile : plateau) {
            // Direct downhill outlets retain priority. The lake body can receive several inflows without acquiring
            // a single board-wide translation; isolated/closed pools are animated by their liquid's wave field.
            if (downstream.containsKey(tile.coords()) || lakes.contains(tile.coords())) { continue; }
            for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                if (neighbor.elevation() == tile.elevation()
                      && distance.get(neighbor.coords()) == distance.get(tile.coords()) + 1) {
                    downstream.put(tile.coords(), neighbor.coords());
                    break;
                }
            }
            // A fed branch may leave the board even when another branch has an on-board lower outlet. Closed tips
            // have no invented outlet through their banks and instead keep their local surface circulation.
            if (!downstream.containsKey(tile.coords()) && edge(scene, tile.coords()) && distance.get(tile.coords()) > 0) {
                for (int direction = 0; direction < 6; direction++) {
                    Coords outside = tile.coords().translated(direction);
                    if (scene.tile(outside) == null) { downstream.put(tile.coords(), outside); break; }
                }
            }
        }
    }

    /**
     * Steady viscous flow across a level reach between drops. Each open edge conducts in proportion to the
     * pressure difference. Balancing incoming and outgoing flux lets the current cross a wide basin and divide
     * between exits without choosing a single downstream neighbour. Solve once when the terrain changes.
     */
    private static void balanceFlow(BoardScene scene, List<BoardScene.Tile> plateau,
          Map<Coords, List<BoardScene.Tile>> neighbors, Map<Coords, Coords> downstream, Map<Coords, Integer> distance,
          boolean fromInlets, Map<Coords, Vector2> balanced) {
        // A simple channel has only one possible route. Retain its normal speed and waterfall approach.
        if (plateau.stream().noneMatch(tile -> neighbors.get(tile.coords()).size() > 2)) { return; }
        int level = plateau.getFirst().elevation();
        Map<Coords, Float> boundary = new HashMap<>();
        boolean drains = false;
        for (var tile : plateau) {
            Coords at = tile.coords(), next = downstream.get(at);
            if (next == null) { continue; }
            var target = scene.tile(next);
            boolean outlet = target == null || !tile.liquid().connects(target.liquid());
            if (outlet) { boundary.put(at, 0f); }
            else if (!fromInlets && edge(scene, at) && distance.get(at) > 0) { boundary.put(at, 1f); }
            drains |= outlet || target.elevation() < level;
        }
        if (!drains || (!fromInlets && !boundary.containsValue(1f))) { return; }
        // Leave the last hex of a fed blind arm still and let the arm run into it.
        for (var tile : plateau) {
            Coords at = tile.coords();
            if (neighbors.get(at).size() == 1 && !downstream.containsKey(at)) { boundary.put(at, 0f); }
        }

        // Unit pressure at inlets, zero at outlets. Start from the known routing distances so
        // even a long straight channel has a pressure gradient before the bounded relaxation passes.
        float span = Collections.max(distance.values()) + 2;
        Map<Coords, Float> pressure = new HashMap<>();
        distance.forEach((at, steps) -> {
            float fraction = (steps + 1) / span;
            pressure.put(at, fromInlets ? 1 - fraction : fraction);
        });
        for (int pass = 0; pass < 48; pass++) {
            float change = 0;
            for (var tile : plateau) {
                Coords at = tile.coords();
                var adjacent = neighbors.get(at);
                float sum = boundary.getOrDefault(at, 0f);
                for (var other : adjacent) {
                    sum += pressure.getOrDefault(other.coords(), other.elevation() > level ? 1f : 0f);
                }
                float next = sum / (adjacent.size() + (boundary.containsKey(at) ? 1 : 0));
                change = Math.max(change, Math.abs(next - pressure.put(at, next)));
            }
            if (change < .00001f) { break; }
        }

        for (var tile : plateau) {
            Coords at = tile.coords();
            Vector2 flux = new Vector2();
            for (var other : neighbors.get(at)) {
                float head = pressure.getOrDefault(other.coords(), other.elevation() > level ? 1f : 0f);
                // Gravity turns the velocity toward the descending faces before the lip.
                float pull = other.elevation() < level ? 1.6f : 1;
                flux.mulAdd(direction(at, other.coords()), (pressure.get(at) - head) * pull);
            }
            if (boundary.containsKey(at)) {
                if (!downstream.containsKey(at)) { continue; }
                // Continue the interior current across the cut in either direction. Choosing the first
                // missing hex as an outlet would turn every other column toward a diagonal.
                flux.scl(2);
            }
            if (flux.len2() < 1e-8f) { continue; }
            // A straight, single-hex channel contributes two equal edges. Limit extremes at constrictions.
            float flow = flux.len() * span * .5f;
            balanced.put(at, flux.nor().scl((float) Math.sqrt(2 * flow / (1 + flow))));
        }
    }

    /**
     * A narrow mouth can feed a lake. Check the entire opening first, since even a long stretch of coastline can
     * have only two neighbours per hex where the map cuts it off.
     */
    private static Set<Coords> arms(List<List<BoardScene.Tile>> mouths, Map<Coords, List<BoardScene.Tile>> neighbors,
          Set<Coords> lakes) {
        Set<Coords> arms = new HashSet<>();
        ArrayDeque<BoardScene.Tile> pending = new ArrayDeque<>();
        for (List<BoardScene.Tile> mouth : mouths) {
            if (mouth.size() >= 5) { continue; }
            for (BoardScene.Tile tile : mouth) {
                if (neighbors.get(tile.coords()).size() <= 2 && !lakes.contains(tile.coords()) && arms.add(tile.coords())) {
                    pending.add(tile);
                }
            }
        }
        while (!pending.isEmpty()) {
            BoardScene.Tile tile = pending.removeFirst();
            for (BoardScene.Tile neighbor : neighbors.get(tile.coords())) {
                if (neighbor.elevation() == tile.elevation() && !lakes.contains(neighbor.coords())
                      && arms.add(neighbor.coords())) { pending.add(neighbor); }
            }
        }
        return arms;
    }

    /** The plateau's mouths: its hexes at the board's edge, side by side. */
    private static List<List<BoardScene.Tile>> mouths(List<BoardScene.Tile> boundary) {
        List<List<BoardScene.Tile>> mouths = new ArrayList<>();
        Set<Coords> grouped = new HashSet<>();
        for (BoardScene.Tile start : boundary) {
            if (!grouped.add(start.coords())) { continue; }
            List<BoardScene.Tile> mouth = new ArrayList<>(List.of(start));
            for (int i = 0; i < mouth.size(); i++) {
                for (BoardScene.Tile other : boundary) {
                    if (other.coords().distance(mouth.get(i).coords()) == 1 && grouped.add(other.coords())) {
                        mouth.add(other);
                    }
                }
            }
            mouths.add(mouth);
        }
        return mouths;
    }

    /**
     * Level water that leaves the board by two or more mouths and is nowhere five hexes wide (no hex has water two
     * hexes around it on every side) is a river through and through, its pools and braids included.
     */
    private static boolean river(BoardScene scene, List<BoardScene.Tile> plateau, List<List<BoardScene.Tile>> mouths,
          Map<Coords, List<BoardScene.Tile>> neighbors) {
        if (mouths.size() < 2) { return false; }
        for (BoardScene.Tile tile : plateau) {
            boolean open = true;
            for (Coords near : tile.coords().allAtDistanceOrLess(2)) {
                open &= scene.tile(near) == null || neighbors.containsKey(near);
            }
            if (open) { return false; }
        }
        return true;
    }

    /**
     * The mouth an author's current runs to ({@link HexAppearance#current}): the one reached first from the hex that
     * current leaves into, without passing back through its own hex; a current that leaves the board names its own
     * mouth. Null when no hex of the plateau has one that leads to a mouth.
     */
    private static List<BoardScene.Tile> authored(BoardScene scene, List<BoardScene.Tile> plateau,
          List<List<BoardScene.Tile>> mouths, Map<Coords, List<BoardScene.Tile>> neighbors) {
        for (BoardScene.Tile tile : plateau) {
            int side = HexAppearance.current(tile.appearance());
            if (side < 0) { continue; }
            Coords next = tile.coords().translated(side);
            Coords start = scene.tile(next) == null ? tile.coords() : next;
            if (start == next && neighbors.get(tile.coords()).stream().noneMatch(
                  other -> other.coords().equals(next) && other.elevation() == tile.elevation())) { continue; }
            Set<Coords> seen = new HashSet<>(List.of(tile.coords(), start));
            ArrayDeque<Coords> pending = new ArrayDeque<>(List.of(start));
            while (!pending.isEmpty()) {
                Coords at = pending.removeFirst();
                for (List<BoardScene.Tile> mouth : mouths) {
                    if (mouth.stream().anyMatch(end -> end.coords().equals(at))) { return mouth; }
                }
                for (BoardScene.Tile neighbor : neighbors.get(at)) {
                    if (neighbor.elevation() == tile.elevation() && seen.add(neighbor.coords())) {
                        pending.add(neighbor.coords());
                    }
                }
            }
        }
        return null;
    }

    /** The mouth with the lowest land within two hexes; ties go to the south, then the east. */
    private static List<BoardScene.Tile> outlet(BoardScene scene, List<List<BoardScene.Tile>> mouths) {
        Comparator<Coords> southEast = Comparator.comparingInt(Coords::getY).thenComparingInt(Coords::getX);
        List<BoardScene.Tile> best = List.of();
        float lowest = Float.MAX_VALUE;
        Coords last = null;
        for (List<BoardScene.Tile> mouth : mouths) {
            float sum = 0;
            int count = 0;
            for (BoardScene.Tile other : scene.tiles()) {
                if (!other.liquid().present()
                      && mouth.stream().anyMatch(tile -> other.coords().distance(tile.coords()) <= 2)) {
                    sum += other.elevation();
                    count++;
                }
            }
            float land = count == 0 ? 0 : sum / count;
            Coords end = mouth.stream().map(BoardScene.Tile::coords).max(southEast).orElseThrow();
            if (land < lowest || land == lowest && southEast.compare(end, last) > 0) {
                best = mouth;
                lowest = land;
                last = end;
            }
        }
        return best;
    }

    /** Follow the connected stream, not straight-line proximity to an unrelated waterfall. */
    private static float waterfallSpeed(BoardScene scene, BoardScene.Tile tile, Map<Coords, Coords> downstream, Set<Coords> lakes) {
        for (int distance = 0; distance < WATERFALL_APPROACH_HEXES; distance++) {
            Coords next = downstream.get(tile.coords());
            BoardScene.Tile target = next == null ? null : scene.tile(next);
            if (target == null || !tile.liquid().connects(target.liquid())) { break; }
            int drop = tile.elevation() - target.elevation();
            if (drop > 0) {
                // Sloping streams gather whitewater on their descent, not over the level approach (BoardSurface).
                if (BoardSurface.waterSlope(tile, target)) { return 1; }
                // Bounded artistic acceleration, fading upstream over three hexes; no change to GIF timing.
                float proximity = 1 - distance / (float) WATERFALL_APPROACH_HEXES;
                return 1 + 1.25f * (float) Math.sqrt(Math.min(drop, 4)) * proximity;
            }
            if (lakes.contains(tile.coords())) { break; }
            tile = target;
        }
        return 1;
    }

    private static boolean edge(BoardScene scene, Coords coords) {
        return coords.getX() == 0 || coords.getX() == scene.width() - 1 || coords.getY() == 0
              || coords.getY() == scene.height() - 1;
    }

    static float baseSpeed(BoardScene.Tile tile) {
        return tile.liquid().molten() ? LAVA_SPEED : .10f + .04f * tile.liquid().rapids();
    }

    static Vector2 direction(Coords from, Coords to) {
        return new Vector2(BoardGeometry.centerX(to) - BoardGeometry.centerX(from),
              BoardGeometry.centerY(to) - BoardGeometry.centerY(from)).nor();
    }
}
