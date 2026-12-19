/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT_SHIFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOD_SHIFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT;
import static org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_RIGHT;
import static org.lwjgl.glfw.GLFW.GLFW_PRESS;
import static org.lwjgl.glfw.GLFW.GLFW_RELEASE;

import java.io.IOException;
import java.util.List;

import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay;
import megamek.client.ui.widgets.Vector2;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.board.DeploymentReach;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;
import megamek.common.units.Entity;

/** Exercise a real deployment turn on the same local client and renderer as the movement check. */
final class VulkanDeploymentCheck {
    private enum Step { OUTSIDE, PREVIEW, AIM, PLACE, CLEAR, REPLACE, FACE, TURN, SHIFT, SUBMIT, DONE }
    private enum Release { ESCAPE, RIGHT_CLICK, PLACE }

    private Step step = Step.OUTSIDE;
    private Release release = Release.ESCAPE;
    private Vector2 drag;
    private GpuBoardSource source;
    private DeploymentDisplay display;
    private Entity unit;
    private Coords first, second, outside;
    private int actor, frames, sends, facing;
    private volatile Packet deployment;

    void begin(ClientGUI gui, int id, GpuBoardSource source) {
        this.source = source;
        GpuBoardSource.requireSwingThread();
        var client = gui.getClient();
        var game = client.getGame();
        var board = game.getBoard();
        actor = id;
        unit = game.getEntity(id);
        first = unit.getPosition();
        unit.setPosition(null);
        unit.setDeployed(false);
        unit.setDone(false);
        unit.setDeployRound(game.getRoundCount());
        // A small deployment zone around the fixture's clearing, with a visible boundary.
        unit.setStartingPos(Board.START_ANY);
        unit.setStartingAnyNWx(Math.max(0, first.getX() - 1));
        unit.setStartingAnyNWy(Math.max(0, first.getY() - 1));
        unit.setStartingAnySEx(Math.min(board.getWidth() - 1, first.getX() + 1));
        unit.setStartingAnySEy(Math.min(board.getHeight() - 1, first.getY() + 1));
        client.changePhase(GamePhase.DEPLOYMENT);
        game.setTurnVector(List.of(new GameTurn(unit.getOwnerId())));
        game.setTurnIndex(0, Player.PLAYER_NONE);
        display = (DeploymentDisplay) gui.getCurrentPanel();
        if (display.currentEntity() != unit || !DeploymentReach.canDeployAt(game, board, unit, first)) {
            throw new AssertionError("Expected the local unit to deploy in its clearing");
        }
        second = first.allAdjacent().stream().filter(board::contains)
              .filter(c -> board.getHex(c).isClear() && !board.getHex(c).hasBridge())
              .filter(c -> game.getEntitiesVector().stream().noneMatch(other -> c.equals(other.getPosition())))
              .filter(c -> DeploymentReach.canDeployAt(game, board, unit, c)).findFirst().orElseThrow();
        outside = new Coords(first.getX() + (first.getX() >= 2 ? -2 : 2), first.getY());
        // A new deployment actor ignores its first stationary pointer. Move once before checking the forbidden hex.
        source.setHover(first);
        source.refresh();
        source.setHover(outside);
        source.refresh();
    }

    /** The local client forwards packets at its transport boundary. */
    void sent(Packet packet) {
        if (packet.command() == PacketCommand.ENTITY_DEPLOY) {
            GpuBoardSource.requireSwingThread();
            sends++;
            deployment = packet;
        }
    }

