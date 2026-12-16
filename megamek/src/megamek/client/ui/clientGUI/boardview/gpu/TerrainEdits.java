/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;

/** Ground dependencies shared by the per-hex and whole-chunk builders. Read in the build's TerrainSettings scope. */
final class TerrainEdits {
    private TerrainEdits() { }

    static boolean sameBoard(BoardScene a, BoardScene b) {
        return a.boardId() == b.boardId() && a.width() == b.width() && a.height() == b.height();
    }

    static boolean sameSettings(TerrainSettings a, TerrainSettings b) {
        return a != null && a.geometry().sameTerrain(b.geometry()) && a.terrainRevision() == b.terrainRevision();
    }

    /** Whether a build from {@code next} would draw the same as {@code tiles} with the selected Classic mode. */
    static boolean sameTerrain(List<BoardScene.Tile> tiles, List<BoardScene.Tile> next, boolean columns) {
        if (tiles == next) { return true; }
        if (tiles == null || tiles.size() != next.size()) { return false; }
        for (int i = 0; i < tiles.size(); i++) {
            BoardScene.Tile before = tiles.get(i), after = next.get(i);
            if (!before.sameGeometry(after) || before.blackIce() != after.blackIce()
                  || columns && !sameColumnArt(before, after)) { return false; }
        }
        return true;
    }

    /** The art only a Classic build draws: the tileset ground and terrain sprites. */
    static boolean sameColumnArt(BoardScene.Tile a, BoardScene.Tile b) {
        return Objects.equals(a.tileset(), b.tileset()) && Objects.equals(a.tilesetScenery(), b.tilesetScenery());
    }

    /** Inputs to BoardFlow, including the land that determines a level river's outlet. */
    static boolean changesFlow(BoardScene scene, BoardScene.Tile before, BoardScene.Tile tile) {
        if (!before.coords().equals(tile.coords()) || !before.liquid().equals(tile.liquid())) { return true; }
        if (tile.liquid().present()) {
            return before.elevation() != tile.elevation() || before.frozen() != tile.frozen()
                  || HexAppearance.current(before.appearance()) != HexAppearance.current(tile.appearance());
        }
        if (before.elevation() == tile.elevation()) { return false; }
        // BoardFlow.outlet compares mean land elevations within two hexes of each unfrozen edge mouth.
        Coords at = tile.coords();
        int lastX = scene.width() - 1, lastY = scene.height() - 1;
        if (at.getX() > 2 && at.getX() < lastX - 2 && at.getY() > 2 && at.getY() < lastY - 2) { return false; }
        for (int x = Math.max(0, at.getX() - 2); x <= Math.min(lastX, at.getX() + 2); x++) {
            for (int y = Math.max(0, at.getY() - 2); y <= Math.min(lastY, at.getY() + 2); y++) {
                var mouth = scene.tile(x, y);
                if (mouth.liquid().present() && !mouth.frozen() && boundary(scene, mouth.coords())
                      && at.distance(x, y) <= 2) { return true; }
            }
        }
        return false;
    }

    /**
     * Chunks to prepare again after local edits, in chunk coordinates. An empty set keeps all geometry.
     * Null requests a full build when the edit needs the board-wide fit, flow or structure calculations.
     * The caller checks settings and rebuilds every layer in a changed chunk, including the planting and picking.
     */
    static Set<Coords> changedChunks(BoardScene before, BoardScene after, float previousFloor, float nextFloor) {
        if (before == null || !sameBoard(before, after)
              || before.ground().tiles() != before.tiles() || after.ground().tiles() != after.tiles()) {
            return null;
        }
        boolean floorChanged = previousFloor != nextFloor;
        if (!floorChanged && before.tiles() == after.tiles()) { return Set.of(); }

        Set<Coords> chunks = new HashSet<>();
        Set<Coords> affected = new HashSet<>();
        for (int i = 0; i < after.tiles().size(); i++) {
            var was = before.tiles().get(i);
            var tile = after.tiles().get(i);
            var at = tile.coords();
            if (floorChanged && boundary(after, at)) { addChunk(chunks, at); }
            if (was == tile || was.sameGeometry(tile) && was.blackIce() == tile.blackIce()
                  && was.cover().equals(tile.cover())) { continue; }
            if (!at.equals(was.coords()) || !local(was) || !local(tile)
                  || BoardConcrete.near(before, at) || BoardConcrete.near(after, at)) { return null; }
            dependents(before, after, at, reshapes(was, tile), affected, null);
        }
        // Test the dependency region, not the entire board or even the unchanged parts of its chunks.
        for (Coords at : affected) {
            var was = before.tile(at);
            var tile = after.tile(at);
            if (!local(was) || was != tile && !local(tile)) { return null; }
            addChunk(chunks, at);
        }
        return chunks;
    }

