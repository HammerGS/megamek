/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudKit.signed;
import static megamek.client.ui.toolkit.UiKit.text;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.common.ManeuverType;
import megamek.common.board.Coords;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * One chip over the planned route's destination: a shortcut that repeats the dock's Confirm move where the player
 * looks, as the deployment's chip does over a placed unit (battle HUD layout, rule 2). Its main button says what the
 * move is ("Move · Run 5/5") and, on a second line, what it buys (TMM and heat); the line under the button takes the
 * route's gait colour. It stands on the destination's head, where the route's ghost carries the unit's pose (the
 * Tactical View's base ring north). After Move, the dock's context command while it answers the unit's situation
 * (Stand up, Unjam…); a plain stance stays in the dock. A unit that changes elevation (a VTOL) gets Go down and Go up
 * as the chip's ends, its elevation leading the second line. Esc, a right-click or the dock's Clear take a route back,
 * so the chip has no Clear of its own. Ground units choose their facing on the projected hex; flights retain their
 * turn handles. The column (chip, setup tag) and the handles are the
 * board chip's ({@link GpuBoardChip}), as deployment's. Before the unit has a route the chip stands on the unit itself,
 * offering Hold (the dock's Hold position: Done for a walked-on unit, whose entry MegaMek has yet to commit) and, for
 * a walked-on unit, ✕ to take the walk-on back; on its own hex the chip stands above the unit's tag. A walk-on unit
 * setting up its entry (walk-on step 1) gets Enter instead of Hold, its ends stepping the height it enters at, and its
 * changed setup as an amber tag above the chip; once it entered, ✕ takes it back to that step. The controls show only
 * in the player's own movement turn while the destination (or the unit) is on the shown board and on screen, and
 * MegaMek's Done (Hold position before a route) is enabled.
 */
final class GpuMoveConfirm implements GpuHud.Component {
    private static final float LIFT = GpuBoardChip.LIFT;
    /** The context's least width. */
    private static final float CONTEXT = 72;
    private static final float MIDDLE = GpuBoardChip.TurnArrows.MIDDLE;
    private static final String GO_UP = MoveCommand.MOVE_RAISE_ELEVATION.getCmd();
    private static final String GO_DOWN = MoveCommand.MOVE_LOWER_ELEVATION.getCmd();
    private static final String TURN = MoveCommand.MOVE_TURN.getCmd();
    /** How far the fly-off tag stands above the hex the flight leaves the map from, clear of its exit arrow. */
    private static final float FLY_OFF_LIFT = 22;

    private final GpuHudState state;
    private final GpuBoardSource source;
    private final BoardCamera camera;
    private final GpuNameplates nameplates;
    private final Group root = new Group();
    /** The board chip: Move (or Hold, Enter), the context, ✕ and, for a unit that changes elevation, its ends. */
    private final GpuBoardChip.Chip chip;
    /** A walk-on unit's setup tag while it sets up its entry, above the chip: deployment's {@link GpuSetupTag}. */
    private final GpuSetupTag tag;

    private final GpuFacingRing ring;
    private final GpuBoardChip.TurnArrows turns;
    private final UiButton context;
    /** The height choice the ends step while the unit sets up its entry, deployment's {@link GpuDeployHeight}. */
    private final GpuDeployHeight deployHeight;
    /** Where a flight's owed hexes leave the map, an amber tag: "FLIES OFF · 18 HEXES UNUSED". */
    private final Table flyOff = new Table();
    private final Label flyOffLabel;
    /** The walk-on unit whose entry height the ends choose now, or -1 while they plot Go up and Go down. */
    private int placingId = -1;
    private GpuHud.Inputs inputs;
    private Ghost ghost;
    private Rectangle coastBounds;
    private String contextId = "";
    private String mainId = "";
    /** Whether the chip's main button enters a walk-on unit (walk-on step 1) instead of MegaMek's command. */
    private boolean entering;

    GpuMoveConfirm(GpuHudKit kit, GpuBoardSource source, GpuHudState state, BoardCamera camera,
          GpuNameplates nameplates, GpuDeployHeight deployHeight) {
        this.state = state;
        this.source = source;
        this.camera = camera;
        this.nameplates = nameplates;
        this.deployHeight = deployHeight;
        UiKit ui = kit.ui;
        root.setName("move-confirm");
        root.setTransform(false);
        root.setTouchable(Touchable.childrenOnly);
        ring = new GpuFacingRing(ui, root, source, camera);
        chip = new GpuBoardChip.Chip(ui, "move-confirm", this::confirm,
              step -> stepHeight(step < 0 ? GO_DOWN : GO_UP, step), () -> source.moves().clearOrWithdraw());
        context = ui.button("hud-confirm-step", null, "", null);
        context.setName("move-confirm-context");
        context.getLabel().setEllipsis(true);
        context.getCell(context.getLabel()).minWidth(0);
        UiKit.onChange(context, this::pressContext);
        chip.slot(context, CONTEXT);
        root.addActor(chip);
        tag = new GpuSetupTag(ui, "move-confirm-setup-tag", null);
        root.addActor(tag);
        turns = new GpuBoardChip.TurnArrows(ui, root, "move-confirm-turn", step -> source.moves().turn(step));
        flyOff.setName("move-confirm-fly-off-box");
        flyOff.setBackground(ui.skin.getDrawable("deploy-tag"));
        flyOff.setTouchable(Touchable.disabled);
        flyOff.add(ui.icon("fly-off", 12, UiTheme.AMBER)).padRight(5);
        flyOffLabel = ui.label("", "hud-button", 10, UiTheme.AMBER);
        flyOffLabel.setName("move-confirm-fly-off");
        flyOff.add(flyOffLabel);
        flyOff.setVisible(false);
        root.addActor(flyOff);
    }

    @Override
    public Actor actor() {
        return root;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        this.inputs = inputs;
        showFlyOff(inputs);
        ghost = ghost(inputs);
        coastBounds = null;
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        boolean flight = move.traits().flight() != null && !move.setsUpEntry();
        // A flight turns by MegaMek's Turn, and only where its straight hexes allow one: until then its turn arrows
        // hide. An Immelmann or Split-S turns to any facing for free until it flies on, and a spheroid in atmosphere
        // turns free in place though MegaMek disables its Turn. A ground unit turns where its facing matters (not
        // infantry whose weapons all fire around it).
        BoardScene.Command turn = flight ? command(TURN) : null;
        GpuFlight flying = move.traits().flight();
        boolean groundRing = GpuFacingRing.covers(inputs.frame());
        ring.beginFrame(inputs.frame());
        boolean turning = ghost != null && !groundRing && (flight ? (usable(turn)
              || flying.vector() && (usable(command(MoveCommand.MOVE_TURN_LEFT.getCmd()))
                    || usable(command(MoveCommand.MOVE_TURN_RIGHT.getCmd())))
              || flying.actions().facing() != ManeuverType.MAN_NONE
              || flying.turnLeft().free() || flying.turnRight().free())
              && (flying.turnLeft().able() || flying.turnRight().able()) : move.facingMatters());
        chip.setVisible(ghost != null);
        if (!turning) {
            turns.hide();
        }
        BoardScene.Command up = command(GO_UP);
        BoardScene.Command down = command(GO_DOWN);
        GpuBoardSource.WalkOnEntry entry = source == null ? null : source.walkOnEntry();
        if (entry == null) {
            entry = GpuBoardSource.WalkOnEntry.NONE;
        }
        boolean ownEntry = entry.unitId() == move.entityId();
        boolean settingUp = ownEntry && entry.stage() == GpuBoardSource.EntryStage.SETTING_UP;
        // While the unit sets up its entry, the chip's ends choose among the heights it could deploy at there, as
        // deployment's do; afterwards they plot Go up and Go down.
        GpuBoardSource.HeightChoice placing = ghost != null && settingUp && deployHeight != null
              ? deployHeight.choice(move.entityId()) : null;
        placingId = placing == null ? -1 : move.entityId();
        boolean elevates = ghost != null && (settingUp ? placing != null : steps(inputs.frame().scene(), move));
        if (ghost == null) {
            tag.setVisible(false);
            entering = false;
            return;
        }
        if (!ghost.home() && inputs.view().hoveredUnit() != move.entityId()) {
            // A ghost over the unit's own hex (an Immelmann's climb) would read through any of the tag: it hides.
            boolean over = !(flight && flying.vector()) && !move.route().isEmpty()
                  && move.route().getLast().coords().equals(position(inputs, move));
            nameplates.yieldTo(move.entityId(), new Rectangle(ghost.ground().x - ghost.width() / 2, ghost.ground().y,
                  ghost.width(), ghost.height()), over ? 0 : GpuNameplates.YIELDED_TAG_OPACITY);
        }
        // Walk-on step 1: Enter settles the entry hex, facing, height, mode and setup; step 2's ✕ goes back to it.
        entering = settingUp && entry.placed();
        boolean entered = ownEntry && entry.stage() == GpuBoardSource.EntryStage.ENTERED;
        GpuTransport transport = move.traits().transport();
        boolean staying = move.route().isEmpty() && !move.traits().converting()
              && (transport == null || !transport.planned());
        boolean owes = flight && flying.left() > 0 && flying.actions().landing().armed() == null
              && flying.actions().ramming().armed() == null;
        mainId = staying && !owes ? holdId() : doneId();
        boolean drifting = flight && flying.vector();
        // A flight's Move waits while its velocity still owes hexes: the tip says how many.
        boolean waits = !entering && (owes || !usable(command(mainId)));
        chip.main(entering ? text("GpuBoard.hud.move.entry.enter")
              : drifting ? text("SpaceFlight.arrival", flying.space().end().getBoardNum(), GpuHudKit.facing(move.facing()))
              : staying && !owes ? text("GpuBoard.hud.move.hold")
              : flight ? text("GpuBoard.hud.move.confirmFlight", flying.thrust(),
                    flying.space() == null ? flying.safe() : flying.max())
              : text("GpuBoard.hud.move.confirmPlan", move.typeLabel(), move.cost(), move.budget()),
              entering ? text("GpuBoard.hud.move.entry.enterTip",
                    GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE))
              : staying && !drifting ? text("GpuBoard.hud.move.holdTip") : text("GpuBoard.hud.move.confirmTip",
                    GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE)), waits);
        if (waits && owes && flying.togo() > 0) {
            chip.mainTip(text("GpuBoard.hud.move.flightOwes", flying.togo()));
        }
        // The second line: the elevation it ends at (a unit that changes it), then what the route buys.
        List<String> parts = new ArrayList<>();
        if (placing != null) {
            parts.add(deployHeight.label(placing));
        } else if (elevates) {
            parts.add(GpuDeployHeight.label(GpuDeployHeight.Kind.of(move.traits()), move.traits().elevation()));
        }
        if ((!staying || drifting) && flight) {
            if (flying.space() != null && !drifting && flying.overThrust()) {
                parts.add(text("SpaceFlight.over"));
            }
            // Aero earn no target movement modifier (Compute.getEarnedTargetMovementModifier): evading is what counts
            GpuFlightActions.Evade evade = move.traits().flight().actions().evade();
            if (evade.planned()) {
                parts.add(text("GpuBoard.hud.move.confirmEvading", signed(evade.bonus())));
            }
            parts.add(text("GpuBoard.hud.move.confirmHeat", signed(move.heat())));
        } else if (!staying) {
            GpuGroundActions ground = move.traits().ground();
            if ((ground != null) && (ground.evade() != null) && ground.evade().planned()) {
                parts.add(text("GpuBoard.hud.move.confirmEvading", signed(ground.evade().bonus())));
            }
            parts.add(text("GpuBoard.hud.move.confirmStats", signed(move.tmm()), signed(move.heat())));
        }
        chip.stats(String.join(" · ", parts));
        BoardScene.Command pick = GpuMoveContext.pick(inputs.frame().scene().commands(),
              move.traits().transport() != null);
        // Situation commands (Unload, Unjam, ...) are steps of the move; a walk-on unit takes none before it entered
        boolean pressing = !settingUp && GpuMoveContext.pressing(pick);
        contextId = pressing ? pick.id() : "";
        if (pressing) {
            context.setText(UiTheme.upper(GpuMoveContext.caption(pick)));
        }
        chip.slot(pressing);
        // Only a walked-on unit without a route has ✕: Esc, a right-click and the dock's Clear take a route back.
        chip.clear(staying && move.walkedOn(), text(entering ? "GpuBoard.hud.move.entry.withdrawTip" : entered
              ? "GpuBoard.hud.move.entry.setupTip" : "GpuBoard.hud.dock.withdrawWalkOn"));
        if (placing != null) {
            chip.ends(true, text("GpuBoard.hud.move.entry.heightDown"), text("GpuBoard.hud.move.entry.heightUp"),
                  true, true);
        } else {
            chip.ends(elevates, label(down), label(up), usable(down), usable(up));
        }
        chip.pack(staying || waits ? null : gait(move));
        if (flying != null && flying.vector() && flying.space().plan() != null) {
            clearVector(inputs, move.entityId(), flying.space());
        }
        Vector2 head = ghost.head();
        float bottom = head.y;
        if (groundRing && move.facingMatters()) {
            float top = ring.show(inputs, state, ghost.coords(), ghost.level(), move.facing());
            if (ghost.home()) {
                nameplates.clearRing(move.entityId(), inputs.view().unitHeads().get(move.entityId()), top);
            }
            bottom = Math.max(bottom, top);
        }
        if (ghost.home()) {
            bottom = Math.max(bottom, nameplates.top(move.entityId(), head.y));
        }
        float turnWidth = ghost.width();
        if (drifting) {
            // The facing chevron and the offset thrust arrow can both extend past a small fighter's sprite.
            float width = hexWidth();
            bottom = Math.max(bottom, ghost.ground().y + width * .57f);
            turnWidth = Math.max(turnWidth, width * (flying.space().changed() ? 1.3f : 1.1f));
            // Braking can leave the original destination immediately above the new one.
            if (coastBounds != null && coastBounds.overlaps(new Rectangle(head.x - chip.getWidth() / 2,
                  bottom + LIFT, chip.getWidth(), chip.getHeight()))) {
                bottom = coastBounds.y + coastBounds.height;
            }
        }
        // While the unit sets up its entry, a changed setup shows on the chip as deployment's does.
        GpuDeploySetup.Choice setup = entering ? source.setupChoice() : null;
        boolean tagged = setup != null && setup.unitId() == move.entityId() && !setup.tag().isEmpty();
        tag.setVisible(tagged);
        if (tagged) {
            tag.show(setup);
        }
        // The board chip's column, as deployment's: the chip on the head, the tag on top.
        GpuBoardChip.stack(root.getParent(), head.x, bottom + LIFT, chip, tag);
        if (turning) {
            turns.show(text("GpuBoard.hud.move.turnLeftTip",
                        GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_LEFT)),
                  text("GpuBoard.hud.move.turnRightTip",
                        GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_RIGHT)), true, root.getParent(),
                  ghost.middle(), turnWidth, chip);
        }
    }

    /** The unit's hex on the board now, or null off it. */
    private static Coords position(GpuHud.Inputs inputs, GpuMovePlan.Snapshot move) {
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(inputs.frame().status(), move.entityId());
        return unit == null ? null : unit.position();
    }

    /** The route's gait colour: its last step's band in the player's movement colours, or null. */
    private Integer gait(GpuMovePlan.Snapshot move) {
        GpuMovePlan.Band band = move.route().isEmpty() ? null : move.route().getLast().band();
        return band == null || inputs.preferences() == null ? null : inputs.preferences().movementColors().get(band);
    }

    private static boolean usable(BoardScene.Command command) {
        return command != null && command.enabled();
    }

    /** The chip's situation command; a down Mek's Stand up stands it in the plan, keeping the route, as the dock's. */
    private void pressContext() {
        if (contextId.equals(GpuMoveContext.GET_UP) && inputs != null
              && inputs.frame().panels().move().traits().stand() != null) {
            source.moves().toggleStand();
        } else {
            run(contextId);
        }
    }

    private static String label(BoardScene.Command command) {
        return command == null ? "" : command.label();
    }

    /** A chip end: while the unit sets up its entry it steps the height it enters at, else it runs MegaMek's {@code command}. */
    private void stepHeight(String command, int step) {
        if (placingId >= 0) {
            deployHeight.step(placingId, step, false);
        } else {
            run(command);
        }
    }

    /**
     * The destination's ghost on screen (y up): its ground point, the unit's screen size and the view. The chip stands
     * on its head and the ground facing ring surrounds its base.
     */
    private record Ghost(Coords coords, float level, Vector2 ground, float width, float height, boolean tactical,
          boolean home) {
        Vector2 head() {
            return new Vector2(ground).add(0, (tactical ? GpuBoardLabels.RING_NORTH : GpuBoardLabels.TIP_HEIGHT) * height);
        }

        /** The ghost's middle: the Tactical View's ring centre, else .55 up the unit as the labels' middle. */
        Vector2 middle() {
            return tactical ? new Vector2(ground) : new Vector2(ground).add(0, MIDDLE * height);
        }
    }

    private void clearVector(GpuHud.Inputs inputs, int unitId, GpuFlight.Space space) {
        var scene = inputs.frame().scene();
        var start = scene.tile(space.plan().origin());
        var end = scene.tile(space.end());
        if (start == null || end == null) {
            return;
        }
        Vector2 origin = screen(inputs, start, ghost.level());
        Vector2 target = screen(inputs, end, ghost.level());
        if (space.changed() && !space.plan().offBoard()) {
            var tile = scene.tile(space.plan().unpowered());
            Vector2 coast = tile == null ? null : screen(inputs, tile, ghost.level());
            if (coast != null) {
                coastBounds = vectorBounds(coast);
                if (space.end().equals(space.plan().origin())) {
                    target = coast;
                }
            }
        }
        if (origin != null && target != null && target.y > origin.y) {
            nameplates.clearVector(unitId, inputs, origin, target, hexWidth());
        }
    }

    private float hexWidth() {
        return BoardGeometry.width() / camera.camera.zoom * root.getParent().getWidth() / camera.camera.viewportWidth;
    }

    private Rectangle vectorBounds(Vector2 center) {
        float width = hexWidth();
        return new Rectangle(center.x - width / 2, center.y - width / 2, width, width);
    }

    /** Stage-space obstacles and base heights for movement checks, after the chip and nameplates have settled. */
    void movementBounds(List<Rectangle> occupied, Map<Coords, Float> bases) {
        nameplates.addBounds(occupied, 1);
        for (BoardScene.Unit unit : inputs.frame().scene().units()) {
            Rectangle rect = inputs.view().unitRects().get(unit.id());
            if (rect != null) {
                var at = unit.location();
                float base = unit.id() == inputs.frame().panels().move().entityId()
                      ? checkBase(at.coords(), at.elevation(), rect.y) : rect.y;
                bases.merge(at.coords(), base, Math::min);
                occupied.add(rect);
            }
        }
        if (ghost != null) {
            if (coastBounds != null) {
                occupied.add(coastBounds);
                occupied.add(vectorBounds(ghost.ground()));
            }
            float bottom = ghost.ground().y - (ghost.tactical() ? ghost.height() / 2 : 0);
            bases.merge(ghost.coords(), checkBase(ghost.coords(), ghost.level(), bottom), Math::min);
            occupied.add(new Rectangle(ghost.ground().x - ghost.width() / 2, bottom, ghost.width(), ghost.height()));
            occupied.add(new Rectangle(chip.getX(), chip.getY(), chip.getWidth(), chip.getHeight()));
            turns.addBounds(occupied);
            ring.addBounds(occupied);
        }
    }

    /** In isometric view the unit rectangle ends at the ground point, not the near edge of its footprint. */
    private float checkBase(Coords coords, float level, float bottom) {
        BoardScene.Tile tile = inputs.frame().scene().tile(coords);
        if (tile == null || camera == null || root.getParent() == null) {
            return bottom;
        }
        float scale = root.getParent().getHeight() / camera.camera.viewportHeight;
        float z = screenZ(inputs, tile, level);
        Vector3 corner = new Vector3();
        Vector3 projected = new Vector3();
        for (int i = 0; i < 6; i++) {
            BoardGeometry.corner(corner, coords, 0, i).z = z;
            if (BoardCamera.project(camera.camera, corner, projected)) {
                bottom = Math.min(bottom, projected.y * scale);
            }
        }
        return bottom;
    }

    /**
     * The destination's ghost this frame, or the unit itself before it has a route, or null while there is nothing to
     * confirm: not the player's movement turn, a dialog or the forces overview over the board, no planned unit on the
     * shown board (or a walk-on unit not yet entered), the point off screen, or MegaMek's Done (Hold position without
     * a route) not enabled.
     */
    private Ghost ghost(GpuHud.Inputs inputs) {
        BoardScene scene = inputs.frame().scene();
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuBoardSource.WalkOnEntry entry = source == null ? null : source.walkOnEntry();
        // A unit setting up its entry has the chip even outside the planner (an aerospace unit, a Fighter LAM).
        boolean settingUp = entry != null && entry.unitId() == move.entityId()
              && entry.stage() == GpuBoardSource.EntryStage.SETTING_UP;
        if (scene == null || camera == null || inputs.dialog() != null || state.overview || !status.myTurn()
              || !status.phase().isMovement() || state.turnLocked(status) || !move.active()
              || !move.planner() && move.traits().flight() == null && !settingUp
              || move.holdingRemaining() > 0 || move.attacks().shown() != null) {
            return null;
        }
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, move.entityId());
        boolean onBoard = unit != null && unit.position() != null && unit.boardId() == scene.boardId();
        // A flight keeps its controls while MegaMek's Done waits for the hexes its velocity still owes: its height ends
        // and turns stay by the unit, and the chip's Move waits, disabled.
        boolean flight = move.traits().flight() != null;
        Coords coords;
        float level;
        boolean home;
        if (!settingUp && flight && move.traits().flight().vector()) {
            BoardScene.Unit drawn = drawn(scene, move.entityId());
            if (drawn == null || !onBoard || move.traits().entering()) { return null; }
            coords = move.traits().flight().space().end();
            level = drawn.location().elevation();
            home = coords.equals(unit.position());
        } else if (move.route().isEmpty()) {
            BoardScene.Unit drawn = drawn(scene, move.entityId());
            BoardScene.Command hold = command(move.traits().converting() ? doneId() : holdId());
            if (move.traits().entering() || !onBoard || drawn == null || hold == null
                  || !hold.enabled() && !flight) {
                return null;
            }
            coords = drawn.location().coords();
            level = drawn.location().elevation();
            home = true;
        } else {
            GpuMovePlan.Step last = move.route().getLast();
            BoardScene.Command done = command(doneId());
            if (last.boardId() != scene.boardId() || done == null || !done.enabled() && !flight) {
                return null;
            }
            coords = last.coords();
            level = last.level();
            // A flight's ghost that climbs or dives in place (an Immelmann, a Split-S) hangs over the unit, not on it.
            BoardScene.Unit drawn = flight ? drawn(scene, move.entityId()) : null;
            home = onBoard && coords.equals(unit.position())
                  && (drawn == null || Math.abs(drawn.location().elevation() - level) < .5f);
        }
        BoardScene.Tile tile = scene.tile(coords);
        Vector2 point = tile == null ? null : screen(inputs, tile, level);
        if (point == null) {
            return null;
        }
        Rectangle rect = inputs.view().unitRects().get(move.entityId());
        return new Ghost(coords, level, point, rect == null ? 0 : rect.width, rect == null ? 0 : rect.height,
              inputs.view().tactical(), home);
    }

    private static float screenZ(GpuHud.Inputs inputs, BoardScene.Tile tile, float level) {
        return inputs.view().tactical() || level == tile.elevation()
              ? BoardGeometry.surfaceZ(tile) : level * BoardGeometry.level();
    }

    /**
     * The point at {@code level} over {@code tile} in the HUD's coordinates (y up), on its surface in the Tactical View
     * or at its own level; null off screen.
     */
    private Vector2 screen(GpuHud.Inputs inputs, BoardScene.Tile tile, float level) {
        Coords coords = tile.coords();
        Vector3 world = new Vector3(BoardGeometry.centerX(coords), BoardGeometry.centerY(coords),
              screenZ(inputs, tile, level));
        Actor parent = root.getParent();
        Vector2 point = GpuNameplates.project(camera.camera, world);
        if (point == null || parent == null || parent.getWidth() <= 0) {
            return null;
        }
        return point.scl(parent.getWidth() / camera.camera.viewportWidth,
              parent.getHeight() / camera.camera.viewportHeight);
    }

    /**
     * The fly-off tag over the hex where the acting flight's owed hexes leave the map, in the player's own movement
     * turn while no dialog or forces overview covers the board.
     */
    private void showFlyOff(GpuHud.Inputs inputs) {
        BoardScene scene = inputs.frame().scene();
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuFlight flight = move.active() ? move.traits().flight() : null;
        GpuFlight.Exit exit = flight == null || move.traits().entering() ? null : flight.exit();
        BoardScene.Tile tile = exit == null || scene == null ? null : scene.tile(exit.from());
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, move.entityId());
        boolean shown = tile != null && camera != null && inputs.dialog() == null && !state.overview
              && status.myTurn() && status.phase().isMovement() && !state.turnLocked(status) && unit != null
              && unit.boardId() == scene.boardId();
        Vector2 point = null;
        if (shown) {
            BoardScene.Unit drawn = drawn(scene, move.entityId());
            float level = !move.route().isEmpty() ? move.route().getLast().level()
                  : drawn == null ? tile.elevation() : drawn.location().elevation();
            point = screen(inputs, tile, level);
        }
        flyOff.setVisible(point != null);
        if (point == null) {
            return;
        }
        flyOffLabel.setText(UiTheme.upper(text("GpuBoard.hud.flight.tag", exit.unused())));
        flyOff.pack();
        flyOff.setPosition(Math.round(point.x - flyOff.getWidth() / 2), Math.round(point.y + FLY_OFF_LIFT));
    }

    /** The scene's unit {@code id} (its first part), or null. */
    private static BoardScene.Unit drawn(BoardScene scene, int id) {
        for (BoardScene.Unit unit : scene.units()) {
            if (unit.id() == id) {
                return unit;
            }
        }
        return null;
    }

    /** The dock's Hold position: the skip, or Done for a walked-on unit without a route. */
    private String holdId() {
        return inputs == null ? "" : inputs.frame().panels().phase().holdId(inputs.frame().panels().move());
    }

    /** Whether the chip has Go down and Go up as its ends: a unit that changes elevation, with either command. */
    static boolean steps(BoardScene scene, GpuMovePlan.Snapshot move) {
        return scene != null && move.traits().elevates() && scene.commands().stream()
              .anyMatch(command -> command.id().equals(GO_UP) || command.id().equals(GO_DOWN));
    }

    private String doneId() {
        return inputs == null ? "" : inputs.frame().panels().phase().doneId();
    }

    private BoardScene.Command command(String id) {
        BoardScene scene = inputs == null ? null : inputs.frame().scene();
        if (scene == null || id == null || id.isEmpty()) {
            return null;
        }
        for (BoardScene.Command command : scene.commands()) {
            if (command.id().equals(id)) {
                return command;
            }
        }
        return null;
    }

    /** The chip's main button: Enter for a walk-on unit setting up its entry, else Move or Hold. */
    private void confirm() {
        if (entering && inputs != null) {
            source.setEntered(inputs.frame().panels().move().entityId(), true);
        } else {
            run(mainId);
        }
    }

    private void run(String id) {
        BoardScene.Command command = command(id);
        if (command != null && command.enabled()) {
            command.action().run();
        }
    }
}
