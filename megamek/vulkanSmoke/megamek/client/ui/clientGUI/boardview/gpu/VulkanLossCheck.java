/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBayCheck.present;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;

import megamek.common.ResolvedAttack;
import megamek.common.units.Entity;
import megamek.common.units.Targetable;
import megamek.common.units.UnitLocation;
import org.megamek.render.math.Matrix4;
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
            install(view, scene, playback);
            frame(view, readback, 0);
            var standing = units.posed(victim.id());
            boolean shatter = standing.visual().meeple() && !UnitAnimator.troops(victim);
            boolean troopers = UnitAnimator.troops(victim) && standing.visual().infantry();
            install(view, gone, playback);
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
            lighting(view, readback, shatter);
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
            install(view, scene, playback);
            view.board().status(status);
            frame(view, readback, 0);
        }
    }

    /** Isolate the paused casualty from the live actors and the green wireframe behind it. */
    private static void lighting(VulkanBoardSession view, VulkanBuffer readback, boolean scale) throws IOException {
        var board = view.board();
        var previous = board.atmosphere();
        boolean eid = board.eid();
        float resolution = (float) view.sceneTarget().width() / view.target().width();
        int bytes = view.target().width() * view.target().height() * 4;
        try {
            // EID bypasses scene scaling. The very same pieces should also survive both directions of this switch.
            if (scale) { view.resolution(.7f); }
            board.eid(true);
            var hot = ByteBuffer.allocate(3 * bytes).order(readback.mapped().order())
                  .put(0, frame(view, readback, 0), 0, 3 * bytes);
            var mask = new BitSet(bytes / 4);
            var losses = view.units().casualties();
            var casualty = losses.removeFirst();
            int thermal = 0;
            try {
                var background = frame(view, readback, 0);
                if (!background.slice(bytes, bytes).equals(hot.slice(bytes, bytes))) {
                    throw new AssertionError("Thermal casualty stole a picking ID");
                }
                for (int i = 0; i < bytes; i += 4) {
                    if (hot.getInt(2 * bytes + i) == background.getInt(2 * bytes + i)) { continue; }
                    mask.set(i / 4);
                    int red = hot.get(i) & 255, green = hot.get(i + 1) & 255, blue = hot.get(i + 2) & 255;
                    if (Math.max(red, blue) > 150 && green < 150) { thermal++; }
                }
            } finally {
                losses.add(casualty);
            }
            int visible = mask.cardinality();
            if (visible < 32 || thermal * 2 < visible) {
                throw new AssertionError("Missing EID casualty colors " + thermal + "/" + visible);
            }
            // Repacking after an empty roster must restore every piece at the same depth and heat.
            var restored = frame(view, readback, 0);
            for (int p = mask.nextSetBit(0); p >= 0; p = mask.nextSetBit(p + 1)) {
                int i = p * 4;
                if (hot.getInt(i) != restored.getInt(i) || hot.getInt(2 * bytes + i) != restored.getInt(2 * bytes + i)) {
                    throw new AssertionError("Repacking changed a thermal casualty at pixel " + p);
                }
            }
            board.eid(false);
            board.atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0));
            var day = hot.put(0, frame(view, readback, 0), 0, bytes);
            board.atmosphere(new BoardAtmosphere.Settings(0, 0, 0, 2, 0, 0));
            var night = frame(view, readback, 0);
            int shaded = 0;
            for (int p = mask.nextSetBit(0); p >= 0; p = mask.nextSetBit(p + 1)) {
                if (Math.abs((day.get(4 * p) & 255) - (night.get(4 * p) & 255)) > 8) { shaded++; }
            }
            if (shaded * 2 < visible) { throw new AssertionError("Unlit casualty " + shaded + "/" + visible); }
            System.out.printf("Verified %d thermal and %d relit casualty pixels out of %d%n", thermal, shaded, visible);
        } finally {
            board.eid(eid);
            board.atmosphere(previous);
            if (scale) { view.resolution(resolution); }
        }
    }

    /** A lethal beam, its checkpoint and its death arrive together. The shot must land before the squad burns. */
    static void laser(VulkanBoardSession view, VulkanBuffer readback, BoardSource.Frame parked,
          BoardScene.Unit tank, BoardScene.Unit squad, Path output) throws IOException {
        var idle = parked.withTimeline(List.of());
        var scene = idle.scene();
        var from = new UnitLocation(tank.id(), tank.location().coords(), 0, 0, scene.boardId());
        var to = new UnitLocation(squad.id(), squad.location().coords(), 0, 0, scene.boardId());
        var hit = new ResolvedAttack(new UUID(7, 846), ResolvedAttack.Kind.SHOT,
              from, to, Targetable.TYPE_ENTITY, 0, "ISMediumLaser", 0, true);
        var fatal = new ResolvedAttack(new UUID(7, 847), ResolvedAttack.Kind.DEATH,
              to, to, Targetable.TYPE_ENTITY, 0, "", 0, true);
        var shot = new BoardScene.Combat(hit, tank, squad, squad.location());
        var death = new BoardScene.Combat(fatal, squad, squad, squad.location());
        var result = idle.withScene(scene.withUnits(List.of(tank, destroyed(squad))));
        var timeline = new VulkanPlayback();
        var history = timeline.history;
        var units = view.units();
        try {
            present(view, readback, timeline, idle, 0);
            var actions = result.withTimeline(List.of(shot, new BoardScene.SceneUpdate(result.scene()), death));
            present(view, readback, timeline, actions, 0);
            var loss = timeline.playback.death(squad);
            if (loss == null || loss.cause == null || !loss.cause.burnsInfantry() || loss.seconds >= 0) {
                throw new AssertionError("Lethal laser did not lead its death");
            }
            double rate = history.speed().rate;
            float lead = UnitSlowMotion.DEATH_LEAD_SECONDS / 2;
            present(view, readback, timeline, result, (-loss.seconds - lead) / rate);
            float slow = history.timeScale(true);
            var standing = present(view, readback, timeline, result, lead / rate);
            if (slow >= 1 || Math.abs(loss.seconds + lead * (1 - slow)) > .0001f
                  || units.posed(squad.id()) == null || !units.casualties().isEmpty()) {
                throw new AssertionError("The squad vanished before the slowed hit arrived");
            }
            int size = view.target().width() * view.target().height();
            int id = scene.tiles().size() + 1 + timeline.scene().units().indexOf(squad);
            var pixels = new BitSet(size);
            for (int i = 0; i < size; i++) {
                if (standing.getInt(4 * (size + i)) == id) { pixels.set(i); }
            }
            present(view, readback, timeline, result, (.001 - loss.seconds) / (rate * history.timeScale(true)));
            if (history.timeScale(true) != 1 || units.posed(squad.id()) != null || units.casualties().size() != 1) {
                throw new AssertionError("Impact missed its casualty or left a slowed clock");
            }
            var burnt = units.casualties().getFirst();
            var held = present(view, readback, timeline, result, .8 * MeepleCasualties.BURN_HOLD_SECONDS / rate);
            save(held, output);
            // Plain grey has edges only between faces. Burnt armor has contrast within those same faces.
            int remaining = 0, textured = 0;
            for (int i = pixels.nextSetBit(0); i >= 0; i = pixels.nextSetBit(i + 1)) {
                if (pixels.get(i + 1) && Math.abs((held.get(4 * i) & 255) - (held.get(4 * i + 4) & 255)) >= 2) {
                    textured++;
                }
                if (held.getInt(4 * (size + i)) == id) { remaining++; }
            }
            if (textured < 32 || textured * 3 < pixels.cardinality()) {
                throw new AssertionError("Missing destroyed armor detail on the burnt squad: " + textured);
            }
            if (burnt.opacity() != 1 || remaining > 0 || burnt.instance.roots.size() != 4) {
                throw new AssertionError("Burnt suits lost their pose, faded early or remained pickable");
            }
            history.togglePaused();
            float seconds = burnt.seconds();
            present(view, readback, timeline, result, 1);
            if (burnt.seconds() != seconds) { throw new AssertionError("Paused casualty kept fading"); }
            history.togglePaused();
            double half = MeepleCasualties.BURN_HOLD_SECONDS + UnitAttack.FADE_SECONDS / 2;
            present(view, readback, timeline, result, (half - seconds) / rate);
            if (Math.abs(burnt.opacity() - .5f) > .001f) { throw new AssertionError("Missing casualty fade"); }
            present(view, readback, timeline, result, 10);
            if (!units.casualties().isEmpty() || timeline.busy()) { throw new AssertionError("Lingering death"); }
            System.out.printf("Slowed lethal shot to %.2f, held four burnt suits with %d/%d textured pixels%n",
                  slow, textured, pixels.cardinality());
        } finally {
            present(view, readback, new VulkanPlayback(), idle, 0);
        }
    }

    /** A crew loss leaves the body exactly as it stood, without a blast, and fades it like any other casualty. */
    static void crewLoss(VulkanBoardSession view, VulkanBuffer readback, BoardSource.Frame parked,
          BoardScene.Unit victim) {
        var idle = parked.withTimeline(List.of());
        var scene = idle.scene();
        var at = new UnitLocation(victim.id(), victim.location().coords(), 0, 0, scene.boardId());
        var fatal = new ResolvedAttack(new UUID(7, 848), ResolvedAttack.Kind.DEATH, at, at, Targetable.TYPE_ENTITY,
              0, "", 0, true).withCrewLoss(true);
        var next = new ArrayList<>(scene.units());
        next.set(next.indexOf(victim), destroyed(victim));
        var gone = idle.withScene(scene.withUnits(next));
        var timeline = new VulkanPlayback();
        var units = view.units();
        try {
            present(view, readback, timeline, idle, 0);
            var standing = units.posed(victim.id());
            var pose = standing.transform.cpy();
            var joints = new ArrayList<Matrix4>();
            standing.roots.forEach(node -> joints.add(node.localTransform.cpy()));
            var death = new BoardScene.Combat(fatal, victim, victim, victim.location());
            present(view, readback, timeline, gone.withTimeline(List.of(death)), 0);
            double rate = timeline.history.speed().rate;
            // Midway through the time a destroyed unit bursts into its fireball.
            present(view, readback, timeline, gone, UnitAttack.DEATH_SECONDS / 2 / rate);
            if (units.posed(victim.id()) != null || units.casualties().size() != 1) {
                throw new AssertionError("A crew loss kept its unit or left no casualty");
            }
            var casualty = units.casualties().getFirst();
            boolean still = Arrays.equals(pose.val, casualty.instance.transform.val)
                  && casualty.instance.roots.size() == joints.size();
            for (int i = 0; still && i < joints.size(); i++) {
                still = Arrays.equals(joints.get(i).val, casualty.instance.roots.get(i).localTransform.val);
            }
            if (!still || casualty.revision() != 0 || view.board().combat().drawnVolumes != 0) {
                throw new AssertionError("A crew loss moved, broke up or exploded the body");
            }
            float fading = casualty.opacity();
            present(view, readback, timeline, gone, UnitAttack.FADE_SECONDS / rate);
            if (!(fading > 0 && fading < 1) || !units.casualties().isEmpty() || timeline.busy()) {
                throw new AssertionError("A crew loss did not fade away, opacity " + fading);
            }
            System.out.printf("Verified a crew loss held its %s pose without a blast and faded from %.2f%n",
                  standing.visual().meeple() ? "token" : "model", fading);
        } finally {
            present(view, readback, new VulkanPlayback(), idle, 0);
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

    private static void install(VulkanBoardSession view, BoardScene scene, UnitPlayback playback) {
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