    private static void addChunk(Set<Coords> chunks, Coords at) {
        chunks.add(new Coords(at.getX() / TerrainLod.CHUNK_SIZE, at.getY() / TerrainLod.CHUNK_SIZE));
    }

    /**
     * A game keeps the original foundations as buildings come down. Compare those separately from the live
     * scenery. A new crater can also displace a distant pavement corner or change a bridge approach or outlet.
     * The emitting backend decides which sections it can retain.
     */
    static Set<Coords> gameTiles(BoardScene before, BoardScene after) {
        if (!sameBoard(before, after) || before.environment() != after.environment()) { return null; }
        if (before.tiles() == after.tiles() && before.ground() == after.ground()) { return Set.of(); }
        var from = before.groundScene();
        var to = after.groundScene();
        boolean sameGround = before.ground() == after.ground();
        var oldFit = sameGround ? null : BoardConcrete.of(from);
        var newFit = sameGround ? null : BoardConcrete.of(to);
        Set<Coords> affected = new HashSet<>();
        Set<Coords> objects = new HashSet<>();
        boolean flow = false;
        for (int i = 0; i < after.tiles().size(); i++) {
            var was = before.tiles().get(i);
            var tile = after.tiles().get(i);
            var at = tile.coords();
            if (!at.equals(was.coords())) { return null; }
            boolean fit = oldFit != newFit && !newFit.sameCorners(oldFit, at);
            boolean formed = !sameGround && !BoardGround.sameInputs(from.tiles().get(i), to.tiles().get(i));
            boolean bridge = (BoardBridge.feature(was) != null || BoardBridge.feature(tile) != null)
                  && !java.util.Objects.equals(BoardBridge.deck(before, was), BoardBridge.deck(after, tile));
            if (!fit && !formed && !bridge && (was == tile || was.sameGeometry(tile)
                  && was.blackIce() == tile.blackIce() && was.cover().equals(tile.cover()))) { continue; }
            flow |= changesFlow(after, was, tile);
            if (fit || formed || bridge || reshapes(was, tile)) {
                dependents(before, after, at, true, affected, null);
            } else {
                affected.add(at);
                dependents(before, after, at, false, objects, null);
            }
        }
        // A lost building can change connected walls, doors and neighbouring plant layouts. Its original
        // footing still shapes the street. Leave bare ground and road paint alone until the ground changes.
        for (var at : objects) {
            if (!after.tile(at).features().isEmpty()) { affected.add(at); }
        }
        if (flow) {
            // An outlet can reverse a remote stretch even when none of its banks changed.
            for (var tile : after.tiles()) {
                if (tile.liquid().present()) { affected.add(tile.coords()); }
            }
        }
        return affected;
    }

    /** A tree or stone is placed again on its support. Routes and authored objects can span other chunks. */
    private static boolean local(BoardScene.Tile tile) {
        return !tile.liquid().present() && natural(tile);
    }

    /** A remote stream can be retained across dry edits outside its dependency region. */
    static boolean natural(BoardScene.Tile tile) {
        if (tile.frozen() || tile.ultraSublevel() || tile.backdrop().present()
              || tile.surface() == BoardScene.Surface.CONCRETE || tile.road() != BoardRoad.Kind.NONE
              || tile.deckRoad() != BoardRoad.Kind.NONE || tile.wayExits() != 0
              || tile.cover().structure() != 0 || tile.cover().reference() != null) { return false; }
        for (var feature : tile.features()) {
            if (feature.authoredPlacement() || feature.decoration() != null) { return false; }
            switch (feature.kind()) {
                case TREE, SCATTER, ROUGH, BOULDER, METAL -> { }
                default -> { return false; }
            }
        }
        return true;
    }

    static boolean boundary(BoardScene scene, Coords at) {
        return at.getX() == 0 || at.getY() == 0 || at.getX() == scene.width() - 1 || at.getY() == scene.height() - 1;
    }

