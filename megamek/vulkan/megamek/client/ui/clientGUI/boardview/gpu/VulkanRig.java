/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;

/** One Mek's pose and paint. The unit library owns the shared meshes, and the view owns the playback clock. */
final class VulkanRig {
    final GpuUnitInstance instance;
    private final UnitAnimator animator;
    private boolean focused;
    private final Supplier<BoardScene> scene;

    VulkanRig(GpuUnitModel visual, BoardScene.Unit unit, BoardSurface.Cache surfaces, Supplier<BoardScene> scene) {
        this.scene = scene;
        animator = new UnitAnimator(surfaces, scene);
        instance = new GpuUnitInstance(visual);
        UnitDamageDisplay.show(instance, unit.model().damage());
        var appearance = unit.model().state().appearance();
        if (appearance != null) { visual.showEquipment(instance, appearance); }
        var paint = paint(unit);
        for (var material : instance.materials) {
            if ("paint".equals(material.id)) { material.set(ColorAttribute.createDiffuse(paint)); }
        }
    }

    /** A patterned camouflage contributes its mean linear pigment until the unit pass can sample the pattern. */
    private static Color paint(BoardScene.Unit unit) {
        var appearance = unit.model().state().appearance();
        var camo = appearance == null ? null : appearance.camo();
        if (camo != null && camo.image() != null) { return GpuCutout.averageColor(camo.image()); }
        var color = new Color(Color.WHITE);
        Color.rgb888ToColor(color, camo == null ? unit.outlineRgb() : camo.rgb());
        return GpuColor.linear(color);
    }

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

    boolean detailChanged(BoardCamera camera) {
        int before = instance.detailRevision();
        instance.equipmentDetail(camera.camera, focused);
        return instance.detailRevision() != before;
    }
}
