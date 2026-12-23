/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SHIFT;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_T;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;

import java.io.IOException;
import java.util.List;

import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.panels.phaseDisplay.MovementDisplay;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.moves.MovePath;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;

/** A local client's movement turn. Only the packet transport is replaced. */
final class VulkanMovementCheck {
    private enum Step {
        PRONE, CENTERED, SWEEP, STAND, HOVER, BOARD, DISTANT, LEAVE, CHOOSE, LOCKED, CROSS, TACTICAL, DIRECT, AUTO, RISK, TIP,
        RESET, OVERLAYS, ENABLE, DAMAGE, DISABLE, HIDE, START, WALK, PLAN, MAP, TURN, FACE, ARROW, CONFIRM_HOVER,
        CLEAR, REPLAN, DONE
    }

    private Coords destination;
    private int actor, frames, facing, standCost, sweep;
    private float initialZoom, proneHeight;
    private boolean openedMap;
    private Entity unit;
    private GpuBoardSource source;
    private Step step = Step.PRONE;
    private MovementDisplay display;
    private volatile Packet sent;
    private int sends;

    /** The clear hex the fixture's mover just vacated. */
    void destination(Coords coords) {
        destination = coords;
    }

    void begin(ClientGUI gui, int id) {
        GpuBoardSource.requireSwingThread();
        actor = id;
        source = GpuBoardWindow.sourceFor(gui);
        var client = gui.getClient();
        var game = client.getGame();
        unit = game.getEntity(id);
        // The first plan includes a real piloting roll for standing up.
        unit.setProne(true);
        unit.moved = EntityMovementType.MOVE_NONE;
        unit.setDone(false);
        unit.setFacing(unit.getPosition().direction(destination));
        unit.setSecondaryFacing(unit.getFacing());
        client.changePhase(GamePhase.MOVEMENT);
        game.setTurnVector(List.of(new GameTurn(unit.getOwnerId())));
        game.setTurnIndex(0, Player.PLAYER_NONE);
        display = (MovementDisplay) gui.getCurrentPanel();
        display.selectEntity(id);
    }

    void sent(Packet packet) {
        if (packet.command() == PacketCommand.ENTITY_MOVE) {
            GpuBoardSource.requireSwingThread();
            sends++;
            sent = packet;
        }
    }

