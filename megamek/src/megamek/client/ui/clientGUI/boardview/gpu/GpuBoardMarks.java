/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** Shared board selection, targets and unit rings, resolved from the HUD's presented frame. */
final class GpuBoardMarks {
    // overlay.js:10-12, the selection palette of both views; movement uses the client's colours.
    static final Color MINT = new Color(.45f, .92f, .80f, 1);
    static final Color CORAL = new Color(1, .44f, .40f, 1);
    private static final Color BLIP = new Color(1, .66f, .34f, 1);
    private static final Color WRECK = new Color(.3f, .3f, .3f, 1);
    /** A missed round's drift line: amber, as the flat board draws it, dashed, ending in an arrowhead. */
    private static final Color DRIFT_AMBER = new Color(1, .75f, 0, .85f);
    private static final float DRIFT_HALF_WIDTH_HEXES = .022f;
    private static final float DRIFT_DASH_HEXES = .16f;
    private static final float DRIFT_GAP_HEXES = .1f;
    private static final float DRIFT_HEAD_HEXES = .24f;
    /** The marks the board hides show at this opacity (occluded selection outlines). */
    static final float HIDDEN_OPACITY = .5f;
    // overlay.js:20-31 and 56-57: the bands of a contact, a wreck, another target and the hovered unit.
    private static final List<Band> CONTACT = List.of(new Band(.05f, .95f, alpha(BLIP, .22f)),
          new Band(.08f, .035f, alpha(BLIP, .7f)));
    private static final List<Band> WRECKED = List.of(new Band(.1f, .03f, alpha(WRECK, .6f)));
    private static final List<Band> TARGETED = List.of(new Band(.04f, .05f, alpha(CORAL, .95f)));
    private static final List<Band> HOVERED = List.of(new Band(.05f, .06f, alpha(Color.WHITE, .85f)));
    /** The sides of a multi-hex unit's oval mark. */
    private static final int OVAL_STEPS = 96;

    /**
     * A band of a mark, level as selection bands: its outer edge {@code inset} hex radii inside the hex
     * edge, {@code width} radii wide; one that reaches the centre fills the hex.
     */
    record Band(float inset, float width, Color color) { }

    /** Only airborne rounds contribute marks. A salvo on one hex shares a single pulse. */
    static final class Incoming {
        private static final Color INCOMING_RED = new Color(1, .12f, .08f, 1);
        private static final float INCOMING_PULSE_SECONDS = .7f;
        private List<Coords> hexes = List.of();
        private float clock;

        void update(List<UnitAttack> attacks) {
            if (hexes.isEmpty()) { clock = 0; }
            hexes = targets(attacks);
        }

        void advance(float seconds) { clock += seconds; }
        boolean empty() { return hexes.isEmpty(); }

        void draw(BoardScene scene, float opacity, Triangle sink) {
            if (hexes.isEmpty()) { return; }
            var mark = bands();
            for (var at : hexes) { hex(scene, at, mark, opacity, sink); }
        }

        /** The hexes the artillery rounds among {@code attacks} are coming down on, each once, while they are in the air. */
        static List<Coords> targets(List<UnitAttack> attacks) {
            if (attacks.isEmpty()) { return List.of(); }
            List<Coords> targets = new ArrayList<>();
            for (UnitAttack attack : attacks) {
                Coords target = attack.event.destination().coords();
                if (attack.artilleryIncoming() && !targets.contains(target)) {
                    targets.add(target);
                }
            }
            return targets;
        }

        /** The red ring and centre of an incoming round's mark, at this moment of its pulse: brighter and wider, then not. */
        private List<Band> bands() {
            float pulse = .5f + .5f * MathUtils.sin(clock * MathUtils.PI2 / INCOMING_PULSE_SECONDS);
            return List.of(new Band(.03f, .08f + .05f * pulse, alpha(INCOMING_RED, .55f + .4f * pulse)),
                  new Band(.74f, .26f, alpha(INCOMING_RED, .35f + .45f * pulse)));
        }
    }

    /** The sink receives display RGB and the final opacity, including the hidden pass's attenuation. */
    @FunctionalInterface
    interface Triangle {
        void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float opacity);

        default void fan(Vector3[] fill, Color color) {
            for (int i = 1; i <= 6; i++) {
                triangle(fill[0], fill[i], fill[i % 6 + 1], color, color.a);
            }
        }

