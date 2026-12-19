/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F;
import static org.lwjgl.glfw.GLFW.glfwSetWindowShouldClose;
import static org.lwjgl.glfw.GLFW.glfwWindowShouldClose;

import java.io.IOException;
import java.util.List;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.panels.phaseDisplay.FiringDisplay;
import megamek.common.Player;
import megamek.common.actions.WeaponAttackAction;
import megamek.common.enums.GamePhase;
import megamek.common.game.GameTurn;
import megamek.common.net.enums.PacketCommand;
import megamek.common.net.packets.Packet;

/**
 * Target an identified opponent, cycle weapons and fire through the live client's phase controller. Then close the
 * window and dismiss the client's Save First question.
 */
final class VulkanFiringCheck {
    private enum Step { PICK, TARGET, WEAPON, QUEUED, DONE, ASKED, DISMISSED }

    private Step step = Step.PICK;
    private ClientGUI gui;
    private FiringDisplay display;
    private int actor, target, weapon, frames, sends;
    private boolean wireframe, nag;
    private long window;
    private volatile Packet sent;

    void begin(ClientGUI gui, VulkanUnitFixture.Setup actors) {
        GpuBoardSource.requireSwingThread();
        this.gui = gui;
        var client = gui.getClient();
        var game = client.getGame();
        var unit = actors.mover();
        var enemy = actors.enemy();
        actor = unit.getId();
        target = enemy.getId();
        // The deployment check left this clear hex vacant, adjacent to the deployed Atlas.
        enemy.setPosition(actors.to());
        enemy.addBeenSeenBy(unit.getOwner());
        unit.setFacing(unit.getPosition().direction(enemy.getPosition()));
        unit.setSecondaryFacing(unit.getFacing());
        unit.setDone(false);
        client.changePhase(GamePhase.FIRING);
        game.setTurnVector(List.of(new GameTurn(unit.getOwnerId())));
        game.setTurnIndex(0, Player.PLAYER_NONE);
        display = (FiringDisplay) gui.getCurrentPanel();
        display.selectEntity(actor);
    }

    void sent(Packet packet) {
        if (packet.command() == PacketCommand.ENTITY_ATTACK) {
            GpuBoardSource.requireSwingThread();
            sends++;
            sent = packet;
        }
    }

    boolean presented(VulkanBoardSession session, BoardSource.Frame frame) throws IOException {
        var fire = frame.panels().fire();
        if (++frames > 120) {
            throw new AssertionError("Firing stalled at " + step + ", actor " + fire.actorId()
                  + ", focus " + fire.focus() + ", weapon " + fire.selectedWeapon() + ", attacks " + fire.attacks());
        }
        if (step.compareTo(Step.DONE) > 0) { return close(session); }
        if (sent != null) {
            if (step != Step.DONE) { throw new AssertionError("Attack sent before Done at " + step); }
            VulkanUiCheck.onSwing(() -> {
                if (sends != 1 || !Integer.valueOf(actor).equals(sent.getObject(0))
                      || !(sent.getObject(1) instanceof List<?> attacks) || display.currentEntity() != null
                      || !display.getAttacks().isEmpty()) {
                    throw new AssertionError("Expected one completed firing turn for " + actor);
                }
                verifyAttack(attacks);
                VulkanClientCheck.verifyHidden();
                // A saved preference must not skip the question.
                var preferences = GUIPreferences.getInstance();
                nag = preferences.getNoSaveNag();
                preferences.setValue(GUIPreferences.ADVANCED_NO_SAVE_NAG, false);
            });
            window = session.window().handle();
            glfwSetWindowShouldClose(window, true);
            step = Step.ASKED;
            return false;
        }
        if (!fire.editable() || fire.actorId() != actor) { return false; }
        switch (step) {
            case PICK -> {
                VulkanClientCheck.pick(session, target);
                step = Step.TARGET;
            }
            case TARGET, WEAPON -> {
                if (fire.focus().key().unitId() != target || step == Step.WEAPON && weapon == fire.selectedWeapon()) {
                    break;
                }
                weapon = fire.selectedWeapon();
                // Cycle at least once. Skip rear mounts and other shots the real HUD rates impossible.
                if (step == Step.TARGET || fire.weapons().stream().noneMatch(row -> row.eqNum() == weapon
                      && row.target().unitId() == target && row.usable() && row.odds() > 0)) {
                    VulkanClientCheck.key(session, GLFW_KEY_DOWN);
                    step = Step.WEAPON;
                } else {
                    if (!fire.attacks().isEmpty()) { throw new AssertionError("Attack queued before Fire"); }
                    wireframe = session.input().battle().tuning.wireframe();
                    VulkanClientCheck.key(session, GLFW_KEY_F);
                    step = Step.QUEUED;
                }
            }
            case QUEUED -> {
                if (fire.attacks().isEmpty()) { break; }
                var shot = fire.attacks().getFirst();
                if (fire.attacks().size() != 1 || shot.eqNum() != weapon || shot.target().unitId() != target
                      || session.input().battle().tuning.wireframe() != wireframe) {
                    throw new AssertionError("Expected the selected weapon to fire once, got " + fire.attacks());
                }
                VulkanUiCheck.onSwing(() -> verifyAttack(display.getAttacks()));
                VulkanClientCheck.capture(session, "client-fire");
                VulkanClientCheck.button(session, "dock-main");
                step = Step.DONE;
            }
            case DONE -> { }
        }
        return false;
    }

    /** Closing the window asks Save First in it. Dismissing the question keeps the game in the same window. */
    private boolean close(VulkanBoardSession session) throws IOException {
        boolean asking = GpuBoardWindow.dialogPendingFor(gui) && session.input().battle().hud.isModal();
        if (step == Step.ASKED) {
            if (!asking) { return false; }
            String title = GpuBoardWindow.sourceFor(gui).dialog().title();
            if (!title.equals(Messages.getString("ClientGUI.gameSaveFirst"))) {
                throw new AssertionError("Closing asked " + title);
            }
            VulkanUiCheck.onSwing(() -> GUIPreferences.getInstance().setValue(GUIPreferences.ADVANCED_NO_SAVE_NAG, nag));
            VulkanClientCheck.key(session, GLFW_KEY_ESCAPE);
            step = Step.DISMISSED;
            return false;
        }
        if (asking) { return false; }
        // The answer ends the question's nested loop before this runs: the client has made its choice.
        VulkanUiCheck.onSwing(() -> {
            if (gui.isDead() || !GpuBoardWindow.isActiveFor(gui) || !GpuBoardWindow.isRunning()
                  || session.window().handle() != window || glfwWindowShouldClose(window)) {
                throw new AssertionError("A dismissed close left the game");
            }
            VulkanClientCheck.verifyHidden();
        });
        System.out.println("Verified Save First on a native close, dismissed with the game kept in its window");
        return true;
    }

    private void verifyAttack(List<?> attacks) {
        if (attacks.size() != 1 || !(attacks.getFirst() instanceof WeaponAttackAction shot)
              || shot.getEntityId() != actor || TargetKey.of(shot).unitId() != target || shot.getWeaponId() != weapon) {
            throw new AssertionError("Expected one shot from " + actor + " at " + target + " using weapon " + weapon);
        }
    }
}
