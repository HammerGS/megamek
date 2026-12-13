/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.util.List;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Group;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.panels.phaseDisplay.MovementDisplay;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.moves.MovePath;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;

/** A local client's movement turn. Only the packet transport is replaced. */
final class VulkanMovementCheck {
    private enum Step { PRONE, RISK, TIP, RESET, START, WALK, PLAN, FACE, CLEAR, REPLAN, DONE }

    private Coords destination;
    private int actor, frames, facing;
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
                Group rolls = session.input().battle().stage().getRoot().findActor("route-rolls");
                if (rolls.getChildren().isEmpty() || !rolls.getChildren().first().isVisible()) {
                    throw new AssertionError("Plotted piloting roll has no board label");
                }
                var plate = rolls.getChildren().first();
                var point = plate.localToScreenCoordinates(new Vector2(plate.getWidth() / 2, plate.getHeight() / 2));
                var metrics = session.window().metrics();
                session.input().move(point.x / metrics.ratioX(), point.y / metrics.ratioY());
                step = Step.TIP;
            }
            case TIP -> {
                if (!session.input().battle().stage().getRoot().findActor("route-rolls-card").isVisible()) { break; }
                VulkanClientCheck.capture(session, "client-risk");
                VulkanClientCheck.button(session, "dock-clear-route");
                step = Step.RESET;
            }
            case RESET -> {
                if (!plan.route().isEmpty()) { break; }
                Group rolls = session.input().battle().stage().getRoot().findActor("route-rolls");
                if (rolls.getChildren().first().isVisible()
                      || session.input().battle().stage().getRoot().findActor("route-rolls-card").isVisible()) {
                    throw new AssertionError("Clearing the path left its risk label or tooltip");
                }
                VulkanUiCheck.onSwing(() -> {
                    unit.setProne(false);
                    display.selectEntity(actor);
                });
                step = Step.START;
            }
            case PLAN, REPLAN -> {
                if (plan.route().isEmpty()) { break; }
                if (!plan.legal() || plan.cost() != 1 || plan.type() != EntityMovementType.MOVE_WALK
                      || !destination.equals(plan.destination()) || !destination.equals(plan.route().getLast().coords())) {
                    throw new AssertionError("Expected a one-hex walk to " + destination + ", got " + plan.route());
                }
                VulkanUiCheck.onSwing(() -> verifyPath(display.getPlannedMovement()));
                if (step == Step.PLAN) {
                    VulkanClientCheck.capture(session, "client-move");
                    facing = (plan.facing() + 1) % 6;
                    Coords aim = destination.translated(facing);
                    if (VulkanClientCheck.hexPoint(session, aim, false) == null) {
                        facing = (plan.facing() + 5) % 6;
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