    /** Inputs that can move the banks and corners beside a shore. */
    static boolean reshapes(BoardScene.Tile before, BoardScene.Tile tile) {
        return before.elevation() != tile.elevation() || before.waterDepth() != tile.waterDepth()
              || !before.liquid().equals(tile.liquid()) || before.wayExits() != tile.wayExits()
              || before.road() != tile.road() || before.roadCuts() != tile.roadCuts()
              || BoardRoad.singleLane(before) != BoardRoad.singleLane(tile)
              || before.cliffTopExits() != tile.cliffTopExits() || before.ultraSublevel() != tile.ultraSublevel()
              || before.surface() != tile.surface() || before.backdrop() != tile.backdrop();
    }

    /** Ground and object dependencies of one edit. A builder that retains ground separately also collects its changes. */
    static void dependents(BoardScene before, BoardScene after, Coords at, boolean shore, Set<Coords> tiles,
          Set<Coords> groundChanges) {
        int reach = shore ? editReach(before, after, at) : 2;
        if (nearPlant(before, at) || nearPlant(after, at)) { reach = Math.max(reach, BoardIndustrial.REACH); }
        for (int x = Math.max(0, at.getX() - reach); x <= Math.min(after.width() - 1, at.getX() + reach); x++) {
            for (int y = Math.max(0, at.getY() - reach - 1); y <= Math.min(after.height() - 1, at.getY() + reach + 1); y++) {
                if (at.distance(x, y) > reach) { continue; }
                var changed = new Coords(x, y);
                tiles.add(changed);
                if (shore && groundChanges != null) { groundChanges.add(changed); }
            }
        }
    }

    /** A change beside an industrial plant can affect its entire layout. */
    private static boolean nearPlant(BoardScene scene, Coords at) {
        if (scene == null) { return false; }
        for (int direction = -1; direction < 6; direction++) {
            var tile = scene.tile(direction < 0 ? at : at.translated(direction));
            if (tile != null && tile.features().stream().anyMatch(BoardIndustrial::supports)) { return true; }
        }
        return false;
    }

    static int editReach(BoardScene before, BoardScene after, Coords at) {
        // Smooth steps move their corners on a field like the shore's, read from the levels round them.
        if (BoardRelief.tuning().stepOutline() == BoardRelief.StepOutline.SMOOTH
              && before.tile(at).groundLevel() != after.tile(at).groundLevel()) { return BoardSurface.SHORE_RINGS; }
        if (!shoreNearby(before, after, at)) { return 2; }
        BoardScene.Tile was = before.tile(at), is = after.tile(at);
        if ((was.liquid().present() || is.liquid().present()) && !deepened(was, is)) { return BoardSurface.SHORE_RINGS; }
        // A height edit can change a neighbouring road approach, which in turn pins its shore field.
        List<Coords> local = new ArrayList<>();
        local.add(at);
        for (int direction = 0; direction < 6; direction++) { local.add(at.translated(direction)); }
        for (Coords coords : local) {
            if (after.tile(coords) != null && BoardRelief.shoreClass(before, before.tile(coords))
                  != BoardRelief.shoreClass(after, after.tile(coords))) { return BoardSurface.SHORE_RINGS; }
        }
        // Local levels/materials affect corners, the adjacent land's corner allowance, and its borrowed walls.
        return 3;
    }

    /**
     * A pool that only grew deeper or shallower and stays at least a level deep. Beyond a level the shore field and the
     * river's channels read no depth ({@link BoardRiver} clamps it), so its bed, the beds it meets and the steps down
     * into it change, as with a level edit beside water.
     */
    private static boolean deepened(BoardScene.Tile was, BoardScene.Tile is) {
        return was.waterDepth() != is.waterDepth() && Math.min(was.waterDepth(), is.waterDepth()) >= 1
              && BoardSurface.shape(was, 0).equals(BoardSurface.shape(is, 0));
    }

    /** Dry relief has only local neighbours; the larger dependency radius belongs to shore deformation. */
    private static boolean shoreNearby(BoardScene before, BoardScene after, Coords at) {
        int radius = BoardSurface.SHORE_RINGS;
        for (int x = Math.max(0, at.getX() - radius); x <= Math.min(after.width() - 1, at.getX() + radius); x++) {
            for (int y = Math.max(0, at.getY() - radius - 1); y <= Math.min(after.height() - 1, at.getY() + radius + 1); y++) {
                if (at.distance(x, y) > radius) { continue; }
                Coords coords = new Coords(x, y);
                if (before.tile(coords).liquid().present() || after.tile(coords).liquid().present()) { return true; }
            }
        }
        return false;
    }
}
