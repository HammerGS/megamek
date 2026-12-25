/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay.DeployCommand;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Touchable;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The board chip over the unit the player just placed: a shortcut that repeats the dock's Deploy and Clear where the
 * player looks, above the unit's nameplate (battle HUD layout, rule 2), the same chip ({@link GpuBoardChip.Chip}) a
 * moving unit gets over its route. Deploy sends the placement and its facing (MegaMek's Done); ✕ takes the unit back
 * off the board. They show only in the player's own deployment turn while the placed unit is on screen and MegaMek's
 * Done is enabled. A unit with a choice of heights in its hex (an aerospace unit's altitude, a VTOL's elevation) shows
 * that height on Deploy's second line and steps it with the chip's ends or Ctrl+wheel, as the dock's stepper does. A
 * unit whose starting setup differs from how it began shows an amber tag ({@link GpuSetupTag}) above the chip naming
 * the changes between the two, which opens upward into each change under the pointer, so the board says what Deploy
 * sends. The ground facing ring and the flight's turn handles work as in movement.
 */
final class GpuDeployConfirm implements GpuHud.Component {
    private static final String CLEAR = DeployCommand.DEPLOY_CLEAR_DEPLOY.getCmd();

    private final GpuNameplates nameplates;
    private final GpuHudState state;
    private final Group root = new Group();
    /** The board chip: lower, Deploy (its height on the second line), higher, ✕. */
    private final GpuBoardChip.Chip chip;
    private final GpuDeployHeight deployHeight;
    private final GpuBoardSource source;
    /** The placed unit's setup tag: the changes in short, opening upward into each under the pointer. */
    private final GpuSetupTag tag;
    /** The placed unit's turn arrows, at its sides below the chip. */
    private final GpuBoardChip.TurnArrows turns;
    private final GpuFacingRing ring;

    private GpuHud.Inputs inputs;
    private int actorId = -1;

    GpuDeployConfirm(GpuHudKit kit, GpuBoardSource source, GpuHudState state, GpuNameplates nameplates,
          GpuDeployHeight deployHeight, BoardCamera camera) {
        this.source = source;
        this.nameplates = nameplates;
        this.state = state;
        this.deployHeight = deployHeight;
        UiKit ui = kit.ui;
        root.setName("deploy-confirm");
        root.setTransform(false);
        root.setTouchable(Touchable.childrenOnly);
        ring = new GpuFacingRing(ui, root, source, camera);
        chip = new GpuBoardChip.Chip(ui, "deploy-confirm", () -> run(doneId()),
              step -> deployHeight.step(actorId, step, false), () -> run(CLEAR));
        root.addActor(chip);
        tag = new GpuSetupTag(ui, "deploy-setup-tag", null);
        root.addActor(tag);
        turns = new GpuBoardChip.TurnArrows(ui, root, "deploy-confirm-turn", step -> source.turnPlaced(actorId, step));
    }

    @Override
    public Actor actor() {
        return root;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        this.inputs = inputs;
        ring.beginFrame(inputs.frame());
        Vector2 at = anchor(inputs);
        chip.setVisible(at != null);
        if (at == null) {
            tag.setVisible(false);
            turns.hide();
            return;
        }
        chip.main(text("GpuBoard.hud.deploy.confirm"), text("GpuBoard.hud.deploy.confirmTip",
              GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE)), false);
        GpuBoardSource.HeightChoice choice = deployHeight.choice(actorId);
        chip.stats(choice == null ? "" : deployHeight.label(choice));
        chip.ends(choice != null, text("GpuBoard.hud.deploy.heightDown"), text("GpuBoard.hud.deploy.heightUp"),
              true, true);
        chip.clear(true, text("GpuBoard.hud.deploy.clearTip"));
        chip.pack(null);
        GpuDeploySetup.Choice setup = source.setupChoice();
        boolean tagged = setup != null && setup.unitId() == actorId && !setup.tag().isEmpty();
        tag.setVisible(tagged);
        if (tagged) {
            tag.show(setup);
        }
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(inputs.frame().status(), actorId);
        boolean ground = GpuFacingRing.covers(inputs.frame());
        if (ground && actor.turns()) {
            for (BoardScene.Unit unit : inputs.frame().scene().units()) {
                if (unit.id() == actorId) {
                    float top = ring.show(inputs, state, actor.position(), unit.location().elevation(), actor.facing());
                    nameplates.clearRing(actorId, inputs.view().unitHeads().get(actorId), top);
                    at.y = Math.max(top, nameplates.top(actorId, at.y));
                    break;
                }
            }
        }
        GpuBoardChip.stack(root.getParent(), at.x, at.y + GpuBoardChip.LIFT, chip, tag);
        Rectangle rect = inputs.view().unitRects().get(actorId);
        if (ground || actor == null || !actor.turns() || rect == null) {
            turns.hide();
            return;
        }
        // The middle of the placed unit: the Tactical View's ring centre, else .55 up the unit, as a moving unit's.
        Vector2 middle = inputs.view().tactical() ? rect.getCenter(new Vector2())
              : new Vector2(rect.x + rect.width / 2, rect.y + GpuBoardChip.TurnArrows.MIDDLE * rect.height);
        turns.show(text("GpuBoard.hud.deploy.turnLeftTip",
                    GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_LEFT)),
              text("GpuBoard.hud.deploy.turnRightTip",
                    GpuHintLine.key(inputs.preferences(), KeyCommandBind.TURN_RIGHT)),
              true, root.getParent(), middle, rect.width, chip);
    }

    /**
     * Where the chip stands this frame, centred above the placed unit's plate (y up), or null while it has nothing to
     * confirm: not the player's deployment turn, a dialog or the forces overview over the board, the acting unit not
     * placed or off screen, or MegaMek's Done not enabled.
     */
    private Vector2 anchor(GpuHud.Inputs inputs) {
        BoardScene scene = inputs.frame().scene();
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        if (scene == null || inputs.dialog() != null || state.overview || !status.myTurn()
              || !status.phase().isDeployment() || state.turnLocked(status)) {
            return null;
        }
        GpuBattleStatus.UnitStatus actor = GpuHudState.unit(status, status.actorId());
        if (actor == null || actor.position() == null || actor.boardId() != scene.boardId()) {
            return null;
        }
        BoardScene.Command done = command(doneId());
        Vector2 head = inputs.view().unitHeads().get(actor.id());
        if (done == null || !done.enabled() || head == null) {
            return null;
        }
        actorId = actor.id();
        return new Vector2(head.x, nameplates.top(actor.id(), head.y));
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

    private void run(String id) {
        BoardScene.Command command = command(id);
        if (command != null && command.enabled()) {
            command.action().run();
        }
    }
}