    boolean presented(VulkanBoardSession session, BoardSource.Frame frame) throws IOException {
        var status = frame.status();
        if (++frames > 90) {
            throw new AssertionError("Deployment stalled at " + step + " (" + release + "), actor " + status.actorId()
                  + ", expected facing " + facing);
        }
        if (deployment != null) {
            if (step != Step.DONE) { throw new AssertionError("Premature deployment at " + step); }
            VulkanUiCheck.onSwing(this::verifySent);
            return true;
        }
        if (!status.phase().isDeployment() || !status.myTurn() || status.actorId() != actor) { return false; }
        var current = GpuHudState.unit(status, actor);
        if (current == null) { throw new AssertionError("Missing deployer " + actor); }
        switch (step) {
            case OUTSIDE -> {
                var zone = BoardDeploymentGeometry.zoneFills(frame.scene());
                if (!zone.containsKey(first) || !zone.containsKey(second) || zone.containsKey(outside)
                      || frame.scene().units().stream().anyMatch(u -> u.id() == actor)) {
                    throw new AssertionError("Wrong deployment zone or ghost outside it");
                }
                verifyEmpty(session);
                // Publish stationary hovers for hidden windows. All drags use the real board picks.
                source.setHover(first);
                VulkanUiCheck.onSwing(source::refresh);
                step = Step.PREVIEW;
            }
            case PREVIEW, AIM -> {
                verifyEmpty(session);
                // Switching hexes after each cancellation proves the preview was unpinned.
                Coords origin = release == Release.RIGHT_CLICK ? second : first;
                var ghost = session.board().scene().units().stream().filter(u -> u.id() == actor).findFirst();
                if (ghost.isEmpty() || !origin.equals(ghost.get().location().coords())) { break; }
                if (!UnitPlacement.placingPreview(ghost.get(), status)) {
                    throw new AssertionError("Missing deployment preview at " + origin);
                }
                if (step == Step.PREVIEW) {
                    if (release == Release.ESCAPE) { VulkanClientCheck.capture(session, "client-deploy-preview"); }
                    aim(session, origin, (int) ghost.get().location().facing());
                    step = Step.AIM;
                } else if (ghost.get().location().facing() == facing) {
                    if (release == Release.ESCAPE) {
                        VulkanClientCheck.key(session, GLFW_KEY_ESCAPE);
                    } else if (release == Release.RIGHT_CLICK) {
                        session.input().button(drag.x, drag.y, GLFW_MOUSE_BUTTON_RIGHT, GLFW_PRESS, 0);
                        session.input().button(drag.x, drag.y, GLFW_MOUSE_BUTTON_RIGHT, GLFW_RELEASE, 0);
                    }
                    VulkanClientCheck.endDrag(session, drag);
                    if (release == Release.PLACE) {
                        step = Step.PLACE;
                    } else {
                        release = release == Release.ESCAPE ? Release.RIGHT_CLICK : Release.PLACE;
                        source.setHover(release == Release.RIGHT_CLICK ? second : first);
                        step = Step.PREVIEW;
                    }
                }
                VulkanUiCheck.onSwing(source::refresh);
            }
            case PLACE, REPLACE -> {
                if (current.position() == null) { break; }
                Coords expected = step == Step.PLACE ? first : second;
                if (!expected.equals(current.position())) {
                    throw new AssertionError("Expected deployment at " + expected + ", got " + current.position());
                }
                // The board holds the aimed pose while the actual placement and turn run on the EDT.
                if (step == Step.PLACE && current.facing() != facing) { break; }
                VulkanUiCheck.onSwing(() -> {
                    if (unit.getFacing() != current.facing()) { throw new AssertionError("Wrong placement facing"); }
                    if (unit.isDeployed() || !expected.equals(unit.getPosition()) || !display.getButDone().isEnabled()) {
                        throw new AssertionError("Placement must await confirmation");
                    }
                });
                if (step == Step.PLACE) {
                    source.setHover(null);
                    VulkanClientCheck.button(session, "deploy-confirm-clear");
                    step = Step.CLEAR;
                } else {
                    aim(session, second, current.facing());
                    step = Step.FACE;
                }
            }
            case CLEAR -> {
                if (current.position() == null) {
                    verifyEmpty(session);
                    VulkanClientCheck.pickHex(session, second);
                    step = Step.REPLACE;
                }
            }
            case FACE, TURN, SHIFT, SUBMIT -> {
                if (current.facing() != facing) { break; }
                VulkanUiCheck.onSwing(() -> {
                    if (sends != 0 || unit.getFacing() != facing || !second.equals(unit.getPosition())) {
                        throw new AssertionError("Wrong placement turn");
                    }
                });
                if (step == Step.FACE) {
                    VulkanClientCheck.endDrag(session, drag);
                    facing = (current.facing() + 1) % 6;
                    VulkanClientCheck.button(session, "deploy-confirm-turn-right");
                    step = Step.TURN;
                } else if (step == Step.TURN) {
                    VulkanClientCheck.capture(session, "client-deploy");
                    shiftClick(session, current.facing());
                    step = Step.SHIFT;
                } else if (step == Step.SHIFT) {
                    cancelConfirm(session);
                    step = Step.SUBMIT;
                } else {
                    // The HUD press broke the previous click pair. Both releases must survive the next presentation.
                    VulkanClientCheck.pick(session, actor);
                    VulkanClientCheck.pick(session, actor);
                    step = Step.DONE;
                }
            }
            case DONE -> { }
        }
        return false;
    }

