/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

import megamek.client.ui.Messages;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.common.Hex;
import megamek.common.board.BoardEditorBlueprint;
import megamek.common.board.BoardFile;
import megamek.common.board.BridgeSpan;
import megamek.common.board.BuildingVolumes;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.enums.BuildingType;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;

/**
 * The editor computes the pending brush result on the EDT without changing the document.
 * Vulkan compares route geometry off-thread and draws changed pieces, ghosts and stand-ins.
 * In a game the same preview data shows work in progress.
 */
final class GpuEditorPreview {
    private GpuEditorPreview() { }

    /** Capital height of editor readouts in layout units. */
    static final float LABEL_HEIGHT = 11;

    /**
     * The preview as the render thread draws it, made on the EDT ({@link #data}): the hex the event lands on, whether it
     * erases, the hexes it changes (while a route is drawn by hand, the hexes of its path), the objects it shows by hex
     * (Paint: each changed hex's objects afterwards; Erase: those that go), the terrain stand-ins, their tint (rgba8888),
     * the label at {@link #at}, route stubs (marked red), the pending tiles of the route neighbourhood the event touches
     * (empty where it touches no route), and whether the brush draws routes or authored buildings, whose own terrain
     * shows as their pieces rather than as stand-ins.
     */
    record Data(Coords at, boolean erase, List<Coords> hexes, Map<Coords, List<BoardScene.Feature>> objects,
          List<StandIn> standIns, int tint, String label, List<Coords> stubs, List<DeckOutline> decks,
          Map<Coords, BoardScene.Tile> routes, boolean routeBrush) {
        static final Data NONE = new Data(null, false, List.of(), Map.of(), List.of(), 0, "", List.of(), List.of(), Map.of(), false);

        /** Anchor the label over the proposed surface, or the existing ground when there is no stand-in. */
        Vector3 labelPoint(BoardScene scene) {
            for (var volume : standIns) {
                if (at.equals(volume.coords())) { return BoardGeometry.center(at, volume.high() + .5f); }
            }
            var tile = scene.tile(at);
            return BoardGeometry.center(at, (tile == null ? 0 : tile.elevation()) + .5f);
        }
    }
    record DeckOutline(Coords at, int level, boolean removed) { }

    /**
     * A terrain card's result in one hex, in levels: a flat top at {@code high}, sides down to {@code low} where it holds
     * a volume (water to its bed, a structure or canopy from the ground), and a centreline to each of {@code exits}.
     */
    record StandIn(Coords coords, float low, float high, int exits) { }

    /** Erase's red: the editor's issue red. */
    private static final Color ERASE = Color.valueOf("FF554C");
    private static final Color ERASE_LINE = new Color(1, .8f, .78f, 1);
    /**
     * The most object ghosts, and the most hexes of a route neighbourhood, a preview builds: a hex stamp's objects over
     * a wide brush show by its footprint and stand-ins only, as building a ghost each (a decal's projection, a route's
     * ground) would stall the frame.
     */
    static final int GHOSTS = 200;
    /** Height fields that stand as volumes: every blueprint height field but a bridge's deck. */
    private static final Set<Integer> VOLUMES = BoardEditorBlueprint.get().components().stream()
          .flatMap(component -> component.fields().stream()).filter(BoardEditorBlueprint.Field::height)
          .map(field -> Terrains.getType(field.terrain())).filter(type -> type != Terrains.BRIDGE_ELEV)
          .collect(Collectors.toUnmodifiableSet());

