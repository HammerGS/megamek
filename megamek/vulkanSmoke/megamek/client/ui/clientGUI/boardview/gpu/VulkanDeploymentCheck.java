/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.IOException;
import java.util.List;

import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay;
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
    private enum Step { OUTSIDE, PREVIEW, PLACE, CLEAR, REPLACE, TURN, DONE }

    private Step step = Step.OUTSIDE;
    private GpuBoardSource source;
    private DeploymentDisplay display;
    private Entity unit;
    private Coords first, second, outside;
    private int actor, frames, sends, facing, press;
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
            throw new AssertionError("Deployment stalled at " + step + ", actor " + status.actorId());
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
                // Hidden GLFW windows have no pointer. Publish the hover, then use real Vulkan picks for both clicks.
                source.setHover(first);
                VulkanUiCheck.onSwing(source::refresh);
                step = Step.PREVIEW;
            }
            case PREVIEW -> {
                var ghost = session.board().scene().units().stream().filter(u -> u.id() == actor).findFirst();
                if (ghost.isEmpty()) { break; }
                if (!UnitPlacement.placingPreview(ghost.get(), status)
                      || !first.equals(ghost.get().location().coords())) {
                    throw new AssertionError("Missing deployment preview at " + first);
                }
                verifyEmpty(session);
                VulkanClientCheck.capture(session, "client-deploy-preview");
                VulkanClientCheck.pickHex(session, first);
                step = Step.PLACE;
            }
            case PLACE, REPLACE -> {
                if (current.position() == null) { break; }
                Coords expected = step == Step.PLACE ? first : second;
                if (!expected.equals(current.position())) {
                    throw new AssertionError("Expected deployment at " + expected + ", got " + current.position());
                }
                VulkanUiCheck.onSwing(() -> {
                    if (unit.isDeployed() || !expected.equals(unit.getPosition()) || !display.getButDone().isEnabled()) {
                        throw new AssertionError("Placement must await confirmation");
                    }
                });
                if (step == Step.PLACE) {
                    source.setHover(null);
                    VulkanClientCheck.button(session, "clear");
                    step = Step.CLEAR;
                } else {
                    var strip = session.input().turn();
                    press = strip.hit((int) strip.dock().buttonX("done"), (int) strip.dock().buttonY("done"));
                    facing = (current.facing() + 1) % 6;
                    VulkanClientCheck.button(session, "right");
                    step = Step.TURN;
                }
            }
            case CLEAR -> {
                if (current.position() == null) {
                    verifyEmpty(session);
                    VulkanClientCheck.pickHex(session, second);
                    step = Step.REPLACE;
                }
            }
            case TURN -> {
                if (current.facing() != facing) { break; }
                var strip = session.input().turn();
                int x = (int) strip.dock().buttonX("done"), y = (int) strip.dock().buttonY("done");
                if (press >= VulkanTurnStrip.BACKGROUND || strip.hit(x, y) == press || !strip.click(press, x, y)) {
                    throw new AssertionError("The old deployment press survived rotation");
                }
                VulkanUiCheck.onSwing(() -> {
                    if (sends != 0 || unit.getFacing() != facing) { throw new AssertionError("Wrong placement turn"); }
                });
                VulkanClientCheck.capture(session, "client-deploy");
                VulkanClientCheck.button(session, "done");
                step = Step.DONE;
            }
            case DONE -> { }
        }
        return false;
    }

    private void verifyEmpty(VulkanBoardSession session) throws IOException {
        if (session.input().turn().dock().buttonX("done") >= 0) {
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
