/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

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
import org.megamek.render.math.Vector2;

/** A local client's movement turn. Only the packet transport is replaced. */
final class VulkanMovementCheck {
    private enum Step {
        PRONE, RISK, TIP, RESET, OVERLAYS, ENABLE, DAMAGE, DISABLE, HIDE, START, WALK, PLAN, MAP, TURN, FACE,
        ARROW, CLEAR, REPLAN, DONE
    }

    private Coords destination;
    private int actor, frames, facing, turn;
    private boolean openedMap;
    private Entity unit;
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
        if (++frames > 90) {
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
        switch (step) {
            case PRONE -> {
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
                    turn = 1;
                    facing = (plan.facing() + turn) % 6;
                    Coords aim = destination.translated(facing);
                    if (VulkanClientCheck.hexPoint(session, aim, false) == null) {
                        turn = 5;
                        facing = (plan.facing() + turn) % 6;
                        aim = destination.translated(facing);
                    }
                    VulkanClientCheck.endDrag(session, VulkanClientCheck.beginDrag(session, destination, aim));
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
                        throw new AssertionError("Dragging the route end did not turn in place");
                    }
                });
                // The board's Move chip turns on the same way. A reversed turn could cancel the drag's.
                facing = (facing + turn) % 6;
                VulkanClientCheck.button(session, turn == 1 ? "move-confirm-turn-right" : "move-confirm-turn-left");
                step = Step.ARROW;
            }
            case ARROW -> {
                if (plan.facing() != facing) { break; }
                VulkanUiCheck.onSwing(() -> {
                    MovePath path = display.getPlannedMovement();
                    if (path.getFinalFacing() != facing || !destination.equals(path.getFinalCoords())
                          || !path.isMoveLegal()) {
                        throw new AssertionError("The Move chip's turn arrow did not turn the route's end");
                    }
                });
                System.out.println("Verified the board Move chip's turn arrow turning the planned route's end");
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
