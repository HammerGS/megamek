/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.swing.JPanel;

import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.common.Player;
import megamek.common.battleArmor.BattleArmor;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.Tank;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;

/** A squad boards, disembarks, rides and swarms the same carrier with each choice of models. */
record VulkanBayCheck(BoardSource.Frame parked, BoardSource.Frame loaded, BoardSource.Frame unloaded,
      BoardSource.Frame reduced, int squad, Coords carrier, VulkanFamilyCheck families) {
    /** The squad's pixels on screen and their middle. */
    private record Shown(int pixels, Vector2 middle) { }

    /** Publish the loading and unloading from the game's own state. The tank's rear door faces the squad. */
    static VulkanBayCheck capture(Board board, Coords at, Coords spot) throws IOException {
        var game = new Game();
        game.setBoard(board);
        game.setPhase(GamePhase.MOVEMENT);
        var owner = new Player(0, "Local");
        game.addPlayer(owner.getId(), owner);
        var tank = new Tank();
        tank.setWeight(80);
        tank.setMovementMode(EntityMovementMode.TRACKED);
        for (int location = 0; location < tank.locations(); location++) { tank.initializeInternal(10, location); }
        var squad = new BattleArmor();
        squad.setSquadSize(4);
        for (int member = 1; member <= squad.getSquadSize(); member++) { squad.initializeInternal(1, member); }
        VulkanUnitFixture.deploy(game, tank, 1, owner, at, spot.direction(at));
        VulkanUnitFixture.deploy(game, squad, 2, owner, spot, 0);
        try (var view = new BoardClientState(game, null, null, 0, null)) {
            view.setLocalPlayer(owner);
            var panel = new JPanel();
            try (var source = new GpuBoardSource(view, () -> panel)) {
                var parked = source.takeFrame();
                squad.setTransportId(tank.getId());
                squad.setPosition(null);
                source.refresh();
                var loaded = source.takeFrame();
                squad.setTransportId(Entity.NONE);
                squad.setPosition(spot);
                source.refresh();
                var unloaded = source.takeFrame();
                squad.initializeInternal(0, 4);
                source.refresh();
                var reduced = source.takeFrame();
                return new VulkanBayCheck(parked, loaded, unloaded, reduced, squad.getId(), at,
                      VulkanFamilyCheck.capture(game, owner, at, spot, source));
            }
        }
    }

    void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path, String name)
          throws IOException {
        var scene = parked.scene();
        var spot = unit(scene).location();
        var from = BoardGeometry.center(spot.coords(), spot.elevation());
        var to = BoardGeometry.center(carrier, scene.tile(carrier).elevation());
        camera.setTactical(false, scene);
        camera.look(from.cpy().lerp(to, .5f), BoardGeometry.width() / 420);
        try {
            var way = project(view, camera, to).sub(project(view, camera, from));
            for (var mode : UnitDisplayMode.values()) {
                view.display(mode);
                verify(view, readback, camera, way, mode, path.resolve(name + "-bay-" + mode.name() + ".png"));
                var tank = scene.units().stream().filter(unit -> unit.id() != squad).findFirst().orElseThrow();
                if (mode == UnitDisplayMode.ALL_MEEPLES) { splashes(view, camera, scene, tank); }
                if (mode != UnitDisplayMode.MEK_MEEPLES) {
                    VulkanLossCheck.verify(view, readback, camera, parked, tank,
                          path.resolve(name + "-death-" + mode.name() + ".png"));
                    VulkanLossCheck.crewLoss(view, readback, parked, tank);
                }
                if (mode == UnitDisplayMode.ALL_MEEPLES) {
                    VulkanLossCheck.verify(view, readback, camera, parked, unit(scene),
                          path.resolve(name + "-lost-squad.png"));
                    VulkanLossCheck.laser(view, readback, parked, tank, unit(scene),
                          path.resolve(name + "-burnt-squad.png"));
                    individualLoss(view, readback);
                }
                riders(view, readback, path.resolve(name + "-swarm-" + mode.name() + ".png"));
            }
            families.verify(view, readback, camera, scene);
            view.replaceUnits(scene);
            present(view, readback, new VulkanPlayback(), parked.withTimeline(List.of()), 0);
        } finally {
            camera.endLook(scene);
        }
    }

    private void splashes(VulkanBoardSession view, BoardCamera camera, BoardScene scene, BoardScene.Unit tank) {
        var passenger = unit(scene).withAttachment(new BoardScene.Attachment(tank.id(), false));
        var release = new UnitAttachmentMotion(
              new BoardScene.AttachmentChange(0, passenger, null, tank, BoardScene.Release.WATER));
        var pose = new GpuUnitInstance(view.units().posed(squad));
        int level = scene.tile(passenger.location().coords()).elevation();
        var water = BoardScene.Tile.Ground.plain(level, 1, BoardScene.Surface.SAND);
        var wet = scene.withTiles(scene.tiles().stream().map(tile -> new BoardScene.Tile(tile.coords(), water,
              List.of(), BoardScene.Cover.NONE, true, false, List.of(), null, null, BoardFireSmoke.NONE, false, null))
              .toList());
        var splashes = new VulkanSplashes(Map.of());
        float height = BoardGeometry.height();
        pose.transform.trn(0, 0, height);
        splashes.begin(camera.camera, BoardAtmosphere.DEFAULTS, true);
        splashes.suits(wet, release, pose);
        if (splashes.count() != 0) { throw new AssertionError("The suits splashed above water"); }
        pose.transform.trn(0, 0, -2 * height);
        splashes.suits(wet, release, pose);
        release.seconds = .4f;
        splashes.begin(camera.camera, BoardAtmosphere.DEFAULTS, true);
        splashes.suits(wet, release, pose);
        if (splashes.count() != 4 || splashes.spray.size() == 0) {
            throw new AssertionError("Expected a spray and ring at each of four immersed suits");
        }
        release.seconds = 4;
        splashes.begin(camera.camera, BoardAtmosphere.DEFAULTS, true);
        splashes.suits(wet, release, pose);
        if (splashes.count() != 0) { throw new AssertionError("Immersed suits retriggered their bursts"); }
    }

    private void individualLoss(VulkanBoardSession view, VulkanBuffer readback) {
        var timeline = new VulkanPlayback();
        var image = present(view, readback, timeline, reduced.withTimeline(List.of()), 0);
        var survivors = view.units().posed(squad);
        var losses = view.units().casualties();
        if (shown(view, image) == null || survivors.visual().rigs().size() != 3 || losses.size() != 1
              || losses.getFirst().pose != null || losses.getFirst().instance.roots.size() != 1) {
            throw new AssertionError("A single loss should leave three survivors and one fallen figure");
        }
        var previous = losses.getFirst().instance.roots.getFirst().globalTransform.cpy();
        view.units().advance(.65f, false, null);
        render(view.board(), view.target(), view.commands(), readback, 0);
        if (java.util.Arrays.equals(previous.val, losses.getFirst().instance.roots.getFirst().globalTransform.val)) {
            throw new AssertionError("The lost suit did not fall");
        }
        view.units().advance(4, false, null);
        render(view.board(), view.target(), view.commands(), readback, 0);
        if (!losses.isEmpty()) { throw new AssertionError("The fallen figure outlived its fade"); }
        System.out.println("Retained one falling figure and three standing squad members");
    }

    private void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Vector2 way,
          UnitDisplayMode mode, Path path) throws IOException {
        var timeline = new VulkanPlayback();
        double half = UnitAttachmentMotion.BAY_DURATION / (2 * timeline.history.speed().rate);
        var rest = shown(view, present(view, readback, timeline, parked.withTimeline(List.of()), 0));
        var suit = view.units().posed(squad);
        var rigs = suit.visual().rigs();
        if (rest == null || rigs.size() != 4 || rigs.stream().anyMatch(rig -> !rig.trooper()
              || rig.meeple() != (mode == UnitDisplayMode.ALL_MEEPLES))) {
            throw new AssertionError("Expected four battle armor figures in " + mode);
        }
        verifySquadHeat(view, readback);
        var tank = view.units().posed(1);
        if (tank.visual().meeple() != (mode == UnitDisplayMode.ALL_MEEPLES)) {
            throw new AssertionError("Wrong carrier model in " + mode);
        }

        var start = shown(view, present(view, readback, timeline, loaded, 0));
        if (start == null || Math.abs(walked(rest, start, way)) > .05f) {
            throw new AssertionError("The squad left its spot before its walk: " + rest + ", " + start);
        }
        var image = present(view, readback, timeline, loaded.withTimeline(List.of()), half);
        save(image, path);
        var entering = shown(view, image);
        verifyHalfway(rest, entering, way);
        verifyHead(view, camera);
        verifySettled(view, readback, timeline, loaded);

        var door = shown(view, present(view, readback, timeline, unloaded, 0));
        if (door != null && door.pixels() > rest.pixels() / 10) {
            throw new AssertionError("The squad showed before it left the door: " + door);
        }
        var leaving = shown(view, present(view, readback, timeline, unloaded.withTimeline(List.of()), half));
        verifyHalfway(rest, leaving, way);
        verifyHead(view, camera);
        verifySettled(view, readback, timeline, unloaded);
        System.out.printf("Verified a squad's %s through a bay door, %.0f%% in and %.0f%% out halfway%n",
              mode, 100 * walked(rest, entering, way), 100 * walked(rest, leaving, way));
    }

    /** Four equal suits should all have warm cores, even at the edges of the formation. */
    private void verifySquadHeat(VulkanBoardSession view, VulkanBuffer readback) {
        var board = view.board();
        var scene = board.scene();
        int id = scene.tiles().size() + 1 + scene.units().indexOf(unit(scene));
        int size = view.target().width() * view.target().height();
        boolean eid = board.eid();
        try {
            board.eid(true);
            var pixels = render(board, view.target(), view.commands(), readback, 0);
            int suits = 0, warm = 0;
            for (int p = 0; p < size; p++) {
                if (pixels.getInt(4 * (size + p)) != id) { continue; }
                suits++;
                if ((pixels.get(4 * p) & 255) > 230 && (pixels.get(4 * p + 2) & 255) < 70) { warm++; }
            }
            if (suits < 64 || warm * 2 < suits) {
                throw new AssertionError("EID cooled the outer suits, warm pixels " + warm + "/" + suits);
            }
            System.out.printf("Verified thermal formation with %d/%d warm suit pixels%n", warm, suits);
        } finally {
            board.eid(eid);
        }
    }

    /** The label follows the moving squad throughout its passage through the bay. */
    private void verifyHead(VulkanBoardSession view, BoardCamera camera) {
        var units = view.units();
        var shown = units.posed(squad);
        var projected = GpuNameplates.project(camera.camera, shown.visual().anchor(shown, camera.camera.up));
        var hud = units.hudView(camera, camera.camera.viewportWidth, 1, true, GpuBoardClicks.Pick.NONE,
              Entity.NONE, GpuFireOrders.Snapshot.EMPTY);
        var anchor = hud.unitHeads().get(squad);
        if (anchor == null || projected == null || anchor.dst(projected.x, projected.y) > .01f) {
            throw new AssertionError("Bay label detached from the moving squad " + anchor + " vs " + projected);
        }
    }

    /** Reverse publication order to require final carrier transforms before placing either grip. */
    private void riders(VulkanBoardSession view, VulkanBuffer readback, Path output) throws IOException {
        var scene = parked.scene();
        var tank = scene.units().stream().filter(u -> u.id() != squad).findFirst().orElseThrow();
        var rider = unit(scene).at(tank.location());
        Vector2 previous = null;
        for (boolean hostile : List.of(false, true)) {
            var bound = rider.withAttachment(new BoardScene.Attachment(tank.id(), hostile));
            var publication = parked.withTimeline(List.of()).withScene(scene.withUnits(List.of(bound, tank)));
            var pixels = present(view, readback, new VulkanPlayback(), publication, 0);
            var drawn = shown(view, pixels);
            if (drawn == null || previous != null && drawn.middle().epsilonEquals(previous, 1)) {
                throw new AssertionError("Missing or identical friendly and hostile grips");
            }
            previous = drawn.middle();
            int w = view.target().width(), h = view.target().height(), id = scene.tiles().size() + 1;
            boolean hit = false;
            for (int p = 0; p < w * h && !hit; p++) {
                if (pixels.getInt(4 * (w * h + p)) == id) {
                    hit = bound.equals(view.board().pickUnit(p % w, p / w, w, h));
                }
            }
            if (!hit) { throw new AssertionError("No pickable rider pixels"); }
            if (hostile) { save(pixels, output); }
        }
        carried(view, readback, tank, rider);
    }

    /** Suits ride along as their carrier turns and drives, and a swarm neither overlaps nor moves its riders. */
    private void carried(VulkanBoardSession view, VulkanBuffer readback, BoardScene.Unit tank, BoardScene.Unit rider) {
        var scene = parked.scene();
        var idle = parked.withTimeline(List.of());
        var at = tank.location();
        var turned = tank.at(new BoardScene.Waypoint(at.coords(), at.elevation(), (at.facing() + 2) % 6));
        var spot = unit(scene).location();
        var there = new BoardScene.Waypoint(spot.coords(), spot.elevation(), at.facing());
        var drive = new BoardScene.Movement(tank.id(), scene.boardId(), List.of(at, there),
              EntityMovementType.MOVE_WALK, 0);
        for (boolean hostile : List.of(false, true)) {
            var bound = rider.withAttachment(new BoardScene.Attachment(tank.id(), hostile));
            var on = idle.withScene(scene.withUnits(List.of(bound, tank)));
            present(view, readback, new VulkanPlayback(), on, 0);
            var rest = grip(view, tank.id());
            present(view, readback, new VulkanPlayback(), idle.withScene(scene.withUnits(List.of(bound, turned))), 0);
            var spun = grip(view, tank.id());
            var timeline = new VulkanPlayback();
            present(view, readback, timeline, on, 0);
            var arrived = idle.withScene(scene.withUnits(List.of(bound.at(there), tank.at(there))));
            present(view, readback, timeline, arrived.withTimeline(List.of(drive)), 0);
            var motion = timeline.playback.motions.get(tank.id());
            if (motion == null) { throw new AssertionError("The carrier did not drive"); }
            present(view, readback, timeline, arrived, .5 * motion.remainingSeconds() / timeline.history.speed().rate);
            if (!motion.isMoving()) { throw new AssertionError("The carrier was not on its way"); }
            var driving = grip(view, tank.id());
            for (var moved : List.of(spun, driving)) {
                // Riding sways a model's hull slightly; a suit left behind drifts as far as its carrier went.
                if (!(moved[1].dst(rest[1]) > 1 && moved[0].dst(rest[0]) < .05f * moved[1].dst(rest[1]))) {
                    throw new AssertionError((hostile ? "Swarmers" : "Riders") + " lost their carrier: grip "
                          + rest[0] + " -> " + moved[0] + " while moving " + moved[1].dst(rest[1]));
                }
            }
        }

        var friendly = rider.withAttachment(new BoardScene.Attachment(tank.id(), false));
        present(view, readback, new VulkanPlayback(), idle.withScene(scene.withUnits(List.of(friendly, tank))), 0);
        var alone = troopers(view.units().posed(squad));
        var swarm = rider.withAttachment(new BoardScene.Attachment(tank.id(), true));
        var other = new BoardScene.Unit(squad + 100, swarm.part(), swarm.name(), swarm.location(), swarm.image(),
              false, swarm.annotations(), swarm.height(), swarm.airborne(), swarm.model(), swarm.outlineRgb(),
              swarm.footprint(), swarm.attachment(), swarm.heat());
        present(view, readback, new VulkanPlayback(),
              idle.withScene(scene.withUnits(List.of(friendly, other, tank))), 0);
        var riders = troopers(view.units().posed(squad));
        var swarmers = troopers(view.units().posed(other.id()));
        for (int i = 0; i < alone.size(); i++) {
            if (!alone.get(i).getCenter(new Vector3()).epsilonEquals(riders.get(i).getCenter(new Vector3()), .01f)) {
                throw new AssertionError("A swarm moved friendly rider " + i);
            }
        }
        for (var suit : swarmers) {
            for (var nearby : riders) {
                if (suit.intersects(nearby)) { throw new AssertionError("Swarmer " + suit + " overlaps " + nearby); }
            }
        }
        System.out.printf("Verified riders and swarmers on a turning and driving carrier, and a swarm beside %d"
              + " unmoved riders%n", riders.size());
    }

    /** The squad's first suit in its carrier's frame, then in the world. */
    private Vector3[] grip(VulkanBoardSession view, int carrier) {
        var suit = view.units().posed(squad);
        var hull = view.units().posed(carrier);
        var world = suit.joint(suit.visual().rigs().getFirst().container()).globalTransform.getTranslation(new Vector3())
              .mul(suit.transform);
        return new Vector3[] { world.cpy().mul(hull.transform.cpy().inv()), world };
    }

    /** Each suit's posed world bounds. */
    private static List<BoundingBox> troopers(GpuUnitInstance squad) {
        return squad.visual().rigs().stream()
              .map(rig -> squad.joint(rig.container()).bounds().mul(squad.transform)).toList();
    }

    private static void verifyHalfway(Shown rest, Shown now, Vector2 way) {
        float share = now == null ? Float.NaN : walked(rest, now, way);
        if (!(share > .15f && share < .9f)) {
            throw new AssertionError("The squad is not on its way through the door: " + now + " from " + rest);
        }
    }

    /** Once through, nothing of the walk may remain in the poses, the shadows or the picks. */
    private static void verifySettled(VulkanBoardSession view, VulkanBuffer readback, VulkanPlayback timeline,
          BoardSource.Frame frame) {
        var idle = frame.withTimeline(List.of());
        var image = present(view, readback, timeline, idle, 10);
        var settled = ByteBuffer.allocate(image.remaining()).put(image.duplicate()).flip();
        if (timeline.busy() || !settled.equals(present(view, readback, new VulkanPlayback(), idle, 0))) {
            throw new AssertionError("The walk through the door left the squad or its carrier changed");
        }
    }

    /** Present a publication after {@code seconds} of playback, as the window's loop does. */
    static ByteBuffer present(VulkanBoardSession view, VulkanBuffer readback, VulkanPlayback timeline,
          BoardSource.Frame next, double seconds) {
        timeline.accept(next, seconds, false);
        if (!timeline.apply(view.board(), true)) {
            view.replaceUnits(timeline.scene());
            if (!timeline.apply(view.board(), true)) { throw new AssertionError("The squad's artwork did not fit"); }
        }
        return render(view.board(), view.target(), view.commands(), readback, 0);
    }

    /** How far the squad's middle has come from its spot, as a share of the way to the carrier's. */
    private static float walked(Shown rest, Shown now, Vector2 way) {
        return now.middle().cpy().sub(rest.middle()).dot(way) / way.len2();
    }

    private Shown shown(VulkanBoardSession view, ByteBuffer pixels) {
        var scene = view.board().scene();
        var unit = unit(scene);
        if (unit == null) { return null; }
        int id = scene.tiles().size() + 1 + scene.units().indexOf(unit);
        int width = view.target().width(), size = width * view.target().height(), count = 0;
        var sum = new Vector2();
        for (int p = 0; p < size; p++) {
            if (pixels.getInt(4 * (size + p)) != id) { continue; }
            sum.add(p % width, p / width);
            count++;
        }
        return count == 0 ? null : new Shown(count, sum.scl(1f / count));
    }

    private BoardScene.Unit unit(BoardScene scene) {
        return scene.units().stream().filter(unit -> unit.id() == squad).findFirst().orElse(null);
    }

    private static Vector2 project(VulkanBoardSession view, BoardCamera camera, Vector3 point) {
        var ndc = point.cpy().prj(camera.camera.combined);
        return new Vector2((1 + ndc.x) * view.target().width() / 2, (1 - ndc.y) * view.target().height() / 2);
    }
}