    /**
     * {@code preview} as the render thread draws it ({@link Data}); {@code capture} makes a hex the tile it would be at its
     * coords (BoardTiles#preview), whose minimap colour ({@link GpuMinimap#colour}) tints Paint's stand-ins, and captures
     * the route neighbourhood the event touches. A route drawn by hand is labelled with what it lays ({@code brush} where
     * no terrain names it), its length and the session's notice; {@code routeBrush} says the brush draws routes. On the EDT.
     */
    static Data data(BoardEditorSession.Preview preview, boolean erase, BoardEditorSession.Brush brush, boolean routeBrush,
          BiFunction<Coords, Hex, BoardScene.Tile> capture) {
        if (preview.after().isEmpty() && preview.path().isEmpty() && preview.layers().isEmpty()) { return Data.NONE; }
        Set<String> removed = preview.removed().stream().map(BoardEditorSession.Selection::object).collect(Collectors.toSet());
        Map<Coords, List<BoardScene.Feature>> objects = new LinkedHashMap<>();
        List<StandIn> standIns = new ArrayList<>();
        List<DeckOutline> decks = new ArrayList<>();
        Coords labelled = null;
        for (var entry : preview.after().entrySet()) {
            Coords at = entry.getKey();
            Hex after = entry.getValue(), before = preview.before().get(at);
            if (after.getBuildingReference() != null && after.containsTerrain(Terrains.BUILDING)) {
                decks.add(new DeckOutline(at, after.getLevel() + after.terrainLevel(Terrains.BLDG_ELEV), false));
            }
            if (!before.hasBridge() && after.hasBridge() && HexAppearance.implicit(after.getAppearance())) {
                decks.add(new DeckOutline(at, BridgeSpan.deck(after), false));
            } else if (before.hasBridge() && !after.hasBridge()) {
                decks.add(new DeckOutline(at, BridgeSpan.deck(before), true));
            }
            var shown = BoardFeatures.decorations(after, at);
            var was = BoardFeatures.decorations(before, at);
            if (!erase && !shown.equals(was)) { objects.put(at, shown); }
            if (erase) {
                // What goes: the removed objects, and what a rail owns (its buffer stops) that goes with its sides.
                var goes = was.stream().filter(feature -> !shown.contains(feature) && (removed.contains(feature.decoration().id())
                      || BoardFeatures.terrainOwned(feature.decoration()))).toList();
                if (!goes.isEmpty()) { objects.put(at, goes); }
            }
            if (!terrain(before).equals(terrain(after))) {
                standIns.add(erase ? standIn(at, before, after) : standIn(at, after, before));
                if (labelled == null || at.equals(preview.at())) { labelled = at; }
            }
        }
        String label = labelled == null ? "" : label(preview.before().get(labelled), preview.after().get(labelled), erase);
        if (erase && !removed.isEmpty()) {
            String count = Messages.getString("BoardEditor.previewObjects", removed.size());
            label = label.isEmpty() ? count : label + ", " + count;
        }
        if (erase && !label.isEmpty()) { label = Messages.getString("BoardEditor.previewRemoves", label); }
        List<Coords> hexes = List.copyOf(preview.after().keySet());
        if (!preview.path().isEmpty()) {
            label = Messages.getString("BoardEditor.previewPath", label.isEmpty() ? brush.label() : label, preview.path().size());
            if (!preview.notice().isEmpty()) { label += " \u00B7 " + preview.notice(); }
            hexes = preview.path().stream().distinct().toList();
        }
        if (preview.path().isEmpty() && !preview.notice().isEmpty()) { label = preview.notice(); }
        List<Coords> stubs = new ArrayList<>(preview.stubs());
        preview.layers().forEach((at, layer) -> { if (layer.refused() && !stubs.contains(at)) { stubs.add(at); } });
        int tint = erase ? Color.rgba8888(ERASE) : labelled == null ? 0
              : GpuMinimap.colour(capture.apply(labelled, preview.after().get(labelled)));
        Map<Coords, BoardScene.Tile> routes = new LinkedHashMap<>();
        Set<Coords> area = new LinkedHashSet<>(preview.after().keySet());
        area.addAll(preview.path());
        if (preview.at() != null) { area.add(preview.at()); }
        boolean touchesRoutes = !preview.path().isEmpty() || preview.after().entrySet().stream().anyMatch(entry ->
              routed(entry.getValue(), entry.getKey()) || routed(preview.before().get(entry.getKey()), entry.getKey()));
        if (touchesRoutes && area.size() <= GHOSTS) {
            // A join changes its neighbours' curves, ramps and end caps even without changing their saved fields.
            for (int ring = 0; ring < 2; ring++) {
                for (Coords at : List.copyOf(area)) {
                    for (int side = 0; side < 6; side++) { area.add(at.translated(side)); }
                }
            }
            for (Coords at : area) {
                var tile = capture.apply(at, preview.after().get(at));
                if (tile != null) { routes.put(at, tile); }
            }
        }
        boolean authored = brush != null && brush.object() != null && BuildingVolumes.of(brush.object().asset()).present();
        return new Data(labelled == null ? preview.at() : labelled, erase, hexes, objects, List.copyOf(standIns), tint, label,
              List.copyOf(stubs), List.copyOf(decks), Map.copyOf(routes), routeBrush || authored);
    }

    /**
     * A game's work in progress as ghosts of what it builds (a bridge being built, a hex being fortified, rubble being
     * cleared): {@code done} is each hex as it will be, whose tile's new features (sandbags, a cleared path) and route
     * pieces (a bridge) the board's own builders make, as for Paint, without the editor's stand-ins, outlines and label.
     * On the EDT.
     */
    static Data work(Map<Coords, Hex> before, Map<Coords, Hex> done, BiFunction<Coords, Hex, BoardScene.Tile> capture) {
        if (done.isEmpty()) { return Data.NONE; }
        Coords at = done.keySet().iterator().next();
        var paint = data(new BoardEditorSession.Preview(at, before, done, List.of(), "", null, Map.of()), false, null, true,
              capture);
        Map<Coords, List<BoardScene.Feature>> objects = new LinkedHashMap<>();
        done.forEach((coords, hex) -> {
            var tile = capture.apply(coords, hex);
            if (tile != null) { objects.put(coords, tile.features()); }
        });
        return new Data(at, false, List.of(), objects, List.of(), 0, "", List.of(), List.of(), paint.routes(), true);
    }

