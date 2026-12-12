/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudKit.signed;
import static megamek.client.ui.gdx.UiKit.text;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;

/**
 * One chip over the planned route's destination: a shortcut that repeats the dock's Confirm move where the player
 * looks, as the deployment's chip does over a placed unit (battle HUD layout, rule 2). Its main button says what the
 * move is ("Move · Run 5/5") and, on a second line, what it buys (TMM and heat); the line under the button takes the
 * route's gait colour. It stands on the destination's head, where the route's ghost carries the unit's pose (the
 * Tactical View's base ring north). After Move, the dock's context command while it answers the unit's situation
 * (Stand up, Unjam…); a plain stance stays in the dock. A unit that changes elevation (a VTOL) gets Go down and Go up
 * as the chip's ends, its elevation leading the second line. Esc, a right-click or the dock's Clear take a route back,
 * so the chip has no Clear of its own. Beside the ghost, quiet turn arrows turn it (the dock keeps Turn left and Turn
 * right in More), and their tips teach the drag that faces any hex. The column (chip, setup tag) and the arrows are the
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
    private static final float BUTTON = GpuBoardChip.BUTTON;
    private static final float GAP = GpuBoardChip.GAP;
    /** Move's least width and the context's. */
    private static final float CONFIRM = 96;
    private static final float CONTEXT = 72;
    /** The gait line under Move: 2 units high, inset from the button's rounded corners. */
    private static final float GAIT_HEIGHT = 2;
    private static final float GAIT_INSET = 4;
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
    private final Table chip = new Table();
    /** A walk-on unit's setup tag while it sets up its entry, above the chip: deployment's {@link GpuSetupTag}. */
    private final GpuSetupTag tag;

    private final UiButton confirm;
    private final Label confirmTip;
    /** Move's second line: the elevation, TMM and heat the route ends with. */
    private final Label stats;
    private final Cell<Label> statsCell;
    /** The route's gait colour under Move. */
    private final Image gait;
    private final UiButton clear;
    private final Label clearTip;
    private final Cell<UiButton> clearCell;
    /** The turn arrows beside the ghost, the board chip's, as deployment's. */
    private final GpuBoardChip.TurnArrows turns;
    private final UiButton context;
    private final Cell<UiButton> contextCell;
    /** Go down and Go up, the chip's ends for a unit that changes elevation. */
    private final UiButton lower;
    private final UiButton higher;
    private final Label lowerTip;
    private final Label higherTip;
    private final Cell<UiButton> lowerCell;
    private final Cell<UiButton> higherCell;
    /** The height choice the ends step while the unit sets up its entry, deployment's {@link GpuDeployHeight}. */
    private final GpuDeployHeight deployHeight;
    /** Where a flight's owed hexes leave the map, an amber tag: "FLIES OFF · 18 HEXES UNUSED". */
    private final Table flyOff = new Table();
    private final Label flyOffLabel;
    /** The walk-on unit whose entry height the ends choose now, or -1 while they plot Go up and Go down. */
    private int placingId = -1;
    private GpuHud.Inputs inputs;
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
        confirm = ui.button("hud-confirm", "check", text("GpuBoard.hud.move.confirm"), null);
        confirm.setName("move-confirm-done");
        confirmTip = ui.tip(confirm).getActor();
        stats = ui.label("", "hud-sub", 10, Color.WHITE);
        stats.setName("move-confirm-stats");
        confirm.details.add(stats);
        confirm.row();
        statsCell = confirm.add(stats).colspan(2);
        UiKit.onChange(confirm, this::confirm);
        gait = new Image(ui.skin.get("white", Texture.class));
        gait.setName("move-confirm-gait");
        gait.setTouchable(Touchable.disabled);
        context = ui.button("hud-confirm-step", null, "", null);
        context.setName("move-confirm-context");
        context.getLabel().setEllipsis(true);
        context.getCell(context.getLabel()).minWidth(0);
        UiKit.onChange(context, this::pressContext);
        clear = ui.button("hud-confirm-clear", "close", null, null);
        clear.setName("move-confirm-clear");
        clearTip = ui.tip(clear).getActor();
        UiKit.onChange(clear, () -> source.moves().clearOrWithdraw());
        lower = ui.button("hud-confirm-step", "chevron-down", null, null);
        lower.setName("move-confirm-height-down");
        lowerTip = ui.tip(lower).getActor();
        UiKit.onChange(lower, () -> stepHeight(GO_DOWN, -1));
        higher = ui.button("hud-confirm-step", "chevron-up", null, null);
        higher.setName("move-confirm-height-up");
        higherTip = ui.tip(higher).getActor();
        UiKit.onChange(higher, () -> stepHeight(GO_UP, 1));
        lowerCell = chip.add(lower).width(BUTTON).minHeight(BUTTON).fillY().padRight(GAP);
        chip.add(confirm).minWidth(CONFIRM).minHeight(BUTTON).fillY();
        contextCell = chip.add(context).minWidth(CONTEXT).minHeight(BUTTON).fillY().padLeft(GAP);
        clearCell = chip.add(clear).width(BUTTON).minHeight(BUTTON).fillY().padLeft(GAP);
        higherCell = chip.add(higher).width(BUTTON).minHeight(BUTTON).fillY().padLeft(GAP);
        chip.addActor(gait);
        chip.setVisible(false);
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
        Ghost ghost = ghost(inputs);
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        boolean flight = move.traits().flight() != null;
        // A flight turns by MegaMek's Turn, which only some aerospace units have (not a spheroid in atmosphere), and
        // only where its straight hexes allow one: until then its turn arrows hide. A ground unit turns where its
        // facing matters (not infantry whose weapons all fire around it).
        BoardScene.Command turn = flight ? command(TURN) : null;
        boolean turning = ghost != null && (flight ? usable(turn) && (move.traits().flight().turnLeft().able()
              || move.traits().flight().turnRight().able()) : move.facingMatters());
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
        // Walk-on step 1: Enter settles the entry hex, facing, height, mode and setup; step 2's ✕ goes back to it.
        entering = settingUp && entry.placed();
        boolean entered = ownEntry && entry.stage() == GpuBoardSource.EntryStage.ENTERED;
        boolean staying = move.route().isEmpty() && !move.traits().converting();
        mainId = staying ? holdId() : doneId();
        confirm.setText(UiTheme.upper(entering ? text("GpuBoard.hud.move.entry.enter")
              : staying ? text("GpuBoard.hud.move.hold")
              : text("GpuBoard.hud.move.confirmPlan", move.typeLabel(), move.cost(), move.budget())));
        confirmTip.setText(entering ? text("GpuBoard.hud.move.entry.enterTip",
              GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE))
              : staying ? text("GpuBoard.hud.move.holdTip") : text("GpuBoard.hud.move.confirmTip",
              GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE)));
        // A flight's Move waits while its velocity still owes hexes: the tip says how many.
        boolean waits = !entering && !usable(command(mainId));
        confirm.setDisabled(waits);
        if (waits && flight && move.traits().flight().togo() > 0) {
            confirmTip.setText(text("GpuBoard.hud.move.flightOwes", move.traits().flight().togo()));
        }
        // The second line: the elevation it ends at (a unit that changes it), then what the route buys.
        List<String> parts = new ArrayList<>();
        if (placing != null) {
            parts.add(deployHeight.label(placing));
        } else if (elevates) {
            parts.add(GpuDeployHeight.label(GpuDeployHeight.Kind.of(move.traits()), move.traits().elevation()));
        }
        if (!staying) {
            parts.add(text("GpuBoard.hud.move.confirmStats", signed(move.tmm()), signed(move.heat())));
        }
        String line = UiTheme.upper(String.join(" · ", parts));
        stats.setText(line);
        statsCell.setActor(line.isEmpty() ? null : stats);
        BoardScene.Command pick = GpuMoveContext.pick(inputs.frame().scene().commands());
        // Situation commands (Unload, Unjam, ...) are steps of the move; a walk-on unit takes none before it entered
        boolean pressing = !settingUp && GpuMoveContext.pressing(pick);
        contextId = pressing ? pick.id() : "";
        context.setVisible(pressing);
        if (pressing) {
            context.setText(UiTheme.upper(GpuMoveContext.caption(pick)));
        }
        // Without a context command its cell closes. Only a walked-on unit without a route has ✕: Esc, a right-click
        // and the dock's Clear take a route back.
        contextCell.setActor(pressing ? context : null).minWidth(pressing ? CONTEXT : 0)
              .padLeft(pressing ? GAP : 0);
        boolean clears = staying && move.walkedOn();
        clear.setVisible(clears);
        clearCell.setActor(clears ? clear : null).width(clears ? BUTTON : 0).padLeft(clears ? GAP : 0);
        clearTip.setText(text(entering ? "GpuBoard.hud.move.entry.withdrawTip" : entered
              ? "GpuBoard.hud.move.entry.setupTip" : "GpuBoard.hud.dock.withdrawWalkOn"));
        lower.setVisible(elevates);
        higher.setVisible(elevates);
        lowerCell.setActor(elevates ? lower : null).width(elevates ? BUTTON : 0).padRight(elevates ? GAP : 0);
        higherCell.setActor(elevates ? higher : null).width(elevates ? BUTTON : 0).padLeft(elevates ? GAP : 0);
        if (placing != null) {
            lowerTip.setText(text("GpuBoard.hud.move.entry.heightDown"));
            higherTip.setText(text("GpuBoard.hud.move.entry.heightUp"));
            lower.setDisabled(false);
            higher.setDisabled(false);
        } else if (elevates) {
            lowerTip.setText(label(down));
            higherTip.setText(label(up));
            lower.setDisabled(!usable(down));
            higher.setDisabled(!usable(up));
        }
        chip.invalidate();
        chip.pack();
        showGait(move, staying || waits);
        Vector2 head = ghost.head();
        // On the unit's own hex its tag stands on the same head: the controls stand on the tag.
        float bottom = ghost.home() ? Math.max(head.y, nameplates.top(move.entityId(), head.y)) : head.y;
        // While the unit sets up its entry, a changed setup shows on the chip as deployment's does.
        GpuDeploySetup.Choice setup = entering ? source.setupChoice() : null;
        boolean tagged = setup != null && setup.unitId() == move.entityId() && !setup.tag().isEmpty();
        tag.setVisible(tagged);
        if (tagged) {
            tag.show(setup);
        }
        // The board chip's column, as deployment's: the chip on the head, the tag on top.
        GpuBoardChip.stack(root.getParent(), head.x, bottom + LIFT, null, chip, tag);
        if (turning) {
            turns.show(text("GpuBoard.hud.move.turnLeftTip",
                        GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_LEFT)),
                  text("GpuBoard.hud.move.turnRightTip",
                        GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_RIGHT)), true, root.getParent(),
                  ghost.middle(), ghost.width, chip);
        }
    }

    /** The route's gait colour (its last step's band, in the player's movement colours) along Move's bottom. */
    private void showGait(GpuMovePlan.Snapshot move, boolean hidden) {
        GpuMovePlan.Band band = hidden || move.route().isEmpty() ? null : move.route().getLast().band();
        Integer rgb = band == null || inputs.preferences() == null ? null
              : inputs.preferences().movementColors().get(band);
        gait.setVisible(rgb != null);
        if (rgb == null) {
            return;
        }
        gait.setColor(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, 1);
        gait.setBounds(confirm.getX() + GAIT_INSET, confirm.getY() + 1, confirm.getWidth() - 2 * GAIT_INSET,
              GAIT_HEIGHT);
        gait.toFront();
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
     * on its head and the turn arrows at its sides.
     */
    private record Ghost(Vector2 ground, float width, float height, boolean tactical, boolean home) {
        Vector2 head() {
            return new Vector2(ground).add(0, (tactical ? GpuBoardLabels.RING_NORTH : GpuBoardLabels.TIP_HEIGHT) * height);
        }

        /** The ghost's middle: the Tactical View's ring centre, else .55 up the unit as the labels' middle. */
        Vector2 middle() {
            return tactical ? new Vector2(ground) : new Vector2(ground).add(0, MIDDLE * height);
        }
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
              || move.holdingRemaining() > 0) {
            return null;
        }
        GpuBattleStatus.UnitStatus unit = GpuHudState.unit(status, move.entityId());
        boolean onBoard = unit != null && unit.position() != null && unit.boardId() == scene.boardId();
        // A flight keeps its controls while MegaMek's Done waits for the hexes its velocity still owes: its height row
        // and turns stay by the unit, and the chip's Move waits, disabled.
        boolean flight = move.traits().flight() != null;
        Coords coords;
        float level;
        boolean home;
        if (move.route().isEmpty()) {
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
            home = onBoard && coords.equals(unit.position());
        }
        BoardScene.Tile tile = scene.tile(coords);
        Vector2 point = tile == null ? null : screen(inputs, tile, level);
        if (point == null) {
            return null;
        }
        Rectangle rect = inputs.view().unitRects().get(move.entityId());
        return new Ghost(point, rect == null ? 0 : rect.width, rect == null ? 0 : rect.height,
              inputs.view().tactical(), home);
    }

    /**
     * The point at {@code level} over {@code tile} in the HUD's coordinates (y up), on its surface in the Tactical View
     * or at its own level; null off screen.
     */
    private Vector2 screen(GpuHud.Inputs inputs, BoardScene.Tile tile, float level) {
        Coords coords = tile.coords();
        Vector3 world = inputs.view().tactical() || level == tile.elevation()
              ? new Vector3(BoardGeometry.centerX(coords), BoardGeometry.centerY(coords), BoardGeometry.surfaceZ(tile))
              : BoardGeometry.center(coords, level);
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
