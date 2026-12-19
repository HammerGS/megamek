/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import megamek.common.Configuration;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardSceneryLayouts;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Compare the editor support and actual rendered height at every structure detail level. */
final class VulkanStructureCheck {
    private static final int SIZE = 448;
    private static final Coords TANK = new Coords(2, 2), REPEAT = new Coords(2, 3);
    private static final Coords WALL = new Coords(3, 2), HIGH = new Coords(3, 1);
    private static final Coords ORE = new Coords(1, 2), SALVAGE = new Coords(1, 1);
    private static final Coords TEETH = new Coords(1, 3), TIMBER = new Coords(3, 3);
    private static final Coords CAR = new Coords(2, 1);
    private static final Coords LIFTED = new Coords(4, 3), DECK = new Coords(4, 1), HALL = new Coords(0, 2);

    private static BoardScene scene() {
        var board = Board.createEmptyBoard(5, 5);
        var tank = "pavement:1;fuel_tank:1;fuel_tank_elev:2;fuel_tank_cf:50;fuel_tank_magn:100";
        var painted = new Hex(0, tank, "");
        painted.setDecorations(List.of(new BoardDecoration("mark", "decal", "decal/emblems/red-cross",
              null, 0, 0, 0, false, .15, BoardDecoration.Placement.on("fuelTank", 0), 0, true)));
        board.setHex(TANK, painted);
        board.setHex(REPEAT, new Hex(0, tank, ""));
        board.setHex(WALL, new Hex(0, "building:5:9;bldg_elev:2;bldg_cf:120", ""));
        board.setHex(HIGH, new Hex(0, "building:5:12;bldg_elev:3;bldg_cf:120", ""));
        board.setHex(ORE, new Hex(0, "metal_deposit:5", ""));
        board.setHex(SALVAGE, new Hex(0, "arms:1;legs:1", ""));
        board.setHex(TEETH, new Hex(0, "rough:1;fluff:1", ""));
        board.setHex(TIMBER, new Hex(0, "rough:1;fluff:2", ""));
        BoardSceneryLayouts.convert(board, List.of(TEETH, TIMBER));
        var parking = new Hex(0, "pavement:1", "");
        parking.setDecorations(List.of(new BoardDecoration("car", "prop", "scenery/vehicles/car",
              null, 0, 0, 30, false, 1, BoardDecoration.Placement.ground(), 0, false)));
        board.setHex(CAR, parking);
        var floating = new Hex(0, "", "");
        floating.setDecorations(List.of(new BoardDecoration("lifted", "prop", "scenery/vehicles/car",
              null, 0, 0, 30, false, 1, BoardDecoration.Placement.surface("ground", "top", 3), 0)));
        board.setHex(LIFTED, floating);
        board.setHex(DECK, new Hex(0, "pavement:1;bridge:1:9;bridge_cf:40;bridge_elev:2", ""));
        board.setHex(HALL, new Hex(0, "building:2;bldg_elev:3;bldg_cf:40", ""));
        return GpuEditorTerrainPreviews.scene(board);
    }

    private static Ray ray(Coords at) { return new Ray(BoardGeometry.center(at, 20), new Vector3(0, 0, -1)); }