    /** Drag off the actual Done chip. The next frame must still have the placed actor and no deployment packet. */
    private void cancelConfirm(VulkanBoardSession session) {
        var done = VulkanClientCheck.visibleButton(session, "deploy-confirm-done");
        var end = VulkanClientCheck.hexPoint(session, second, false);
        if (done == null || end == null) { throw new AssertionError("No exposed deployment control or hex"); }
        var size = session.window().metrics();
        var input = session.input();
        input.button(done.x / size.ratioX(), done.y / size.ratioY(), GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, 0);
        end.set((end.x + .5f) / size.ratioX(), (end.y + .5f) / size.ratioY());
        input.move(end.x, end.y);
        VulkanClientCheck.endDrag(session, end);
    }

    /**
     * Shift held at the press turns the placed unit toward the clicked hex though it comes up before the button. With
     * the release's modifiers the click would place the unit there or do nothing.
     */
    private void shiftClick(VulkanBoardSession session, int previous) {
        for (var to : second.allAdjacent()) {
            var point = VulkanClientCheck.hexPoint(session, to, true);
            if (second.direction(to) != previous && point != null) {
                facing = second.direction(to);
                var size = session.window().metrics();
                double x = (point.x + .5) / size.ratioX(), y = (point.y + .5) / size.ratioY();
                var input = session.input();
                input.key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_PRESS, GLFW_MOD_SHIFT);
                input.button(x, y, GLFW_MOUSE_BUTTON_LEFT, GLFW_PRESS, GLFW_MOD_SHIFT);
                input.key(session.window(), GLFW_KEY_LEFT_SHIFT, GLFW_RELEASE, 0);
                input.button(x, y, GLFW_MOUSE_BUTTON_LEFT, GLFW_RELEASE, 0);
                return;
            }
        }
        throw new AssertionError("No exposed neighbour of " + second);
    }

    private void aim(VulkanBoardSession session, Coords origin, int previous) {
        for (var to : origin.allAdjacent()) {
            int direction = origin.direction(to);
            if (direction != previous && VulkanClientCheck.hexPoint(session, to, false) != null) {
                facing = direction;
                drag = VulkanClientCheck.beginDrag(session, origin, to);
                return;
            }
        }
        throw new AssertionError("No visible alternative facing from " + origin);
    }

    private void verifyEmpty(VulkanBoardSession session) throws IOException {
        if (VulkanClientCheck.visibleButton(session, "deploy-confirm-done") != null) {
            throw new AssertionError("Deploy enabled without a placement");
        }
        VulkanUiCheck.onSwing(() -> {
            if (sends != 0 || unit.getPosition() != null || unit.isDeployed() || display.getButDone().isEnabled()) {
                throw new AssertionError("An unplaced unit cannot deploy");
            }
        });
    }

    private void verifySent() {
        var expected = List.of(actor, second, unit.getBoardId(), facing, unit.getElevation(), 0, false);
        if (sends != 1 || !expected.equals(java.util.Arrays.asList(deployment.data()))
              || !unit.isDeployed() || !second.equals(unit.getPosition()) || display.currentEntity() != null) {
            throw new AssertionError("Expected one deployment at " + second + ", got " + sends + " packets");
        }
        VulkanClientCheck.verifyHidden();
    }
}
