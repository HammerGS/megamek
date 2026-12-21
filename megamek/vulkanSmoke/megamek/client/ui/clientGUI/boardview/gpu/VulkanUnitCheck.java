/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.common.ResolvedAttack;
import megamek.common.enums.GamePhase;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.WeaponType;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Mek;
import megamek.common.units.Targetable;
import megamek.common.units.UnitLocation;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanCommands;
import org.megamek.render.vulkan.VulkanTarget;

/** Compare the visible unit IDs, picks and projected walk on the same playback clock. */
record VulkanUnitCheck(VulkanBoardRenderer board, VulkanTarget target, VulkanCommands commands, VulkanBuffer readback,
      BoardCamera camera) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, VulkanUnitFixture fixture,
          BoardCamera camera, Path path, String name) throws IOException {
        var board = view.board();
        var units = view.units();
        var check = new VulkanUnitCheck(board, view.target(), view.commands(), readback, camera);
        var before = fixture.before();
        var after = fixture.after();
        var from = center(fixture.movement().path().getFirst());
        var to = center(fixture.movement().path().getLast());
        var timeline = fixture.timeline();
        var playback = timeline.playback;
        boolean tactical = camera.tactical(), eid = board.eid();
        board.eid(false);
        camera.setTactical(false, before);
        camera.look(from.cpy().lerp(to, .5f), BoardGeometry.width() / 220);
        try {
            var contacts = before.units().stream().filter(BoardScene.Unit::sensorContact).toList();
            if (!board.units(before.withUnits(contacts), playback)) {
                throw new AssertionError("Contact artwork unavailable");
            }
            render(board, view.target(), view.commands(), readback, 0);
            long sensorBytes = view.gpu().memoryUsage().bufferBytes();
            check.visibility(fixture, view, path.resolve(name + "-units-focus.png"));
            long backup = view.gpu().memoryUsage().bufferBytes() - sensorBytes;
            if (backup <= 0) { throw new AssertionError("Expected shadow backup on first caster"); }
            System.out.printf("Deferred %d shadow bytes until first visible caster%n", backup);
            check.outline(fixture, path.resolve(name + "-unit-outline.png"));
            VulkanModelUnitCheck.verify(view, readback, fixture, camera, path, name);
            try {
                check.replay(fixture, view, path, name);
            } finally {
                view.display(UnitDisplayMode.ALL_MEEPLES);
            }
            // Look under the meeple so its base doesn't occlude the jet nozzles.
            float tilt = camera.tilt();
            camera.tilt(72 - tilt);
            check.jump(fixture, path.resolve(name + "-jump.png"));
            camera.tilt(tilt - camera.tilt());
            // Same scene, camera and clock with the unit draws empty. No caster may survive a later concealment.
            var empty = before.withUnits(List.of());
            board.units(empty, playback);
            var clean = check.copyFrame();
            int id = fixture.id();
            var start = check.frame(timeline, id, from, null);
            var speed = UnitMotion.Speed.NORMAL;
            var motion = fixture.startWalk(timeline);
            var settled = fixture.walked().withTimeline(List.of());
            timeline.accept(settled, .5 * motion.remainingSeconds() / speed.rate, false);
            var position = motion.surfacePosition(after);
            if (Math.min(position.dst(from), position.dst(to)) < from.dst(to) * .2f) {
                throw new AssertionError("Walk skipped the intermediate pose");
            }
            var moving = check.frame(timeline, id, position, path.resolve(name + "-units-walk.png"));
            timeline.accept(settled, 10, false);
            if (motion.isMoving() || !motion.position().epsilonEquals(to, .001f)) {
                throw new AssertionError("Walk did not settle at " + to);
            }
            var end = check.frame(timeline, id, to, path.resolve(name + "-units-iso.png"));
            // Artwork need not be centered on its feet. Its projected offset should follow a straight, level walk.
            start.checkOffset(moving);
            start.checkOffset(end);
            var frames = new VulkanUiCheck(view, readback, check.copyFrame());
            var deployment = fixture.input().verify(frames, timeline, end.sample(), id,
                  path.resolve(name + "-units-actor.png"));
            check.shadows(clean, after.tiles().size());
            check.steady(units, after, playback);
            check.relight(units);
            check.placement(fixture, deployment, units, clean);
            check.replace(view, clean, after, playback);
            check.markers(view, after, playback, fixture);

            board.eid(true);
            var thermal = check.frame(timeline, id, to, path.resolve(name + "-units-thermal.png"));
            end.checkOffset(thermal);
            if (thermal.colors == end.colors) { throw new AssertionError("EID left ordinary unit colors"); }
            board.eid(false);
            camera.setTactical(true, after);
            var top = check.frame(timeline, id, to, path.resolve(name + "-units-top.png"));
            check.conceal(playback, after, top);
            System.out.printf("Unit %d verified, %d moving, %d settled, %d thermal, %d tactical pixels%n",
                  id, moving.count, end.count, thermal.count, top.count);
        } finally {
            board.eid(false);
            camera.setTactical(false, before);
            camera.endLook(before);
            camera.setTactical(tactical, before);
            board.eid(eid);
            board.units(before, new UnitPlayback());
        }
    }

    private ByteBuffer copyFrame() {
        var image = render(board, target, commands, readback, 0);
        return ByteBuffer.allocate(image.remaining()).order(image.order()).put(image.duplicate()).flip();
    }

    /** A report can start and finish an animation without any new server publications. */
    private void replay(VulkanUnitFixture fixture, VulkanBoardSession view, Path path, String name) throws IOException {
        var units = view.units();
        var start = fixture.start();
        var scene = start.scene();
        var actor = scene.units().stream().filter(unit -> unit.id() == fixture.id()).findFirst().orElseThrow();
        int enemy = fixture.tracked().movements().getFirst().entityId();
        var target = scene.units().stream().filter(unit -> unit.id() == enemy).findFirst().orElseThrow();
        var equipment = actor.model().state().structure().equipment();
        var laser = equipment.stream()
              .filter(mount -> !mount.rear() && "LA".equals(mount.location()) && "laser".equals(mount.family()))
              .findFirst().orElseThrow();
        var result = new ResolvedAttack(new UUID(7, 820), ResolvedAttack.Kind.SHOT,
              new UnitLocation(actor.id(), actor.location().coords(), 0, 0, scene.boardId()),
              new UnitLocation(target.id(), target.location().coords(), 0, 0, scene.boardId()),
              Targetable.TYPE_ENTITY, laser.index(), laser.internalName(), Mek.LOC_LEFT_ARM, true);
        var event = new GpuReportLog.CombatEvent(result.id(), 1, GamePhase.FIRING, result.kind(),
              actor.id(), target.id(), "Medium Laser", "LA", true, 5, List.of(), null, 0);
        var reports = new GpuReportLog.Snapshot(1, GamePhase.FIRING_REPORT, List.of(), Map.of(), List.of(event),
              List.of(), List.of(), List.of());
        var idle = new BoardSource.Frame(scene, List.of(), start.context(), start.globalCommands(), start.tooltip(),
              start.centerRequest(), start.boardGeneration(), start.actorName(), start.scenarioAtmosphere(), reports,
              start.status(), start.panels());
        var timeline = new VulkanPlayback();
        timeline.accept(start, 0, false);
        var shot = new BoardScene.Combat(result, actor, target, target.location());
        timeline.accept(idle.withTimeline(List.of(shot)), 0, false);
        attackFrame(timeline, idle, units, null);
        timeline.accept(idle, 10, false);
        var history = timeline.history;
        if (timeline.busy() || !timeline.apply(board, true) || history.takeShown().size() != 1) {
            throw new AssertionError("Live shot did not settle with a single popup");
        }
        var settled = copyFrame();
        if (board.combatDraws() != 0) { throw new AssertionError("Live shot continued drawing after completion"); }
        new VulkanUiCheck(view, readback, settled).firing(idle, timeline, shot);
        for (boolean replay : List.of(false, true)) {
            if (replay) {
                view.display(UnitDisplayMode.MODELS);
                settled = copyFrame();
                if (units.modelsDrawn() != scene.units().size()) { throw new AssertionError("Missing Atlas models"); }
                history.replay(null);
            } else {
                history.replayStep(history.played().getFirst());
            }
            int before = units.poseRevision();
            timeline.accept(idle, .01, false);
            if (!timeline.busy() || timeline.running() || !timeline.apply(board, false)
                  || before == units.poseRevision() || !history.takeShown().isEmpty()) {
                throw new AssertionError("Review missed the initial pose, counted as live or popped up early");
            }
            attackFrame(timeline, idle, units, replay ? path.resolve(name + "-units-laser.png") : null);
            int started = units.poseRevision();
            timeline.accept(idle, 10, false);
            if (timeline.busy() || !timeline.apply(board, false) || started == units.poseRevision()
                  || !history.takeShown().equals(history.played())) {
                throw new AssertionError("Review failed to settle or lost the impact popup");
            }
            var finalFrame = render(board, this.target, commands, readback, 0);
            if (board.combatDraws() != 0 || !settled.equals(finalFrame)) {
                throw new AssertionError("Lingering review effect or pose with " + units.modelsDrawn() + " models");
            }
        }

        var type = (WeaponType) EquipmentType.get("ISSRM6");
        var rack = equipment.stream().filter(mount -> type.getInternalName().equals(mount.internalName()))
              .findFirst().orElseThrow();
        int count = type.getRackSize();
        var profile = new ResolvedAttack.Shot("", Set.of(), false, false, 1, count, false, count);
        var salvo = new ResolvedAttack(new UUID(7, 821), result.kind(), result.attacker(), result.target(),
              result.targetType(), rack.index(), rack.internalName(), Mek.LOC_LEFT_TORSO, true, null, profile,
              List.of(new ResolvedAttack.Impact("CT", false, 2 * count)));
        var launch = new BoardScene.Combat(salvo, actor, target, target.location());
        timeline.accept(idle.withTimeline(List.of(launch)), 0, false);
        attackFrame(timeline, idle, units, path.resolve(name + "-units-missiles.png"));
        impactFrame(timeline, idle, path.resolve(name + "-units-impact.png"));
        timeline.accept(idle, 10, false);
        if (timeline.busy() || !timeline.apply(board, false)
              || !settled.equals(render(board, this.target, commands, readback, 0))
              || board.combatModels() != 0 || board.combatDraws() != 0 || board.combat().drawnVolumes != 0) {
            throw new AssertionError("Missiles, exhaust or impact survived the salvo");
        }
        long imageBytes = view.gpu().memoryUsage().imageBytes();
        groundImpact(timeline, idle, actor, fixture.movement().path().getLast(),
              fixture.tracked().movements().getFirst().path().getLast(), settled,
              path.resolve(name + "-units-ground-impact.png"));
        surfaceImpacts(shot, path, name);
        if (view.gpu().memoryUsage().imageBytes() != imageBytes) {
            throw new AssertionError("Damage atlas survived board replacement");
        }
    }

    private void surfaceImpacts(BoardScene.Combat shot, Path path, String name) throws IOException {
        var weapon = (WeaponType) EquipmentType.get("ISAC20");
        var gun = shot.attacker().model().state().structure().equipment().stream()
              .filter(mount -> weapon.getInternalName().equals(mount.internalName())).findFirst().orElseThrow();
        var profile = new ResolvedAttack.Shot("", Set.of(), false, false, 1, 0, false, null, null, null,
              true, weapon.getRackSize()).withDamagePerHit(weapon.getDamage());
        var source = shot.result();
        var miss = new ResolvedAttack(new UUID(7, 824), source.kind(), source.attacker(), source.target(),
              source.targetType(), gun.index(), gun.internalName(), Mek.LOC_RIGHT_TORSO, false, null, profile);
        var attack = new UnitAttack(new BoardScene.Combat(miss, shot.attacker(), shot.target(), shot.destination()));
        var ground = board.picking();
        attack.landscape = ground::hit;
        attack.landscapeSegment = (ray, length) -> {
            var full = ground.hit(ray);
            var segment = ground.segment(ray, length);
            if (full != null && full.distance() <= length * length && !full.equals(segment)) {
                throw new AssertionError("Short flight picked " + segment + " instead of " + full);
            }
            return segment;
        };
        var effect = attack.effect(shot.entityId(), gun.index());
        // Use the largest exposed north-facing wall, including the rim of an otherwise level map.
        GpuGroundDamage.Impact impact = null;
        float largest = 0;
        for (var tile : ground.scene().tiles()) {
            if (tile.coords().getY() != 0) { continue; }
            for (var face : ground.surfaces().get(tile.coords()).walls()) {
                var n = face.b().cpy().sub(face.a()).crs(face.c().cpy().sub(face.a()));
                if (n.y < 0) { n.scl(-1); }
                float area = n.y;
                if (area <= largest || n.nor().y < .9f) { continue; }
                var at = face.a().cpy().add(face.b()).add(face.c()).scl(1f / 3);
                var origin = at.cpy().mulAdd(n, BoardRelief.metres(20));
                if (origin.y <= 0) { continue; }
                var aim = at.cpy().mulAdd(n, -BoardRelief.metres(.1f));
                var contact = attack.landscapeContact(t -> origin.cpy().lerp(aim, (float) t), 1);
                if (contact == null || contact.surface().face() != face) { continue; }
                largest = area;
                impact = new GpuGroundDamage.Impact(attack, "cliff", origin, contact.point(), effect, profile);
            }
        }
        if (impact == null) { throw new AssertionError("No exposed cliff on the north rim"); }
        surfaceImpact(impact, path.resolve(name + "-units-cliff-impact.png"));
        for (String receiver : List.of("building", "industrial")) {
            boolean present = false;
            impact = null;
            for (var group : ground.structures()) {
                if (!receiver.equals(group.receiver())) { continue; }
                present = true;
                var center = group.bounds().getCenter(new Vector3());
                var origin = center.cpy();
                origin.y = group.bounds().max.y + BoardRelief.metres(8);
                var aim = center.cpy();
                aim.y = group.bounds().min.y;
                var contact = attack.landscapeContact(t -> origin.cpy().lerp(aim, (float) t), 1);
                if (contact == null || !receiver.equals(contact.surface().receiver())) { continue; }
                var selection = ground.pointed(new Ray(origin, new Vector3(0, -1, 0))).surface();
                if ("industrial".equals(receiver) && selection != null && receiver.equals(selection.receiver())) {
                    throw new AssertionError("Industrial machinery blocked hex selection");
                }
                impact = new GpuGroundDamage.Impact(attack, receiver, origin, contact.point(), effect, profile);
                break;
            }
            if (!present) { continue; }
            if (impact == null) { throw new AssertionError("Missed every " + receiver); }
            surfaceImpact(impact, path.resolve(name + "-units-" + receiver + "-impact.png"));
        }
    }

    private void surfaceImpact(GpuGroundDamage.Impact impact, Path output) throws IOException {
        var at = impact.point();
        var contact = impact.attack().landscapeContact(at);
        var before = at.cpy().mulAdd(contact.incoming(), -BoardRelief.metres(.1f));
        if (impact.attack().landscapeContact(t -> impact.origin().cpy().lerp(before, (float) t), 1) != null) {
            throw new AssertionError("Flight stopped before " + impact.key() + " but still registered a hit");
        }
        var eye = camera.camera;
        float zoom = eye.zoom;
        try {
            eye.zoom = BoardGeometry.width() / target.height();
            eye.position.set(impact.origin());
            eye.up.set(Vector3.Z);
            eye.lookAt(at);
            eye.update();
            var clean = copyFrame();
            board.damage().impact(impact);
            var marked = copyFrame();
            int w = target.width(), h = target.height(), bytes = 4 * w * h;
            if (!clean.slice(bytes, 2 * bytes).equals(marked.slice(bytes, 2 * bytes))) {
                throw new AssertionError(impact.key() + " mark changed picking IDs or depth");
            }
            int owner = VulkanScene.id(board.scene(), contact.surface().coords()), changed = 0;
            float extent = 2 * impact.radius() / eye.zoom + 1;
            for (int i = 0; i < bytes; i += 4) {
                if (clean.get(i) == marked.get(i) && clean.get(i + 1) == marked.get(i + 1)
                      && clean.get(i + 2) == marked.get(i + 2)) { continue; }
                if (Math.hypot(i / 4 % w - w / 2, i / 4 / w - h / 2) > extent) {
                    throw new AssertionError(impact.key() + " mark spread outside the impact");
                }
                if (clean.getInt(bytes + i) == owner) { changed++; }
            }
            if (changed == 0) { throw new AssertionError("No visible mark on " + impact.key() + " at " + at); }
            save(marked, output);
            board.damage().impact(impact);
            if (!marked.equals(render(board, target, commands, readback, 0))) {
                throw new AssertionError("Repeated contact repainted " + impact.key());
            }
            board.resetDamage();
            if (!clean.equals(render(board, target, commands, readback, 0))) {
                throw new AssertionError(impact.key() + " mark survived reset");
            }
            System.out.printf("Verified %d %s pixels and stable repeat contact%n", changed, impact.key());
        } finally {
            eye.zoom = zoom;
            camera.update();
        }
    }

    private BoardScene.Combat skipImpact(VulkanPlayback timeline, BoardSource.Frame idle, BoardScene.Unit actor,
          BoardScene.Waypoint point, int id) {
        var scene = idle.scene();
        var from = actor.location().coords();
        var origin = new UnitLocation(actor.id(), from, 0, scene.tile(from).elevation(), scene.boardId());
        var landing = new UnitLocation(Entity.NONE, point.coords(), 0, scene.tile(point.coords()).elevation(),
              scene.boardId());
        var weapon = (WeaponType) EquipmentType.get("ISLongTom");
        var profile = new ResolvedAttack.Shot("", Set.of(), true, false, 1, 0, true, null, origin, landing,
              true, weapon.getRackSize()).withDamagePerHit(weapon.getRackSize());
        // An unmodelled mount keeps the artillery round independent of the Atlas's weapon bindings.
        var result = new ResolvedAttack(new UUID(7, id), ResolvedAttack.Kind.SHOT, origin, landing,
              Targetable.TYPE_HEX_ARTILLERY, 999, weapon.getInternalName(), Entity.NONE, true, null, profile);
        var shot = new BoardScene.Combat(result, actor, null, point);
        timeline.history.skip();
        timeline.accept(idle.withTimeline(List.of(shot)), 0, false);
        if (timeline.busy() || !timeline.playback.attacks().isEmpty() || !timeline.apply(board, false)) {
            throw new AssertionError("Skipped artillery round left a live volley");
        }
        return shot;
    }

    /** Check the material separately from the blades removed by a crater. */
    private void groundImpact(VulkanPlayback timeline, BoardSource.Frame idle, BoardScene.Unit actor,
          BoardScene.Waypoint point, BoardScene.Waypoint second, ByteBuffer covered, Path output) throws IOException {
        var scene = idle.scene();
        board.setGrass(false, 1);
        var clean = copyFrame();
        board.setGrass(true, 1);
        var shot = skipImpact(timeline, idle, actor, point, 822);
        // A failed swapchain acquisition advances playback again before a draw can consume the contact.
        timeline.accept(idle, .05, false);
        if (!timeline.apply(board, false)) { throw new AssertionError("Cannot resume skipped frame"); }
        var withBlades = settledGround(timeline, idle);
        int bytes = target.width() * target.height() * 4;
        board.setGrass(false, 1);
        var marked = copyFrame();
        if (!clean.slice(bytes, 2 * bytes).equals(marked.slice(bytes, 2 * bytes))) {
            throw new AssertionError("Ground material changed picking IDs or depth");
        }
        board.setGrass(true, 1);
        int cleared = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (covered.getInt(bytes + i) == withBlades.getInt(bytes + i)
                  && covered.getInt(2 * bytes + i) == withBlades.getInt(2 * bytes + i)) { continue; }
            if (covered.getInt(2 * bytes + i) == clean.getInt(2 * bytes + i)
                  && withBlades.getInt(2 * bytes + i) == marked.getInt(2 * bytes + i)) {
                throw new AssertionError("Depth changed outside vegetation");
            }
            cleared++;
        }
        int tile = VulkanScene.id(scene, point.coords()), changed = 0;
        for (int i = 0; i < bytes; i += 4) {
            if (clean.getInt(bytes + i) == tile && clean.getInt(i) != marked.getInt(i)) { changed++; }
        }
        if (changed == 0) { throw new AssertionError("No crater on " + point.coords()); }
        save(withBlades, output);

        timeline.playback.review(shot);
        var review = timeline.playback.attack();
        double impact = review.contactSeconds + review.recoverySeconds / 8;
        timeline.accept(idle, impact / timeline.history.speed().rate, false);
        if (!timeline.playback.reviewing() || !timeline.apply(board, false)) {
            throw new AssertionError("Missing artillery review at contact");
        }
        var replayed = settledGround(timeline, idle);
        int mismatch = withBlades.mismatch(replayed);
        if (mismatch >= 0) {
            throw new AssertionError("Artillery review changed "
                  + VulkanBoardPreview.difference(target, withBlades, replayed, mismatch));
        }

        // The second shot touches different image layers. Growing the atlas must keep the first mark.
        skipImpact(timeline, idle, actor, second, 823);
        var both = settledGround(timeline, idle);
        int another = VulkanScene.id(scene, second.coords()), retained = 0, added = 0;
        for (int i = 0; i < bytes; i += 4) {
            int id = covered.getInt(bytes + i);
            if (id == another && both.getInt(i) != withBlades.getInt(i)) { added++; }
            if (id == tile && both.getInt(i) == withBlades.getInt(i) && both.getInt(i) != covered.getInt(i)) { retained++; }
        }
        if (added == 0 || retained == 0) {
            throw new AssertionError("Second crater added " + added + " pixels, retained " + retained);
        }
        var replacement = new BoardSource.Frame(scene, List.of(), idle.context(), idle.globalCommands(), idle.tooltip(),
              idle.centerRequest(), idle.boardGeneration() + 1, idle.actorName(), idle.scenarioAtmosphere(),
              idle.reports(), idle.status(), idle.panels());
        timeline.accept(replacement, 0, false);
        if (!timeline.replaced() || !timeline.apply(board, true)
              || !covered.equals(render(board, target, commands, readback, 0))) {
            throw new AssertionError("Ground damage survived board replacement");
        }
        System.out.printf("Verified %d crater pixels and %d changed grass depths, stable after review and cleared on replacement%n",
              changed, cleared);
    }

    private ByteBuffer settledGround(VulkanPlayback timeline, BoardSource.Frame idle) {
        // Draw the contact before advancing. The crater can span several frames of the ground paint budget.
        for (int frame = 0; frame < 24; frame++) {
            render(board, target, commands, readback, 0);
            timeline.accept(idle, frame == 0 ? 10 : 0, false);
            if (timeline.busy() || !timeline.apply(board, false)) {
                throw new AssertionError("Artillery did not settle");
            }
            if (frame > 0 && !board.damage().painting()) { break; }
        }
        if (board.damage().painting()) { throw new AssertionError("Unfinished ground damage"); }
        var image = copyFrame();
        int effects = board.combatDraws();
        var redraw = render(board, target, commands, readback, 0);
        if (effects != 0 || board.combatDraws() != 0) {
            throw new AssertionError("Settled ground damage still drew combat effects (" + effects
                  + " draws, then " + board.combatDraws() + ")");
        }
        int mismatch = image.mismatch(redraw);
        if (mismatch >= 0) {
            var ground = board.damage().ground;
            throw new AssertionError("Ground damage redraw changed "
                  + VulkanBoardPreview.difference(target, image, redraw, mismatch)
                  + " with " + ground.marks() + " marks across " + ground.tileCount() + " layers");
        }
        return image;
    }

    /** Use the fixture's path as a jump and compare the same midair pose with and without exhaust. */
    private void jump(VulkanUnitFixture fixture, Path output) throws IOException {
        var timeline = fixture.timeline();
        var move = fixture.movement();
        var jump = new BoardScene.Movement(move.entityId(), move.boardId(), move.path(), EntityMovementType.MOVE_JUMP, 3);
        var settled = fixture.walked().withTimeline(List.of());
        timeline.accept(settled.withTimeline(List.of(jump)), 0, false);
        if (!timeline.apply(board, true)) { throw new AssertionError("Missing jump artwork"); }
        render(board, target, commands, readback, 0);
        var motion = timeline.playback.motions.get(move.entityId());
        timeline.accept(settled, .5 * motion.remainingSeconds() / timeline.history.speed().rate, false);
        if (!timeline.apply(board, false) || motion.sample().jets() == null) { throw new AssertionError("No jump"); }
        var pose = withoutCombat();
        var flying = render(board, target, commands, readback, 0);
        int bytes = target.width() * target.height() * 4;
        int flame = 0;
        for (int i = 0; i < bytes; i += 4) {
            int blue = (flying.get(i + 2) & 255) - (pose.get(i + 2) & 255);
            int red = (flying.get(i) & 255) - (pose.get(i) & 255);
            if (blue > 60 && blue > red + 40) { flame++; }
        }
        if (board.combatDraws() < 2 || flame == 0
              || !pose.slice(bytes, 2 * bytes).equals(flying.slice(bytes, 2 * bytes))) {
            throw new AssertionError("Missing jump flame or smoke, or exhaust changed picks or depth");
        }
        save(flying, output);
        timeline.accept(settled, 10, false);
        timeline.apply(board, false);
        render(board, target, commands, readback, 0);
        if (board.combatDraws() != 0) { throw new AssertionError("Exhaust lingered after landing"); }
        System.out.printf("Verified %d jet flame pixels, unchanged picks and depth, and clearing on landing%n", flame);
    }

    private ByteBuffer withoutCombat() {
        var effects = board.combat(null);
        try {
            var pose = copyFrame();
            if (board.combatDraws() != 0) { throw new AssertionError("Combat pass still active"); }
            return pose;
        } finally {
            board.combat(effects);
        }
    }

    /** Sample the shot on the playback clock, then redraw the identical pose with only combat effects enabled. */
    private void attackFrame(VulkanPlayback timeline, BoardSource.Frame idle, VulkanUnits units, Path output)
          throws IOException {
        var attack = timeline.playback.attack();
        if (attack == null || attack.event.attacker() == null || attack.event.target() == null) {
            throw new AssertionError("Missing captured shot or participants");
        }
        var result = attack.event.result();
        boolean missiles = result.shot() != null && result.shot().missiles() > 0;
        String effect = missiles ? "missile" : "laser";
        if (!effect.equals(attack.effect(attack.event.entityId(), result.equipmentIndex()))) {
            throw new AssertionError("Expected " + effect + " effect");
        }
        if (!timeline.apply(board, false)) { throw new AssertionError("Missing attack artwork"); }
        var ready = copyFrame();
        double firing = UnitAttack.ANTICIPATION_SECONDS
              + (missiles ? attack.flightSeconds * .5 : UnitAttack.RECOIL_KICK_SECONDS);
        timeline.accept(idle, (firing - attack.seconds) / timeline.history.speed().rate, false);
        if (!timeline.apply(board, false) || attack.flight() <= 0 || attack.flight() >= 1) {
            throw new AssertionError("Expected a shot in flight");
        }
        var pose = withoutCombat();
        var image = render(board, target, commands, readback, 0);
        if (output != null) {
            var source = attack.event.attacker();
            var posed = units.combatInstances().get(source.id() + ":" + source.part());
            if (!(posed instanceof GpuUnitInstance model) || model.visual().equipment().stream()
                  .filter(attack::fires).flatMap(binding -> binding.emitters().stream())
                  .noneMatch(e -> effect.equals(e.effect()) && model.joint(e.node()) != null)) {
                throw new AssertionError("Missing model emitter for " + effect);
            }
            save(image, output);
        }
        if (missiles && (board.combatModels() == 0 || board.combatDraws() < 2)) {
            throw new AssertionError("Expected missile bodies and a separate exhaust pass");
        }
        if (!missiles && board.combat().lights().stream().noneMatch(source -> source.end() != null)) {
            throw new AssertionError("Missing light along the beam");
        }
        int bytes = target.width() * target.height() * 4;
        if (!pose.slice(bytes, 2 * bytes).equals(image.slice(bytes, 2 * bytes))) {
            throw new AssertionError("Shot changed picking IDs or depth");
        }
        var scene = timeline.scene();
        int first = scene.tiles().size() + 1;
        int actor = first + scene.units().indexOf(attack.event.attacker());
        int victim = first + scene.units().indexOf(attack.event.target());
        int moved = 0, changed = 0, visible = 0;
        for (int i = 0; i < bytes; i += 4) {
            int id = pose.getInt(bytes + i);
            if (id == actor && ready.getInt(bytes + i) == actor
                  && pose.getInt(2 * bytes + i) != ready.getInt(2 * bytes + i)) { moved++; }
            if (id == victim) { visible++; }
            if (pose.getInt(i) != image.getInt(i)) { changed++; }
        }
        if (actor < first || victim < first || (!missiles && moved == 0) || visible == 0
              || board.combatDraws() == 0 || changed == 0) {
            throw new AssertionError(effect + " pose check found " + moved + " moving pixels, " + visible
                  + " target pixels, " + changed + " effect pixels in " + board.combatDraws() + " draws");
        }
        System.out.printf("Verified %d %s pixels, %d projectile models and %d draws with unchanged IDs and depth%n",
              changed, effect, board.combatModels(), board.combatDraws());
    }

    private ByteBuffer withoutVolumes() {
        board.combat().showVolumes = false;
        try {
            return copyFrame();
        } finally {
            board.combat().showVolumes = true;
        }
    }

    /** Compare only the fireballs. The launched salvo keeps its captured endpoints even behind the struck model. */
    private void impactFrame(VulkanPlayback timeline, BoardSource.Frame idle, Path output) throws IOException {
        var attack = timeline.playback.attack();
        double impact = attack.contactSeconds + attack.recoverySeconds / 8;
        timeline.accept(idle, (impact - attack.seconds) / timeline.history.speed().rate, false);
        if (!timeline.apply(board, false) || attack.contactFlash() <= 0) { throw new AssertionError("Missing impact"); }
        var under = withoutVolumes();
        var image = copyFrame();
        int bytes = target.width() * target.height() * 4;
        int volumes = board.combat().drawnVolumes;
        if (board.combat().lights().stream().noneMatch(source -> source.end() == null)) {
            throw new AssertionError("Impact did not illuminate its surroundings");
        }
        if (volumes == 0 || !under.slice(bytes, 2 * bytes).equals(image.slice(bytes, 2 * bytes))) {
            throw new AssertionError("Missing impact volumes or changed picking IDs or depth");
        }
        save(image, output);
        var stable = camera.camera.combined.cpy();
        board.combat().impactShake = true;
        try {
            var shaken = render(board, target, commands, readback, 0);
            if (image.slice(bytes, 2 * bytes).equals(shaken.slice(bytes, 2 * bytes))) {
                throw new AssertionError("Impact did not shift world geometry");
            }
            if (!java.util.Arrays.equals(stable.val, camera.camera.combined.val)) {
                throw new AssertionError("Impact shifted the input camera");
            }
        } finally {
            board.combat().impactShake = false;
        }
        timeline.history.togglePaused();
        try {
            timeline.accept(idle, 10, false);
            if (!timeline.apply(board, false) || !image.equals(render(board, target, commands, readback, 0))) {
                throw new AssertionError("Paused impact changed");
            }
            // Remove only the occluder for this comparison. In reversed depth its hull is nearer than what it hid.
            var scene = timeline.scene();
            var victim = attack.event.target();
            int id = scene.tiles().size() + 1 + scene.units().indexOf(victim);
            var open = scene.withUnits(scene.units().stream().filter(unit -> unit.id() != victim.id()).toList());
            if (!board.units(open, timeline.playback)) { throw new AssertionError("Cannot isolate the target"); }
            var clear = withoutVolumes();
            var exposed = render(board, target, commands, readback, 0);
            int visible = 0, hidden = 0;
            for (int i = 0; i < bytes; i += 4) {
                if (image.getInt(i) != under.getInt(i)) { visible++; }
                else if (image.getInt(bytes + i) == id && exposed.getInt(i) != clear.getInt(i)
                      && image.getFloat(2 * bytes + i) > exposed.getFloat(2 * bytes + i)) { hidden++; }
            }
            if (visible == 0 || hidden == 0) {
                throw new AssertionError("Impact pixels visible " + visible + ", hidden by target " + hidden);
            }
            System.out.printf("Verified %d paused volumes, %d visible pixels, %d hidden%n", volumes, visible, hidden);
        } finally {
            timeline.history.togglePaused();
            if (!timeline.apply(board, true)) { throw new AssertionError("Cannot restore struck model"); }
        }
    }

    private void visibility(VulkanUnitFixture fixture, VulkanBoardSession view, Path focus) throws IOException {
        var units = view.units();
        var timeline = new VulkanPlayback();
        var playback = timeline.playback;
        var initial = fixture.initial();
        var hidden = fixture.concealed().scene();
        var contact = fixture.before().units().stream().filter(BoardScene.Unit::sensorContact).findFirst().orElseThrow();
        var enemy = initial.units().stream().filter(u -> u.id() == contact.id()).findFirst().orElseThrow();
        var from = center(enemy.location());
        var empty = new VulkanScene.Picking(initial.withUnits(List.of()), Map.of(), Map.of(), List.of(), 0,
              TerrainSettings.capture());
        try (var vacant = new VulkanUnits(empty, UnitDisplayMode.DEFAULT, view.assets().models, new VulkanArtwork(), false)) {
            if (vacant.present(initial, playback)) { throw new AssertionError("Empty board accepted unknown artwork"); }
        }
        timeline.accept(fixture.start(), 0, false);
        var shown = frame(timeline, enemy.id(), from, null);
        var state = new GpuHudState(timeline.history);
        state.update(fixture.start(), false);
        state.inspected = enemy.id();
        new VulkanUiCheck(view, readback, copyFrame()).glow(fixture.start(), state, false, focus);
        tactical(view, fixture.start(), state, focus.resolveSibling("tactical-bases.png"));
        timeline.accept(fixture.tracked(), 0, false);
        var speed = UnitMotion.Speed.NORMAL;
        var motion = playback.motions.get(enemy.id());
        if (motion == null || !motion.isMoving()) { throw new AssertionError("Opponent never started moving"); }
        timeline.accept(fixture.tracked().withTimeline(List.of()), .5 * motion.remainingSeconds() / speed.rate, false);
        var moving = fixture.tracked().scene();
        var position = motion.surfacePosition(moving);
        if (!motion.isMoving() || position.epsilonEquals(from, .001f)) {
            throw new AssertionError("Expected an intermediate pose at concealment");
        }
        var visible = frame(timeline, enemy.id(), position, null);
        int w = target.width(), h = target.height();
        int x = visible.sample % w, y = visible.sample / w;
        if (board.selection(x, y, w, h).entityId() != enemy.id()) { throw new AssertionError("Missing hover"); }
        timeline.accept(fixture.concealed(), 0, false);
        if (playback.motions.containsKey(enemy.id()) || !timeline.apply(board, false)
              || board.pickUnit(x, y, w, h) != null || board.selection(x, y, w, h).entityId() == enemy.id()) {
            throw new AssertionError("Opponent remained pickable after concealment");
        }
        var concealed = copyFrame();
        state.update(fixture.concealed(), timeline.running());
        new VulkanUiCheck(view, readback, concealed).noFocus(fixture.concealed(), state, enemy.id());
        if (board.pickUnit(x, y, w, h) != null || board.selection(x, y, w, h).entityId() == enemy.id()
              || board.pickUnit(shown.sample % w, shown.sample / w, w, h) != null) {
            throw new AssertionError("Concealed opponent retained a pick");
        }
        timeline.accept(fixture.blip(), 0, false);
        frame(timeline, contact.id(), from, null);
        state.update(fixture.blip(), timeline.running());
        new VulkanUiCheck(view, readback, copyFrame()).noFocus(fixture.blip(), state, enemy.id());
        timeline.accept(fixture.detected(), 0, false);
        if (playback.motions.containsKey(contact.id())) { throw new AssertionError("Animated an anonymous path"); }
        frame(timeline, contact.id(), center(contact.location()), null);
        steady(units, fixture.before(), playback);
        board.units(hidden, playback);
        if (concealed.mismatch(render(board, target, commands, readback, 0)) >= 0) {
            throw new AssertionError("A sensor contact left color, depth or ID changes after concealment");
        }
        // Replay the original publication after the simulated return to the identified state.
        var first = fixture.start();
        timeline.accept(fixture.walked(), 0, false);
        if (!timeline.running()) { throw new AssertionError("No pending action before board replacement"); }
        var reset = new BoardSource.Frame(initial, first.timeline(), first.context(), first.globalCommands(),
              first.tooltip(), first.centerRequest(), first.boardGeneration() + 1, first.actorName(), first.scenarioAtmosphere());
        timeline.accept(reset, 0, false);
        if (!timeline.replaced() || timeline.running() || !playback.motions.isEmpty()) {
            throw new AssertionError("Replaced board retained the earlier unit motion");
        }
        var restored = frame(timeline, enemy.id(), from, null);
        if (!shown.equals(restored)) { throw new AssertionError("Opponent did not regain its identified appearance"); }
        System.out.println("Verified identified, hidden, anonymous and restored unit visibility");
    }

    /** On the very first tactical frame bases replace world rings. The HUD then adds only the badges. */
    private void tactical(VulkanBoardSession view, BoardSource.Frame frame, GpuHudState state, Path output)
          throws IOException {
        var units = view.units();
        var presented = state.presented(frame);
        boolean perspective = camera.perspective();
        camera.setTactical(true, frame.scene());
        try {
            units.marks(view.ui(), presented, state, Entity.NONE, null, BoardSource.UiPreferences.Overlays.DEFAULTS);
            var bases = copyFrame();
            units.marks(view.ui(), presented, state, Entity.NONE, null, BoardSource.UiPreferences.Overlays.DEFAULTS);
            if (!bases.equals(copyFrame())) { throw new AssertionError("Unstable first tactical frame"); }
            var check = new VulkanUiCheck(view, readback, bases);
            var badges = check.draw();
            if (badges.equals(bases)) { throw new AssertionError("Missing tactical badges"); }
            save(badges, output);
            check.tacticalOverlays(presented, state, badges);
            units.clearMarks();
            var plain = copyFrame();
            int bytes = target.width() * target.height() * 4;
            if (plain.equals(bases) || !plain.slice(bytes, bytes * 2).equals(bases.slice(bytes, bytes * 2))) {
                throw new AssertionError("Missing tactical bases or changed picks or depth");
            }
            for (boolean projected : List.of(false, true)) {
                camera.setPerspective(projected);
                tacticalPicks(frame.scene(), copyFrame());
            }
            System.out.println("Verified first tactical frame, bases and badges with unchanged picks and depth");
        } finally {
            units.clearMarks();
            camera.setPerspective(perspective);
            camera.setTactical(false, frame.scene());
        }
    }

    /** The Tactical View picks the flat artwork, then the unit's occupied hex under the rest of the base. */
    private void tacticalPicks(BoardScene scene, ByteBuffer frame) {
        int w = target.width(), h = target.height(), ink = 0, base = 0;
        int id = scene.tiles().size();
        var picking = new UnitPicking();
        for (var unit : scene.units()) {
            id++;
            var icon = GpuUnitModel.meeple(unit.image());
            var capNode = icon.restPose().joint(MeepleVisual.ROOT);
            capNode.parts.removeIf(part -> !MeepleVisual.ARTWORK.equals(part.material()));
            var center = center(unit.location());
            var tile = scene.tile(unit.location().coords());
            UnitPlacement.ground(scene, tile, tile, center, false, board.picking().bridges()::get);
            MeepleAnimator.place(icon, icon.restPose(), unit, UnitMotion.Sample.STILL, camera.camera.up,
                  center, 60 * unit.location().facing(), null, true);
            var oval = GpuUnitBases.oval(scene, unit);
            for (int angle = 0; angle < 360; angle += 15) {
                var rim = oval.rim(angle);
                for (float radius : new float[]{.25f, .5f, .75f, .95f}) {
                    var p = center.cpy().add(rim.x * radius, rim.y * radius, 0).prj(camera.camera.combined);
                    int x = (int) ((1 + p.x) * .5f * w), y = (int) ((1 - p.y) * .5f * h);
                    if (x < 0 || y < 0 || x >= w || y >= h) { continue; }
                    var ray = VulkanCamera.ray(camera, x, y, w, h);
                    boolean cap = Float.isFinite(picking.distance(icon.restPose(), ray));
                    boolean drawn = frame.getInt(4 * (w * h + x + y * w)) == id;
                    boolean picked = unit.equals(board.pickUnit(x, y, w, h));
                    var resolved = board.selection(x, y, w, h);
                    if (cap != picked || drawn != cap || resolved.entityId() != unit.id()) {
                        throw new AssertionError("Tactical " + unit.id() + " at " + x + "," + y + " cap " + cap
                              + " drawn " + drawn + " picked " + picked + " resolved " + resolved);
                    }
                    if (cap) { ink++; }
                    else { base++; }
                }
            }
        }
        if (ink < 8 || base < 8) { throw new AssertionError("Missing tactical icon or free base samples"); }
        System.out.printf("Verified %d tactical icon picks and %d base picks, perspective %s%n",
              ink, base, camera.perspective());
    }

    /** Force a ridge on any board by lowering the mover until the camera ray crosses the next hex's ground. */
    private void outline(VulkanUnitFixture fixture, Path output) throws IOException {
        var scene = fixture.initial();
        var actor = scene.units().stream().filter(u -> u.id() == fixture.id()).findFirst().orElseThrow();
        var point = actor.location();
        var playback = new UnitPlayback();
        var lower = new BoardScene.Waypoint(point.coords(),
              point.elevation() - BoardGeometry.width() / BoardGeometry.level(), point.facing());
        board.units(scene.withUnits(List.of()), playback);
        var clean = copyFrame();
        int pixels = target.width() * target.height(), hidden = 0;
        for (var pose : List.of(point, lower)) {
            // Vary just the player's outline color. No visible surface, object ID or depth may change.
            var red = outlineFrame(scene, actor, pose, playback, 0xff0000);
            var blue = outlineFrame(scene, actor, pose, playback, 0x0000ff);
            int changed = 0;
            for (int p = 0; p < pixels; p++) {
                int id = 4 * (pixels + p), depth = 4 * (2 * pixels + p);
                if (red.getInt(id) != blue.getInt(id) || red.getInt(depth) != blue.getInt(depth)) {
                    throw new AssertionError("Outline changed picking or depth");
                }
                if (red.getInt(4 * p) == blue.getInt(4 * p)) { continue; }
                if (red.getInt(id) > scene.tiles().size() || (red.get(4 * p) & 255) <= (blue.get(4 * p) & 255)
                      || (red.get(4 * p + 2) & 255) >= (blue.get(4 * p + 2) & 255)) {
                    throw new AssertionError("Wrong player tint or exposed surface repainted");
                }
                changed++;
            }
            if (pose == point && changed != 0) { throw new AssertionError("Unobscured unit glows"); }
            if (pose == lower) {
                if (changed < 64) { throw new AssertionError("Missing obscured unit outline: " + changed); }
                hidden = changed;
                save(blue, output);
            }
        }
        board.units(scene.withUnits(List.of()), playback);
        if (clean.mismatch(copyFrame()) >= 0) { throw new AssertionError("Outline survived concealment"); }
        board.units(scene, playback);
        System.out.printf("Verified %d obscured player-colored pixels, identical IDs, depth and exposed unit%n", hidden);
    }

    private ByteBuffer outlineFrame(BoardScene scene, BoardScene.Unit actor, BoardScene.Waypoint pose,
          UnitPlayback playback, int rgb) {
        var tinted = new BoardScene.Unit(actor.id(), actor.part(), actor.name(), pose, actor.image(), false,
              actor.annotations(), actor.height(), actor.airborne(), actor.model(), rgb);
        if (!board.units(scene.withUnits(List.of(tinted)), playback)) { throw new AssertionError("Missing actor"); }
        return copyFrame();
    }

    private static Vector3 center(BoardScene.Waypoint point) {
        return BoardGeometry.center(point.coords(), point.elevation());
    }

    private record Footprint(float dx, float dy, int count, int sample, int colors) {
        void checkOffset(Footprint next) {
            if (Math.hypot(next.dx - dx, next.dy - dy) > 12) {
                throw new AssertionError("Unit pixels drifted from the projected pose: " + this + " to " + next);
            }
        }
    }

    private Footprint frame(VulkanPlayback timeline, int id, Vector3 expected, Path output) throws IOException {
        var shown = timeline.scene();
        if (!timeline.apply(board, true)) { throw new AssertionError("Unexpected artwork revision"); }
        var pixels = render(board, target, commands, readback, 0);
        if (output != null) { save(pixels, output); }
        Footprint result = null;
        if (shown.units().size() != 3) { throw new AssertionError("Expected three visible tokens"); }
        for (int i = 0; i < shown.units().size(); i++) {
            var unit = shown.units().get(i);
            var point = unit.id() == id ? expected : center(unit.location());
            var footprint = footprint(pixels, shown.tiles().size() + 1 + i, unit, point);
            if (unit.id() == id) { result = footprint; }
        }
        if (result == null) { throw new AssertionError("Missing mover " + id); }
        return result;
    }

    private Footprint footprint(ByteBuffer pixels, int expected, BoardScene.Unit unit, Vector3 point) {
        int w = target.width(), h = target.height(), size = w * h;
        var ndc = unit.sensorContact() ? GpuMarkers.center(point,
              BoardGeometry.height() * GpuMarkers.SENSOR_SIZE_IN_HEXES, .5f * BoardGeometry.hexScale()) : point.cpy();
        ndc.prj(camera.camera.combined);
        float x = (1 + ndc.x) * .5f * w, y = (1 - ndc.y) * .5f * h;
        float nearest = Float.POSITIVE_INFINITY;
        int count = 0, sample = -1, colors = 0;
        int minX = w, minY = h, maxX = 0, maxY = 0;
        for (int p = 0; p < size; p++) {
            int offset = 4 * (size + p);
            if (pixels.getInt(offset) != expected) { continue; }
            float z = pixels.getFloat(4 * (2 * size + p));
            if (!(z > 0 && z < 1)) { throw new AssertionError("Invalid unit depth " + z); }
            if (unit.sensorContact()) {
                int rgb = (pixels.get(4 * p) & 255) << 16 | (pixels.get(4 * p + 1) & 255) << 8
                      | (pixels.get(4 * p + 2) & 255);
                if (rgb != GpuMarkers.SENSOR_RGB) {
                    throw new AssertionError("Unexpected contact tint #" + Integer.toHexString(rgb));
                }
            }
            count++;
            colors = 31 * colors + pixels.getInt(4 * p);
            int px = p % w, py = p / w;
            minX = Math.min(minX, px);
            minY = Math.min(minY, py);
            maxX = Math.max(maxX, px);
            maxY = Math.max(maxY, py);
            float dx = px + .5f - x, dy = py + .5f - y;
            float distance = dx * dx + dy * dy;
            // Pick an interior pixel on the drawn shape, keeping clear of alpha-tested silhouette edges.
            if (distance < nearest && px > 0 && px < w - 1 && py > 0 && py < h - 1
                  && pixels.getInt(offset - 4) == expected && pixels.getInt(offset + 4) == expected
                  && pixels.getInt(offset - 4 * w) == expected && pixels.getInt(offset + 4 * w) == expected) {
                sample = p;
                nearest = distance;
            }
        }
        if (sample < 0 || count < 64) { throw new AssertionError("Missing visible unit " + unit.id()); }
        var hit = board.pickUnit(sample % w, sample / w, w, h);
        if (!unit.equals(hit)) {
            throw new AssertionError("Wrong unit pick for " + unit.id() + " at " + sample % w + "," + sample / w
                  + " projected " + x + "," + y + " got " + (hit == null ? "null" : hit.id()));
        }
        // A nearby contact can cover the middle of the token. Its platform font changes the visible pixels'
        // centroid even when the silhouette follows the projected path exactly.
        float dx = (minX + maxX + 1) * .5f - x, dy = (minY + maxY + 1) * .5f - y;
        if (Math.hypot(dx, dy) > .45f * BoardGeometry.width() / camera.camera.zoom) {
            throw new AssertionError("Unit " + unit.id() + " drawn away from its pose by " + dx + ", " + dy);
        }
        return new Footprint(dx, dy, count, sample, colors);
    }

    /** Keep the pose fixed while a deployment status change swaps the material and pickability. */
    private void placement(VulkanUnitFixture fixture, VulkanClickCheck.Deployment status, VulkanUnits units,
          ByteBuffer empty) {
        var scene = fixture.after();
        var mover = scene.units().stream().filter(unit -> unit.id() == fixture.id()).findFirst().orElseThrow();
        var friend = scene.units().stream().filter(unit -> unit != mover && !unit.sensorContact())
              .findFirst().orElseThrow();
        var playback = new UnitPlayback();
        int w = target.width(), h = target.height();
        try {
            board.units(scene.withUnits(List.of()), playback);
            board.status(status.preview());
            render(board, target, commands, readback, 0);
            int shadows = units.shadowPasses();
            board.units(scene.withUnits(List.of(mover)), playback);
            board.status(status.preview());
            int cyan = preview(empty, false);
            if (shadows != units.shadowPasses()) { throw new AssertionError("Preview cast a shadow"); }

            board.status(status.placed());
            var solid = copyFrame();
            int sample = footprint(solid, scene.tiles().size() + 1, mover, center(mover.location())).sample();
            int x = sample % w, y = sample / w;
            if (board.selection(x, y, w, h).entityId() != mover.id()) { throw new AssertionError("No placed pick"); }
            board.status(status.preview());
            preview(empty, false);
            if (board.pickUnit(x, y, w, h) != null || board.selection(x, y, w, h).entityId() == mover.id()) {
                throw new AssertionError("Preview still intercepted the pointer");
            }
            board.status(status.placed());
            if (solid.mismatch(render(board, target, commands, readback, 0)) >= 0
                  || board.selection(x, y, w, h).entityId() != mover.id()) {
                throw new AssertionError("Re-deployment failed to restore the same unit, shadow and pick");
            }

            // Black ice warns in red. The unit underneath must stay put when the preview enters its hex.
            var tiles = new ArrayList<>(scene.tiles());
            var tile = scene.tile(friend.location().coords());
            tiles.set(tiles.indexOf(tile), new BoardScene.Tile(tile.coords(), tile.ground(), tile.features(),
                  tile.cover(), tile.footing(), tile.barren(), true, tile.text(), tile.tileset(), tile.tilesetScenery(),
                  tile.fireSmoke(), tile.impassable(), tile.minimap()));
            var icy = scene.withTiles(tiles);
            board.units(icy.withUnits(List.of(friend)), playback);
            board.status(status.preview());
            var occupied = copyFrame();
            var pair = icy.withUnits(List.of(friend, mover.at(friend.location())));
            board.units(pair, playback);
            board.status(status.preview());
            int red = preview(occupied, true);
            // Same roster, different deployment state. A solid mover shares the hex and both poses are pickable.
            board.status(status.placed());
            var solidPair = render(board, target, commands, readback, 0);
            var shifts = UnitPlacement.stackOffsets(pair, ignored -> false);
            for (int i = 0; i < pair.units().size(); i++) {
                var unit = pair.units().get(i);
                var shift = shifts.get(unit.id());
                var expected = center(unit.location()).add(shift.x(), shift.y(), 0);
                footprint(solidPair, pair.tiles().size() + 1 + i, unit, expected);
            }
            board.status(status.preview());
            preview(occupied, true);
            System.out.printf("Verified %d cyan and %d red preview pixels, stack, picks and re-deployment%n", cyan, red);
        } finally {
            board.status(null);
            board.units(scene, playback);
        }
    }

    private int preview(ByteBuffer under, boolean hazard) {
        var ghost = render(board, target, commands, readback, 0);
        return preview(under, ghost, target.width() * target.height() * 4, hazard);
    }

    static int preview(ByteBuffer under, ByteBuffer ghost, int bytes, boolean hazard) {
        if (under.slice(bytes, bytes * 2).mismatch(ghost.slice(bytes, bytes * 2)) >= 0) {
            throw new AssertionError("Preview changed underlying IDs or depth");
        }
        int tinted = 0;
        for (int p = 0; p < bytes; p += 4) {
            if (under.getInt(p) == ghost.getInt(p)) { continue; }
            int r = ghost.get(p) & 255, g = ghost.get(p + 1) & 255, b = ghost.get(p + 2) & 255;
            if (hazard ? r > Math.max(g, b) : r < Math.min(g, b)) { tinted++; }
        }
        if (tinted < 64) { throw new AssertionError("Missing " + (hazard ? "red" : "cyan") + " ghost"); }
        return tinted;
    }

    private void relight(VulkanUnits units) {
        var sky = board.backdrop();
        if (sky == null) { return; }
        var reference = copyFrame();
        int bytes = target.width() * target.height() * 4;
        int shadows = units.shadowPasses();
        float ev = sky.exposure() > 0 ? -1 : 1;
        for (float hour : new float[] { sky.hour(), sky.hour() + 7 }) {
            board.atmosphere(new BoardAtmosphere.Settings(hour, sky.clouds(), sky.fog(), sky.groundLayerHeight(),
                  sky.haze(), ev, sky.effects(), sky.pressure(), sky.temperature(), sky.moonlight(), sky.taint(), sky.gravity()));
            var image = render(board, target, commands, readback, 0);
            if (reference.slice(bytes, bytes * 2).mismatch(image.slice(bytes, bytes * 2)) >= 0
                  || reference.mismatch(image) < 0) {
                throw new AssertionError("Relighting must change only color");
            }
            if ((hour == sky.hour()) != (shadows == units.shadowPasses())) {
                throw new AssertionError("Expected shadow updates only for the sun movement");
            }
        }
        board.atmosphere(sky);
        if (reference.mismatch(render(board, target, commands, readback, 0)) >= 0) {
            throw new AssertionError("Lighting round trip left stale shadows");
        }
        System.out.println("Verified exposure, sun movement and exact lighting restoration");
    }

    private void steady(VulkanUnits units, BoardScene scene, UnitPlayback playback) {
        int runs = units.uploadedRuns(), shadows = units.shadowPasses();
        board.units(playback.present(scene), playback);
        render(board, target, commands, readback, 0);
        if (units.uploadedRuns() != runs || units.shadowPasses() != shadows) {
            throw new AssertionError("Repeated presentation uploaded unit poses or refreshed shadows");
        }
        render(board, target, commands, readback, GpuMarkers.SPIN_PERIOD_SECONDS / 2);
        if (units.uploadedRuns() != runs + 1 || units.shadowPasses() != shadows) {
            throw new AssertionError("Spinning contact should only update its own instance run");
        }
    }

    private void replace(VulkanBoardSession view, ByteBuffer clean, BoardScene scene, UnitPlayback playback) {
        var identified = copyFrame();
        var overflow = new ArrayList<>(scene.units());
        overflow.addAll(scene.units());
        var larger = scene.withUnits(overflow);
        if (board.units(larger, playback)) { throw new AssertionError("Exceeded the installed pose capacity"); }
        if (clean.mismatch(render(board, target, commands, readback, 0)) >= 0) {
            throw new AssertionError("Unit removal left a shadow, ID or depth change");
        }
        view.replaceUnits(larger);
        if (!board.units(larger, playback)) { throw new AssertionError("Expanded unit batch did not fit"); }
        if (!board.units(scene, playback) || identified.mismatch(render(board, target, commands, readback, 0)) >= 0) {
            throw new AssertionError("Resizing the same artwork changed a visible pose or shadow");
        }
        var contact = scene.units().stream().filter(BoardScene.Unit::sensorContact).findFirst().orElseThrow();
        var anonymous = scene.withUnits(List.of(contact));
        view.replaceUnits(anonymous);
        contactOnly(clean, anonymous, playback);
        if (board.units(scene, playback)) { throw new AssertionError("Unexpected identified artwork"); }
        view.replaceUnits(scene);
        if (!board.units(scene, playback) || identified.mismatch(render(board, target, commands, readback, 0)) >= 0) {
            throw new AssertionError("Restoring identified artwork changed a pixel, ID or depth");
        }
        System.out.println("Verified artwork replacement, expanded capacity and old shadow removal");
    }

    /** Coins stand over their hex above its unit, pick as their hex, follow a drag and leave nothing when removed. */
    private void markers(VulkanBoardSession view, BoardScene scene, UnitPlayback playback, VulkanUnitFixture fixture) {
        var unit = scene.units().stream().filter(u -> u.id() == fixture.id()).findFirst().orElseThrow();
        var hex = unit.location().coords();
        var open = fixture.movement().path().getFirst().coords();
        var objective = BoardMarker.Kind.OBJECTIVE;
        var flag = new GpuBots.Waypoint(1, List.of(unit.id()), unit.id(), "Lance", 0, "Hold", open, scene.boardId(),
              null, false);
        var s = scene;
        var marked = new BoardScene(s.boardId(), s.width(), s.height(), s.tiles(), s.units(), s.plannedPath(),
              s.selectedId(), s.phase(), s.commands(), s.light(), s.firingLines(), s.rangeBorders(),
              List.of(new BoardMarker(BoardMarker.Kind.COLLAPSE_WARNING, hex, s.tile(hex).elevation()),
                    new BoardMarker(objective, open, s.tile(open).elevation(), objective.rgb(), "Lance Hold")),
              s.tactical(), s.rangeLabels(), s.fieldOfView(), s.electronicWarfare(), s.designations(), s.starShells(),
              s.ground(), s.workGhosts());
        var plain = copyFrame();
        var roof = BoardGeometry.center(hex, 0);
        roof.z = view.units().posed(unit.id()).world().max.z;
        roof.prj(camera.camera.combined);
        if (!board.units(marked, playback)) {
            view.replaceUnits(marked);
            if (!board.units(marked, playback)) { throw new AssertionError("Marker coins did not fit"); }
        }
        var coins = copyFrame();
        int w = target.width(), h = target.height(), size = w * h;
        int occupied = VulkanScene.id(scene, hex), empty = VulkanScene.id(scene, open), above = 0, clicked = 0;
        for (int p = 0; p < size; p++) {
            int now = coins.getInt(4 * (size + p));
            if (now == plain.getInt(4 * (size + p))) { continue; }
            int x = p % w, y = p / w;
            if (now == occupied && y + .5f < (1 - roof.y) * .5f * h) {
                above++;
                continue;
            }
            var pick = board.selection(x, y, w, h);
            if (now != empty || !open.equals(pick.coords()) || pick.onTerrain() || pick.entityId() != Entity.NONE) {
                throw new AssertionError("Coin pixel " + x + "," + y + " with ID " + now + " sank into its unit or"
                      + " picked " + pick);
            }
            clicked++;
        }
        if (above < 64 || clicked < 64) { throw new AssertionError("Coin pixels " + above + " and " + clicked); }

        // A dragged flag stands on the pointer's point, here beyond its hex, until it drops back into its hex.
        var home = BoardGeometry.center(open, s.tile(open).elevation());
        var point = home.cpy().lerp(BoardGeometry.center(hex, s.tile(open).elevation()), -.6f);
        board.carry(flag, point);
        var middle = GpuMarkers.center(point, GpuMarkers.markerSize(camera.camera, 1, false),
              BoardGeometry.level() * GpuMarkers.CLEARANCE_LEVELS).prj(camera.camera.combined);
        int cx = (int) ((1 + middle.x) * .5f * w), cy = (int) ((1 - middle.y) * .5f * h), carried = 0;
        var dragged = copyFrame();
        for (int y = cy - 2; y <= cy + 2; y++) {
            for (int x = cx - 2; x <= cx + 2; x++) {
                // The flag and the ground behind its new position can share the home hex's ID.
                // A visible flag also changes the colour and comes closer in reversed depth.
                int at = 4 * (x + y * w), bytes = 4 * size;
                if (dragged.getInt(bytes + at) == empty && dragged.getInt(at) != coins.getInt(at)
                      && dragged.getFloat(2 * bytes + at) > coins.getFloat(2 * bytes + at)) {
                    carried++;
                }
            }
        }
        board.carry(null, null);
        if (carried == 0 || coins.mismatch(copyFrame()) >= 0) {
            throw new AssertionError("The flag did not follow the drag or return to " + open + " when dropped");
        }
        if (!board.units(scene, playback) || plain.mismatch(copyFrame()) >= 0) {
            throw new AssertionError("Removed coins left color, ID or depth changes");
        }
        System.out.printf("Verified %d coin pixels above their unit, %d picking their empty hex, a dragged flag"
              + " and removal%n", above, clicked);
    }

    private void contactOnly(ByteBuffer clean, BoardScene scene, UnitPlayback playback) {
        var contact = scene.units().getFirst();
        board.units(scene, playback);
        var pixels = render(board, target, commands, readback, 0);
        int size = target.width() * target.height(), id = scene.tiles().size() + 1;
        for (int p = 0; p < size; p++) {
            if (pixels.getInt(4 * (size + p)) == id) { continue; }
            if (pixels.getInt(4 * p) != clean.getInt(4 * p)) {
                throw new AssertionError("Contact changed the unoccupied board at pixel " + p);
            }
        }
        var front = footprint(pixels, id, contact, center(contact.location()));
        pixels = render(board, target, commands, readback, GpuMarkers.SPIN_PERIOD_SECONDS / 2);
        var back = footprint(pixels, id, contact, center(contact.location()));
        System.out.printf("Anonymous contact verified, %d front and %d back pixels%n", front.count, back.count);
    }

    private void shadows(ByteBuffer clean, int tiles) {
        var pixels = readback.mapped();
        int size = target.width() * target.height(), shaded = 0;
        for (int p = 0; p < size; p++) {
            int id = pixels.getInt(4 * (size + p));
            if (id <= 0 || id > tiles || clean.getInt(4 * (size + p)) != id) { continue; }
            if (clean.getInt(4 * (2 * size + p)) != pixels.getInt(4 * (2 * size + p))) {
                throw new AssertionError("Shadow changed board depth");
            }
            if ((clean.get(4 * p + 1) & 255) - (pixels.get(4 * p + 1) & 255) > 8) { shaded++; }
        }
        if (shaded < 32) { throw new AssertionError("Missing unit shadows on the board"); }
        System.out.println("Unit shadows darkened " + shaded + " board pixels");
    }

    private void conceal(UnitPlayback playback, BoardScene scene, Footprint last) {
        var empty = scene.withUnits(List.of());
        var events = scene.units().stream().<BoardScene.Animation>map(unit ->
              new BoardScene.Concealed(unit.id(), scene.boardId())).toList();
        playback.accept(events, empty, ignored -> false);
        board.units(playback.present(empty), playback);
        int w = target.width(), h = target.height(), size = w * h;
        if (board.pickUnit(last.sample % w, last.sample / w, w, h) != null) {
            throw new AssertionError("Concealed unit is pickable before the next frame");
        }
        var pixels = render(board, target, commands, readback, 0);
        for (int p = 0; p < size; p++) {
            if (pixels.getInt(4 * (size + p)) > empty.tiles().size()) {
                throw new AssertionError("Concealed unit ID remained at pixel " + p);
            }
        }
        if (board.pickUnit(last.sample % w, last.sample / w, w, h) != null) {
            throw new AssertionError("Concealed unit is still pickable");
        }
    }
}