    static void verify(String device, boolean offsets) throws IOException {
        var camera = new BoardCamera();
        camera.resize(SIZE, SIZE);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 138;
        camera.center(BoardGeometry.center(TANK, 0));
        var scene = scene();
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(new VulkanScene.EditCache()),
              false, offsets, null, view -> {
                  var picking = view.board().picking();
                  var mark = picking.decoration(ray(TANK));
                  if (mark == null || !"mark".equals(mark.object().id()) || Math.abs(mark.geometry().anchorLevel() - 2) > .01f
                        || !"fuelTank".equals(picking.placement(ray(TANK)).receiver())
                        || !"building".equals(picking.placement(ray(WALL)).receiver())
                        || !"ground".equals(picking.placement(ray(ORE)).receiver())) {
                      throw new AssertionError("Structure, artwork or ground support mismatch");
                  }
                  for (var at : List.of(TANK, REPEAT)) {
                      var parts = picking.buildings().stream().filter(p -> p.owner().equals(at)).toList();
                      if (parts.size() != 1 || Math.abs(parts.getFirst().bounds().max.z / BoardGeometry.level() - 2) > .001f) {
                          throw new AssertionError("Incorrect near mesh for tank at " + at);
                      }
                  }
                  checkLevels(view, camera);
                  return false;
              });
        greenhouses(camera);
        fracture();
        blackout(device, offsets);
        System.out.println("Verified Vulkan structure levels, glass, open kit floors and connected blackouts");
        occupied(device, offsets);
    }

    /** A unit stands on the first floor of the three-storey hall, enclosed by its walls and roof. */
    private static void occupied(String device, boolean offsets) throws IOException {
        var camera = new BoardCamera();
        camera.resize(SIZE, SIZE);
        camera.setPerspective(false);
        camera.setIsometric(true);
        var image = ImageIO.read(new File(Configuration.unitImagesDir(), "meks/Atlas_7K.png"));
        var unit = new BoardScene.Unit(1, -1, "Atlas", new BoardScene.Waypoint(HALL, 1, 0), new BoardScene.Pixels(image),
              false, null, 1, false);
        var scene = scene().withUnits(List.of(unit));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(), false, offsets, null,
              view -> {
                  var board = view.board();
                  try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      camera.camera.zoom = BoardGeometry.width() / 110;
                      camera.center(BoardGeometry.center(DECK, 1).lerp(BoardGeometry.center(LIFTED, 1), .5f));
                      VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
                      // The pointer rests on the car, three levels above its hex.
                      var car = board.picking().pointed(ray(LIFTED)).surface();
                      if (car == null || !LIFTED.equals(car.coords())
                            || GpuLosResult.pointedLevel(ray(LIFTED).origin.z - (float) Math.sqrt(car.distance())) < 3) {
                          throw new AssertionError("Missing floating car " + car);
                      }
                      walkable(board, DECK, 2);
                      walkable(board, LIFTED, 0);
                      camera.camera.zoom = BoardGeometry.width() / 150;
                      camera.center(BoardGeometry.center(HALL, 1.5f));
                      float solid = top(board, VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0));
                      walkable(board, HALL, 3);
                      int through = floors(view, camera, unit);
                      // The Tactical View removes the occupied shell, and only while it is occupied.
                      camera.setTactical(true, scene);
                      var tactical = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
                      float open = top(board, tactical);
                      int tiles = scene.tiles().size(), bytes = SIZE * SIZE * Integer.BYTES, shown = 0, sample = -1;
                      for (int i = 0; i < SIZE * SIZE; i++) {
                          int id = tactical.getInt(bytes + i * Integer.BYTES);
                          if (id <= tiles) { continue; }
                          shown++;
                          if (sample < 0 && VulkanModelUnitCheck.interior(tactical, bytes + i * Integer.BYTES, SIZE, id)) {
                              sample = i;
                          }
                      }
                      var pick = sample < 0 ? GpuBoardClicks.Pick.NONE : board.selection(sample % SIZE, sample / SIZE, SIZE, SIZE);
                      board.units(scene.withUnits(List.of()), new UnitPlayback());
                      float closed = top(board, VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0));
                      if (solid < 2.8f || closed < 2.8f || open > 1 || pick.entityId() != unit.id()) {
                          throw new AssertionError("Occupied hall " + solid + " levels in 3D, " + open + " and " + closed
                                + " in the Tactical View with and without the unit; " + shown + " unit pixels, picked " + pick);
                      }
                      System.out.printf("Verified walkable roof, deck and floating-object levels, other-floor picks around "
                            + "an enclosed unit, %d picks through its shell and the Tactical View cutaway%n", through);
                  }
                  return false;
              });
    }

    /** The hover ring and the ruler stand on a roof or a deck, never on a floating object. */
    private static void walkable(VulkanBoardRenderer board, Coords at, int level) {
        var pick = board.selection(ray(at), null);
        if (!at.equals(pick.coords()) || Float.isNaN(pick.pointedZ()) || GpuLosResult.pointedLevel(pick.pointedZ()) != level) {
            throw new AssertionError("Expected walkable level " + level + " at " + at + ": " + pick);
        }
    }

    /** Another floor's surface never takes the unit inside, yet a ray through the shell to the unit does. */
    private static int floors(VulkanBoardSession view, BoardCamera camera, BoardScene.Unit unit) {
        var board = view.board();
        var pose = view.units().posed(unit.id()).pose();
        var geometry = new UnitPicking();
        int floor = Math.round(unit.location().elevation()), through = 0;
        var levels = new BitSet();
        for (int y = 0; y < SIZE; y += 2) {
            for (int x = 0; x < SIZE; x += 2) {
                var pick = board.selection(x, y, SIZE, SIZE);
                if (!HALL.equals(pick.coords())) { continue; }
                if (!Float.isNaN(pick.pointedZ())) {
                    int level = GpuLosResult.pointedLevel(pick.pointedZ());
                    if ((pick.entityId() == unit.id()) != (level == floor)) {
                        throw new AssertionError("Floor " + level + " at " + x + "," + y + " picked " + pick.entityId());
                    }
                    if (level != floor) { levels.set(level); }
                } else if (pick.entityId() == unit.id()) {
                    float distance = geometry.distance(pose, VulkanCamera.ray(camera, x, y, SIZE, SIZE));
                    var shell = board.pick(x, y, SIZE, SIZE);
                    if (shell != null && shell.distance() < distance) { through++; }
                }
            }
        }
        if (through == 0 || levels.cardinality() < 2) {
            throw new AssertionError("Expected picks through the shell and on two other floors: " + through + ", " + levels);
        }
        return through;
    }

    /** The highest surface drawn with the hall's hex ID, in levels. */
    private static float top(VulkanBoardRenderer board, ByteBuffer pixels) {
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, board.projection(), SIZE, SIZE);
        int id = VulkanScene.id(board.scene(), HALL), bytes = SIZE * SIZE * Integer.BYTES;
        var point = new Vector3();
        float top = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < SIZE * SIZE; i++) {
            if (pixels.getInt(bytes + i * Integer.BYTES) != id) { continue; }
            float depth = pixels.getFloat(2 * bytes + i * Float.BYTES);
            top = Math.max(top, point.set(i % SIZE + .5f, i / SIZE + .5f, depth).prj(inverse).z);
        }
        return top / BoardGeometry.level();
    }

    /** Lose two rooms above a standing floor. The shared slab at the foot still meets the rubble. */
    private static void fracture() {
        var plan = new Area(new Rectangle2D.Double(-18, -KitOutline.H, 36, 60));
        var original = new Area(plan);
        var surface = GpuBuildingInterior.triangles(plan);
        var damage = new VulkanBrokenSlabs(List.of(new VulkanBrokenSlabs.Opening(3, 1, 3)), 1,
              BoardScene.Ruin.CONCRETE);
        for (int level = 0; level < 4; level++) {
            float z = GpuBuildingInterior.height(level, GpuBuilding.LEVEL_HEIGHT);
            var writer = new VulkanMeshWriter(6);
            GpuBuildingInterior.floor(writer, surface, surface, plan, z);
            var mesh = new GeneratedMesh();
            damage.floor(mesh, writer, surface, surface, plan, level, z);
            boolean cut = false, debris = false;
            for (var part : mesh.parts.entrySet()) {
                var data = part.getValue();
                for (int i = 0; i < data.size; i += RigidGlb.STRIDE) {
                    if (data.items[i + 2] > z + .05f) { debris = true; }
                    if (part.getKey().equals(BuildingRubble.SLAB)) {
                        float y = data.items[i + 1];
                        if (y > -KitOutline.H + .1 && y < -KitOutline.H + 16) { cut = true; }
                    }
                }
            }
            if (!plan.equals(original) || cut != (level == 2) || debris != (level == 1 || level == 2)) {
                throw new AssertionError("Wrong fracture or altered walking surface on floor " + level);
            }
        }
    }

    /** One long wing crosses a cache boundary. The touching eleventh hex has no link to it. */
    private static void blackout(String device, boolean offsets) throws IOException {
        var camera = new BoardCamera();
        camera.resize(2 * SIZE, SIZE);
        camera.setPerspective(false);
        camera.setIsometric(true);
        camera.orbit(45, 8);
        camera.camera.zoom = BoardGeometry.width() / 78;
        camera.center(BoardGeometry.center(new Coords(2, 6), 0));
        var cache = new VulkanScene.EditCache();
        // Cut the link after six, then isolate the damaged hex. Losing that hex also darkens the surviving wing.
        record Step(int floors, int lastDark, boolean drop) { }
        var steps = List.of(new Step(4, 0, false), new Step(2, 10, false), new Step(3, 10, false), new Step(3, 6, false),
              new Step(3, 1, false), new Step(0, 6, false), new Step(0, 10, false),
              new Step(3, 10, false), new Step(0, 10, true), new Step(4, 0, false), new Step(0, 10, true));
        var previous = new VulkanFalls.Source[1];
        int[] step = { 0 };
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            var board = Board.createEmptyBoard(5, 13);
            var state = steps.get(step[0]);
            for (int y = 1; y <= 11; y++) {
                int exits = y == 11 ? 0 : (y > 1 ? 1 : 0) | (y < 10 ? 8 : 0);
                int split = state.lastDark();
                if (split > 0 && split < 10) {
                    if (y == split) { exits &= ~8; }
                    if (y == split + 1) { exits &= ~1; }
                }
                var hex = new Hex(0, "building:3:" + exits + ";bldg_elev:4;bldg_cf:40;pavement:1", "");
                hex.setAppearance(Map.of("footprint", HexAppearance.SQUARE));
                if (y == 1 || state.drop() && y <= 10) { hex.setStandingFloors(state.floors()); }
                board.setHex(new Coords(2, y), hex);
            }
            var load = new VulkanScene.Load(GpuEditorTerrainPreviews.scene(board), camera, BoardAtmosphere.DEFAULTS);
            if (state.drop()) { load.fallSource = previous[0]; }
            return load.build(cache);
        }, false, offsets, null, view -> {
            var board = view.board();
            if (steps.get(step[0]).drop()) {
                var change = BoardScene.TileTransition.of(previous[0].scene(), board.scene(), ignored -> null);
                if (board.falls().pieces() == 0) { throw new AssertionError("Missing falling walls"); }
                var clock = new VulkanFallClock();
                clock.advance(0, change, 1);
                // Look ahead of the wave in an unpowered building, behind it in one that had lights on.
                if (steps.get(step[0] - 1).lastDark() == 0) { clock.advance(.65, change, 1); }
                board.falls().track(clock, 1);
            } else {
                previous[0] = board.falls().source(board.picking().bridges());
                // Probe the shared edge after a partial collapse, a complete loss, a disconnect and a repair.
                var state = steps.get(step[0]);
                var upper = new Coords(2, 2);
                boolean open = state.floors() < 4 && state.lastDark() > 1;
                var damage = VulkanBrokenSlabs.of(board.scene(), board.scene().tile(upper));
                if (open != (damage != null) || open && !damage.openings().equals(
                      List.of(new VulkanBrokenSlabs.Opening(0, state.floors(), 4)))) {
                    throw new AssertionError("Fractured the wrong storeys for " + state);
                }
                for (int level = Math.max(1, Math.min(3, state.floors())); level < 4; level++) {
                    var origin = BoardGeometry.center(upper, level + .5f).add(0, 35.6f * BoardGeometry.hexScale(), 0);
                    checkFloor(board.picking(), upper, origin, open);
                }
            }
            board.atmosphere(new BoardAtmosphere.Settings(0, 0, 0, 2, 0, 0));
            try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                var image = VulkanBoardPreview.render(board, view.target(), view.commands(), buffer, 0);
                int bytes = 2 * SIZE * SIZE * Integer.BYTES;
                var lit = new boolean[board.scene().tiles().size() + 1];
                for (int i = 0; i < bytes; i += 4) {
                    int red = image.get(i) & 255;
                    if (red > 215 && (image.get(i + 1) & 255) > 200 && (image.get(i + 2) & 255) + 25 < red) {
                        lit[image.getInt(bytes + i)] = true;
                    }
                }
                for (int y = 1; y <= 11; y++) {
                    if (lit[VulkanScene.id(board.scene(), new Coords(2, y))] != (y > steps.get(step[0]).lastDark())) {
                        throw new AssertionError("Wrong window lighting in hex " + y + " at step " + step[0]);
                    }
                }
            }
            return ++step[0] < steps.size();
        });
    }

    /** A missing neighbour exposes all three slabs, but the adjacent intact greenhouse stays empty. */
    private static void greenhouses(BoardCamera camera) {
        var board = Board.createEmptyBoard(5, 5);
        var open = new Coords(2, 2);
        var closed = new Coords(3, 2);
        for (var at : List.of(open, closed)) {
            int exits = at.equals(open) ? 8 : 0;
            var hex = new Hex(0, "building:2:" + exits + ";bldg_elev:3;bldg_cf:40", "grass");
            hex.setAppearance(Map.of("building",
                  new HexAppearance(null, "buildings/frontier/frontier@greenhouse", null, null)));
            board.setHex(at, hex);
        }
        var scene = GpuEditorTerrainPreviews.scene(board);
        var revision = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build();
        if (revision.translucentDraws() <= revision.paintDraws()) {
            throw new AssertionError("Frontier panes missing from the translucent pass");
        }
        for (int level = 0; level < 3; level++) {
            for (var at : List.of(open, closed)) {
                checkFloor(revision.picking(), at, BoardGeometry.center(at, level + .5f), at.equals(open));
            }
        }
    }

    private static void checkFloor(VulkanScene.Picking picking, Coords at, Vector3 origin, boolean expected) {
        var hit = picking.pointed(new Ray(origin, new Vector3(0, 0, -1))).floor();
        boolean slab = hit != null && "building".equals(hit.receiver()) && at.equals(hit.coords())
              && Math.abs(Math.sqrt(hit.distance()) / BoardGeometry.level() - .5) < .005;
        if (slab != expected) {
            throw new AssertionError("Unexpected floor at " + at + " under " + origin + " hit " + hit);
        }
    }

    private static void checkLevels(VulkanBoardSession view, BoardCamera camera) {
        var board = view.board();
        board.setGrass(false, 1);
        var point = new Vector3();
        var inverse = new Matrix4();
        var heights = new float[board.scene().tiles().size() + 1];
        int tank = VulkanScene.id(board.scene(), TANK), repeat = VulkanScene.id(board.scene(), REPEAT);
        var first = BoardGeometry.center(TANK, 0);
        var second = BoardGeometry.center(REPEAT, 0);
        float radius = BoardGeometry.width() * .13f;
        int bytes = SIZE * SIZE * Integer.BYTES;
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            for (int width : new int[] { 320, 138, 45, 21, 13 }) {
                camera.camera.zoom = BoardGeometry.width() / width;
                camera.center(BoardGeometry.center(TANK, 0));
                var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
                VulkanCamera.pixelToWorld(inverse, board.projection(), SIZE, SIZE);
                java.util.Arrays.fill(heights, 0);
                for (int i = 0; i < SIZE * SIZE; i++) {
                    int id = pixels.getInt(bytes + i * Integer.BYTES);
                    if (id == 0) { continue; }
                    float depth = pixels.getFloat(2 * bytes + i * Float.BYTES);
                    float z = point.set(i % SIZE + .5f, i / SIZE + .5f, depth).prj(inverse).z;
                    // Measure the roof itself. Edge-on side fittings can extrapolate depth at subpixel coverage.
                    if (id == tank || id == repeat) {
                        var center = id == tank ? first : second;
                        float dx = center.x - point.x, dy = center.y - point.y;
                        if (dx * dx + dy * dy > radius * radius) { continue; }
                    }
                    heights[id] = Math.max(heights[id], z / BoardGeometry.level());
                }
                expect(board.scene(), heights, TANK, 1.8f, 2.01f, width);
                if (width > 138) { continue; }
                expect(board.scene(), heights, REPEAT, 1.8f, 2.01f, width);
                expect(board.scene(), heights, WALL, 1.8f, 2.5f, width);
                expect(board.scene(), heights, HIGH, 2.8f, 3.5f, width);
                if (width == 138) {
                    int center = (SIZE * SIZE / 2 + SIZE / 2) * Integer.BYTES;
                    if ((pixels.get(center) & 255) <= (pixels.get(center + 1) & 255) + 35) {
                        throw new AssertionError("Tank roof lost its painted mark");
                    }
                    expect(board.scene(), heights, SALVAGE, .1f, 2, width);
                    expect(board.scene(), heights, ORE, .1f, 1, width);
                    expect(board.scene(), heights, TEETH, .15f, .45f, width);
                    // The standing stumps among the felled trunks are 1.8–2.1 levels tall before burial.
                    expect(board.scene(), heights, TIMBER, 1.6f, 2.2f, width);
                }
            }
            var objects = board.picking().objects();
            if (board.picking().decoration(ray(CAR)) == null) { throw new AssertionError("Missing parked car"); }
            camera.camera.zoom = BoardGeometry.width() / 9;
            camera.center(BoardGeometry.center(CAR, 0));
            for (boolean pinned : new boolean[] { false, true, false }) {
                objects.pinned = pinned ? Set.of("car") : Set.of();
                VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
                if (objects.get("car").shown() != pinned || (board.picking().decoration(ray(CAR)) != null) != pinned) {
                    throw new AssertionError("Small object visibility and picking disagree with the editor pin");
                }
            }
        }
    }

    private static void expect(BoardScene scene, float[] heights, Coords at, float low, float high, int width) {
        float height = heights[VulkanScene.id(scene, at)];
        if (!(height >= low && height <= high)) {
            throw new AssertionError("Incorrect height at " + at + " with " + width + " px hexes: " + height);
        }
    }
}
