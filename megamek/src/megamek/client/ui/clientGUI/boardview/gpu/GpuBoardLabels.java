/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudKit.percent;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudKit.shown;
import static megamek.client.ui.toolkit.UiKit.text;
import static megamek.client.ui.toolkit.UiTheme.rgba;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import megamek.client.ui.clientGUI.boardview.BoardTactical.GroundRun;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiPixels;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTheme.EdgeBox;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.Touchable;
import megamek.common.actions.AirGroundAttack.Kind;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * Board labels, the HUD's lowest layer with the nameplates: the fire preview's TN badges and flowing guides,
 * the selected weapon's TN badges, the traces of the queued attacks with the target cards' leaders, the waypoint
 * numbers and the playback pop-ups. The guides, traces and leaders are the prototype's #fx layer,
 * {@link #fx()}, which lies under every board label; the rest is {@link #actor()}. The badges of the hovered unit and
 * of the unit the card shows are drawn over the others. Units are placed by the frame's HudView and hexes by the board
 * camera; the component presents snapshots only and posts no command.
 */
final class GpuBoardLabels implements GpuHud.Component {
    /** The Move chip at .9 of the unit's height over its hex. */
    static final float TIP_HEIGHT = .9f;
    /** The Tactical View anchors a unit's labels at its base ring's north point, half up its screen square. */
    static final float RING_NORTH = .5f;
    /** In the Tactical View lines between units end on a circle just outside their base rings (r .88 apothems). */
    private static final float RING_GAP = .88f / GpuUnitBases.RING;
    /**
     * .tnb: bottom-centred 4 units above the unit's nameplate (on its head without one); 3 8 padding inside a 1-unit
     * border; 6 between TN and odds.
     */
    private static final float BADGE_RISE = 4;
    private static final float BADGE_GAP = 6;
    /**
     * .pinno: a 20-unit disc, 700 11 Roboto, shadow 0 2px 6px rgba(0, 0, 0, .5), centred on the route's own point at its
     * waypoint in both views ({@link #routePoint}): the line runs through it and it covers the line.
     */
    private static final float PIN_SIZE = 20;
    /** The Tactical View's waypoint badges (circle, number and shadow) are half as large again: the user, 2026-11-20. */
    private static final float TACTICAL_PIN_SCALE = 1.5f;
    private static final float PIN_TEXT = 11;
    /** Guides: 1.8 (open row 2.6) wide, dash 7 7 flowing 14 units every 1.1 s; a two-way pair sits 3 apart. */
    private static final float GUIDE_WIDTH = 1.8f;
    private static final float GUIDE_OPEN_WIDTH = 2.6f;
    private static final float GUIDE_DASH = 7;
    private static final float GUIDE_SECONDS = 1.1f;
    private static final float PAIR = 3;
    /**
     * Guides of each direction at most, the preview's best first, besides the open row's: every shot is badged, but a
     * crowded battle keeps its guides legible.
     */
    private static final int GUIDES = 50;
    /** Guides and traces keep this much space around both units' screen rectangles. */
    private static final float UNIT_GAP = 3;
    /** Traces: 1.6 wide, dash 2 5 with round caps; the Tactical View's are 2 wide, dash 5 5 (flat.js:55). */
    private static final float TRACE_WIDTH = 1.6f;
    private static final float TRACE_DASH = 2;
    private static final float TRACE_GAP = 5;
    private static final float FLAT_TRACE_WIDTH = 2;
    private static final float FLAT_TRACE_DASH = 5;
    /** Leaders: 1.2 wide to an 8-unit square diamond with a 1-unit white stroke. */
    private static final float LEADER_WIDTH = 1.2f;
    private static final float DIAMOND = 8;
    private static final float SQRT2 = (float) Math.sqrt(2);
    /** Attack results rise 30 units a second and fade over 1.6 s. */
    private static final float POP_SPEED = 30;
    private static final float POP_FADE = 1.6f;
    /** Gone at 1.8 s of 1x playback; faster playback shortens it, by half at most (overlay.js showShot). */
    private static final float POP_LIFE = 1.8f;
    private static final double POP_PACE = 2;
    /** Reading time is in real seconds, independent of the movement playback speed. */
    private static final float CHECK_HOLD = 3f;
    private static final float MULTIPLE_CHECK_HOLD = 6.5f;
    private static final float CHECK_FADE = .6f;
    private static final float CHECK_LIFT = 6;
    /** overlay.js frozenFx: while the playback is paused or reviewing, the newest pop-up is held at .35 s at most. */
    private static final float POP_FROZEN_AGE = .35f;
    /** Pop-ups of one unit stack: an older one rides this far over the next newer one (stackPops). */
    private static final float POP_GAP = 4;
    /** The stroke ramp's texel centres: clear outside, opaque inside. */
    private static final float CLEAR = .25f;
    private static final float OPAQUE = .75f;

    private static final Color GUIDE_OUT = UiTheme.alpha(UiTheme.MINT, .85f);
    private static final Color GUIDE_IN = rgba(240, 110, 100, .85f);
    private static final Color TRACE = UiTheme.alpha(Color.WHITE, .7f);
    private static final Color TRACE_PRIMARY = UiTheme.alpha(Color.WHITE, .95f);
    private static final Color FLAT_TRACE = UiTheme.alpha(Color.WHITE, .9f);
    private static final Color FLAT_TRACE_SECONDARY = UiTheme.alpha(UiTheme.CORAL, .9f);
    /** Spotting and TAG links: dotted light blue, 2.5 on and 4.5 off, with the link's icon on a disc halfway. */
    private static final Color LINK = Color.valueOf("8CC4FF");
    private static final float LINK_WIDTH = 1.6f;
    private static final float LINK_DASH = 2.5f;
    private static final float LINK_GAP = 4.5f;
    private static final float LINK_DISC = 16;
    private static final Color LEADER = UiTheme.alpha(Color.WHITE, .8f);
    private static final Color DIAMOND_FILL = Color.valueOf("EC6F64");
    private static final Color PIN_FILL = Color.valueOf("F2F5F1");
    private static final Color PIN_INK = Color.valueOf("17201E");
    private static final Color POP_HIT = Color.valueOf("FFD27A");
    private static final Color POP_MISS = Color.valueOf("E4E4E0");
    private static final Color POP_EDGE = Color.valueOf("6B4200");
    private static final Color POP_GLOW = rgba(255, 160, 40, .15f);
    private static final Color POP_SHADOW = rgba(0, 0, 0, .3f);

    private static final String TARGET_NUMBER = "GpuBoard.hud.common.targetNumber";
    private static final String HIT = "GpuBoard.hud.common.hit";
    private static final String MISS = "GpuBoard.hud.common.miss";

    private final UiKit ui;
    private final GpuHudState state;
    private final BoardCamera camera;
    private final GpuContactsPanel contacts;
    private final GpuNameplates nameplates;
    private final Texture white;
    /** Two texels, clear and opaque: every stroke is feathered across one unit on each side. */
    private final Texture ramp;
    /** An antialiased white disc for the waypoint numbers. */
    private final Texture disc;
    private final Drawable badgeBox;
    private final Drawable openBadgeBox;
    private final Drawable offBadgeBox;
    private final Table root = new Table();
    /** The #fx layer: guides, traces and leaders. */
    private final Strokes strokes = new Strokes();
    /** The Tactical View's "REAR" chip two hexes behind the enemy whose arcs the ground layer shades. */
    private final Table rear = new Table();
    private final Group pins = new Group();
    private final Group badges = new Group();
    private final List<RunBadge> runs = new ArrayList<>();
    private final Map<Kind, Texture> runIcons = new EnumMap<>(Kind.class);
    /** The playback pop-ups, oldest first: they age, then stack. */
    private final Group pops = new Group() {
        @Override
        public void act(float delta) {
            super.act(delta);
            stackPops();
        }
    };
    private final List<Pin> pinActors = new ArrayList<>();
    private final Map<Integer, Badge> badgeActors = new HashMap<>();
    /** The anchors of the targets that get a card this frame, for the leaders. */
    private final Map<TargetKey, Vector2> cardHeads = new HashMap<>();
    private Map<TargetKey, Rectangle> cards = Map.of();
    private GpuHud.Inputs inputs;
    private boolean frozen;
    private float popLife = POP_LIFE;

    /**
     * {@code camera} places the labels that belong to hexes (the waypoint numbers, guides from
     * the destination); {@code contacts} owns the guide toggles (F3), and the open preview row is the enemy the card
     * shows (F9); the pop-ups come from the state's playback history. The TN badges stand on the {@code nameplates},
     * which update first.
     */
    GpuBoardLabels(GpuHudKit kit, GpuBoardSource source, GpuHudState state, BoardCamera camera,
          GpuContactsPanel contacts, GpuNameplates nameplates) {
        ui = kit.ui;
        this.state = state;
        this.camera = camera;
        this.contacts = contacts;
        this.nameplates = nameplates;
        white = ui.skin.get("white", Texture.class);
        ramp = ramp();
        disc = disc(Math.round(2 * PIN_SIZE));
        badgeBox = box(rgba(23, 33, 33, .92f), UiTheme.alpha(UiTheme.CORAL, .7f), 4, 9);
        openBadgeBox = box(rgba(60, 30, 28, .95f), Color.WHITE, 4, 9);
        offBadgeBox = box(rgba(23, 33, 33, .92f), rgba(174, 187, 180, .35f), 4, 9);
        root.setName("board-labels");
        strokes.setName("board-fx");
        // Labels never take a press: the board below gets it, as the prototype's label layer lets it through.
        root.setTouchable(Touchable.disabled);
        rear.setName("rear-chip");
        rear.setBackground(box(rgba(255, 196, 84, .92f), rgba(255, 214, 140, 1), 2, 7));
        rear.add(ui.label(UiTheme.upper(text("GpuBoard.hud.labels.rear")), "hud-medium", 11, Color.valueOf("2A2112")));
        rear.pack();
        for (Group layer : List.of(pins, badges, pops)) {
            layer.setTransform(false);
        }
        root.addActor(rear);
        root.addActor(pins);
        root.addActor(badges);
        root.addActor(new Actor() {
            @Override
            public void draw(Batch batch, float parentAlpha) {
                var previous = batch.getColor().cpy();
                for (RunBadge badge : runs) {
                    float size = state.hoveredRun == badge.run() ? 28 : 23;
                    batch.setColor(1, 1, 1, parentAlpha);
                    batch.draw(runIcons.computeIfAbsent(badge.run().area().kind(), GpuBoardLabels::runIcon),
                          badge.at().x - size / 2, badge.at().y - size / 2, size, size);
                }
                batch.setColor(previous);
            }
        });
        root.addActor(pops);
    }

    @Override
    public Actor actor() {
        return root;
    }

    /**
     * The prototype's #fx layer: the fire preview's guides, the attack traces and the target cards' leaders. It spans
     * the window as {@link #actor()} does and lies under every board label, the nameplates included (r1 section 1.3),
     * so GpuHud gives it the labels layer's first slot.
     */
    Actor fx() {
        return strokes;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        this.inputs = inputs;
        GpuHud.HudView view = inputs.view();
        GpuHudData panels = inputs.frame().panels();
        BoardScene scene = inputs.frame().scene();
        strokes.reset();
        cardHeads.clear();
        // The badged units in the order of the preview's and the orders' lists.
        Set<Integer> badged = new LinkedHashSet<>();
        strokes.round = view.tactical();
        rear(scene, inputs.frame().status(), view);
        groundRuns(scene, view);
        plan(scene, panels.move(), view);
        preview(scene, panels.preview(), panels.move(), view, badged);
        fire(panels.fire(), view, badged);
        if (inputs.preferences().overlays().unitLinks()) {
            // View > Unit Links: the spotting and TAG lines, as the boards' C3 lines.
            links(inputs.frame().status().links(), view);
        }
        badgeActors.entrySet().removeIf(entry -> {
            boolean gone = !badged.contains(entry.getKey());
            if (gone) {
                entry.getValue().remove();
            }
            return gone;
        });
        GpuHudKit.stack(badged.stream().map(badgeActors::get).toList(), badgeActors.get(view.hoveredUnit()),
              badgeActors.get(state.cardUnit()));
        stackPops();
        // The playback's pop-ups: each step the history presented since the last frame, a shot as it lands.
        for (GpuPlaybackHistory.Step step : state.history.takeShown()) {
            if (step.attack() != null) {
                show(step.attack());
            } else if (step.roll() != null) {
                show(step.roll());
            } else {
                show(step.notFired());
            }
        }
        freeze(state.history.frozen());
        double pace = state.history.speed().rate / UnitMotion.Speed.NORMAL.rate;
        popLife = (float) (POP_LIFE / (pace > 0 ? Math.min(POP_PACE, pace) : 1));
    }

    /**
     * The target cards' rectangles by target, in this component's units, as the target cards placed them this frame;
     * a card that does not cover its target's anchor gets a leader to it (r1 3.13).
     */
    void cards(Map<TargetKey, Rectangle> placed) {
        cards = Map.copyOf(placed);
    }

    /**
     * Shows the pop-up of one presented attack at its target (A.10 J10): the damage and the locations hit over the
     * weapon, its cluster hits or "Location destroyed", or a miss with the roll against the target number of the
     * report entry linked to it. {@link #update} calls it when the shot lands, in live play and in review.
     */
    void show(GpuReportLog.CombatEvent attack) {
        GpuReportLog.Entry entry = inputs == null ? null : inputs.frame().reports().entries().stream()
              .filter(candidate -> attack.id().equals(candidate.attack())).findFirst().orElse(null);
        if (!attack.hit()) {
            // The roll line keeps its case, as the prototype's "7 vs 8+".
            boolean rolled = entry != null && entry.roll() != null && entry.targetNumber() != null;
            pop(attack.targetId(), text(MISS), rolled
                  ? text("GpuBoard.hud.labels.missRoll", entry.roll(), entry.targetNumber()) : "", false);
            return;
        }
        // Entity.getLocationAbbr(HitData) names a rear hit "CTR".
        String locations = attack.impacts().stream()
              .map(impact -> impact.rear() ? impact.location() + "R" : impact.location()).distinct()
              .collect(Collectors.joining(" "));
        String title = attack.damage() > 0 ? text("GpuBoard.hud.labels.damage", attack.damage(), locations).strip()
              : text(HIT);
        String sub = entry != null && entry.locationDestroyed() ? text("GpuBoard.hud.labels.locationDestroyed")
              : attack.missileHits() != null && attack.missiles() > 0
              ? text("GpuBoard.hud.labels.cluster", attack.weapon(), attack.missileHits(), attack.missiles())
              : attack.weapon();
        pop(attack.targetId(), title, UiTheme.upper(sub), true);
    }

    /** The same check and dice as the log, anchored to the unit that rolled. */
    void show(GpuReportLog.PsrItem roll) {
        var outcome = GpuEventLine.outcome(roll, true);
        String dice = GpuEventLine.dice(roll);
        if (roll.kind().group() == GpuReportLog.Kind.LAUNCH && inputs != null) {
            var unit = GpuHudState.unit(inputs.frame().status(), roll.entityId());
            String name = roll.kind() == GpuReportLog.CheckKind.BAY_DOOR ? roll.reasons()
                  : unit == null || unit.sensorContact() ? "" : unit.name();
            if (!name.isBlank()) {
                dice = text("GpuBoard.hud.labels.namedRoll", name, dice);
            }
        }
        pop(roll.entityId(), outcome.text(), dice, false, outcome.color());
    }

    /** Shows "Not fired" at the target of an attack entry that was impossible and so has no combat event (J10). */
    void show(GpuReportLog.Entry attack) {
        if (attack.notFired() != null) {
            pop(attack.targetId(), text("GpuBoard.hud.labels.notFired"), "", false);
        }
    }

    /**
     * While the playback is paused or reviewing, only the newest pop-up shows and it stays young (overlay.js
     * frozenFx); {@link #update} sets it from the playback history.
     */
    void freeze(boolean frozen) {
        this.frozen = frozen;
    }

    @Override
    public void dispose() {
        ramp.dispose();
        disc.dispose();
        runIcons.values().forEach(Texture::dispose);
    }

    private record RunBadge(GroundRun run, Vector2 at) { }

    private void groundRuns(BoardScene scene, GpuHud.HudView view) {
        runs.clear();
        state.hoveredRun = null;
        if (scene == null || scene.tiles().isEmpty() || scene.tactical().runs().isEmpty() || root.getStage() == null) {
            return;
        }
        var stage = root.getStage();
        var pointer = stage.screenToStageCoordinates(new Vector2(stage.host().pointerX(), stage.host().pointerY()));
        boolean overPanel = inputs.panelBounds().stream().anyMatch(panel -> panel.contains(pointer.x, pointer.y));
        root.stageToLocalCoordinates(pointer);
        var unit = state.presented(view.hoveredUnit());
        Coords hovered = unit != null && !unit.sensorContact() ? unit.position() : view.hovered();
        GroundRun overIcon = null;
        for (GroundRun run : scene.tactical().runs()) {
            if (hovered != null && run.area().hexes().contains(hovered)) { state.hoveredRun = run; }
            Coords first = run.area().hexes().getFirst();
            if (scene.tile(first) == null) { continue; }
            var centre = GpuBoardTagProjection.hexPoint(scene, first);
            Vector2 at = screen(centre);
            if (at == null) { continue; }
            // Take the lower right edge in screen space so the badge stays clear of the unit's nameplate.
            Vector2 edge = at;
            for (int corner = 0; corner < 6; corner++) {
                var point = screen(BoardGeometry.corner(first, centre.z / BoardGeometry.level(), corner));
                if (point != null && point.x - point.y > edge.x - edge.y) { edge = point; }
            }
            var badge = edge.cpy().add(5, -5);
            for (RunBadge other : runs) {
                if (other.at().dst(badge) < 23) { badge.x = other.at().x + 25; }
            }
            runs.add(new RunBadge(run, badge));
            if (pointer.dst(badge) <= 13) { overIcon = run; }
        }
        if (overIcon != null) { state.hoveredRun = overIcon; }
        if (overPanel || stage.host().touched() || view.playbackBusy() || inputs.dialog() != null
              || state.dialog != GpuHudState.Dialog.NONE) { state.hoveredRun = null; }
        if (state.hoveredRun != null) { highlightRun(scene, view, state.hoveredRun); }
    }

    private void highlightRun(BoardScene scene, GpuHud.HudView view, GroundRun run) {
        Vector2 previous = null;
        for (Coords cell : run.track()) {
            Vector2 point = hex(scene, cell);
            if (previous != null && point != null) {
                strokes.add(previous, point, null, null, 2, UiTheme.AMBER, 6, 4, true, true);
            }
            previous = point;
        }
        for (Coords cell : run.area().hexes()) {
            if (scene.tile(cell) == null) { continue; }
            float elevation = BoardTacticalGeometry.floatingZ(scene, cell) / BoardGeometry.level();
            previous = screen(BoardGeometry.corner(cell, elevation, 0));
            for (int corner = 1; corner <= 6; corner++) {
                var point = screen(BoardGeometry.corner(cell, elevation, corner));
                if (previous != null && point != null) {
                    strokes.add(previous, point, null, null, 2, UiTheme.AMBER, 0, 0, false, false);
                }
                previous = point;
            }
        }
        var bounds = view.unitRects().get(run.actor());
        if (bounds != null) {
            float x = bounds.x - 4, y = bounds.y - 4;
            for (int dx : new int[] { 1, -1 }) {
                for (int dy : new int[] { 1, -1 }) {
                    var corner = new Vector2(dx > 0 ? x : x + bounds.width + 8, dy > 0 ? y : y + bounds.height + 8);
                    strokes.add(corner, corner.cpy().add(7 * dx, 0), null, null, 2, UiTheme.AMBER, 0, 0, false, false);
                    strokes.add(corner, corner.cpy().add(0, 7 * dy), null, null, 2, UiTheme.AMBER, 0, 0, false, false);
                }
            }
        }
    }

    private static Texture runIcon(Kind kind) {
        var image = new java.awt.image.BufferedImage(96, 96, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        try {
            g.scale(4, 4);
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new java.awt.Color(21, 30, 30, 245));
            g.fillOval(0, 0, 24, 24);
            g.setColor(new java.awt.Color(255, 194, 96));
            g.drawOval(1, 1, 22, 22);
            g.setStroke(new java.awt.BasicStroke(1.7f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
            switch (kind) {
                case STRAFE -> {
                    g.drawLine(5, 13, 12, 6);
                    g.drawLine(7, 17, 17, 7);
                    g.drawLine(12, 18, 19, 11);
                }
                case STRIKE -> {
                    g.drawOval(7, 7, 10, 10);
                    for (int arm = 0; arm < 4; arm++) {
                        g.drawLine(12, 4, 12, 9);
                        g.rotate(Math.PI / 2, 12, 12);
                    }
                }
                case ALTITUDE, DIVE -> {
                    if (kind == Kind.DIVE) { g.rotate(Math.PI / 2, 12, 12); }
                    g.fillOval(8, 9, 12, 6);
                    g.fillPolygon(new int[] { 5, 11, 11, 5 }, new int[] { 8, 11, 13, 16 }, 4);
                }
            }
        } finally {
            g.dispose();
        }
        return UiPixels.rgba(image, Texture.Filter.LINEAR);
    }

    // The movement plan: the waypoint numbers (A.7 G8).

    private void plan(BoardScene scene, GpuMovePlan.Snapshot move, GpuHud.HudView view) {
        // Only a plotted route of a unit the HUD plans, on the board shown.
        boolean planned = scene != null && move.active() && move.planner() && move.destination() != null
              && !move.route().isEmpty() && move.route().getLast().boardId() == scene.boardId();
        List<GpuMovePlan.Step> shown = planned ? move.pins() : List.of();
        GpuFlight flight = move.active() && scene != null ? move.traits().flight() : null;
        List<GpuFlight.Owed> ahead = flight != null && flight.space() != null ? flight.owed() : List.of();
        while (pinActors.size() < Math.max(shown.size(), ahead.size())) {
            pinActors.add(new Pin(pinActors.size() + 1));
        }
        float scale = view.tactical() ? TACTICAL_PIN_SCALE : 1;
        Vector2 last = null;
        for (int index = 0; index < pinActors.size(); index++) {
            boolean owed = index < ahead.size() && ahead.get(index).boardId() == scene.boardId();
            Vector2 point = owed ? hex(scene, ahead.get(index).coords())
                  : index < shown.size() ? routePoint(scene, shown.get(index)) : null;
            if (owed && point != null) {
                if (last != null && last.dst(point) < (PIN_SIZE + 2) * scale) {
                    point = null;
                } else {
                    last = point;
                }
            }
            pinActors.get(index).place(point, scale, owed);
        }
    }

    /**
     * The "REAR" chip of the enemy whose arcs the Tactical View shades: two hexes behind it, opposite its facing;
     * hidden without arcs or outside the Tactical View.
     */
    private void rear(BoardScene scene, GpuBattleStatus.Snapshot status, GpuHud.HudView view) {
        GpuBattleStatus.Arc arc = status.arc();
        GpuBattleStatus.UnitStatus unit = status.units().stream().filter(listed -> listed.id() == arc.unitId())
              .findFirst().orElse(null);
        Vector2 at = !view.tactical() || unit == null || unit.facing() < 0 || arc.origin() == null ? null
              : hex(scene, arc.origin().translated((unit.facing() + 3) % 6, 2));
        rear.setVisible(at != null);
        if (at != null) {
            rear.setPosition(Math.round(at.x - rear.getWidth() / 2), Math.round(at.y - rear.getHeight() / 2));
        }
    }

    // The movement fire preview: TN badges and guides (A.6 F9).

    private void preview(BoardScene scene, GpuFirePreview.Snapshot preview, GpuMovePlan.Snapshot move,
          GpuHud.HudView view, Set<Integer> badged) {
        if (!preview.active()) {
            return;
        }
        // The open row is the enemy the card shows (GpuContactsPanel).
        int open = state.cardUnit();
        boolean outgoing = contacts == null || contacts.outgoingGuides();
        boolean incoming = contacts == null || contacts.incomingGuides();
        // Use the same destination level as the movement ghost, including floors and flight height.
        Rectangle body = preview.fromDestination() && !move.route().isEmpty() ? ghost(scene, preview, move, view)
              : view.unitRects().get(preview.unitId());
        Vector2 source = body == null ? null : body.getCenter(new Vector2());
        int outgoingGuides = 0;
        int incomingGuides = 0;
        for (GpuFirePreview.Contact contact : preview.contacts()) {
            if (contact.sensor()) {
                continue;
            }
            // Every shot and threat; the open row's stand out.
            boolean opened = contact.id() == open;
            GpuFirePreview.Side out = contact.outgoing();
            boolean shot = out.available() > 0;
            boolean threat = contact.incoming().available() > 0;
            if (shot) {
                badge(contact.id(), view, text(TARGET_NUMBER, shown(out.best())), percent(out.odds()), "",
                      opened ? openBadgeBox : badgeBox, badged);
            }
            Rectangle enemy = view.unitRects().get(contact.id());
            Vector2 target = enemy == null ? null : enemy.getCenter(new Vector2());
            boolean drawOut = outgoing && shot && (opened || outgoingGuides < GUIDES);
            boolean drawIn = incoming && threat && (opened || incomingGuides < GUIDES);
            if (source == null || target == null || !drawOut && !drawIn) {
                continue;
            }
            float width = opened ? GUIDE_OPEN_WIDTH : GUIDE_WIDTH;
            // A pair sits side by side: the outgoing guide right of the line from the shooter to the target.
            Vector2 aside = new Vector2(target).sub(source).nor().rotate90(-1).scl(drawOut && drawIn ? PAIR : 0);
            if (drawOut) {
                outgoingGuides++;
                strokes.add(new Vector2(source).add(aside), new Vector2(target).add(aside), body, enemy,
                      width, GUIDE_OUT, GUIDE_DASH, GUIDE_DASH, true, false);
            }
            if (drawIn) {
                incomingGuides++;
                strokes.add(new Vector2(target).sub(aside), new Vector2(source).sub(aside), enemy, body,
                      width, GUIDE_IN, GUIDE_DASH, GUIDE_DASH, true, false);
            }
        }
    }

    /** The spotting and TAG links between units, with an eye or a crosshair halfway. C3 links are drawn in the scene. */
    private void links(List<GpuBattleStatus.Link> links, GpuHud.HudView view) {
        for (GpuBattleStatus.Link link : links) {
            if (link.network()) {
                continue;
            }
            Rectangle from = view.unitRects().get(link.fromId());
            Rectangle to = view.unitRects().get(link.toId());
            if (from == null || to == null) {
                continue;
            }
            Vector2 start = from.getCenter(new Vector2());
            Vector2 end = to.getCenter(new Vector2());
            strokes.add(start, end, from, to, LINK_WIDTH, LINK, LINK_DASH, LINK_GAP, false, false);
            strokes.mark(start.lerp(end, .5f), link.kind() == GpuBattleStatus.Link.Kind.SPOT ? "spotting" : "locate");
        }
    }

    // Weapon declaration: TN badges on other enemies, traces and the anchors of the carded targets (A.8 H23, H32).

    private void fire(GpuFireOrders.Snapshot fire, GpuHud.HudView view, Set<Integer> badged) {
        if (!fire.active()) {
            return;
        }
        Set<TargetKey> carded = fire.carded();
        for (GpuFireOrders.Badge badge : fire.badges()) {
            // Target cards replace the labels of their units.
            if (carded.contains(TargetKey.unit(badge.targetId()))) {
                continue;
            }
            boolean reason = badge.reason() != null && !badge.reason().isEmpty();
            badge(badge.targetId(), view, reason ? "" : text(TARGET_NUMBER, shown(badge.value())),
                  reason ? "" : percent(badge.odds()), reason ? badge.reason() : "",
                  reason ? offBadgeBox : badgeBox, badged);
        }
        Vector2 middle = trace(fire.actorId(), view);
        for (GpuFireOrders.Target target : fire.targets()) {
            int unit = target.key().unitId();
            // A hex, building or minefield: its hex's centre.
            Vector2 to = unit != Entity.NONE ? trace(unit, view) : view.head(target.key());
            if (middle == null || to == null) {
                continue;
            }
            if (view.tactical()) {
                strokes.add(middle, to, view.unitRects().get(fire.actorId()), view.unitRects().get(unit),
                      FLAT_TRACE_WIDTH, target.primary() ? FLAT_TRACE : FLAT_TRACE_SECONDARY, FLAT_TRACE_DASH,
                      FLAT_TRACE_DASH, false, false);
            } else {
                strokes.add(middle, to, view.unitRects().get(fire.actorId()), view.unitRects().get(unit),
                      TRACE_WIDTH, target.primary() ? TRACE_PRIMARY : TRACE, TRACE_DASH, TRACE_GAP, false, true);
            }
        }
        for (TargetKey key : carded) {
            Vector2 head = view.head(key);
            if (head != null) {
                cardHeads.put(key, head);
            }
        }
    }

    /** A TN badge bottom-centred over the unit's nameplate (.tnb); a reason instead of a roll uses the .off look. */
    private void badge(int unit, GpuHud.HudView view, String value, String percent, String reason, Drawable box,
          Set<Integer> badged) {
        Vector2 head = view.unitHeads().get(unit);
        if (head == null || !badged.add(unit)) {
            return;
        }
        Badge badge = badgeActors.computeIfAbsent(unit, id -> new Badge());
        badge.show(value, percent, reason, box);
        badge.setPosition(Math.round(head.x - badge.getWidth() / 2),
              Math.round(nameplates.top(unit, head.y) + BADGE_RISE));
    }

    // Playback pop-ups (A.10 J10).

    /** A pop-up at a unit: the title in upper case over {@code sub} as given. */
    private void pop(int unit, String title, String sub, boolean hit) {
        pop(unit, title, sub, hit, null);
    }

    private void pop(int unit, String title, String sub, boolean hit, Color checkColor) {
        if (unit == Entity.NONE) {
            // An attack at a hex or a building: no unit, so the view gives the pop-up no place.
            return;
        }
        Pop added = new Pop(unit, UiTheme.upper(title), sub, hit, checkColor);
        if (checkColor != null) {
            // Checks presented together (e.g. a fighter and its bay door) share a longer reading window.
            for (Actor actor : pops.getChildren().reversed()) {
                Pop previous = (Pop) actor;
                if (previous.life > 0) {
                    break;
                }
                if (previous.checkColor != null) {
                    previous.hold = MULTIPLE_CHECK_HOLD;
                    added.hold = MULTIPLE_CHECK_HOLD;
                    break;
                }
            }
        }
        pops.addActor(added);
        stackPops();
    }

    /** All resolved results rise above the nameplate. The newest stays closest to the unit. */
    private void stackPops() {
        if (inputs == null || !pops.hasChildren()) {
            return;
        }
        Map<Integer, List<Pop>> stacks = new LinkedHashMap<>();
        for (Actor actor : pops.getChildren().reversed()) {
            Pop pop = (Pop) actor;
            pop.follow(inputs.view());
            if (pop.anchored && pop.getColor().a > 0 && (!frozen || pop.newest())) {
                stacks.computeIfAbsent(pop.unit, ignored -> new ArrayList<>()).add(pop);
            }
        }
        List<Rectangle> occupied = new ArrayList<>(inputs.panelBounds());
        occupied.addAll(inputs.view().unitRects().values());
        nameplates.addBounds(occupied, 1);
        Rectangle bounds = new Rectangle(POP_GAP, POP_GAP, inputs.metrics().width() - 2 * POP_GAP,
              inputs.metrics().height() - 2 * POP_GAP);
        for (List<Pop> stack : stacks.values()) {
            placeStack(stack, bounds, occupied);
        }
    }

    /** Reserve the whole rise, so a result never jumps sideways halfway through another unit's label. */
    private static void placeStack(List<Pop> stack, Rectangle bounds, List<Rectangle> occupied) {
        Pop first = stack.getFirst();
        Rectangle target = new Rectangle(first.anchor.x, first.anchor.y, 0, 0);
        float room = bounds.y + bounds.height - target.y - GpuCardPlacement.GAP;
        int start = 0;
        while (start < stack.size()) {
            float width = 0;
            float height = 0;
            float travel = 0;
            int end = start;
            while (end < stack.size()) {
                Pop pop = stack.get(end);
                float next = height + (end == start ? 0 : POP_GAP) + pop.getHeight();
                if (end > start && next > room) {
                    break;
                }
                width = Math.max(width, pop.getWidth());
                height = next;
                travel = Math.max(travel, pop.checkColor == null ? POP_SPEED * POP_FADE : CHECK_LIFT);
                end++;
            }
            travel = Math.clamp(room - height, 0, travel);
            var card = new GpuCardPlacement.Card(first.unit, width, height + travel, target);
            Rectangle box = GpuCardPlacement.above(card, bounds, occupied);
            occupied.add(box);
            float bottom = box.y;
            for (int i = start; i < end; i++) {
                Pop pop = stack.get(i);
                float lift = pop.checkColor == null ? pop.age * POP_SPEED : (1 - pop.getColor().a) * CHECK_LIFT;
                float y = Math.max(bottom, box.y + Math.min(travel, lift));
                pop.setPosition(Math.round(box.x + (width - pop.getWidth()) / 2), Math.round(y));
                bottom = y + pop.getHeight() + POP_GAP;
            }
            start = end;
        }
    }

    // Anchors, in this component's units: the HUD root spans the board camera's viewport from its lower left corner.

    /** A weapon line connects the centres of the displayed units, regardless of facing or camera mode. */
    private static Vector2 trace(int unit, GpuHud.HudView view) {
        Rectangle rect = view.unitRects().get(unit);
        return rect == null ? null : rect.getCenter(new Vector2());
    }

    /** Trim a centre-to-centre segment at both units, after any paired-guide offset. Overlapping ends draw nothing. */
    static boolean clip(Vector2 from, Vector2 to, Rectangle source, Rectangle target) {
        return clip(from, to, source, target, false);
    }

    /**
     * As {@link #clip(Vector2, Vector2, Rectangle, Rectangle)}; {@code round}: the units are the Tactical View's bases,
     * whose lines end on a circle just outside the ring their square bounds.
     */
    static boolean clip(Vector2 from, Vector2 to, Rectangle source, Rectangle target, boolean round) {
        Vector2 direction = new Vector2(to).sub(from);
        float length = direction.len();
        direction.nor();
        float start = round ? ringClearance(from, direction, source) : clearance(from, direction, source);
        float end = round ? ringClearance(to, new Vector2(direction).scl(-1), target)
              : clearance(to, new Vector2(direction).scl(-1), target);
        if (length <= start + end) { return false; }
        from.mulAdd(direction, start);
        to.mulAdd(direction, -end);
        return true;
    }

    /** Distance from a point to the circle just outside a base's ring, centred in its square, along the line. */
    private static float ringClearance(Vector2 point, Vector2 direction, Rectangle body) {
        if (body == null) { return 0; }
        Vector2 offset = new Vector2(point).sub(body.getCenter(new Vector2()));
        float radius = Math.max(body.width, body.height) / 2 * RING_GAP;
        // The far intersection of the line from the point with the circle: t^2 + 2bt + c = 0.
        float b = offset.dot(direction);
        float root = b * b - (offset.len2() - radius * radius);
        return root < 0 ? 0 : Math.max(0, -b + (float) Math.sqrt(root));
    }

    /** Distance from a point inside the padded unit rectangle to its edge along the line. */
    private static float clearance(Vector2 point, Vector2 direction, Rectangle body) {
        if (body == null) { return 0; }
        float exit = Float.POSITIVE_INFINITY;
        if (direction.x != 0) {
            exit = ((direction.x > 0 ? body.x + body.width + UNIT_GAP : body.x - UNIT_GAP) - point.x)
                  / direction.x;
        }
        if (direction.y != 0) {
            exit = Math.min(exit, ((direction.y > 0 ? body.y + body.height + UNIT_GAP : body.y - UNIT_GAP) - point.y)
                  / direction.y);
        }
        return Math.max(0, exit);
    }

    /**
     * The unit's screen rectangle at the planned elevation, or centred on the hex in the Tactical View.
     * Hide a stale preview's guides until its destination matches the current movement ghost.
     */
    private Rectangle ghost(BoardScene scene, GpuFirePreview.Snapshot preview, GpuMovePlan.Snapshot move,
          GpuHud.HudView view) {
        if (scene == null || move.entityId() != preview.unitId() || move.route().isEmpty()) { return null; }
        GpuMovePlan.Step end = move.route().getLast();
        if (!end.coords().equals(preview.from()) || end.boardId() != preview.boardId()) { return null; }
        Rectangle rect = view.unitRects().get(preview.unitId());
        Vector2 ground = plannedPoint(scene, end, view);
        if (rect == null || ground == null) {
            return null;
        }
        return new Rectangle(ground.x - rect.width / 2, view.tactical() ? ground.y - rect.height / 2 : ground.y,
              rect.width, rect.height);
    }

    /** Movement labels follow the exact floor; the Tactical View keeps its flat board projection. */
    private Vector2 plannedPoint(BoardScene scene, GpuMovePlan.Step step, GpuHud.HudView view) {
        BoardScene.Tile tile = scene.tile(step.coords());
        if (tile == null || step.boardId() != scene.boardId()) { return null; }
        return view.tactical() || step.level() == tile.elevation() ? hex(scene, step.coords())
              : screen(BoardGeometry.center(step.coords(), step.level()));
    }

    /**
     * The route's own point at a pinned waypoint, as the route is drawn: its hex's centre at its floor (the
     * hex's surface, water included, for a step on the ground), {@link GpuMoveRoute#LIFT} over it. Null off
     * this board, without a camera or behind it.
     */
    private Vector2 routePoint(BoardScene scene, GpuMovePlan.Step step) {
        BoardScene.Tile tile = scene.tile(step.coords());
        if (tile == null || step.boardId() != scene.boardId()) { return null; }
        Vector3 point = BoardGeometry.center(step.coords(), step.level());
        if (step.level() == tile.elevation()) { point.z = BoardGeometry.surfaceZ(tile); }
        return screen(point.add(0, 0, GpuMoveRoute.LIFT * BoardGeometry.WIDTH / 2));
    }

    /** A hex's visible surface, water included, in this component's units; null without a camera or behind it. */
    private Vector2 hex(BoardScene scene, Coords coords) {
        BoardScene.Tile tile = scene == null ? null : scene.tile(coords);
        return tile == null ? null : screen(new Vector3(BoardGeometry.centerX(coords), BoardGeometry.centerY(coords),
              BoardGeometry.surfaceZ(tile)));
    }

    /** A world point in this component's units; null without a camera or behind it. */
    private Vector2 screen(Vector3 world) {
        if (camera == null || root.getWidth() <= 0) {
            return null;
        }
        Vector2 point = GpuNameplates.project(camera.camera, world);
        return point == null ? null : point.scl(root.getWidth() / camera.camera.viewportWidth,
              root.getHeight() / camera.camera.viewportHeight);
    }

    /** A label box: its fill under a one-unit border, as CSS paints a background under a translucent border. */
    private Drawable box(Color fill, Color border, float vertical, float horizontal) {
        return UiTheme.pad(new EdgeBox(white, fill, border, 1, 1, 1, 1), vertical, horizontal);
    }

    private static Texture ramp() {
        ByteBuffer pixels = ByteBuffer.allocateDirect(8).putInt(0xFFFFFF00).putInt(0xFFFFFFFF);
        Texture texture = UiPixels.rgba(2, 1, pixels.flip(), Texture.Filter.LINEAR);
        return texture;
    }

    /** A white disc {@code size} texels wide with analytic edge coverage, drawn at half size and less. */
    private static Texture disc(int size) {
        ByteBuffer pixels = ByteBuffer.allocateDirect(size * size * 4);
        float half = size / 2f;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float coverage = Math.clamp(half - (float) Math.hypot(x + .5f - half, y + .5f - half), 0, 1);
                pixels.putInt(0xFFFFFF00 | Math.round(coverage * 255));
            }
        }
        Texture texture = UiPixels.rgba(size, size, pixels.flip(), Texture.Filter.LINEAR);
        return texture;
    }

    /** The prototype's SVG layer: straight and dashed strokes, feathered by one unit, and the leaders' diamonds. */
    private final class Strokes extends Actor {
        /** One stroke from {@code from} to {@code to}; a dash of 0 draws it solid. */
        private record Stroke(Vector2 from, Vector2 to, float width, Color color, float dash, float gap,
              boolean flowing, boolean round) { }

        /** A link's icon on a disc. */
        private record Mark(Vector2 at, String icon) { }

        private final List<Stroke> list = new ArrayList<>();
        private final List<Mark> marks = new ArrayList<>();
        /** The units are the Tactical View's bases: lines end on circles around their rings. */
        boolean round;
        private final float[] vertices = new float[20];
        /** Seconds of the guides' flow. */
        private float clock;

        Strokes() {
            setTouchable(Touchable.disabled);
        }

        void reset() {
            list.clear();
            marks.clear();
        }

        void add(Vector2 from, Vector2 to, Rectangle source, Rectangle target, float width, Color color,
              float dash, float gap, boolean flowing, boolean round) {
            from = new Vector2(from);
            to = new Vector2(to);
            if (clip(from, to, source, target, this.round)) {
                list.add(new Stroke(from, to, width, color, dash, gap, flowing, round));
            }
        }

        void mark(Vector2 at, String icon) {
            marks.add(new Mark(at, icon));
        }

        @Override
        public void act(float delta) {
            super.act(delta);
            clock += delta;
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            float x = getX();
            float y = getY();
            for (Stroke stroke : list) {
                line(batch, stroke, x, y, parentAlpha);
            }
            Color previous = batch.getColor().cpy();
            for (Mark mark : marks) {
                float half = LINK_DISC / 2;
                batch.setColor(.09f, .13f, .13f, .92f * parentAlpha);
                batch.draw(disc, x + mark.at().x - half, y + mark.at().y - half, LINK_DISC, LINK_DISC);
                batch.setColor(LINK.r, LINK.g, LINK.b, parentAlpha);
                ui.skin.getDrawable("icon-" + mark.icon()).draw(batch, x + mark.at().x - half + 2,
                      y + mark.at().y - half + 2, LINK_DISC - 4, LINK_DISC - 4);
            }
            batch.setColor(previous);
            // Leaders run from the nearest point of a card to its target's anchor, unless the card covers it.
            for (Map.Entry<TargetKey, Vector2> entry : cardHeads.entrySet()) {
                Rectangle card = cards.get(entry.getKey());
                Vector2 head = entry.getValue();
                if (card == null) {
                    continue;
                }
                Vector2 start = new Vector2(Math.max(card.x, Math.min(head.x, card.x + card.width)),
                      Math.max(card.y, Math.min(head.y, card.y + card.height)));
                if (start.equals(head)) {
                    continue;
                }
                line(batch, new Stroke(start, head, LEADER_WIDTH, LEADER, 0, 0, false, false), x, y, parentAlpha);
                // An 8-unit square turned 45 degrees, its 1-unit stroke centred on its edge.
                diamond(batch, x + head.x, y + head.y, (DIAMOND / 2 + .5f) * SQRT2, Color.WHITE,
                      parentAlpha);
                diamond(batch, x + head.x, y + head.y, (DIAMOND / 2 - .5f) * SQRT2, DIAMOND_FILL,
                      parentAlpha);
            }
        }

        /** One stroke; dashes start at its origin and flow toward its end at the guides' speed. */
        private void line(Batch batch, Stroke stroke, float x, float y, float alpha) {
            Vector2 along = new Vector2(stroke.to()).sub(stroke.from());
            float length = along.len();
            if (length < .5f) {
                return;
            }
            along.scl(1 / length);
            float color = Color.toFloatBits(stroke.color().r, stroke.color().g, stroke.color().b,
                  stroke.color().a * alpha);
            float ax = x + stroke.from().x;
            float ay = y + stroke.from().y;
            if (stroke.dash() <= 0) {
                segment(batch, ax, ay, along, 0, length, stroke.width() / 2, color);
                return;
            }
            float period = stroke.dash() + stroke.gap();
            float phase = stroke.flowing() ? clock / GUIDE_SECONDS * period % period : 0;
            // Round caps reach half the width past each dash.
            float cap = stroke.round() ? stroke.width() / 2 : 0;
            for (float start = phase - period; start < length; start += period) {
                float from = Math.max(0, start - cap);
                float to = Math.min(length, start + stroke.dash() + cap);
                if (to > from) {
                    segment(batch, ax, ay, along, from, to, stroke.width() / 2, color);
                }
            }
        }

        /** A piece of a stroke: an opaque core and a one-unit feather on each side that fades to clear. */
        private void segment(Batch batch, float x, float y, Vector2 along, float from, float to, float half,
              float color) {
            float startX = x + along.x * from;
            float startY = y + along.y * from;
            float endX = x + along.x * to;
            float endY = y + along.y * to;
            float core = Math.max(0, half - .5f);
            float outer = half + .5f;
            quad(batch, startX, startY, endX, endY, -along.y, along.x, -core, core, OPAQUE, OPAQUE, color);
            quad(batch, startX, startY, endX, endY, -along.y, along.x, core, outer, OPAQUE, CLEAR, color);
            quad(batch, startX, startY, endX, endY, -along.y, along.x, -outer, -core, CLEAR, OPAQUE, color);
        }

        /** The band between two offsets across a segment, its texture running from {@code u1} to {@code u2}. */
        private void quad(Batch batch, float startX, float startY, float endX, float endY, float acrossX,
              float acrossY, float offset1, float offset2, float u1, float u2, float color) {
            corner(0, startX + acrossX * offset1, startY + acrossY * offset1, color, u1);
            corner(5, startX + acrossX * offset2, startY + acrossY * offset2, color, u2);
            corner(10, endX + acrossX * offset2, endY + acrossY * offset2, color, u2);
            corner(15, endX + acrossX * offset1, endY + acrossY * offset1, color, u1);
            batch.draw(ramp, vertices, 0, vertices.length);
        }

        private void diamond(Batch batch, float x, float y, float radius, Color color, float alpha) {
            float packed = Color.toFloatBits(color.r, color.g, color.b, color.a * alpha);
            corner(0, x, y - radius, packed, OPAQUE);
            corner(5, x + radius, y, packed, OPAQUE);
            corner(10, x, y + radius, packed, OPAQUE);
            corner(15, x - radius, y, packed, OPAQUE);
            batch.draw(ramp, vertices, 0, vertices.length);
        }

        private void corner(int offset, float x, float y, float color, float u) {
            vertices[offset] = x;
            vertices[offset + 1] = y;
            vertices[offset + 2] = color;
            vertices[offset + 3] = u;
            vertices[offset + 4] = .5f;
        }
    }

    /** A TN badge (.tnb): the roll in 700 15 Condensed white and its odds in 500 11 ink2, or a muted reason. */
    private final class Badge extends Table {
        private final Label value = ui.label("", "hud-phase", 15, Color.WHITE);
        private final Label odds = ui.label("", "hud-medium", 11, UiTheme.ACCENT);
        private final Label reason = ui.label("", "hud-medium", 10.5f, UiTheme.MUTED);
        private List<Object> shown = List.of();

        Badge() {
            setName("tn-badge");
            setTouchable(Touchable.disabled);
            badges.addActor(this);
        }

        void show(String roll, String percent, String why, Drawable box) {
            List<Object> next = List.of(roll, percent, why, box);
            if (next.equals(shown)) {
                return;
            }
            shown = next;
            clearChildren();
            setBackground(box);
            if (why.isEmpty()) {
                value.setText(roll);
                odds.setText(percent);
                // The odds sit on the roll's baseline.
                add(value).bottom();
                add(odds).bottom().padLeft(BADGE_GAP).padBottom(1);
            } else {
                reason.setText(why);
                add(reason);
            }
            pack();
        }
    }

    /** One waypoint's number: a disc centred on the route at its waypoint, {@code scale} times its size. */
    private final class Pin {
        private final Label label;
        private float scale;
        private boolean owed;
        private final Group badge = new Group() {
            @Override
            public void draw(Batch batch, float parentAlpha) {
                Color previous = batch.getColor().cpy();
                // The soft shadow 2 below, then the disc.
                for (float spread : new float[] { 6, 3 }) {
                    batch.setColor(0, 0, 0, .18f * parentAlpha);
                    batch.draw(disc, getX() - spread * scale / 2, getY() - (2 + spread / 2) * scale,
                          getWidth() + spread * scale, getHeight() + spread * scale);
                }
                Color fill = owed ? PIN_INK : PIN_FILL;
                batch.setColor(fill.r, fill.g, fill.b, parentAlpha);
                batch.draw(disc, getX(), getY(), getWidth(), getHeight());
                batch.setColor(previous);
                super.draw(batch, parentAlpha);
            }
        };

        Pin(int number) {
            badge.setName("pin-" + number);
            badge.setTransform(false);
            label = ui.label(String.valueOf(number), "hud-medium", PIN_TEXT, PIN_INK);
            badge.addActor(label);
            pins.addActor(badge);
            resize(1);
        }

        void place(Vector2 point, float scale, boolean owed) {
            badge.setVisible(point != null);
            if (point != null) {
                if (this.owed != owed) {
                    this.owed = owed;
                    label.getStyle().fontColor = owed ? UiTheme.AMBER : PIN_INK;
                }
                if (scale != this.scale) { resize(scale); }
                badge.setPosition(Math.round(point.x - badge.getWidth() / 2),
                      Math.round(point.y - badge.getHeight() / 2));
            }
        }

        /** The circle, its number and its shadow at {@code scale} times their size. */
        private void resize(float scale) {
            this.scale = scale;
            badge.setSize(PIN_SIZE * scale, PIN_SIZE * scale);
            UiKit.size(label, "hud-medium", PIN_TEXT * scale);
            label.pack();
            label.setPosition(Math.round((badge.getWidth() - label.getWidth()) / 2),
                  Math.round((badge.getHeight() - label.getHeight()) / 2));
        }
    }

    /**
     * A playback pop-up (.pop3d): 800 26 Condensed gold with a dark edge and a glow for a hit, 16 light grey
     * letter-spaced for a miss or a roll, and a 700 11 Condensed white line under it; rising and fading.
     */
    private final class Pop extends Group {
        private final int unit;
        private final boolean hit;
        private final Color checkColor;
        private final Label title;
        private final Label sub;
        private final Vector2 anchor = new Vector2();
        private boolean anchored;
        /** The age the pop-up shows, held while frozen, and the time since it appeared, which always runs. */
        private float age;
        private float life;
        private float hold;

        Pop(int unit, String titleText, String subText, boolean hit, Color checkColor) {
            this.unit = unit;
            this.hit = hit;
            this.checkColor = checkColor;
            hold = checkColor == null ? 0 : CHECK_HOLD;
            setName("pop-up");
            setTransform(false);
            setTouchable(Touchable.disabled);
            title = hit ? ui.label(titleText, "hud-phase", 26, Color.WHITE)
                  : ui.label(titleText, "hud-main", 16, Color.WHITE);
            sub = ui.label(subText, "hud-caption", 11, Color.WHITE);
            title.pack();
            sub.pack();
            float subHeight = subText.isEmpty() ? 0 : sub.getHeight();
            title.setPosition(0, subHeight);
            addActor(title);
            if (!subText.isEmpty()) {
                addActor(sub);
            }
            setSize(Math.max(title.getWidth(), sub.getWidth()), title.getHeight() + subHeight);
            title.setX(Math.round((getWidth() - title.getWidth()) / 2));
            sub.setX(Math.round((getWidth() - sub.getWidth()) / 2));
        }

        /** Follow the unit and keep the last anchor when it leaves the view. */
        void follow(GpuHud.HudView view) {
            Rectangle body = view.unitRects().get(unit);
            Vector2 head = view.unitHeads().get(unit);
            if (head != null || body != null) {
                float x = head != null ? head.x : body.x + body.width / 2;
                float top = head != null ? head.y : body.y + body.height;
                if (body != null) {
                    top = Math.max(top, body.y + body.height);
                }
                anchor.set(x, Math.max(top, nameplates.top(unit, top)));
                anchored = true;
            }
        }

        private boolean newest() {
            return pops.getChildren().getLast() == this;
        }

        @Override
        public void act(float delta) {
            super.act(delta);
            life += delta;
            age = frozen ? Math.min(age, POP_FROZEN_AGE) : age + delta;
            float fade = checkColor == null ? POP_FADE : CHECK_FADE;
            getColor().a = 1 - Math.clamp((age - hold) / fade, 0f, 1f);
            // The layer places the pop-ups that stay once all of them aged.
            if (life >= (checkColor == null ? popLife : hold + fade) && !(frozen && newest())) {
                remove();
            }
        }

        @Override
        public void draw(Batch batch, float parentAlpha) {
            if ((frozen && !newest()) || !anchored || getColor().a <= 0 || parentAlpha <= 0) {
                return;
            }
            if (hit) {
                // text-shadow: 0 2px 0 #6b4200, 0 0 16px rgba(255, 160, 40, .6), 0 2px 8px #000; the last lowest.
                for (float[] offset : new float[][] { { -2, -3 }, { 2, -3 }, { 0, -5 } }) {
                    layer(batch, offset[0], offset[1], POP_SHADOW, POP_SHADOW, parentAlpha);
                }
                for (float[] offset : new float[][] { { -3, 0 }, { 3, 0 }, { 0, 3 }, { 0, -3 } }) {
                    layer(batch, offset[0], offset[1], POP_GLOW, POP_GLOW, parentAlpha);
                }
                layer(batch, 0, -2, POP_EDGE, POP_EDGE, parentAlpha);
            } else {
                // text-shadow: 0 2px 6px #000.
                for (float[] offset : new float[][] { { -1, -2 }, { 1, -2 }, { 0, -3 } }) {
                    layer(batch, offset[0], offset[1], POP_SHADOW, POP_SHADOW, parentAlpha);
                }
            }
            layer(batch, 0, 0, checkColor != null ? checkColor : hit ? POP_HIT : POP_MISS, Color.WHITE, parentAlpha);
        }

        /** The two lines once, moved by (dx, dy) and drawn in the given colours. */
        private void layer(Batch batch, float dx, float dy, Color titleColor, Color subColor, float alpha) {
            title.setColor(titleColor);
            sub.setColor(subColor);
            moveBy(dx, dy);
            super.draw(batch, alpha);
            moveBy(-dx, -dy);
        }
    }
}
