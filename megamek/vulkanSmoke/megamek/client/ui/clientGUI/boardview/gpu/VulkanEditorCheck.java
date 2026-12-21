/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.event.InputEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardDecoration;
import megamek.common.board.Coords;
import org.megamek.render.FloatArray;
import org.megamek.render.InstancePass;
import org.megamek.render.IntArray;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Apply real editor commands on the EDT and compare each installed revision with its depth and picking attachments. */
final class VulkanEditorCheck {
    private static final Coords CENTER = new Coords(3, 11);
    private static final Coords CORNER = new Coords(7, 7);
    private static final Coords CRUST = new Coords(12, 13);
    private static final int WIDTH = 320, HEIGHT = 240;
    private final VulkanScene.EditCache cache = new VulkanScene.EditCache();
    private final BoardCamera camera = new BoardCamera();
    private final VulkanPlayback timeline = new VulkanPlayback();
    private final GpuMapSource source;
    private final float[] depths = new float[2];
    private int step;
    private byte[] shaded, edges;
    private long editedUpload, repeatedUpload;
    private BoardTacticalGeometry.Surface crust;

    private VulkanEditorCheck(GpuMapSource source) {
        this.source = source;
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 96;
        camera.center(BoardGeometry.center(CENTER, 0));
    }

    static void verify(String device, boolean offsets) throws Exception {
        verifyPackedGround();
        verifyTops();
        verifyCityImpact();
        verifyCollapseLayers();
        verifyTunnelImpact();
        VulkanFallCheck.verify(device, offsets);
        VulkanEditorObjectCheck.verify(device, offsets);
        VulkanDecalCheck.verify(device, offsets);
        VulkanStructureCheck.verify(device, offsets);
        var setup = new FutureTask<>(() -> {
            var editor = new BoardEditorSession();
            // Three chunks per axis leave distant partial chunks beyond the corner edit's neighbours.
            var board = Board.createEmptyBoard(17, 17);
            // Exercise the water atlas and remote vegetation as well as the edited ground.
            board.setHex(new Coords(14, 3), new Hex(0, "water:1", ""));
            board.setHex(new Coords(14, 14), new Hex(0, "water:1", ""));
            board.setHex(new Coords(13, 11), new Hex(0, "woods:1", ""));
            // The second crust patch can be reused after the first one introduces its materials.
            board.setHex(new Coords(2, 2), new Hex(0, "magma:1", ""));
            board.setHex(CRUST, new Hex(0, "magma:1", ""));
            editor.open(board, null);
            editor.command(new Command(Action.TOOL, BoardEditorSession.Tool.SCULPT.name()), null);
            return new GpuMapSource(editor.game(), null, editor);
        });
        SwingUtilities.invokeAndWait(setup);
        var source = setup.get();
        try {
            var check = new VulkanEditorCheck(source);
            VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, check.camera,
                  empty -> check.revision(empty.assets().palette), true, offsets, null, check::sample);
            System.out.println("Verified Vulkan editor depth and picks through sculpt, undo, redo and Ctrl-click,"
                  + " plus cache parity for interior, corner and FAR builds and sealed tunnel mouths in both modes");
        } finally {
            SwingUtilities.invokeAndWait(source::close);
        }
    }

    /** Check shared prototypes in the dense batch. sameTriangles resolves reserved editor addresses below. */
    private static void verifyStones(VulkanScene.Revision revision) {
        var batch = revision.batch();
        int draws = 0, stones = 0, fine = 0;
        for (int draw = revision.afterRoad(); draw < revision.meshDraws(); draw++) {
            int job = draw * InstancePass.JOB_WORDS;
            int mask = batch.jobs()[job + 3];
            if (mask != VulkanLod.STONES && mask != VulkanLod.FINE_STONES) { continue; }
            draws++;
            int count = batch.jobs()[job + 2];
            if (mask == VulkanLod.FINE_STONES) { fine += count; }
            else { stones += count; }
            for (int i = 0; i < count; i++) {
                int record = (batch.jobs()[job] + i) * InstancePass.INSTANCE_FLOATS;
                int group = (int) batch.instances()[record + 15];
                if (!(batch.instances()[record + 13] > 0 && batch.instances()[record + 3] > 0
                      && batch.instances()[record + 6] > 0 && revision.groups()[group].stoneDiameter > 0)) {
                    throw new AssertionError("Missing owner, size or culling group for a loose stone");
                }
            }
            int at = draw * InstancePass.COMMAND_WORDS;
            int first = batch.commands()[at + 2], base = batch.commands()[at + 3];
            for (int i = first; i < first + batch.commands()[at]; i++) {
                int p = (batch.indices()[i] + base) * 16;
                float x = batch.vertices()[p], y = batch.vertices()[p + 1], z = batch.vertices()[p + 2];
                if (!(x * x + y * y <= 1.0001f && z >= 0 && z <= 1.0001f && batch.vertices()[p + 12] < 0)) {
                    throw new AssertionError("Loose rock left its footprint or lost its projected material");
                }
            }
        }
        if (draws == 0 || stones + fine <= draws || stones != fine) {
            throw new AssertionError("Loose stones must share meshes at both detail levels");
        }
    }

    private static void verifyPackedGround() {
        for (int count : new int[] { 65_536, 65_537 }) {
            var input = new FloatArray(count * 16);
            input.setSize(count * 16);
            for (int i = 0; i < count; i++) {
                input.items[i * 16] = i;
                input.items[i * 16 + 7] = i % 2 == 0 ? -0f : 0f;
                input.items[i * 16 + 15] = Float.intBitsToFloat(0x7fc00000 | i);
            }
            var order = new IntArray();
            order.add(0, 32768, count - 1);
            var mesh = VulkanGround.Mesh.copy(input, order, true);
            var output = new FloatArray(mesh.floats());
            var indices = new IntArray(mesh.count());
            mesh.append(output, indices);
            if (mesh.bytes() >= input.size * 4L || output.size != input.size || !equalBits(input.items, output.items)
                  || !Arrays.equals(order.toArray(), indices.toArray())) {
                throw new AssertionError("Terrain packing changed vertex bits or local indices at " + count);
            }
        }
    }

    private static void verifyTops() {
        var board = Board.createEmptyBoard(17, 9);
        board.setHex(new Coords(3, 3), new Hex(3, "", "desert"));
        board.setHex(new Coords(13, 5), new Hex(2, "", "desert"));
        board.setHex(new Coords(5, 5), new Hex(0, "water:0", "desert"));
        board.setHex(new Coords(6, 5), new Hex(0, "water:2", "desert"));
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.center(BoardGeometry.center(new Coords(3, 3), 3));
        var cache = new VulkanScene.EditCache();
        new VulkanScene.Load(GpuEditorTerrainPreviews.scene(board), camera, BoardAtmosphere.DEFAULTS).build(cache);
        board.setHex(new Coords(2, 3), new Hex(1, "", "desert"));
        var scene = GpuEditorTerrainPreviews.scene(board);
        var edited = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build(cache);
        var fresh = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS).build();
        int layers = fresh.picking().settings().switches().on(BoardSwitch.GROUND_SECOND_LAYER) ? 2 : 1;
        if (fresh.desertLayers() != layers || edited.desertLayers() != layers
              || !equalBits(edited.cover().parameters(), fresh.cover().parameters())) {
            throw new AssertionError("Incorrect desert material layers after sculpting");
        }
        verifyStones(fresh);
        var ranges = edited.plainGround();
        if (cache.reused() == 0 || ranges.length != 2 || ranges[0] != 0 || ranges[1] >= edited.firstRoad()
              || !Arrays.equals(ranges, fresh.plainGround()) || !sameTriangles(edited.batch(), fresh.batch())
              || !equalBits(edited.batch().instances(), fresh.batch().instances())
              || !equalBits(edited.batch().bounds(), fresh.batch().bounds())
              || !Arrays.equals(edited.batch().jobs(), fresh.batch().jobs())) {
            throw new AssertionError("Cached ground partition changed triangle, owner or culling order");
        }
        verifyDryTops(fresh);
    }

    private static void verifyDryTops(VulkanScene.Revision revision) {
        var ranges = revision.plainGround();
        for (int at = 0; at < ranges.length; at += 2) {
            verifyDryTops(revision.batch(), ranges[at], ranges[at + 1]);
        }
    }

    private static void verifyDryTops(VulkanScene.Batch batch, int start, int end) {
        for (int i = start; i < end; i++) {
            int offset = i * InstancePass.COMMAND_WORDS;
            int first = batch.commands()[offset + 2], base = batch.commands()[offset + 3];
            for (int j = first; j < first + batch.commands()[offset]; j++) {
                int at = (batch.indices()[j] + base) * 16;
                float x = batch.vertices()[at + 3], y = batch.vertices()[at + 4], z = batch.vertices()[at + 5];
                if (batch.vertices()[at + 6] < 0 || !(z >= .87 * Math.sqrt(x * x + y * y + z * z))) {
                    throw new AssertionError("Wall in the top projection at draw " + i);
                }
                // The soil shader specializes away water and wall code only for groundTag profiles.
                if (batch.vertices()[at + 14] > -3 || batch.vertices()[at + 15] >= 0) {
                    throw new AssertionError("Non-ground profile in dry top draw " + i);
                }
            }
        }
    }

    private VulkanScene.Revision revision(VulkanScene.Palettes installed) throws IOException {
        // Wait for the queued pointer and its release to finish before taking the next publication.
        try {
            SwingUtilities.invokeAndWait(source::refresh);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (InvocationTargetException failure) {
            throw new IOException(failure.getCause());
        }
        timeline.take(source, 0);
        var load = new VulkanScene.Load(timeline.scene(), camera, timeline.atmosphere());
        if (step == 9 || step == 12) { return load.build(); }
        if (step == 8) { load.palette = installed; }
        if (step == 10 && installed != VulkanScene.Palettes.EMPTY) {
            throw new AssertionError("Fresh build kept a stale palette");
        }
        var revision = load.build(cache);
        if (step == 8 && (!revision.textures().resident() || revision.textures().palette != installed.board()
              || installed.board().beds().isEmpty() || revision.textures().metal() != null
              || revision.magma() == null || !revision.magma().maps().resident()
              || revision.magma().maps().palette() != installed.lava())) {
            throw new AssertionError("Repeated editor build repacked the installed materials or lost the section bed");
        }
        if ((step == 1 || step == 7) && cache.reused() <= 0) {
            throw new AssertionError("Interior sculpt did not reuse any distant terrain chunks");
        }
        if (step == 7) { crust = revision.picking().surfaces().get(CRUST); }
        if (step == 8 && (crust == null || crust != revision.picking().surfaces().get(CRUST))) {
            throw new AssertionError("Repeating the same edit should reuse the remote crust section");
        }
        if (step == 6 && (load.lod != TerrainLod.FAR || cache.reused() != 0)) {
            throw new AssertionError("Zooming out should rebuild all terrain at FAR");
        }
        if (step == 1 || step == 5 || step == 6 || step == 7 || step == 11) {
            compare(revision, new VulkanScene.Load(timeline.scene(), camera, timeline.atmosphere()).build());
        }
        return revision;
    }

    private static void verifyCollapseLayers() {
        var board = new Board();
        board.load("""
              size 1 4
              hex 0101 0 "pavement:1;building:2:0;bldg_elev:3;bldg_cf:40" ""
              hex 0102 0 "pavement:1;building:2:0;bldg_elev:3;bldg_cf:40" ""
              hex 0103 0 "pavement:1;building:2:0;bldg_elev:3;bldg_cf:40" ""
              hex 0104 0 "pavement:1;building:2:0;bldg_elev:3;bldg_cf:40" ""
              end
              """, null);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.camera.zoom = BoardGeometry.width() / 54;
        camera.center(BoardGeometry.center(new Coords(0, 1), 0));
        var cache = new VulkanScene.EditCache();
        var state = new GpuBoardState();
        var scene = GpuEditorTerrainPreviews.scene(board);
        var revision = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        // Simulate an installed array with room for the six debris finishes. Intact buildings still
        // use the first facade after we remove its earliest occurrence.
        int layers = revision.textures().layers();
        for (int y = 0; y < 2; y++) {
            board.collapseBuilding(new Coords(0, y));
            var changed = GpuEditorTerrainPreviews.scene(board);
            var load = new VulkanScene.Load(changed, camera, BoardAtmosphere.DEFAULTS, state, false);
            load.palette = new VulkanScene.Palettes(revision, layers + 6);
            revision = load.build(cache);
            if (y == 0 && revision.textures().insertion != layers) {
                throw new AssertionError("The first collapse shifted existing material layers");
            }
            if (y == 1 && !revision.textures().resident()) {
                throw new AssertionError("The second collapse restaged unchanged textures");
            }
        }
    }

    /** A crater cuts a road. A surviving street inside the very same chunk must keep its installed support. */
    private static void verifyCityImpact() {
        var board = Board.createEmptyBoard(18, 5);
        var falling = new Coords(15, 2);
        var remote = new Coords(4, 2);
        var street = new Coords(9, 2);
        var span = new Coords(12, 2);
        var crossing = new Coords(14, 2);
        // A live bridge in the street's chunk borrows its banks while other dry hexes stay installed.
        board.setHex(span, new Hex(0, "bridge:2:9;bridge_elev:2;bridge_cf:40", ""));
        board.setHex(span.translated(0), new Hex(2));
        board.setHex(span.translated(3), new Hex(2));
        for (var at : java.util.List.of(falling, remote)) {
            board.setHex(at, new Hex(0, "pavement:1;building:2:0;bldg_elev:3;bldg_cf:40", ""));
        }
        // Two hexes in one chunk must share their decoration bounds and detail group even on a partial replay.
        for (int x : new int[] { 2, 6 }) {
            board.getHex(x, 2).setDecorations(java.util.List.of(new BoardDecoration("car" + x, "prop",
                  "scenery/vehicles/car", null, 0, 0, 30, false, 1, BoardDecoration.Placement.ground(), 0, false)));
        }
        for (int x : new int[] { 5, street.getX(), crossing.getX() }) {
            for (int y = 0; y < board.getHeight(); y++) {
                // One burn is at the flat end of a ramp. The other severs a ramp halfway down.
                int level = x == crossing.getX() && (y == 0 || y > crossing.getY()) ? 1 : 0;
                board.setHex(new Coords(x, y), new Hex(level, "pavement:1;road:1:9", ""));
            }
        }
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.camera.zoom = BoardGeometry.width() / 54;
        camera.center(BoardGeometry.center(falling, 0));
        var state = new GpuBoardState();
        var cache = new VulkanScene.EditCache();
        var original = GpuEditorTerrainPreviews.scene(board);
        var before = new VulkanScene.Load(original, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache).picking();
        var frame = before.buildings().stream().filter(p -> p.owner().equals(remote)).findFirst().orElseThrow();
        new VulkanScene.Load(original, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        int streets = cache.keptRoads();
        if (streets < 15) { throw new AssertionError("Missing original street coats " + streets); }
        board.setHex(falling, new Hex(-3, "rough:1", ""));
        board.setHex(span.translated(3), new Hex(1));
        var lost = board.getHex(crossing);
        lost.destroyRoad(board::getHex);
        lost.removeAllTerrains();
        lost.setLevel(-2);
        board.setHex(crossing, lost);
        var changed = GpuEditorTerrainPreviews.scene(board);
        if (changed.tile(crossing).road() != BoardRoad.Kind.NONE || changed.tile(crossing.translated(0)).roadCuts() != 8
              || changed.tile(crossing.translated(3)).roadCuts() != 1 || changed.tile(street).roadCuts() != 0) {
            throw new AssertionError("Only the two approaches to the crater should have burnt ends");
        }
        verifyClassicStreets(original, changed, camera, crossing);
        var load = new VulkanScene.Load(changed, camera, BoardAtmosphere.DEFAULTS, state, false);
        var cached = load.build(cache);
        var fresh = new VulkanScene.Load(changed, camera, BoardAtmosphere.DEFAULTS, state, false).build();
        verifyBurnedEnds(cached, changed, crossing);
        // Both outside walls get deeper, but the two whole streets still keep their end hexes.
        if (cache.reused() == 0 || cache.keptRoads() != streets - 1
              || cached.picking().surfaces().get(remote) != before.surfaces().get(remote)
              || cached.picking().surfaces().get(street) != before.surfaces().get(street)
              || !cached.picking().bridges().get(span).facets().equals(fresh.picking().bridges().get(span).facets())
              || cached.picking().floor() >= before.floor()
              || cached.picking().buildings().stream().noneMatch(p -> p.owner().equals(remote)
                    && p != frame && p.shell().indices() == frame.shell().indices()
                    && p.shell().stride() == RigidGlb.STRIDE && p.shell().xyz() == frame.shell().xyz())
              || fresh.picking().buildings().stream().anyMatch(p -> p.owner().equals(remote) && p.shell().stride() != 3)
              || cached.picking().buildings().stream().anyMatch(p -> p.owner().equals(falling))
              || cached.masks() == null || cached.firstRoad() == cached.afterRoad()) {
            throw new AssertionError("City crater reused " + cache.reused() + " sections, with "
                  + (cached.afterRoad() - cached.firstRoad()) + " road draws and "
                  + cached.picking().buildings().size() + " building parts");
        }
        compareBatch(cached, fresh);
        compareBatch(cached, new VulkanScene.Load(changed, camera, BoardAtmosphere.DEFAULTS, state, true).build());
    }

    private static void verifyClassicStreets(BoardScene original, BoardScene changed, BoardCamera camera, Coords crossing) {
        // Classic repacks the artwork pages but keeps its fitted road meshes, including the half ramp.
        var columns = new VulkanScene.EditCache();
        var classicState = new GpuBoardState();
        var initial = BoardScene.Landscape.of(original, BoardAtmosphere.DEFAULTS, null);
        var damaged = BoardScene.Landscape.of(changed, BoardAtmosphere.DEFAULTS, initial);
        new VulkanScene.Load(initial, camera, BoardAtmosphere.DEFAULTS, classicState, false,
              BoardSwitches.BASE, true).build(columns);
        var result = new VulkanScene.Load(damaged, camera, BoardAtmosphere.DEFAULTS, classicState, false,
              BoardSwitches.BASE, true).build(columns);
        verifyBurnedEnds(result, changed, crossing);
        if (columns.keptRoads() != 14) {
            throw new AssertionError("Classic retained " + columns.keptRoads() + " of 14 intact street hexes");
        }
        compareBatch(result, new VulkanScene.Load(damaged, camera, BoardAtmosphere.DEFAULTS, classicState, true,
              BoardSwitches.BASE, true).build());
    }

    private static void verifyBurnedEnds(VulkanScene.Revision revision, BoardScene changed, Coords crossing) {
        int burned = 0;
        var batch = revision.batch();
        for (int draw = revision.firstRoad(); draw < revision.afterRoad(); draw++) {
            int offset = batch.jobs()[draw * InstancePass.JOB_WORDS] * InstancePass.INSTANCE_FLOATS;
            var owner = changed.tiles().get((int) batch.instances()[offset + 13] - 1);
            if (owner.coords().equals(crossing) || batch.instances()[offset + 10] != owner.roadCuts()) {
                throw new AssertionError("Misplaced road or burned end at " + owner.coords());
            }
            if (owner.roadCuts() == 0) { continue; }
            if (batch.instances()[offset + 8] != BoardGeometry.centerX(owner.coords())
                  || batch.instances()[offset + 9] != BoardGeometry.centerY(owner.coords())) {
                throw new AssertionError("Wrong origin for broken road at " + owner.coords());
            }
            burned++;
        }
        if (burned != 2) { throw new AssertionError("Expected two burned approaches, got " + burned); }
    }

    /** A wet chunk meets a dry street through two high hexes. The far exit controls both halves of the bore. */
    private static void verifyTunnelImpact() {
        var board = Board.createEmptyBoard(5, 13);
        var pond = new Coords(1, 2);
        var source = pond.translated(0);
        var near = new Coords(2, 8);
        var far = near.translated(3, 3);
        board.setHex(pond, new Hex(0, "water:1", ""));
        board.setHex(source, new Hex(3, "water:1", ""));
        board.setHex(near, new Hex(0, "road:1:8", ""));
        board.setHex(near.translated(3), new Hex(5, "", ""));
        board.setHex(near.translated(3, 2), new Hex(5, "", ""));
        board.setHex(far, new Hex(1, "road:1:1", ""));
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.camera.zoom = BoardGeometry.width() / 54;
        camera.center(BoardGeometry.center(near, 0));
        var state = new GpuBoardState();
        var cache = new VulkanScene.EditCache();
        var original = GpuEditorTerrainPreviews.scene(board);
        var before = new VulkanScene.Load(original, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        for (int stage = 0; stage < 3; stage++) {
            boolean open = stage != 1;
            if (stage > 0) { board.setHex(far, new Hex(1, open ? "road:1:1" : "", "")); }
            var scene = stage == 0 ? original : GpuEditorTerrainPreviews.scene(board);
            if (BoardTunnel.entrances(scene, scene.tile(near)).getFirst().bore().open() != open) {
                throw new AssertionError("Expected tunnel open = " + open);
            }
            var retained = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
            var supports = retained.picking().surfaces();
            var first = before.picking().surfaces();
            if (stage == 0 && (supports.get(near) != first.get(near) || supports.get(pond) != first.get(pond)
                  || supports.get(far) != first.get(far))) {
                throw new AssertionError("Rebuilt unchanged tunnel supports");
            }
            var fresh = new VulkanScene.Load(scene, camera, BoardAtmosphere.DEFAULTS, state, false).build();
            if (retained.masks() == null || !retained.water().field().equals(fresh.water().field())) {
                throw new AssertionError("Cached tunnel approach or nearby water differs at stage " + stage);
            }
            if (retained.spray() == null || fresh.spray() == null
                  || !equalBits(retained.spray().launches(), fresh.spray().launches())
                  || !retained.spray().bounds().min.equals(fresh.spray().bounds().min)
                  || !retained.spray().bounds().max.equals(fresh.spray().bounds().max)
                  || !retained.cover().hexes().equals(fresh.cover().hexes())) {
                throw new AssertionError("Waterfall spray or flow changed across a tunnel edit");
            }
            compareBatch(retained, fresh);
            verifyPortals(fresh, scene);
        }
        board.setHex(source, new Hex(0, "water:1", ""));
        var level = GpuEditorTerrainPreviews.scene(board);
        var still = new VulkanScene.Load(level, camera, BoardAtmosphere.DEFAULTS, state, false).build(cache);
        if (!still.picking().surfaces().get(source).waterfalls().isEmpty() || still.spray() != null
              || still.cover().hexes().remaining() != level.tiles().size() * Integer.BYTES) {
            throw new AssertionError("Leveling the stream retained its waterfall, spray or flow layer");
        }
        verifyPortals(new VulkanScene.Load(BoardScene.Landscape.of(original, BoardAtmosphere.DEFAULTS, null), camera,
              BoardAtmosphere.DEFAULTS, null, false, BoardSwitches.BASE, true).build(), original);
    }

    /** Each tunnel mouth seals its cliff cut with one portal model, placed at the mouth's own origin. */
    private static void verifyPortals(VulkanScene.Revision revision, BoardScene scene) {
        var batch = revision.batch();
        var instances = batch.instances();
        int mouths = 0;
        for (var tile : scene.tiles()) {
            for (var mouth : BoardTunnel.entrances(scene, tile)) {
                mouths++;
                var origin = mouth.transform().getTranslation(new Vector3());
                int owner = VulkanScene.id(scene, tile.coords()), placed = 0;
                for (int draw = revision.afterRoad(); draw < revision.meshDraws(); draw++) {
                    int job = draw * InstancePass.JOB_WORDS, here = 0;
                    for (int i = 0; i < batch.jobs()[job + 2]; i++) {
                        int record = (batch.jobs()[job] + i) * InstancePass.INSTANCE_FLOATS;
                        if ((int) instances[record + 13] == owner && instances[record] == origin.x
                              && instances[record + 1] == origin.y && instances[record + 2] == origin.z) {
                            here++;
                        }
                    }
                    if (here > 1) { throw new AssertionError("Duplicate tunnel portal at " + tile.coords()); }
                    placed += here;
                }
                if (placed == 0) { throw new AssertionError("Unsealed tunnel mouth at " + tile.coords()); }
            }
        }
        if (mouths == 0) { throw new AssertionError("No tunnel mouth to seal"); }
    }

    private static void compareBatch(VulkanScene.Revision cached, VulkanScene.Revision fresh) {
        var roads = cached.masks();
        var masks = fresh.masks();
        if (roads != masks && (roads == null || masks == null || roads.width() != masks.width()
              || roads.height() != masks.height() || roads.layers() != masks.layers()
              || !roads.pixels().equals(masks.pixels()))) {
            throw new AssertionError("Cached road mask layout or BC4 data differs from fresh build");
        }
        var sky = cached.sky();
        var other = fresh.sky();
        if (sky != other && (sky == null || other == null || sky.width() != other.width()
              || sky.height() != other.height() || sky.layers() != other.layers()
              || !equalBits(new float[] { sky.x(), sky.y(), sky.z(), sky.cell(), sky.layer() },
                    new float[] { other.x(), other.y(), other.z(), other.cell(), other.layer() })
              || !equalBits(sky.heights(), other.heights()) || !equalBits(sky.floors(), other.floors()))) {
            throw new AssertionError("Cached sky heights, floors or placement differ from fresh build");
        }
        var a = cached.batch();
        var b = fresh.batch();
        if (!equalBits(a.vertices(), b.vertices()) || !sameTriangles(a, b)
              || !equalBits(a.instances(), b.instances()) || !Arrays.equals(a.jobs(), b.jobs())
              || !Arrays.equals(a.parts(), b.parts()) || !equalBits(a.bounds(), b.bounds())) {
            throw new AssertionError("Cached batch differs from fresh build");
        }
    }

    private void compare(VulkanScene.Revision cached, VulkanScene.Revision fresh) {
        compareBatch(cached, fresh);
        var actual = cached.textures();
        var expected = fresh.textures();
        if (!cached.hasCrust() || cached.plainGround().length == 0) {
            throw new AssertionError("Expected separate ordinary and volcanic ground draws");
        }
        verifyDryTops(fresh);
        if (!Arrays.equals(cached.plainGround(), fresh.plainGround())
              || !equalBits(cached.terrain(), fresh.terrain()) || cached.scorchSlot() != fresh.scorchSlot()
              || !equalBits(cached.cover().parameters(), fresh.cover().parameters())
              || !equalBits(actual.surfaceData(), expected.surfaceData()) || actual.layers() != expected.layers()
              || !cached.transmitting().equals(fresh.transmitting())
              || !actual.albedo().equals(expected.albedo()) || !actual.finish().equals(expected.finish())
              || !Objects.equals(actual.metal(), expected.metal())) {
            throw new AssertionError("Cached material slots differ from fresh build at step " + step);
        }
        if (cached.water() == null || fresh.water() == null || !cached.water().hasField()
              || !cached.water().field().equals(fresh.water().field())
              || !cached.water().exposure().pixels().equals(fresh.water().exposure().pixels())) {
            throw new AssertionError("Cached water differs from fresh build at step " + step);
        }
        if (cached.picking().floor() != fresh.picking().floor()
              || !cached.picking().surfaces().equals(fresh.picking().surfaces())) {
            throw new AssertionError("Cached picking geometry differs from fresh build at step " + step);
        }
    }

    /** Compare addresses after removing the editor's reserved space and each EID page's vertex base. */
    static boolean sameTriangles(VulkanScene.Batch cached, VulkanScene.Batch fresh) {
        var layout = cached.geometry();
        var a = cached.commands();
        var b = fresh.commands();
        if (a.length != b.length || cached.indices().length != fresh.indices().length) { return false; }
        for (int i = 0; i < a.length; i += InstancePass.COMMAND_WORDS) {
            if (a[i] != b[i] || a[i + 1] != b[i + 1] || a[i + 4] != b[i + 4]) { return false; }
            if (a[i] == 0) { continue; }
            int start = layout.logicalIndex(a[i + 2]);
            if (start != b[i + 2] || layout.logicalIndex(a[i + 2] + a[i] - 1) != start + a[i] - 1) { return false; }
            for (int j = start; j < start + a[i]; j++) {
                int point = layout.logicalVertex(cached.indices()[j] + a[i + 3]);
                if (point != fresh.indices()[j] + b[i + 3]) { return false; }
            }
        }
        return true;
    }

    private static boolean equalBits(float[] a, float[] b) {
        if (a.length != b.length) { return false; }
        for (int i = 0; i < a.length; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) { return false; }
        }
        return true;
    }

    private Ray centerRay() {
        return VulkanCamera.ray(camera, WIDTH / 2, HEIGHT / 2, WIDTH, HEIGHT);
    }

    private boolean sample(VulkanBoardSession view) {
        var board = view.board();
        var scene = board.scene();
        var at = step == 5 || step == 6 ? CORNER : CENTER;
        int level = step < 5 ? step % 2 : 1;
        if (scene.tile(at).elevation() != level) {
            throw new AssertionError("Wrong editor level at step " + step + ": " + scene.tile(at).elevation());
        }
        board.setGrass(false, 1);
        var ray = centerRay();
        var hit = board.picking().hit(ray);
        if (hit == null || !at.equals(hit.coords()) || hit.face() == null) {
            throw new AssertionError("Missing editor ground at step " + step + ": " + hit);
        }
        var point = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
        float expected = (1 - point.prj(camera.camera.combined).z) * .5f;
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            int count = WIDTH * HEIGHT, pixel = count / 2 + WIDTH / 2;
            int id = pixels.getInt(Integer.BYTES * (count + pixel));
            float depth = pixels.getFloat(Float.BYTES * (2 * count + pixel));
            if (id != VulkanScene.id(scene, at) || !(Math.abs(depth - expected) <= 4 * Math.ulp(1f))) {
                throw new AssertionError("Editor pick disagrees with ID " + id + " or depth " + depth
                      + " at step " + step);
            }
            if (step < 2) { depths[level] = depth; }
            if (step < 5 && (depths[level] != depth || (step > 0 && depths[1] <= depths[0]))) {
                throw new AssertionError("Editor depth did not follow the document at step " + step);
            }
        }
        if (step >= 11 && scene.tile(14, 3).waterDepth() != 2) {
            throw new AssertionError("Pool depth change did not reach the installed scene");
        }
        if (step >= 7) { compareFrames(view, board); }
        var frame = timeline.frame();
        switch (step++) {
            case 0 -> VulkanInput.editGround(source, frame, board, ray, 0);
            case 1 -> source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
            case 2 -> source.editorCommand(new Command(Action.REDO), frame.boardGeneration());
            case 3 -> VulkanInput.editGround(source, frame, board, ray, InputEvent.CTRL_DOWN_MASK);
            case 4 -> {
                camera.center(BoardGeometry.center(CORNER, 0));
                VulkanInput.editGround(source, frame, board, centerRay(), 0);
            }
            case 5 -> camera.look(BoardGeometry.center(CORNER, 0), BoardGeometry.width() / 6);
            case 6 -> {
                camera.center(BoardGeometry.center(CENTER, 0));
                VulkanInput.editGround(source, frame, board, centerRay(), 0);
            }
            // Repeat, install dense (retiring all cached images), then restore with the same CPU cache.
            case 7, 8, 9, 11 -> { }
            case 10 -> {
                shaded = null;
                edges = null;
                source.editorCommand(new Command(Action.SELECT_AT, "14,3", ""), frame.boardGeneration());
                source.editorCommand(new Command(Action.TERRAIN, "water", "2"), frame.boardGeneration());
            }
            default -> { return false; }
        }
        return true;
    }

    private void compareFrames(VulkanBoardSession view, VulkanBoardRenderer board) {
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
              VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            shaded = comparePixels(shaded, pixels, "shaded");
            board.eid(true);
            pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            edges = comparePixels(edges, pixels, "wireframe");
            board.eid(false);
        }
        if (step == 7) { editedUpload = board.uploadBytes(); }
        if (step == 8) { repeatedUpload = board.uploadBytes(); }
        if (step == 9) {
            System.out.printf("Editor sculpt %,d bytes, repeat %,d bytes, fresh %,d bytes%n",
                  editedUpload, repeatedUpload, board.uploadBytes());
            if (Math.max(editedUpload, repeatedUpload) >= board.uploadBytes()) {
                throw new AssertionError("No upload reuse");
            }
        }
    }

    private static byte[] comparePixels(byte[] previous, ByteBuffer pixels, String mode) {
        if (previous == null) {
            var captured = new byte[pixels.remaining()];
            pixels.get(0, captured);
            return captured;
        }
        if (!ByteBuffer.wrap(previous).equals(pixels)) { throw new AssertionError("Editor " + mode + " changed"); }
        return previous;
    }
}