        default void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Color color, float opacity) {
            triangle(a, b, c, color, opacity);
            triangle(c, d, a, color, opacity);
        }
    }

    private final List<BoardMarker> drifts = new ArrayList<>();
    /** The marks' bands by unit and by hex, in drawing order. */
    private Map<Integer, List<Band>> unitMarks = Map.of();
    private Map<Coords, List<Band>> hexMarks = Map.of();
    /**
     * The strongest bands of the acting unit's, the focused target's and the hovered unit's marks once more, drawn only
     * where the terrain or a model hides them, so that a unit behind a building keeps its mark (3D only).
     */
    private Map<Integer, List<Band>> hiddenUnitMarks = Map.of();
    private Map<Coords, List<Band>> hiddenHexMarks = Map.of();

    private BoardScene scene;
    private GpuBattleStatus.Snapshot status;
    private List<GpuBattleStatus.UnitStatus> units;
    private GpuFireOrders.Snapshot fire;
    private GpuPhysicalOptions.Snapshot physical;
    private int hoveredUnit = Entity.NONE;
    private int inspected = Entity.NONE;
    private boolean tactical;
    private int geometry;
    private long revision;
    /** The enemy the shown overlay focuses (its coral glow), or {@code Entity.NONE}. */
    private int focused = Entity.NONE;
    /** The acting unit the shown overlay marks (its mint glow), or {@code Entity.NONE}. */
    private int acting = Entity.NONE;

    boolean empty(boolean top) { return unitMarks.isEmpty() && hexMarks.isEmpty() && (top || drifts.isEmpty()); }
    int acting() { return acting; }
    int focused() { return focused; }

    /** Changes with the marks and board dimensions. A renderer caching vertices must also track moving poses. */
    long revision() { return revision; }

    /** The caller applies GpuHudState.presented to the scene from playback before resolving its marks. */
    void update(GpuBoardSource.Frame presented, GpuHudState state, boolean tactical, int hoveredUnit) {
        GpuHudData panels = presented.panels();
        boolean same = sameDrawing(scene, presented.scene()) && panels.fire() == fire && panels.physical() == physical
              && (scene == null || scene.markers().equals(presented.scene().markers()))
              && presented.status() == status && state.presentedUnits() == units && state.inspected == inspected
              && this.tactical == tactical && this.hoveredUnit == hoveredUnit && geometry == BoardGeometry.revision();
        // Bind the current unit objects even when their values, and hence their marks, are unchanged.
        scene = presented.scene();
        if (same) { return; }
        status = presented.status();
        units = state.presentedUnits();
        fire = panels.fire();
        physical = panels.physical();
        inspected = state.inspected;
        this.tactical = tactical;
        this.hoveredUnit = hoveredUnit;
        geometry = BoardGeometry.revision();
        resolve();
        revision++;
    }

    /** Whether two captures show the same overlay: the same units and terrain (by identity, as its caches compare). */
    static boolean sameDrawing(BoardScene shown, BoardScene next) {
        return shown == next || shown != null && next != null && shown.boardId() == next.boardId()
              && shown.tiles() == next.tiles() && shown.units().equals(next.units());
    }

    /** A glow needs a listed, shown, living unit that is no contact: the actor is friendly, the focus an enemy. */
    private static boolean eligible(GpuBattleStatus.UnitStatus listing, BoardScene.Unit unit, boolean enemy) {
        return listing != null && unit != null && !unit.sensorContact() && !listing.destroyed()
              && (listing.side() == GpuBattleStatus.Side.ENEMY) == enemy;
    }

    /**
     * overlay.js:20-31 and 56-57: the contacts, the wrecks, the acting and focused glows and the side rings (moved
     * units fade), a focused hex's glow, the other targets' rings and the hovered unit's ring. In the Tactical View the
     * units' bases show the side, the glows, contacts and wrecks (GpuUnitBases), so only the hex and target marks stay.
     * Glows mark the acting unit and the focused enemy outside the initiative phases (overlay.js:21-28).
     */
    private void resolve() {
        Map<Integer, List<Band>> byUnit = new HashMap<>();
        Map<Coords, List<Band>> byHex = new LinkedHashMap<>();
        Map<Integer, List<Band>> hiddenByUnit = new HashMap<>();
        Map<Coords, List<Band>> hiddenByHex = new LinkedHashMap<>();
        focused = Entity.NONE;
        acting = Entity.NONE;
        drifts.clear();
        if (scene != null) {
            for (BoardMarker marker : scene.markers()) {
                if (marker.kind() == BoardMarker.Kind.ARTILLERY_DRIFT && marker.driftTo() != null
                      && scene.tile(marker.coords()) != null && scene.tile(marker.driftTo()) != null) {
                    drifts.add(marker);
                }
            }
            GamePhase phase = status.phase();
            Map<Integer, GpuBattleStatus.UnitStatus> listed = units.stream()
                  .collect(Collectors.toMap(GpuBattleStatus.UnitStatus::id, unit -> unit, (a, b) -> a));
            Map<Integer, BoardScene.Unit> shown = new LinkedHashMap<>();
            scene.units().forEach(unit -> shown.putIfAbsent(unit.id(), unit));
            boolean glows = !phase.isInitiative() && !phase.isInitiativeReport();
            int actor = glows && eligible(listed.get(status.actorId()), shown.get(status.actorId()), false)
                  ? status.actorId() : Entity.NONE;
            // The local declaration's focused target; a read-only draft (H33) has none, so the inspected unit glows.
            int focusId = fire.editable() ? fire.focus().key().unitId() : physical.active() ? physical.targetId()
                  : inspected;
            focused = glows && eligible(listed.get(focusId), shown.get(focusId), true) ? focusId : Entity.NONE;
            acting = actor;
            // A focus that is no unit, a hex, a building or a minefield, glows on its hex as a focused enemy does.
            Coords focusHex = glows && fire.editable() ? fire.focus().hex() : null;
            boolean focusShown = focusHex != null && scene.tile(focusHex) != null;
            for (BoardScene.Unit unit : tactical ? List.<BoardScene.Unit>of() : shown.values()) {
                int id = unit.id();
                GpuBattleStatus.UnitStatus listing = listed.get(id);
                if (unit.sensorContact()) {
                    add(byUnit, id, CONTACT);
                } else if (listing != null && listing.destroyed()) {
                    add(byUnit, id, WRECKED);
                } else if (listing != null && (id == actor || id == focused)) {
                    glow(byUnit, hiddenByUnit, id, id == actor ? MINT : CORAL);
                } else if (listing != null) {
                    boolean enemy = listing.side() == GpuBattleStatus.Side.ENEMY;
                    float strength = phase.isMovement() && listing.done() ? .2f : enemy ? .5f : .45f;
                    List<Band> ring = List.of(new Band(.08f, .03f, alpha(enemy ? CORAL : MINT, strength)));
                    add(byUnit, id, ring);
                    // Water or relief can hide the whole ring, even when the unit still has a turn.
                    if (phase.isMovement() && listing.side() == GpuBattleStatus.Side.OWN && listing.pending()
                          && id != hoveredUnit) {
                        add(hiddenByUnit, id, ring);
                    }
                }
            }
            if (focusShown) {
                glow(byHex, hiddenByHex, focusHex, CORAL);
            }
            if (fire.active()) {
                for (GpuFireOrders.Target target : fire.targets()) {
                    if (target.key().equals(fire.focus().key())) {
                        continue;
                    }
                    if (target.hex() == null) {
                        add(byUnit, target.key().unitId(), TARGETED);
                    } else if (scene.tile(target.hex()) != null) {
                        add(byHex, target.hex(), TARGETED);
                    }
                }
            }
            if (hoveredUnit != Entity.NONE && hoveredUnit != actor) {
                add(byUnit, hoveredUnit, HOVERED);
                add(hiddenByUnit, hoveredUnit, HOVERED);
            }
        }
        unitMarks = byUnit;
        hexMarks = byHex;
        hiddenUnitMarks = hiddenByUnit;
        hiddenHexMarks = hiddenByHex;
    }

    /** overlay.js:20: a fill and three rings of rising strength; the strongest also shows where hidden. */
    private static <K> void glow(Map<K, List<Band>> marks, Map<K, List<Band>> hidden, K key, Color color) {
        Band strongest = new Band(.04f, .045f, alpha(color, 1));
        add(marks, key, List.of(new Band(.08f, .92f, alpha(color, .16f)), new Band(-.03f, .2f, alpha(color, .14f)),
              new Band(0, .1f, alpha(color, .3f)), strongest));
        add(hidden, key, List.of(strongest));
    }

    private static <K> void add(Map<K, List<Band>> marks, K key, List<Band> bands) {
        marks.computeIfAbsent(key, ignored -> new ArrayList<>()).addAll(bands);
    }

    /** A missing pose suppresses the mark, including on deployment ghosts. */
    void draw(boolean hidden, Function<BoardScene.Unit, UnitFootprint.Pose> poses, Triangle sink) {
        Map<Integer, List<Band>> byUnit = hidden ? hiddenUnitMarks : unitMarks;
        Map<Coords, List<Band>> byHex = hidden ? hiddenHexMarks : hexMarks;
        if (byUnit.isEmpty() && byHex.isEmpty()) { return; }
        float opacity = hidden ? HIDDEN_OPACITY : 1;
        for (BoardScene.Unit unit : scene.units()) {
            List<Band> bands = byUnit.get(unit.id());
            UnitFootprint.Pose pose = (bands == null) ? null : poses.apply(unit);
            if (pose == null) {
                continue;
            }
            List<Coords> marked = UnitFootprint.markedHexes(scene, pose.unit());
            if (marked.size() > 1) {
                var oval = UnitFootprint.oval(pose.unit(), marked);
                for (Band band : bands) {
                    band((step, inset) -> pose.ovalPoint(oval, MathUtils.PI2 * step / OVAL_STEPS, inset),
                          OVAL_STEPS, band, opacity, sink);
                }
            } else {
                for (Coords occupied : marked) {
                    for (Band band : bands) {
                        band((corner, inset) -> pose.outlinePoint(occupied, corner, inset), 6, band, opacity, sink);
                    }
                }
            }
        }
        for (Map.Entry<Coords, List<Band>> entry : byHex.entrySet()) {
            hex(scene, entry.getKey(), entry.getValue(), opacity, sink);
        }
    }

    /** The Tactical View already draws drift arrows from the flat board's captured strokes. */
    void drawDrifts(float opacity, Triangle sink) {
        for (BoardMarker drift : drifts) {
            driftArrow(drift.coords(), drift.driftTo(), opacity, sink);
        }
    }

    /** A dashed amber line from the hex a round was aimed at to where it came down, ending in an arrowhead. */
    private void driftArrow(Coords aimed, Coords landing, float opacity, Triangle sink) {
        Vector3 from = BoardGeometry.center(aimed, 0).add(0, 0, BoardTacticalGeometry.floatingZ(scene, aimed));
        Vector3 to = BoardGeometry.center(landing, 0).add(0, 0, BoardTacticalGeometry.floatingZ(scene, landing));
        float hex = BoardGeometry.height();
        float length = Vector3.len(to.x - from.x, to.y - from.y, 0);
        if (length < hex * .5f) {
            return;
        }
        Vector3 along = new Vector3(to).sub(from).scl(1 / length);
        Vector3 side = new Vector3(-along.y, along.x, 0).nor();
        float alpha = DRIFT_AMBER.a * opacity;
        float headLength = hex * DRIFT_HEAD_HEXES;
        float lineEnd = length - headLength;
        float halfWidth = hex * DRIFT_HALF_WIDTH_HEXES;
        for (float start = 0; start < lineEnd; start += hex * (DRIFT_DASH_HEXES + DRIFT_GAP_HEXES)) {
            float end = Math.min(lineEnd, start + hex * DRIFT_DASH_HEXES);
            Vector3 dashStart = new Vector3(from).mulAdd(along, start);
            Vector3 dashEnd = new Vector3(from).mulAdd(along, end);
            Vector3 startLeft = new Vector3(dashStart).mulAdd(side, halfWidth);
            Vector3 startRight = new Vector3(dashStart).mulAdd(side, -halfWidth);
            Vector3 endLeft = new Vector3(dashEnd).mulAdd(side, halfWidth);
            Vector3 endRight = new Vector3(dashEnd).mulAdd(side, -halfWidth);
            sink.quad(startLeft, startRight, endRight, endLeft, DRIFT_AMBER, alpha);
        }
        Vector3 headBase = new Vector3(from).mulAdd(along, lineEnd);
        Vector3 headLeft = new Vector3(headBase).mulAdd(side, headLength * .5f);
        Vector3 headRight = new Vector3(headBase).mulAdd(side, -headLength * .5f);
        sink.triangle(headLeft, headRight, to, DRIFT_AMBER, alpha);
    }

    /** A level hex mark, also used for incoming artillery. */
    static void hex(BoardScene scene, Coords hex, List<Band> bands, float opacity, Triangle sink) {
        Vector3 center = BoardGeometry.center(hex, 0);
        float z = BoardTacticalGeometry.floatingZ(scene, hex);
        for (Band band : bands) {
            band((corner, inset) -> BoardGeometry.inset(BoardGeometry.corner(hex, 0, corner), center, inset)
                  .add(0, 0, z), 6, band, opacity, sink);
        }
    }

    /** A point of a mark's outline: its corner {@code corner} moved {@code inset} hex radii toward the centre. */
    private interface Outline {
        Vector3 point(int corner, float inset);
    }

    /** A band has two triangles per side, or one if the band reaches the centre. */
    private static void band(Outline outline, int corners, Band band, float opacity, Triangle sink) {
        Color color = band.color();
        float alpha = color.a * opacity;
        float reach = Math.min(1, band.inset() + band.width());
        Vector3 firstOuter = outline.point(0, band.inset());
        Vector3 firstInner = outline.point(0, reach);
        Vector3 outer = firstOuter;
        Vector3 inner = firstInner;
        for (int corner = 1; corner <= corners; corner++) {
            Vector3 nextOuter = corner == corners ? firstOuter : outline.point(corner, band.inset());
            Vector3 nextInner = corner == corners ? firstInner : outline.point(corner, reach);
            sink.triangle(outer, nextOuter, nextInner, color, alpha);
            if (reach < 1) {
                sink.triangle(outer, nextInner, inner, color, alpha);
            }
            outer = nextOuter;
            inner = nextInner;
        }
    }
}
