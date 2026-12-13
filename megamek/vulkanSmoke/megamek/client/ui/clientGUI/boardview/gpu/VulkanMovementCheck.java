/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.Window;
import java.io.IOException;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import megamek.client.Client;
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
final class VulkanMovementCheck extends Client {
    private enum Step { START, WALK, PLAN, CLEAR, REPLAN, DONE }

    private Coords destination;
    private int actor, frames;
    private Step step = Step.START;
    private MovementDisplay display;
    private volatile Packet sent;
    private int sends;

    VulkanMovementCheck() {
        super("Local", "localhost", 0);
    }

    /** The clear hex the fixture's mover just vacated. */
    void destination(Coords coords) {
        destination = coords;
    }

    void begin(ClientGUI gui, int id) {
        GpuBoardSource.requireSwingThread();
        actor = id;
        var unit = getGame().getEntity(id);
        unit.moved = EntityMovementType.MOVE_NONE;
        unit.setDone(false);
        unit.setFacing(unit.getPosition().direction(destination));
        unit.setSecondaryFacing(unit.getFacing());
        changePhase(GamePhase.MOVEMENT);
        getGame().setTurnVector(List.of(new GameTurn(unit.getOwnerId())));
        getGame().setTurnIndex(0, Player.PLAYER_NONE);
        display = (MovementDisplay) gui.getCurrentPanel();
        display.selectEntity(id);
    }

    @Override
    protected void send(Packet packet) {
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
        if (!GpuBoardClicks.planning(frame) || plan.entityId() != actor || frame.status().actorId() != actor) {
            return false;
        }
        switch (step) {
            case START -> {
                button(session, "walk");
                step = Step.WALK;
            }
            case WALK -> {
                if (plan.mode() == GpuMovePlan.Mode.WALK) {
                    pick(session, destination);
                    step = Step.PLAN;
                }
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
                    button(session, "clear");
                    step = Step.CLEAR;
                } else {
                    button(session, "done");
                    step = Step.DONE;
                }
            }
            case CLEAR -> {
                if (plan.route().isEmpty()) {
                    VulkanUiCheck.onSwing(() -> {
                        if (display.getCurrentEntity() != actor || display.getPlannedMovement().length() != 0) {
                            throw new AssertionError("Clear left the movement path or changed the actor");
                        }
                    });
                    pick(session, destination);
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
        for (Window window : Window.getWindows()) {
            if (window.isShowing()) { throw new AssertionError("Unexpected window " + window.getName()); }
        }
    }

    private void verifyPath(MovePath path) {
        if (path.getEntity().getId() != actor || !path.isMoveLegal() || !destination.equals(path.getFinalCoords())
              || path.getMpUsed() != 1 || path.getLastStepMovementType() != EntityMovementType.MOVE_WALK) {
            throw new AssertionError("Unexpected client movement path " + path);
        }
    }

    private static void button(VulkanBoardSession session, String id) {
        var move = session.input().turn().dock();
        int x = (int) move.buttonX(id), y = (int) move.buttonY(id);
        if (x < 0 || y < 0) { throw new AssertionError("Missing or disabled movement control " + id); }
        click(session, x, y);
    }

    static void pick(VulkanBoardSession session, Coords destination) {
        var board = session.board();
        var metrics = session.window().metrics();
        int w = metrics.pixelWidth(), h = metrics.pixelHeight();
        float elevation = board.scene().tile(destination).elevation();
        var center = BoardGeometry.center(destination, elevation);
        var projection = new Matrix4(board.projection());
        // An adjacent unit's silhouette can cover the center in an oblique view. Try interior points only.
        for (int corner = -1; corner < 6; corner++) {
            var point = center.cpy();
            if (corner >= 0) { point.lerp(BoardGeometry.corner(destination, elevation, corner), .55f); }
            point.prj(projection);
            int x = (int) ((1 + point.x) * w / 2), y = (int) ((1 - point.y) * h / 2);
            var hit = board.selection(x, y, w, h);
            if (destination.equals(hit.coords()) && hit.entityId() == Entity.NONE) {
                click(session, x, y);
                return;
            }
        }
        throw new AssertionError("Could not pick clear movement destination " + destination);
    }

    private static void click(VulkanBoardSession session, int x, int y) {
        var metrics = session.window().metrics();
        session.input().click((x + .5) / metrics.ratioX(), (y + .5) / metrics.ratioY(), 0);
    }
}
