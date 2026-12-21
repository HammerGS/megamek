/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import megamek.common.NuclearDetonation;
import megamek.common.ResolvedAttack;
import megamek.common.units.ProneCause;
import megamek.common.units.Targetable;
import megamek.common.units.UnitLocation;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;

/** Compare the same identified Atlas units as tokens and articulated models on the same board and camera. */
record VulkanModelUnitCheck(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, VulkanUnitFixture fixture,
          BoardCamera camera, Path path, String name) throws IOException {
        var check = new VulkanModelUnitCheck(view, readback, camera);
        var scene = fixture.initial();
        var tokens = check.copy();
        if (view.units().modelsDrawn() != 0 || !scene.units().equals(view.board().scene().units())) {
            throw new AssertionError("Expected the initial identified token roster");
        }
        try {
            var mover = scene.units().stream().filter(u -> u.id() == fixture.id()).findFirst().orElseThrow();
            var ghost = new GpuMoveRoute.Ghost(mover, fixture.movement().path().getLast());
            check.destination(tokens, ghost);
            camera.setTactical(true, scene);
            var flat = check.copy();
            check.destination(flat, ghost);
            camera.setTactical(false, scene);
            var timeline = new VulkanPlayback();
            timeline.accept(fixture.start(), 0, false);
            var models = check.stream(scene, mover, timeline, tokens);
            save(models, path.resolve(name + "-units-models.png"));
            var units = view.units();
            int rigs = units.modelsDrawn(), draws = units.modelDraws();
            if (rigs != 3 || draws < 2) {
                throw new AssertionError("Expected three Atlas rigs, got " + rigs + " in " + draws + " draws");
            }
            check.compare(models, tokens, false);
            check.destination(models, ghost);
            int enemy = fixture.tracked().movements().getFirst().entityId();
            Sample start = null;
            for (var unit : scene.units()) {
                var at = unit.location();
                var sample = check.sample(models, unit.id(), BoardGeometry.center(at.coords(), at.elevation()));
                if (unit.id() == enemy) { start = sample; }
            }
            if (start == null) { throw new AssertionError("Missing identified opponent"); }
            check.smoke(scene, mover);

            int runs = units.uploadedRuns(), shadows = units.shadowPasses();
            check.apply(timeline);
            if (models.mismatch(check.draw()) >= 0 || units.uploadedRuns() != runs || units.shadowPasses() != shadows) {
                throw new AssertionError("Replaying a settled pose changed pixels, instance uploads or shadows");
            }
            view.board().eid(true);
            var thermal = check.draw();
            if (units.modelsDrawn() != rigs) { throw new AssertionError("EID lost the Atlas rigs"); }
            check.compare(models, thermal, true);
            save(thermal, path.resolve(name + "-units-models-thermal.png"));
            view.board().eid(false);
            camera.setTactical(true, scene);
            if (flat.mismatch(check.draw()) >= 0 || units.modelsDrawn() != 0) {
                throw new AssertionError("Tactical view failed to restore the token image, IDs and depth");
            }
            camera.setTactical(false, scene);
            check.switches(models, tokens);
            check.sizes(scene, mover, models);
            check.growth(mover, models);
            check.flash(models, mover.location());
            check.upperBody(scene, mover);
            check.postures(scene, mover, models);
            check.rebuild(scene, mover, models);
            check.closeup(fixture, path.resolve(name + "-units-models-close.png"));
            VulkanDamageCheck.verify(view, readback, fixture, camera, path, name);
            check.walk(fixture, timeline, enemy, start, path.resolve(name + "-units-models-walk.png"));
            System.out.printf("Verified %d Atlas rigs in %d mesh groups, poses, picks, concealment and EID%n",
                  rigs, draws);
        } finally {
            view.board().eid(false);
            camera.setTactical(false, scene);
            view.board().units(scene, new UnitPlayback());
            view.board().status(fixture.start().status());
            view.display(UnitDisplayMode.ALL_MEEPLES);
        }
        if (tokens.mismatch(check.draw()) >= 0 || view.units().modelsDrawn() != 0) {
            throw new AssertionError("Restoring tokens changed color, depth or IDs");
        }
    }

    /** Start with one friendly. The second friendly shares its artwork, the opponent introduces a new image. */
    private ByteBuffer stream(BoardScene scene, BoardScene.Unit mover, VulkanPlayback timeline, ByteBuffer tokens) {
        var units = view.units();
        view.replaceUnits(scene.withUnits(List.of(mover)));
        units.streaming(true);
        try {
            apply(timeline);
            var batch = draw();
            if (units.pages() != 2) { throw new AssertionError("Expected two token batches, got " + units.pages()); }
            int mismatch = tokens.mismatch(batch);
            if (mismatch >= 0) {
                int count = view.target().width() * view.target().height();
                int pixel = mismatch / 4 % count;
                int offset = mismatch & ~3;
                throw new AssertionError("Streamed token pixel " + pixel + " in plane " + mismatch / (4 * count)
                      + " at ID " + tokens.getInt(4 * (count + pixel)) + " changed "
                      + Integer.toHexString(tokens.getInt(offset)) + " to " + Integer.toHexString(batch.getInt(offset)));
            }
            if (!units.display(UnitDisplayMode.MODELS)) {
                throw new AssertionError("Switching to models requested a blocking upload");
            }
            long deadline = System.nanoTime() + 20_000_000_000L;
            do {
                var image = copy();
                if (units.modelsDrawn() == scene.units().size()) {
                    if (units.pages() < 3) { throw new AssertionError("Replaced previously installed unit drawings"); }
                    System.out.printf("Streamed %d models over retained token artwork in %d batches%n",
                          units.modelsDrawn(), units.pages());
                    return image;
                }
                if (units.modelsDrawn() == 0 && tokens.mismatch(image) >= 0) {
                    throw new AssertionError("A waiting model lost its token, depth or ID");
                }
            } while (System.nanoTime() < deadline);
            throw new AssertionError("Models failed to finish streaming");
        } finally {
            units.streaming(false);
        }
    }

    /** The same preview overlays a token, its tactical icon or its articulated rig without editing the scene. */
    private void destination(ByteBuffer before, GpuMoveRoute.Ghost ghost) {
        var units = view.units();
        int runs = units.uploadedRuns(), shadows = units.shadowPasses();
        units.route(ghost);
        try {
            var preview = draw();
            int width = view.target().width(), height = view.target().height();
            VulkanUnitCheck.preview(before, preview, width * height * 4, false);
            int hits = 0;
            // Sample the rendered silhouette. A covered pixel can straddle an edge when antialiasing is on.
            for (int p = 0; p < width * height && hits < 8; p++) {
                if (before.getInt(p * 4) == preview.getInt(p * 4)) { continue; }
                if (ghost.arrival().coords().equals(view.board().pickGhost(p % width, p / width, width, height))) { hits++; }
            }
            if (hits < 8) { throw new AssertionError("Destination did not take picks on its visible surface"); }
        } finally {
            units.route(null);
        }
        if (before.mismatch(draw()) >= 0 || units.uploadedRuns() != runs || units.shadowPasses() != shadows) {
            throw new AssertionError("Showing and clearing a destination changed the scene, uploads or shadows");
        }
    }

    /** The render thread holds the installed terrain's settings, even while a size slider moves. */
    private void sizes(BoardScene scene, BoardScene.Unit mover, ByteBuffer models) {
        var board = view.board();
        var installed = board.picking().settings();
        var g = installed.geometry();
        var family = UnitFamilyScale.MEK;
        float original = family.UNIT_SCALE;
        var playback = new UnitPlayback();
        var at = mover.location();
        var wide = mover.at(at.withFootprint(List.of(at.coords(), at.coords().translated(0))));
        var roster = new ArrayList<>(scene.units());
        roster.set(roster.indexOf(mover), wide);
        try (var ignored = TerrainSettings.use(installed)) {
            var before = view.units().posed(mover.id()).world();
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale() * .8f, g.unitHeightScale(),
                  g.levelHeight(), g.gridShade(), g.multiHexUnitScale(), g.transitions(), g.padding()));
            resized(mover, before, .8f, .8f);
            view.display(UnitDisplayMode.ALL_MEEPLES);
            draw();
            var token = view.units().posed(mover.id()).world();
            BoardGeometry.tune(g);
            resized(mover, token, 1 / .8f, 1);
            view.display(UnitDisplayMode.MODELS);
            draw();
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale(), g.unitHeightScale() * .75f,
                  g.levelHeight(), g.gridShade(), g.multiHexUnitScale(), g.transitions(), g.padding()));
            resized(mover, before, 1, .75f);
            BoardGeometry.tune(g);
            family.tune(original * .9f);
            resized(mover, before, .9f, .9f);
            family.tune(original);
            if (!board.units(scene.withUnits(roster), playback)) { throw new AssertionError("Lost the wide rig"); }
            draw();
            var occupied = view.units().posed(wide.id()).world();
            BoardGeometry.tune(new BoardGeometry.Tuning(g.hexScale(), g.unitScale(), g.unitHeightScale(),
                  g.levelHeight(), g.gridShade(), g.multiHexUnitScale() * .8f, g.transitions(), g.padding()));
            resized(wide, occupied, .8f, .8f);
            if (!installed.geometryCurrent(false)) { throw new AssertionError("Unit sizing rebuilt the board"); }
        } finally {
            family.tune(original);
            BoardGeometry.tune(g);
            view.display(UnitDisplayMode.MODELS);
            if (!board.units(scene, playback)) { throw new AssertionError("Lost the resized roster"); }
        }
        if (models.mismatch(draw()) >= 0) { throw new AssertionError("Size reset changed the held frame"); }
    }

    /** Zoomed out past the threshold a unit grows about its feet, and the pixels it grew into pick it. */
    private void growth(BoardScene.Unit mover, ByteBuffer models) {
        var units = view.units();
        var scene = view.board().scene();
        int id = scene.tiles().size() + 1 + scene.units().indexOf(mover);
        int w = view.target().width(), h = view.target().height(), size = w * h;
        boolean enabled = UnitScreenScale.enabled;
        float zoom = camera.camera.zoom;
        try {
            if (camera.unitGrowth() != 1) { throw new AssertionError("Units already grow at the check's zoom"); }
            camera.camera.zoom = 1.5f * BoardGeometry.width() / (UnitScreenScale.threshold * camera.displayScale());
            camera.update();
            float growth = camera.unitGrowth();
            var grown = copy();
            var large = units.posed(mover.id()).world();
            UnitScreenScale.enabled = false;
            var plain = copy();
            var own = units.posed(mover.id()).world();
            if (Math.abs(growth - 1.5f) > .001f
                  || Math.abs(large.getWidth() - own.getWidth() * growth) > .001f * large.getWidth()
                  || Math.abs(large.getDepth() - own.getDepth() * growth) > .001f * large.getDepth()
                  || Math.abs(large.min.z - own.min.z) > .01f) {
                throw new AssertionError("Growth " + growth + " did not scale the unit about its feet: " + own
                      + " -> " + large);
            }
            int sample = -1;
            for (int p = w; p < size - w && sample < 0; p++) {
                int at = 4 * (size + p);
                if (p % w > 0 && p % w < w - 1 && plain.getInt(at) != id && interior(grown, at, w, id)) { sample = p; }
            }
            int x = sample % w, y = sample / w;
            if (sample < 0 || mover.equals(view.board().pickUnit(x, y, w, h))) {
                throw new AssertionError("No grown pixel outside the unit at its own size");
            }
            UnitScreenScale.enabled = enabled;
            draw();
            if (!mover.equals(view.board().pickUnit(x, y, w, h))) {
                throw new AssertionError("The grown unit missed the pick at " + x + "," + y);
            }
            System.out.printf("Verified %.2fx growth about the feet and a pick on the grown unit%n", growth);
        } finally {
            UnitScreenScale.enabled = enabled;
            camera.camera.zoom = zoom;
            camera.update();
        }
        if (models.mismatch(draw()) >= 0) { throw new AssertionError("Zooming back changed the held frame"); }
    }

    private void resized(BoardScene.Unit unit, BoundingBox before, float width, float height) {
        var frame = draw();
        var units = view.units();
        var bounds = units.posed(unit.id()).world();
        if (Math.abs(bounds.getWidth() - before.getWidth() * width) > .01f
              || Math.abs(bounds.getDepth() - before.getDepth() * height) > .01f
              || Math.abs(bounds.min.z - before.min.z) > .01f) {
            throw new AssertionError("Wrong scale or ground contact " + before + " -> " + bounds);
        }
        var support = bounds.getCenter(new Vector3());
        support.z = bounds.min.z;
        sample(frame, unit.id(), support);
        int runs = units.uploadedRuns();
        draw();
        if (units.uploadedRuns() != runs) { throw new AssertionError("Held size kept uploading"); }
    }

    private void switches(ByteBuffer models, ByteBuffer tokens) {
        var memory = view.gpu().memoryUsage();
        long start = System.nanoTime();
        view.display(UnitDisplayMode.ALL_MEEPLES);
        if (view.units().modelDraws() == 0 || tokens.mismatch(draw()) >= 0) {
            throw new AssertionError("Switching to tokens lost resident models or changed the token view");
        }
        view.display(UnitDisplayMode.MODELS);
        if (models.mismatch(draw()) >= 0 || !memory.equals(view.gpu().memoryUsage())) {
            throw new AssertionError("Returning to models changed pixels or memory usage");
        }
        System.out.printf("Resident token and model round trip with two readbacks in %.1f ms%n",
              (System.nanoTime() - start) / 1e6);
    }

    /** Hide the fireball itself so only the lens effect can brighten the far edges of the frame. */
    private void flash(ByteBuffer models, BoardScene.Waypoint at) {
        var board = view.board();
        var combat = board.combat();
        var event = NuclearDetonation.orbitalBombardment(new UUID(7, 62), board.scene().boardId(), at.coords(),
              Math.round(at.elevation()), 20, 2);
        combat.showVolumes = false;
        try {
            combat.advance(0, true, List.of(new BoardScene.Detonation(event)), false, board.damage());
            combat.advance(.05f, false, List.of(), false, board.damage());
            int width = view.target().width(), height = view.target().height();
            float peak = edgeGain(models, draw(), width, height);
            combat.advance(1.2f, false, List.of(), false, board.damage());
            float after = edgeGain(models, draw(), width, height);
            if (peak < 32 || after < 1 || after >= peak * .8f) {
                throw new AssertionError("Whiteout edge brightness " + peak + " then " + after);
            }
            System.out.printf("Verified flash and afterglow (mean edge red gain %.1f then %.1f)%n", peak, after);
        } finally {
            combat.showVolumes = true;
            combat.advance(0, true, List.of(), false, board.damage());
            board.resetDamage();
        }
        if (models.mismatch(draw()) >= 0) { throw new AssertionError("Flash survived reset"); }
    }

    private static float edgeGain(ByteBuffer before, ByteBuffer frame, int width, int height) {
        long gain = 0;
        int samples = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (x >= width / 16 && x < width * 15 / 16 && y >= height / 16 && y < height * 15 / 16) { continue; }
                int p = (y * width + x) * 4;
                gain += (frame.get(p) & 255) - (before.get(p) & 255);
                samples++;
            }
        }
        return (float) gain / samples;
    }

    /** Check the local joints halfway through a turn, on a held frame, and at their settled angles. */
    private void upperBody(BoardScene scene, BoardScene.Unit unit) {
        var units = view.units();
        var model = unit.model();
        var state = model.state();
        var pose = state.pose();
        var turned = new UnitModelState(state.structure(), state.appearance(),
              new UnitModelState.Pose(pose.proneCause(), pose.facing(), (pose.facing() + 1) % 6, pose.form(),
                    false, true, pose.hullDown(), pose.canHullDown()));
        var next = new BoardScene.UnitModel(model.asset(), model.fallback(), model.variant(), model.figures(),
              1, model.damage(), turned);
        var roster = new ArrayList<>(scene.units());
        roster.set(roster.indexOf(unit), new BoardScene.Unit(unit.id(), unit.part(), unit.name(), unit.location(),
              unit.image(), false, unit.annotations(), unit.height(), unit.airborne(), next, unit.outlineRgb(),
              unit.footprint(), unit.attachment(), unit.heat()));
        var rest = units.posed(unit.id());
        var torso = rest.joint("CT").rotation.cpy();
        var arm = rest.joint("LA").rotation.cpy();
        var playback = new UnitPlayback();
        try {
            if (!view.board().units(scene.withUnits(roster), playback)) { throw new AssertionError("Turn lost its rig"); }
            for (float step : new float[] { .125f, 0, .375f }) {
                units.advance(step, false, null);
                draw();
                var instance = units.posed(unit.id());
                boolean settled = step > .25f;
                checkAngle(torso, instance.joint("CT").rotation, settled ? 60 : 30);
                checkAngle(arm, instance.joint("LA").rotation, settled ? 180 : 45);
            }
        } finally {
            if (!view.board().units(scene, playback)) { throw new AssertionError("Turn lost its roster"); }
            units.advance(0, true, null);
            draw();
            units.advance(0, false, null);
        }
        System.out.println("Verified eased torso twist and arm flip on the posed Atlas");
    }

    /** A Mek published prone or hull-down lies or kneels from its first frame and still takes its picks. */
    private void postures(BoardScene scene, BoardScene.Unit unit, ByteBuffer models) {
        var units = view.units();
        draw();
        float standing = units.posed(unit.id()).world().getDepth();
        var at = unit.location();
        var playback = new UnitPlayback();
        var heights = new ArrayList<Float>();
        try {
            for (var pose : List.of(at.withProneCause(ProneCause.FORCED), at.withHullDown(true))) {
                var roster = new ArrayList<>(scene.units());
                roster.set(roster.indexOf(unit), unit.at(pose));
                if (!view.board().units(scene.withUnits(roster), playback)) { throw new AssertionError("Lost the rig"); }
                var frame = draw();
                float height = units.posed(unit.id()).world().getDepth();
                if (height > (pose.proneCause() == ProneCause.FORCED ? .85f : .9f) * standing) {
                    throw new AssertionError(pose + " stood " + height + " of " + standing);
                }
                heights.add(100 * height / standing);
                sample(frame, unit.id(), BoardGeometry.center(at.coords(), at.elevation()));
            }
        } finally {
            if (!view.board().units(scene, playback)) { throw new AssertionError("Lost the standing rig"); }
        }
        var restored = draw();
        int mismatch = models.mismatch(restored);
        if (mismatch >= 0) {
            throw new AssertionError("Standing up changed "
                  + VulkanBoardPreview.difference(view.target(), models, restored, mismatch));
        }
        System.out.printf("Verified a prone Atlas lying at %.0f%% and a hull-down one kneeling at %.0f%% of its height"
              + " from their first frame%n", heights.get(0), heights.get(1));
    }

    private static void checkAngle(Quaternion before, Quaternion current, float wanted) {
        float angle = before.cpy().conjugate().mul(current).getAngle();
        if (Math.abs(angle - wanted) > .1f) { throw new AssertionError("Turned " + angle + " instead of " + wanted); }
    }

    /** A participant gone since the shot builds from the feet, plays without a pick target, then leaves no trace. */
    private void rebuild(BoardScene scene, BoardScene.Unit actor, ByteBuffer intact) {
        var victim = scene.units().stream().filter(unit -> unit.id() != actor.id()).findFirst().orElseThrow();
        var live = scene.withUnits(scene.units().stream().filter(unit -> unit != victim).toList());
        var shot = new ResolvedAttack(new UUID(4, 6), ResolvedAttack.Kind.SHOT,
              new UnitLocation(actor.id(), actor.location().coords(), 0, 0, scene.boardId()),
              new UnitLocation(victim.id(), victim.location().coords(), 0, 0, scene.boardId()),
              Targetable.TYPE_ENTITY, -1, "Laser", -1, true);
        var playback = new UnitPlayback();
        var status = view.units().status();
        try {
            playback.review(new BoardScene.Combat(shot, actor, victim, victim.location()));
            playback.prepareReview(live);
            var speed = UnitMotion.Speed.NORMAL;
            var absent = reviewPose(playback, live, 0);
            if (view.units().modelsDrawn() != live.units().size()) {
                throw new AssertionError("A review exposed a destroyed unit before its build");
            }
            var half = reviewPose(playback, live, UnitPlayback.BUILD_SECONDS * .3f / speed.rate);
            var full = reviewPose(playback, live, UnitPlayback.BUILD_SECONDS * .7f / speed.rate);
            if (view.units().modelsDrawn() != scene.units().size() || playback.attack().seconds != 0) {
                throw new AssertionError("A review started before the lost participant finished rebuilding");
            }
            // A paused attack must retain its timing, ghost and aim while its real participant changes size.
            var family = UnitFamilyScale.MEK_ASSAULT;
            float scale = family.UNIT_SCALE;
            var before = view.units().posed(actor.id()).world();
            try {
                family.tune(scale * .9f);
                resized(actor, before, .9f, .9f);
            } finally {
                family.tune(scale);
            }
            if (full.mismatch(draw()) >= 0 || playback.attack().seconds != 0) {
                throw new AssertionError("Resizing advanced or changed the held review");
            }
            var at = victim.location();
            var ray = new Ray(BoardGeometry.center(at.coords(), at.elevation() + 6), new Vector3(0, 0, -1));
            var pick = view.board().selection(ray, view.units().pick(ray));
            if (!at.coords().equals(pick.coords()) || pick.entityId() == victim.id()) {
                throw new AssertionError("A review ghost took a pick " + pick);
            }
            int count = view.target().width() * view.target().height();
            int built = 0, pending = 0;
            for (int p = 0; p < count; p++) {
                int z = 4 * (2 * count + p);
                if (full.getFloat(z) <= absent.getFloat(z)) { continue; }
                if (half.getInt(z) == full.getInt(z)) { built++; }
                if (half.getInt(z) == absent.getInt(z)) { pending++; }
            }
            if (built < 24 || pending < 24) {
                throw new AssertionError("Expected a partial rebuild, solid " + built + ", waiting " + pending);
            }
            System.out.printf("Rebuilt review participant, %d solid and %d pending pixels%n", built, pending);
        } finally {
            playback.review(null);
            if (!view.board().units(scene, playback)) { throw new AssertionError("A review lost its roster"); }
            view.board().status(status);
        }
        if (intact.mismatch(draw()) >= 0) { throw new AssertionError("A review left a rebuild effect"); }
        lateAttack(scene, actor, victim, shot, intact);
        if (intact.mismatch(draw()) >= 0) { throw new AssertionError("A late attack left a ghost"); }
    }

    /** A simultaneous shot shows the captured unit as a translucent, unpickable combat ghost. */
    private void lateAttack(BoardScene scene, BoardScene.Unit actor, BoardScene.Unit victim, ResolvedAttack shot,
          ByteBuffer intact) {
        var wreck = VulkanLossCheck.destroyed(victim);
        var roster = new ArrayList<>(scene.units());
        roster.set(roster.indexOf(victim), wreck);
        var live = scene.withUnits(roster);
        var units = view.units();
        var playback = new UnitPlayback();
        try {
            units.advance(0, true, null);
            var absent = reviewPose(playback, live, 0);
            units.advance(0, false, null);
            playback.accept(List.of(new BoardScene.Combat(shot, actor, wreck, wreck.location())), live,
                  units::hasTransports);
            var shown = reviewPose(playback, live, UnitPlayback.BUILD_SECONDS / UnitMotion.Speed.NORMAL.rate);
            var model = units.combatInstances().get(wreck.id() + ":" + wreck.part());
            if (model == null || units.posed(wreck.id()) != null || !units.casualties().isEmpty() || !wreck.dead()) {
                throw new AssertionError("The later shot lost its ghost or revived a casualty");
            }
            var parts = UnitDamageDisplay.locationParts(model, "*");
            if (parts.isEmpty() || parts.stream()
                  .anyMatch(part -> part.material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX))) {
                throw new AssertionError("Expected the captured Atlas in its original colours");
            }
            int count = view.target().width() * view.target().height();
            int id = live.tiles().size() + 1 + roster.indexOf(wreck);
            // Screen-door transparency should reveal the terrain through the original silhouette.
            int visible = 0, gaps = 0;
            for (int p = 0; p < count; p++) {
                int pick = (count + p) * 4;
                if (shown.getInt(pick) == id) { throw new AssertionError("Pickable combat ghost"); }
                if (intact.getInt(pick) != id) { continue; }
                int z = (2 * count + p) * 4;
                if (shown.getFloat(z) > absent.getFloat(z)) { visible++; }
                if (shown.getInt(z) == absent.getInt(z)) { gaps++; }
            }
            if (visible < 24 || gaps < 24
                  || Math.abs((float) visible / (visible + gaps) - UnitPlacement.GHOST_OPACITY) > .08f) {
                throw new AssertionError("Expected a translucent ghost, visible " + visible + ", gaps " + gaps);
            }
            System.out.printf("Verified unpickable attack ghost, %d visible pixels and %d gaps%n", visible, gaps);
        } finally {
            if (!view.board().units(scene, new UnitPlayback())) { throw new AssertionError("Wreck lost its roster"); }
            units.advance(0, false, null);
        }
    }

    private ByteBuffer reviewPose(UnitPlayback playback, BoardScene scene, double elapsed) {
        playback.advance(elapsed, UnitMotion.Speed.NORMAL);
        if (!view.board().units(playback.present(scene), playback)) {
            throw new AssertionError("A review requested new artwork");
        }
        return copy();
    }

    private void closeup(VulkanUnitFixture fixture, Path path) throws IOException {
        var unit = fixture.initial().units().stream().filter(u -> u.id() == fixture.id()).findFirst().orElseThrow();
        var at = unit.location();
        var focus = camera.focus.cpy();
        float azimuth = camera.azimuth(), tilt = camera.tilt(), zoom = camera.camera.zoom;
        try {
            camera.orbit(155 - 60 * at.facing() - azimuth, 62 - tilt);
            camera.camera.zoom = BoardGeometry.width() / 1120;
            camera.center(BoardGeometry.center(at.coords(), at.elevation() + 1));
            var close = draw();
            save(close, path);
            sample(close, unit.id(), BoardGeometry.center(at.coords(), at.elevation()));
            int revision = view.units().poseRevision();
            camera.center(camera.focus.cpy().add(camera.camera.zoom * 4, 0, 0));
            draw();
            if (revision != view.units().poseRevision()) { throw new AssertionError("Pan rebuilt model poses"); }
        } finally {
            camera.orbit(azimuth - camera.azimuth(), tilt - camera.tilt());
            camera.camera.zoom = zoom;
            camera.center(focus);
        }
    }

    private ByteBuffer draw() { return render(view.board(), view.target(), view.commands(), readback, 0); }

    private ByteBuffer copy() {
        var pixels = draw();
        return ByteBuffer.allocate(pixels.remaining()).order(pixels.order()).put(pixels.duplicate()).flip();
    }

    private void apply(VulkanPlayback timeline) {
        if (!timeline.apply(view.board(), true)) { throw new AssertionError("Atlas roster did not fit its own batch"); }
    }

    /** The smoke ray stops at the model. Visible body pixels can gain an outline without losing picks or depth. */
    private void smoke(BoardScene scene, BoardScene.Unit mover) throws IOException {
        var board = view.board();
        var pick = board.picking();
        var tiles = new ArrayList<>(scene.tiles());
        var smoke = new BoardFireSmoke(0, megamek.server.SmokeCloud.SMOKE_HEAVY);
        for (var tile : scene.tiles()) {
            if (tile.coords().distance(mover.location().coords()) > 1) { continue; }
            tiles.set(VulkanScene.id(scene, tile.coords()) - 1, new BoardScene.Tile(tile.coords(), tile.ground(),
                  tile.features(), tile.cover(), tile.footing(), tile.barren(), tile.blackIce(), tile.text(),
                  tile.tileset(), tile.tilesetScenery(), smoke, tile.impassable(), tile.minimap()));
        }
        var cloud = new VulkanScene.Picking(scene.withTiles(List.copyOf(tiles)), pick.surfaces(), pick.bridges(),
              pick.buildings(), pick.floor(), pick.settings());
        int id = scene.tiles().size() + 1 + scene.units().indexOf(mover);
        var outlines = view.units().outlines;
        boolean aa = board.antiAliasing();
        float scale = (float) view.sceneTarget().width() / view.target().width();
        int bytes = view.target().width() * view.target().height() * 4;
        try {
            board.combat().installTerrain(view.filters().cache(), view.target(), cloud);
            for (float fraction : new float[] { 1, .7f, .8f }) {
                view.resolution(fraction);
                board.antiAliasing(fraction < 1);
                var outlined = copy();
                view.units().outlines = null;
                var plain = draw();
                view.units().outlines = outlines;
                if (!outlined.slice(bytes, bytes * 2).equals(plain.slice(bytes, bytes * 2))) {
                    throw new AssertionError("Smoke outline changed picks or depth");
                }
                int changed = 0;
                for (int p = 0; p < bytes; p += 4) {
                    if (plain.getInt(bytes + p) == id && outlined.getInt(p) != plain.getInt(p)) { changed++; }
                }
                if (changed < 16) { throw new AssertionError("Missing smoke outline at scale " + fraction); }
                System.out.printf("Verified %d smoke outline pixels at %.0f%% resolution%n", changed, fraction * 100);
            }
        } finally {
            view.units().outlines = outlines;
            view.resolution(scale);
            board.antiAliasing(aa);
            board.combat().installTerrain(view.filters().cache(), view.target(), pick);
        }
    }

    /** Count only pixels belonging to units. Terrain and shadow differences must not pass this check. */
    private void compare(ByteBuffer models, ByteBuffer other, boolean thermal) {
        int size = view.target().width() * view.target().height(), tiles = view.board().scene().tiles().size();
        int covered = 0, different = 0, outline = 0, sameDepth = 0;
        for (int p = 0; p < size; p++) {
            int id = models.getInt(4 * (size + p)), next = other.getInt(4 * (size + p));
            if (id > tiles) { covered++; }
            if (id != next && (id > tiles || next > tiles)) { outline++; }
            if (id <= tiles || id != next) { continue; }
            if (models.getInt(4 * p) != other.getInt(4 * p)) { different++; }
            int depth = 4 * (2 * size + p);
            if (Math.abs(models.getFloat(depth) - other.getFloat(depth)) < .000001f) { sameDepth++; }
        }
        if (different < 64 || (thermal ? sameDepth < .95 * covered : outline < 64)) {
            throw new AssertionError((thermal ? "EID" : "Token") + " comparison, changed " + different
                  + ", silhouette " + outline + ", matching depth " + sameDepth + "/" + covered);
        }
    }

    private record Sample(int x, int y, Vector2 center, Vector2 projected) { }

    /** Compare a CPU ray through a solid 3x3 patch with the GPU's index in the current presentation. */
    private Sample sample(ByteBuffer pixels, int id, Vector3 support) {
        var scene = view.board().scene();
        var unit = scene.units().stream().filter(candidate -> candidate.id() == id).findFirst().orElseThrow();
        int expected = scene.tiles().size() + 1 + scene.units().indexOf(unit);
        int w = view.target().width(), h = view.target().height(), size = w * h;
        var ndc = support.cpy().add(0, 0, BoardGeometry.level()).prj(camera.camera.combined);
        var projected = new Vector2((1 + ndc.x) * w / 2, (1 - ndc.y) * h / 2);
        int count = 0, sample = -1;
        long sumX = 0, sumY = 0;
        float nearest = Float.POSITIVE_INFINITY;
        for (int p = 0; p < size; p++) {
            int offset = 4 * (size + p);
            if (pixels.getInt(offset) != expected) { continue; }
            float depth = pixels.getFloat(4 * (2 * size + p));
            if (!(depth > 0 && depth < 1)) { throw new AssertionError("Invalid Atlas depth " + depth); }
            int x = p % w, y = p / w;
            sumX += x;
            sumY += y;
            count++;
            float distance = projected.dst2(x + .5f, y + .5f);
            if (distance < nearest && x > 0 && y > 0 && x < w - 1 && y < h - 1
                  && interior(pixels, offset, w, expected)) {
                nearest = distance;
                sample = p;
            }
        }
        if (sample < 0 || count < 64 || Math.sqrt(nearest) > .5f * BoardGeometry.width() / camera.camera.zoom) {
            throw new AssertionError("Missing Atlas " + id + " at its projected pose " + projected);
        }
        int x = sample % w, y = sample / w;
        if (!unit.equals(view.board().pickUnit(x, y, w, h))) {
            throw new AssertionError("Atlas " + id + " interior pick missed at " + x + "," + y);
        }
        return new Sample(x, y, new Vector2((float) sumX / count + .5f, (float) sumY / count + .5f), projected);
    }

    static boolean interior(ByteBuffer pixels, int offset, int width, int expected) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (pixels.getInt(offset + 4 * (dx + dy * width)) != expected) { return false; }
            }
        }
        return true;
    }

    private void walk(VulkanUnitFixture fixture, VulkanPlayback timeline, int id, Sample start, Path output)
          throws IOException {
        timeline.accept(fixture.tracked(), 0, false);
        var motion = timeline.playback.motions.get(id);
        if (motion == null) { throw new AssertionError("Missing Atlas walk"); }
        timeline.accept(fixture.tracked().withTimeline(List.of()),
              .5 * motion.remainingSeconds() / UnitMotion.Speed.NORMAL.rate, false);
        apply(timeline);
        var pixels = draw();
        save(pixels, output);
        var moved = sample(pixels, id, motion.surfacePosition(timeline.scene()));
        var travel = moved.projected().cpy().sub(start.projected());
        var actual = moved.center().cpy().sub(start.center());
        if (!motion.isMoving() || travel.isZero() || actual.dst(travel) > .6f * travel.len()) {
            throw new AssertionError("Atlas walk expected " + travel + " pixels, moved " + actual);
        }
        timeline.accept(fixture.concealed(), 0, false);
        apply(timeline);
        var hidden = draw();
        int w = view.target().width(), h = view.target().height();
        var hit = view.board().pickUnit(moved.x(), moved.y(), w, h);
        int index = hidden.getInt(4 * (w * h + moved.y() * w + moved.x())) - timeline.scene().tiles().size() - 1;
        var remaining = timeline.scene().units();
        if (view.units().modelsDrawn() != 2 || (hit != null && hit.id() == id)
              || index >= remaining.size() || (index >= 0 && !remaining.get(index).equals(hit))) {
            throw new AssertionError("Concealed Atlas retained a visible model or pick");
        }
    }
}
