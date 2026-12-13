/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.ModelInstance;

/** One Mek's pose and paint. The unit library owns the shared meshes, and the view owns the playback clock. */
final class VulkanRig {
    final GpuUnitInstance instance;
    private final UnitAnimator animator;
    private boolean focused;
    private BoardScene.Pixels pattern;
    private int average;
    private final Supplier<BoardScene> scene;

    VulkanRig(GpuUnitModel visual, BoardScene.Unit unit, BoardSurface.Cache surfaces, Supplier<BoardScene> scene) {
        this.scene = scene;
        animator = new UnitAnimator(surfaces, scene);
        instance = new GpuUnitInstance(visual);
        UnitDamageDisplay.show(instance, unit.model().damage());
        var appearance = unit.model().state().appearance();
        if (appearance != null) { visual.showEquipment(instance, appearance); }
    }

    // One exact RGB8 integer fits in the float shared with EID heat. Average a pattern only when the artwork changes.
    int paint(BoardScene.Unit unit) {
        var appearance = unit.model().state().appearance();
        var camo = appearance == null ? null : appearance.camo();
        if (camo == null || camo.image() == null) {
            pattern = null;
            return (camo == null ? unit.outlineRgb() : camo.rgb()) & 0xffffff;
        }
        if (pattern != camo.image()) {
            pattern = camo.image();
            average = rgb(GpuCutout.averageColor(pattern));
        }
        return average;
    }

    static int rgb(Color color) { return channel(color.r) << 16 | channel(color.g) << 8 | channel(color.b); }

    private static int channel(float linear) { return Math.min(255, Math.round(255 * GpuColor.display(linear))); }

    void pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback, float seconds) {
        var visual = instance.visual();
        var placement = travel.placement();
        var sample = travel.sample();
        boolean moving = travel.motion() != null && travel.motion().isMoving();
        float twist = visual.turnsUpperBody() && !moving ? unit.model().twist() * 60f : 0;
        float growth = camera.unitGrowth();
        // Playback supplies the animated sample. Snap unsampled changes since an idle pose may be reused indefinitely.
        animator.apply(visual, instance, unit, sample, seconds, 0, true, twist,
              UnitScreenScale.growth(placement, growth));
        var attacks = playback.attacks();
        animator.attacks(visual, unit, attacks);
        animator.conversion(playback.conversion(), unit);
        // The animator restores each shoulder from the rest pose before applying the gait.
        var pose = unit.model().state().pose();
        if (pose != null && pose.armsFlipped() && visual.flipsArms()) { visual.flipArms(instance, 180); }
        var anchor = visual.place(instance, camera.camera, travel.position(), travel.facing() - twist, placement);
        UnitScreenScale.grow(placement, instance, anchor, growth);
        var board = scene.get();
        animator.groundSupports(board, placement, sample);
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

    /** One pass for all shots from this attacker, after every token has reacted to its hits. */
    void aim(BoardScene.Unit unit, List<UnitAttack> attacks, Map<String, ModelInstance> instances, UnitPicking picking) {
        if (!focused) { return; }
        for (var attack : attacks) {
            var source = attack.event.attacker();
            if (source.id() != unit.id() || !attack.shot() && attack.aimWeight() <= 0) { continue; }
            if (source.part() == unit.part() && source.model() != null) {
                animator.aimAttack(instance.visual(), attack, attacks, instances, picking);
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