    /** Wait for the next published client state before sending each gesture through Vulkan's input path. */
    boolean presented(VulkanBoardSession session, BoardSource.Frame frame) throws IOException {
        var plan = frame.panels().move();
        if (++frames > 160) {
            throw new AssertionError("Movement stalled at " + step + ", actor " + frame.status().actorId()
                  + ", mode " + plan.mode() + ", destination " + plan.destination() + ", cost " + plan.cost());
        }
        if (sent != null) {
            if (step != Step.DONE) { throw new AssertionError("Movement sent before Done at " + step); }
            VulkanUiCheck.onSwing(this::verifySent);
            return true;
        }
        // The phase change can animate the unit falling. Finish playback before issuing a command.
        var state = session.input().battle().hud.state;
        if (state.history.running()) {
            state.history.skip();
            return false;
        }
        if (!GpuBoardClicks.planning(frame) || plan.entityId() != actor || frame.status().actorId() != actor
              || state.turnLocked(frame.status())) {
            return false;
        }
        var camera = session.input().battle().camera;
        switch (step) {
            case PRONE -> {
                var pose = session.units().posed(actor);
                if (plan.traits().stand() == null || pose == null) { break; }
                var bounds = pose.world();
                proneHeight = bounds.max.z - bounds.min.z;
                initialZoom = camera.camera.zoom;
                camera.center(BoardGeometry.center(unit.getPosition(), frame.scene().tile(unit.getPosition()).elevation()));
                camera.zoom(BoardGeometry.width() / (145 * initialZoom));
                camera.orbit(34, -12);
                step = Step.CENTERED;
            }
            case CENTERED -> {
                var pose = session.units().posed(actor);
                if (pose == null || state.facingPreview == null) { break; }
                var bounds = pose.world();
                if (Math.abs(bounds.getCenterX() - BoardGeometry.centerX(unit.getPosition())) > .1f
                      || Math.abs(bounds.getCenterY() - BoardGeometry.centerY(unit.getPosition())) > .1f) {
                    break;
                }
                VulkanClientCheck.capture(session, "client-prone");
                hoverFacing(session, 2);
                step = Step.SWEEP;
            }
            case SWEEP -> {
                var preview = state.facingPreview;
                if (sweep == 0 && (preview == null || preview.facing() != 2)) { break; }
                if (preview == null || preview.facing() != 2 && preview.facing() != 3
                      || plan.facing() != unit.getFacing() || !plan.route().isEmpty()) {
                    throw new AssertionError("Lost the prone SE to S preview at " + sweep + ": " + preview);
                }
                if (sweep == 6) { VulkanClientCheck.capture(session, "client-prone-seam"); }
                if (sweep < 12) {
                    var from = VulkanClientCheck.visibleButton(session, "move-confirm-facing-2");
                    var to = VulkanClientCheck.visibleButton(session, "move-confirm-facing-3");
                    if (from == null || to == null) { throw new AssertionError("Missing prone facing arrows"); }
                    var p = from.lerp(to, ++sweep / 12f);
                    var metrics = session.window().metrics();
                    session.input().move(p.x / metrics.ratioX(), p.y / metrics.ratioY());
                    break;
                }
                if (preview.facing() != 3) { throw new AssertionError("Sweep did not reach south"); }
                session.input().move(1, 1);
                VulkanClientCheck.button(session, "dock-context");
                step = Step.STAND;
            }
            case STAND -> {
                if (!plan.traits().stand().planned() || state.facingPreview == null || !state.facingPreview.standing()) {
                    break;
                }
                if (!unit.getPosition().equals(plan.destination()) || plan.facing() != unit.getFacing()
                      || !plan.legal() || plan.rolls().isEmpty() || plan.facingCosts().stream().anyMatch(mp -> mp != plan.cost())) {
                    throw new AssertionError("Standing changed hex, facing or free facing costs: " + plan.facingCosts());
                }
                if (!standingAt(session, plan.facing())) { break; }
                VulkanClientCheck.capture(session, "client-standing");
                standCost = plan.cost();
                facing = (plan.facing() + 3) % 6;
                hoverFacing(session, facing);
                step = Step.HOVER;
            }
            case HOVER -> {
                if (state.facingPreview == null || state.facingPreview.facing() != facing) {
                    hoverFacing(session, facing);
                    break;
                }
                if (plan.cost() != standCost || plan.facing() != unit.getFacing() || !unit.isProne()) {
                    throw new AssertionError("Hover edited the stand");
                }
                if (!standingAt(session, facing)) { break; }
                VulkanClientCheck.capture(session, "client-stand-hover");
                facing = pointAcrossBoard(session);
                step = Step.BOARD;
            }
            case BOARD -> {
                if (state.facingPreview == null || state.facingPreview.facing() != unit.getFacing()
                      || !standingAt(session, unit.getFacing())) { break; }
                session.input().key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_PRESS, GLFW_MOD_SHIFT);
                facing = pointAcrossBoard(session);
                step = Step.DISTANT;
            }
            case DISTANT -> {
                if (state.facingPreview == null || state.facingPreview.facing() != facing || !standingAt(session, facing)) {
                    pointAcrossBoard(session);
                    break;
                }
                if (plan.facing() != unit.getFacing() || plan.cost() != standCost || !unit.getPosition().equals(plan.destination())) {
                    throw new AssertionError("Pointing across the board changed the stand");
                }
                VulkanClientCheck.capture(session, "client-stand-distant");
                session.input().key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_RELEASE, 0);
                pointAcrossBoard(session);
                step = Step.LEAVE;
            }
            case LEAVE -> {
                if (state.facingPreview == null || state.facingPreview.facing() != unit.getFacing()
                      || !standingAt(session, unit.getFacing())) { break; }
                var point = VulkanClientCheck.hexPoint(session, unit.getPosition().translated(facing, 3), true);
                if (point == null) { throw new AssertionError("Lost the Shift target"); }
                var metrics = session.window().metrics();
                double x = (point.x + .5) / metrics.ratioX(), y = (point.y + .5) / metrics.ratioY();
                session.input().key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_PRESS, GLFW_MOD_SHIFT);
                session.input().button(x, y, Buttons.LEFT, GLFW_PRESS, GLFW_MOD_SHIFT);
                session.input().button(x, y, Buttons.LEFT, GLFW_RELEASE, GLFW_MOD_SHIFT);
                session.input().key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_RELEASE, 0);
                step = Step.CHOOSE;
            }
            case CHOOSE -> {
                if (plan.facing() != facing || !standingAt(session, facing)) { break; }
                if (plan.cost() != standCost || !unit.getPosition().equals(plan.destination()) || !plan.legal()) {
                    throw new AssertionError("Facing after standing moved or charged the unit");
                }
                pointAcrossBoard(session, facing);
                step = Step.LOCKED;
            }
            case LOCKED -> {
                verifyLocked(session, state, plan);
                VulkanClientCheck.capture(session, "client-standing-locked");
                hoverFacing(session, (facing + 3) % 6);
                step = Step.CROSS;
            }
            case CROSS -> {
                verifyLocked(session, state, plan);
                session.input().move(1, 1);
                VulkanClientCheck.key(session, GLFW_KEY_T);
                step = Step.TACTICAL;
            }
            case TACTICAL -> {
                if (!camera.tactical()) { break; }
                VulkanClientCheck.capture(session, "client-standing-tactical");
                VulkanClientCheck.key(session, GLFW_KEY_T);
                VulkanClientCheck.button(session, "dock-clear-route");
                step = Step.DIRECT;
            }
            case DIRECT -> {
                if (camera.tactical() || !plan.route().isEmpty()) { break; }
                camera.orbit(-34, 12);
                camera.zoom(initialZoom / camera.camera.zoom);
                step = Step.AUTO;
            }
            case AUTO -> {
                VulkanClientCheck.pickHex(session, destination);
                step = Step.RISK;
            }
            case START -> {
                if (plan.traits().stand() != null) { break; }
                VulkanClientCheck.button(session, "dock-mode-walk");
                step = Step.WALK;
            }
            case WALK -> {
                if (plan.mode() == GpuMovePlan.Mode.WALK) {
                    VulkanClientCheck.pickHex(session, destination);
                    step = Step.PLAN;
                }
            }
            case RISK -> {
                if (plan.rolls().isEmpty()) { break; }
                hoverRoll(session);
                step = Step.TIP;
            }
            case TIP -> {
                if (!session.input().battle().stage().getRoot().findActor("route-rolls-card").isVisible()) {
                    // During camera centering a thin label can move out from under the pointer between frames.
                    hoverRoll(session);
                    break;
                }
                VulkanClientCheck.capture(session, "client-risk");
                VulkanClientCheck.button(session, "dock-clear-route");
                step = Step.RESET;
            }
            case RESET -> {
                if (!plan.route().isEmpty()) { break; }
                Group rolls = session.input().battle().stage().getRoot().findActor("route-rolls");
                if (rolls.getChildren().getFirst().isVisible()
                      || session.input().battle().stage().getRoot().findActor("route-rolls-card").isVisible()) {
                    throw new AssertionError("Clearing the path left its risk label or tooltip");
                }
                VulkanUiCheck.onSwing(() -> {
                    unit.setProne(false);
                    display.selectEntity(actor);
                });
                step = Step.OVERLAYS;
            }
            case OVERLAYS -> {
                if (plan.traits().stand() != null) { break; }
                VulkanClientCheck.button(session, "utility-overlays");
                step = Step.ENABLE;
            }
            case ENABLE -> {
                VulkanClientCheck.button(session, "overlay-damage");
                VulkanClientCheck.button(session, "utility-overlays");
                step = Step.DAMAGE;
            }
            case DAMAGE -> {
                var numbers = session.units().damageNumbers();
                var sight = frame.scene().fieldOfView();
                if (numbers.isEmpty() || !sight.active()) { break; }
                if (Boolean.getBoolean("checkScale") && (!session.board().scaling()
                      || session.sceneTarget().height() != GpuAtmosphere.scaled(session.target().height(), .5f))) {
                    throw new AssertionError("Expected the visibility mask and movement overlays at 50% resolution");
                }
                var record = state.presentedRecord(actor);
                var origin = state.presented(actor).position();
                for (var entry : numbers.entrySet()) {
                    Coords hex = entry.getKey();
                    int index = hex.getX() * sight.height() + hex.getY();
                    if (origin.equals(hex) || !sight.hexes().get(index).hasLineOfSight()
                          || Math.round(record.damage().get(origin.distance(hex))) != entry.getValue()) {
                        throw new AssertionError("Unexpected damage label at " + hex);
                    }
                }
                if (!damageLabelVisible(session)) { throw new AssertionError("No damage labels on stage"); }
                VulkanClientCheck.capture(session, "client-damage");
                VulkanClientCheck.button(session, "utility-overlays");
                step = Step.DISABLE;
            }
            case DISABLE -> {
                VulkanClientCheck.button(session, "overlay-damage");
                VulkanClientCheck.button(session, "utility-overlays");
                step = Step.HIDE;
            }
            case HIDE -> {
                if (damageLabelVisible(session) || !session.units().damageNumbers().isEmpty()) {
                    throw new AssertionError("Damage overlay persisted after being disabled");
                }
                step = Step.START;
            }
            case PLAN, MAP, TURN, REPLAN -> {
                if (plan.route().isEmpty()) { break; }
                if (!plan.legal() || plan.cost() != 1 || plan.type() != EntityMovementType.MOVE_WALK
                      || !destination.equals(plan.destination()) || !destination.equals(plan.route().getLast().coords())) {
                    throw new AssertionError("Expected a one-hex walk to " + destination + ", got " + plan.route());
                }
                VulkanUiCheck.onSwing(() -> verifyPath(display.getPlannedMovement()));
                if (step == Step.PLAN) {
                    VulkanClientCheck.capture(session, "client-move");
                    openedMap = VulkanClientCheck.visibleButton(session, "minimap-canvas") == null;
                    if (openedMap) { VulkanClientCheck.button(session, "utility-map"); }
                    step = Step.MAP;
                } else if (step == Step.MAP) {
                    var map = VulkanClientCheck.visibleButton(session, "minimap-canvas");
                    if (map == null) { break; }
                    VulkanClientCheck.capture(session, "client-minimap");
                    orbit(session, map);
                    if (openedMap) { VulkanClientCheck.button(session, "minimap-close"); }
                    step = Step.TURN;
                } else if (step == Step.TURN) {
                    if (openedMap && VulkanClientCheck.visibleButton(session, "minimap-canvas") != null) { break; }
                    facing = (plan.facing() + 1) % 6;
                    VulkanClientCheck.button(session, "move-confirm-facing-" + facing);
                    step = Step.FACE;
                } else {
                    VulkanClientCheck.button(session, "dock-main", "move-confirm-done");
                    step = Step.DONE;
                }
            }
            case FACE -> {
                if (plan.facing() != facing) { break; }
                VulkanUiCheck.onSwing(() -> {
                    MovePath path = display.getPlannedMovement();
                    if (path.getFinalFacing() != facing || !destination.equals(path.getFinalCoords())
                          || path.getMpUsed() != 2 || !path.isMoveLegal()) {
                        throw new AssertionError("Facing the destination did not turn in place");
                    }
                });
                facing = (facing + 4) % 6;
                VulkanClientCheck.button(session, "move-confirm-facing-" + facing);
                step = Step.ARROW;
            }
            case ARROW -> {
                if (plan.facing() != facing) { break; }
                VulkanUiCheck.onSwing(() -> {
                    MovePath path = display.getPlannedMovement();
                    if (path.getFinalFacing() != facing || !destination.equals(path.getFinalCoords())
                          || !path.isMoveLegal() || path.getMpUsed() != 2) {
                        throw new AssertionError("A second facing choice did not replace the first");
                    }
                });
                var confirm = VulkanClientCheck.visibleButton(session, "dock-main");
                if (confirm == null) { throw new AssertionError("Confirm move is unreachable"); }
                var metrics = session.window().metrics();
                session.input().move(confirm.x / metrics.ratioX(), confirm.y / metrics.ratioY());
                step = Step.CONFIRM_HOVER;
            }
            case CONFIRM_HOVER -> {
                if (state.facingPreview == null || state.facingPreview.facing() != facing
                      || plan.facing() != facing || plan.cost() != 2 || !destination.equals(plan.destination())) {
                    throw new AssertionError("Moving to Confirm changed the chosen destination facing");
                }
                VulkanClientCheck.capture(session, "client-move-locked");
                System.out.println("Verified stand, hover, locked facing, auto-stand and destination facing");
                VulkanClientCheck.button(session, "dock-clear-route");
                step = Step.CLEAR;
            }
            case CLEAR -> {
                if (plan.route().isEmpty()) {
                    VulkanUiCheck.onSwing(() -> {
                        if (display.getCurrentEntity() != actor || display.getPlannedMovement().length() != 0) {
                            throw new AssertionError("Clear left the movement path or changed the actor");
                        }
                    });
                    VulkanClientCheck.pickHex(session, destination);
                    step = Step.REPLAN;
                }
            }
            case DONE -> { }
        }
        return false;
    }

    /** The HUD updates after the model pass. Check the actual Atlas, not just the requested preview. */
    private boolean standingAt(VulkanBoardSession session, int side) {
        var pose = session.units().posed(actor);
        if (pose == null) { return false; }
        var bounds = pose.world();
        var matrix = pose.transform.val;
        double heading = Math.atan2(matrix[Matrix4.M01], matrix[Matrix4.M00]);
        return bounds.max.z - bounds.min.z > proneHeight * 1.25 && Math.cos(heading - Math.toRadians(60 * side)) > .999;
    }

    private void verifyLocked(VulkanBoardSession session, GpuHudState state, GpuMovePlan.Snapshot plan) {
        if (state.facingPreview == null || state.facingPreview.facing() != facing || !standingAt(session, facing)
              || plan.facing() != facing || plan.cost() != standCost || !unit.getPosition().equals(plan.destination())) {
            throw new AssertionError("Crossing the board or another arrow changed the chosen facing");
        }
    }

    private int pointAcrossBoard(VulkanBoardSession session) {
        return pointAcrossBoard(session, -1);
    }

    private int pointAcrossBoard(VulkanBoardSession session, int except) {
        var metrics = session.window().metrics();
        for (int offset : List.of(1, 2, 4, 5)) {
            int side = (unit.getFacing() + offset) % 6;
            if (side == except) { continue; }
            var point = VulkanClientCheck.hexPoint(session, unit.getPosition().translated(side, 3), true);
            if (point == null) { continue; }
            // The hidden window has no OS cursor. Publish the real board pick after moving its HUD pointer.
            session.input().move((point.x + .5) / metrics.ratioX(), (point.y + .5) / metrics.ratioY());
            var pick = session.board().selection((int) point.x, (int) point.y, metrics.pixelWidth(), metrics.pixelHeight());
            session.input().publishHover(source, pick, false);
            return side;
        }
        throw new AssertionError("No exposed distant hex for facing preview");
    }

    private static void hoverFacing(VulkanBoardSession session, int side) {
        var point = VulkanClientCheck.visibleButton(session, "move-confirm-facing-" + side);
        if (point == null) { throw new AssertionError("Missing facing " + side); }
        var metrics = session.window().metrics();
        session.input().move(point.x / metrics.ratioX(), point.y / metrics.ratioY());
    }

    private static void hoverRoll(VulkanBoardSession session) {
        Group rolls = session.input().battle().stage().getRoot().findActor("route-rolls");
        if (rolls.getChildren().isEmpty() || !rolls.getChildren().getFirst().isVisible()) {
            throw new AssertionError("Plotted piloting roll has no board label");
        }
        var plate = rolls.getChildren().getFirst();
        var point = plate.localToScreenCoordinates(new Vector2(plate.getWidth() / 2, plate.getHeight() / 2));
        var metrics = session.window().metrics();
        session.input().move(point.x / metrics.ratioX(), point.y / metrics.ratioY());
    }

    private static void orbit(VulkanBoardSession session, Vector2 point) {
        var input = session.input();
        var camera = input.battle().camera;
        var size = session.window().metrics();
        double x = (point.x + .5f) / size.ratioX(), y = (point.y + .5f) / size.ratioY();
        float start = camera.azimuth();
        input.button(x, y, Buttons.MIDDLE, GLFW_PRESS, 0);
        input.move(x + 32, y);
        if (start == camera.azimuth()) { throw new AssertionError("Minimap orbit did not reach the camera"); }
        input.move(x, y);
        input.button(x, y, Buttons.MIDDLE, GLFW_RELEASE, 0);
    }

    private static boolean damageLabelVisible(VulkanBoardSession session) {
        Group labels = session.input().battle().stage().getRoot().findActor("board-tags");
        return !labels.getChildren().isEmpty() && labels.getChildren().getFirst().isVisible();
    }

    private void verifySent() {
        if (sends != 1 || !Integer.valueOf(actor).equals(sent.getObject(0))
              || !(sent.getObject(1) instanceof MovePath path)) {
            throw new AssertionError("Expected one movement packet for " + actor + ", got " + sends);
        }
        verifyPath(path);
        if (display.getCurrentEntity() != Entity.NONE) { throw new AssertionError("Done left an active actor"); }
        VulkanClientCheck.verifyHidden();
    }

    private void verifyPath(MovePath path) {
        if (path.getEntity().getId() != actor || !path.isMoveLegal() || !destination.equals(path.getFinalCoords())
              || path.getMpUsed() != 1 || path.getLastStepMovementType() != EntityMovementType.MOVE_WALK) {
            throw new AssertionError("Unexpected client movement path " + path);
        }
    }
}
