/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import org.megamek.render.math.Vector3;

/** One unit's pose and paint. The unit library owns the shared meshes, and the view owns the playback clock. */
final class VulkanRig {
    GpuUnitInstance instance;
    /** The unit's facing in the last pose, which troops are not turned to ({@link GpuUnitModel#placedFacing}). */
    float facing;
    final UnitAnimator animator;
    private final UpperBodyTurn turn = new UpperBodyTurn();
    private final ArmFlip flip = new ArmFlip();
    private boolean focused;
    private final Supplier<BoardScene> scene;

    VulkanRig(BoardSurface.Cache surfaces, Supplier<BoardScene> scene, HexCrowds crowds) {
        this.scene = scene;
        animator = new UnitAnimator(surfaces, scene, crowds);
    }

    /** Replace only the materials and part visibility. The animator keeps its eased joint angles. */
    void dress(GpuUnitModel visual, BoardScene.Unit unit, BoardScene.LocationDamage damage) {
        instance = new GpuUnitInstance(visual);
        UnitDamageDisplay.show(instance, damage);
        var appearance = unit.model().state().appearance();
        if (appearance != null) { visual.showEquipment(instance, appearance); }
    }

    /** {@code door} is the carrier's while the unit goes into or comes out of its bay, else null. */
    void pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback, Vector3 door,
          float clock, float seconds, boolean instant, float loss) {
        var visual = instance.visual();
        var placement = travel.placement();
        var sample = travel.sample();
        facing = travel.facing();
        boolean moving = travel.motion() != null && travel.motion().isMoving();
        float duration = instant ? Float.MAX_VALUE : seconds;
        if (visual.turnsUpperBody()) { turn.advance(moving ? 0 : unit.model().twist(), duration); }
        float growth = camera.unitGrowth();
        if (door != null) {
            var bay = playback.attachment();
            animator.bay(door, bay.progress(), bay.embarking());
        }
        animator.apply(visual, instance, unit, sample, clock, seconds, instant, turn.degrees(),
              UnitScreenScale.growth(placement, growth));
        var attacks = playback.attacks();
        // After contact the casualty pass owns the collapse. Another shot in this volley can still need the ghost.
        var death = playback.death(unit);
        animator.attacks(visual, unit, death != null && death.seconds >= 0
              ? attacks.stream().filter(attack -> attack != death).toList() : attacks);
        animator.conversion(playback.conversion(), unit);
        if (visual.infantry()) { animator.previewCasualties(loss); }
        // The animator restores each shoulder from the rest pose before applying the gait.
        var pose = unit.model().state().pose();
        if (visual.flipsArms()) {
            flip.advance(pose != null && pose.armsFlipped(), duration);
            if (flip.degrees() != 0) { visual.flipArms(instance, flip.degrees()); }
        }
        var anchor = visual.place(instance, camera.camera.up,
              travel.position(), travel.facing() - turn.targetDegrees(), placement);
        UnitScreenScale.grow(placement, instance.transform, anchor, growth);
        var board = scene.get();
        focused = board.selectedId() == unit.id();
        for (var attack : attacks) {
            var event = attack.event;
            if (event.entityId() == unit.id() || event.target() != null && event.target().id() == unit.id()) {
                focused = true;
                break;
            }
        }
        instance.equipmentDetail(camera.camera, focused);
    }

    /** Whether the last pose walked figures through the door, rather than leaving the unit to go through it whole. */
    boolean walkedBay() { return animator.walkedBay(); }

    /** One pass for all shots from this attacker, after every token has reacted to its hits. */
    void aim(BoardScene.Unit unit, List<UnitAttack> attacks, Function<BoardScene.Unit, UnitPose> poses,
          UnitPicking picking) {
        if (!focused) { return; }
        for (var attack : attacks) {
            var source = attack.event.attacker();
            if (source.id() != unit.id() || !attack.shot() && attack.aimWeight() <= 0) { continue; }
            if (source.part() == unit.part() && source.model() != null) {
                animator.aimAttack(instance.visual(), attack, attacks,
                      shot -> poses.apply(shot.event.target()), picking);
            }
            return;
        }
    }

    boolean detailChanged(BoardCamera camera) {
        int before = instance.detailRevision();
        instance.equipmentDetail(camera.camera, focused);
        return instance.detailRevision() != before;
    }
}
