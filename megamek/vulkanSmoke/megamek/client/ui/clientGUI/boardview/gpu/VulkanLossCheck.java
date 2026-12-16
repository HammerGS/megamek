/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import megamek.common.units.Entity;
import org.megamek.render.vulkan.VulkanBuffer;

/** Force a visible fatal transition and verify the falling pieces, pick removal and final clear on the device. */
final class VulkanLossCheck {
    private VulkanLossCheck() { }

    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, BoardSource.Frame parked,
          BoardScene.Unit victim, Path output) throws IOException {
        var scene = parked.scene();
        var units = view.units();
        var status = units.status();
        var playback = new UnitPlayback();
        var next = new ArrayList<>(scene.units());
        next.set(next.indexOf(victim), destroyed(victim));
        var gone = scene.withUnits(next);
        try {
            present(view, scene, playback);
            frame(view, readback, 0);
            var standing = (GpuUnitInstance) units.posed(victim.id());
            boolean shatter = standing.visual().meeple() && !UnitAnimator.troops(victim);
            boolean troopers = UnitAnimator.troops(victim) && standing.visual().infantry();
            present(view, gone, playback);
            frame(view, readback, 0);
            if (units.posed(victim.id()) != null || units.casualties().size() != 1) {
                throw new AssertionError("A dying unit retained its active pose or failed to leave a casualty");
            }
            var casualty = units.casualties().getFirst();
            if (troopers && !casualty.infantryMeeples()) {
                throw new AssertionError("A lost formation would draw a vehicle fireball");
            }
            if (shatter) {
                long limit = System.nanoTime() + 3_000_000_000L;
                while (casualty.revision() == 0 && System.nanoTime() < limit) { frame(view, readback, 0); }
                if (casualty.revision() == 0) { throw new AssertionError("No shattered token"); }
            }
            int count = view.target().width() * view.target().height();
            float time = troopers ? .65f : .24f;
            var falling = frame(view, readback, time);
            save(falling, output);
            var copy = ByteBuffer.allocate(count * 4).put(falling.slice(0, count * 4)).flip();
            if (casualty.pose == null || casualty.opacity() <= 0 || casualty.opacity() > 1) {
                throw new AssertionError("No fading wreck marker");
            }
            if (shatter) { tactical(view, readback, camera, parked.withScene(gone)); }
            var cleared = frame(view, readback, MeepleCasualties.DEBRIS_SECONDS + UnitAttack.FADE_SECONDS);
            if (!units.casualties().isEmpty()) { throw new AssertionError("A casualty outlived its fade"); }
            int changed = 0;
            for (int p = 0; p < count; p++) {
                if (cleared.get(4 * p) != copy.get(4 * p) || cleared.get(4 * p + 1) != copy.get(4 * p + 1)) {
                    changed++;
                }
            }
            if (changed < 32) { throw new AssertionError("No falling pieces on screen"); }
            System.out.printf("Cleared %d casualty pixels after %s%n", changed,
                  shatter ? "token shatter" : troopers ? "troopers fell" : "model fade");
        } finally {
            present(view, scene, playback);
            view.board().status(status);
            frame(view, readback, 0);
        }
    }

    /** With live units omitted from the marks, only the casualty can add a base and a cross. */
    private static void tactical(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera,
          BoardSource.Frame gone) throws IOException {
        var units = view.units();
        var scene = gone.scene();
        camera.setTactical(true, scene);
        try {
            int bytes = view.target().width() * view.target().height() * 4;
            var plain = ByteBuffer.allocate(bytes).put(0, frame(view, readback, 0), 0, bytes);
            var wreck = units.casualties().getFirst().unit;
            var at = wreck.location();
            var point = BoardGeometry.center(at.coords(), at.elevation()).prj(camera.camera.combined);
            int w = view.target().width(), h = view.target().height();
            int x = (int) ((1 + point.x) * .5f * w), y = (int) ((1 - point.y) * .5f * h);
            var pick = view.board().selection(x, y, w, h);
            if (!pick.onTerrain() || !at.coords().equals(pick.coords()) || pick.entityId() != Entity.NONE) {
                throw new AssertionError("Wreck intercepted its terrain pick " + pick);
            }
            var state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            units.marks(view.ui(), gone.withScene(scene.withUnits(List.of())), state,
                  Entity.NONE, null, BoardSource.UiPreferences.Overlays.DEFAULTS);
            var base = ByteBuffer.allocate(bytes * 3).put(0, frame(view, readback, 0), 0, bytes * 3);
            var check = new VulkanUiCheck(view, readback, base);
            if (base.equals(check.draw())) { throw new AssertionError("No tactical wreck cross"); }
            frame(view, readback, MeepleCasualties.DEBRIS_SECONDS + UnitAttack.FADE_SECONDS);
            var cleared = ByteBuffer.allocate(bytes * 3).put(0, frame(view, readback, 0), 0, bytes * 3);
            if (!cleared.equals(new VulkanUiCheck(view, readback, cleared).draw())) {
                throw new AssertionError("Tactical wreck cross survived its fade");
            }
            units.clearMarks();
            // Turning marks off also removes the grid. Exclude those pixels before counting the disappearing ring.
            var bare = frame(view, readback, 0).duplicate().order(cleared.order());
            int ring = 0;
            for (int p = 0; p < bytes; p += 4) {
                if (plain.getInt(p) != base.getInt(p) && cleared.getInt(p) == bare.getInt(p)) { ring++; }
            }
            if (ring < 32) { throw new AssertionError("Fading casualty ring pixels " + ring); }
            System.out.printf("Verified tactical casualty cross and fade-out of %d ring pixels%n", ring);
        } finally {
            units.clearMarks();
            camera.setTactical(false, scene);
        }
    }

    private static void present(VulkanBoardSession view, BoardScene scene, UnitPlayback playback) {
        if (!view.board().units(scene, playback)) { throw new AssertionError("A fatal hit requested new artwork"); }
    }

    private static ByteBuffer frame(VulkanBoardSession view, VulkanBuffer readback, float seconds) {
        view.units().advance(seconds, false, null);
        return render(view.board(), view.target(), view.commands(), readback, 0);
    }

    static BoardScene.Unit destroyed(BoardScene.Unit unit) {
        var model = unit.model();
        var state = model.state();
        var pose = state.pose();
        var dead = new UnitModelState(state.structure(), state.appearance(),
              new UnitModelState.Pose(pose.proneCause(), pose.facing(), pose.secondaryFacing(), pose.form(), true,
                    pose.armsFlipped(), pose.hullDown(), pose.canHullDown()));
        var wreck = new BoardScene.UnitModel(model.asset(), model.fallback(), model.variant(), model.figures(),
              model.twist(), model.damage(), dead);
        return new BoardScene.Unit(unit.id(), unit.part(), unit.name(), unit.location(), unit.image(), false, null,
              unit.height(), unit.airborne(), wreck, unit.outlineRgb(), unit.footprint(), null, unit.heat());
    }
}