    /** Whether {@code hex} holds what the route builders draw: a road, a bridge, a wall or a route's object. */
    private static boolean routed(Hex hex, Coords at) {
        return hex.containsAnyTerrainOf(Terrains.ROAD, Terrains.BRIDGE, Terrains.BUILDING)
              || hex.getBuildingReference() != null
              || hex.getDecorations().stream().anyMatch(object -> BuildingVolumes.of(object.asset()).present())
              || BoardFeatures.decorations(hex, at).stream().anyMatch(feature -> BoardRail.route(feature)
                    || BoardFeatures.terrainOwned(feature.decoration()));
    }

    /** A hex's file form without its objects: what a terrain card changes. */
    private static Object terrain(Hex hex) { return BoardFile.hexNode(hex).without("decorations"); }

    /**
     * {@code hex}'s stand-in ({@link StandIn}): water to its bed, a deck at its height, volumes to their tops, and the
     * centreline of its bridge, road or wall where the event changes it ({@code other} is the hex on the event's other side).
     */
    static StandIn standIn(Coords coords, Hex hex, Hex other) {
        float level = hex.getLevel(), low = level, high = level;
        int way = hex.containsTerrain(Terrains.BUILDING) ? Terrains.BUILDING
              : hex.containsTerrain(Terrains.BRIDGE) ? Terrains.BRIDGE : Terrains.ROAD;
        Terrain shown = hex.getTerrain(way), was = other.getTerrain(way);
        int exits = shown != null && (was == null || was.getLevel() != shown.getLevel() || was.getExits() != shown.getExits())
              ? shown.getExits() & 63 : 0;
        if (hex.containsTerrain(Terrains.WATER) && hex.terrainLevel(Terrains.WATER) > 0) { low = level - hex.terrainLevel(Terrains.WATER); }
        if (way == Terrains.BRIDGE) {
            low = high = level + (hex.hasBridge() ? hex.terrainLevel(Terrains.BRIDGE_ELEV) : 0);
        } else {
            for (int type : VOLUMES) {
                if (hex.containsTerrain(type)) { high = Math.max(high, level + hex.terrainLevel(type)); }
            }
        }
        return new StandIn(coords, low, high, exits);
    }

    /**
     * What the event changes in {@code before} to make {@code after}: Paint the terrain it brings, Erase the terrain that
     * goes, each by the name players see (the hex card's), zones by their IDs; heights show as the stand-ins' volumes.
     */
    private static String label(Hex before, Hex after, boolean erase) {
        Hex from = erase ? after : before, to = erase ? before : after;
        List<String> names = new ArrayList<>();
        for (int type : to.getTerrainTypes()) {
            Terrain terrain = to.getTerrain(type), old = from.getTerrain(type);
            if (old != null && old.getLevel() == terrain.getLevel() && old.getExits() == terrain.getExits()
                  || VOLUMES.contains(type) || type == Terrains.BRIDGE_ELEV) { continue; }
            if (type == Terrains.DEPLOYMENT_ZONE) {
                int zones = terrain.getExits() & ~(old == null ? 0 : old.getExits());
                if (zones != 0) { names.add(Messages.getString("BoardEditor.deploymentZoneMarker", BoardEditorSession.zoneIds(zones))); }
                continue;
            }
            String name = type == Terrains.BUILDING && terrain.getLevel() == BuildingType.WALL.getTypeValue()
                  ? BuildingType.WALL.toString() : Terrains.getDisplayName(type, terrain.getLevel());
            if (name != null && !names.contains(name)) { names.add(name); }
        }
        return String.join(", ", names);
    }

    /**
     * Whether the event's object {@code feature} of {@code tile} shows as an object ghost: a placed object or authored
     * scenery, not a route piece, and new or going.
     */
    static boolean objectGhost(BoardScene.Tile tile, BoardScene.Feature feature, boolean erase) {
        return (feature.decoration() != null || feature.authoredPlacement()) && !TerrainRoutes.routeFeature(tile, feature)
              && (erase || !tile.features().contains(feature));
    }

    static Color centerline(boolean erase) { return erase ? ERASE_LINE : Color.WHITE; }
}
