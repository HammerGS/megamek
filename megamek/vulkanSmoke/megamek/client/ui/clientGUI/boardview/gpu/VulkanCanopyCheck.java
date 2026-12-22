/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import megamek.common.board.BoardModelBounds;
import megamek.common.board.Coords;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Turn the sun across a cutout pine and check silhouettes at the actual tree and shrub zoom switches. */
record VulkanCanopyCheck(VulkanBoardSession view, VulkanBuffer readback) {
    private static final int SIZE = 480, BYTES = SIZE * SIZE * Integer.BYTES;
    private static final Coords ROOT = new Coords(2, 2);
    private static final String PINE = "vegetation/pine-broad";
    private static final String CUP = "fungus/cup-chalice";
    private static final BoardAtmosphere.Settings MORNING = new BoardAtmosphere.Settings(8, 0, 0, 2, 0, 0);
    private static final BoardAtmosphere.Settings AFTERNOON = new BoardAtmosphere.Settings(16, 0, 0, 2, 0, 0);

    private static final BoardAtmosphere.Settings RAIN = new BoardAtmosphere.Settings(8, 0, 0, 2, 0, 0,
          new BoardAtmosphere.Effects(1, 0, 0, 0, 0, 0, 0));

    static void verify(String device, boolean offsets) throws IOException {
        verify(device, offsets, PINE);
        verify(device, offsets, CUP);
        verify(device, offsets, "vegetation/palm");
        verify(device, offsets, "vegetation/palm-bent");
        verify(device, offsets, "vegetation/palm-compact");
        verify(device, offsets, "vegetation/palm-arching");
        verify(device, offsets, "vegetation/birch-forked-snow");
        verify(device, offsets, "vegetation/foliage-rocky");
        verify(device, offsets, "vegetation/foliage-barren");
        verify(device, offsets, "vegetation/foliage-jungle");
        verify(device, offsets, "vegetation/foliage-jungle-3");
    }

    private static void verify(String device, boolean offsets, String species) throws IOException {
        var plant = new BoardScene.Feature(species, 0, 0, 0, 1, 2, 0, BoardScene.FeatureKind.TREE);
        var ground = BoardScene.Tile.Ground.plain(0, -1, BoardScene.Surface.CONCRETE);
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 5; x++) {
            for (int y = 0; y < 5; y++) {
                var at = new Coords(x, y);
                tiles.add(new BoardScene.Tile(at, ground, at.equals(ROOT) ? List.of(plant) : List.of(),
                      BoardScene.Cover.NONE, false, false, List.of(), null, null, BoardFireSmoke.NONE, false, null));
            }
        }
        var scene = new BoardScene(0, 5, 5, tiles, List.of(), List.of(), -1, "", List.of());
        var camera = new BoardCamera();
        camera.resize(SIZE, SIZE);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.orbit(0, 55);
        camera.center(BoardGeometry.center(ROOT, 1));
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera,
              ignored -> new VulkanScene.Load(scene, camera, MORNING).build(), false, offsets, null, view -> {
                  try (var buffer = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                        VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                      new VulkanCanopyCheck(view, buffer).check(camera, plant);
                  }
                  return false;
              });
    }

    private ByteBuffer frame(BoardAtmosphere.Settings sun) {
        view.board().atmosphere(sun);
        // A camera cut at zero settles the new mesh immediately. Both lights see the same pose.
        var data = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        return data.slice(0, 3 * BYTES).order(data.order());
    }

    private void check(BoardCamera camera, BoardScene.Feature plant) throws IOException {
        view.board().setGrass(false, 1);
        // Understory width follows fitted height, even in this unrotated test placement.
        String species = plant.asset();
        float[] box = BoardModelBounds.bounds(species);
        float scale = BoardTreeCoverage.scale(plant, box[5] - box[2]) * BoardGeometry.hexScale();
        float diameter = new Vector3((box[3] - box[0]) * scale, (box[4] - box[1]) * scale,
              plant.height() * BoardGeometry.level()).len();
        if (PINE.equals(species)) { checkLight(camera, diameter); }
        if (CUP.equals(species)) { checkGlow(camera, diameter); }
        checkTransitions(camera, diameter, species);
        if ("vegetation/palm".equals(species)) { checkMulch(camera); }
    }

    /** Sample the mound above the paving and below the top of the kerb, clear of the trunk. */
    private void checkMulch(BoardCamera camera) {
        float metre = BoardRelief.metres(1);
        Vector3 root = BoardGeometry.center(ROOT, 0);
        camera.orbit(29 - camera.azimuth(), 69 - camera.tilt());
        camera.camera.zoom = 7 * metre / SIZE;
        camera.center(root);
        var image = frame(MORNING);
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, view.board().projection(), SIZE, SIZE);
        var point = new Vector3();
        int earth = 0, samples = 0;
        for (int i = 0; i < SIZE * SIZE; i++) {
            int at = i * Integer.BYTES;
            point.set(i % SIZE + .5f, i / SIZE + .5f, image.getFloat(2 * BYTES + at)).prj(inverse).sub(root);
            float edge = Math.max(Math.abs(point.x), Math.abs(point.y));
            if (edge < .7f * metre || edge > 1.1f * metre || point.z < .04f * metre || point.z > .11f * metre) {
                continue;
            }
            int red = image.get(at) & 255, green = image.get(at + 1) & 255, blue = image.get(at + 2) & 255;
            if (red > green + 6 && green > blue + 3) { earth++; }
            samples++;
        }
        if (samples < 500 || earth < samples / 2) {
            throw new AssertionError("Missing bark mulch in the tree pit, " + earth + " of " + samples + " pixels");
        }
    }

    /** The stalk stays dark while the lip and gills glow, including in the last projected view. */
    private void checkGlow(BoardCamera camera, float diameter) {
        var midnight = new BoardAtmosphere.Settings(0, 0, 0, 2, 0, 0);
        var inverse = new Matrix4();
        var point = new Vector3();
        for (int pixels : new int[] { 320, 64, 38, 21 }) {
            camera.camera.zoom = diameter / pixels;
            int stem = 0, cap = 0;
            long stalkRed = 0, capRed = 0, capGreen = 0;
            // The distant stem is only a handful of pixels wide. Sample all four sides.
            for (int angle = 0; angle < 360; angle += 90) {
                camera.orbit(angle - camera.azimuth(), 0);
                var image = frame(midnight);
                VulkanCamera.pixelToWorld(inverse, view.board().projection(), SIZE, SIZE);
                for (int p = 0; p < SIZE * SIZE; p++) {
                    int i = p * Integer.BYTES;
                    float depth = image.getFloat(2 * BYTES + i);
                    if (depth <= 0) { continue; }
                    point.set(p % SIZE + .5f, p / SIZE + .5f, depth).prj(inverse);
                    float height = point.z / BoardGeometry.level();
                    int red = image.get(i) & 255;
                    if (height > 1.55f) {
                        cap++;
                        capRed += red;
                        capGreen += image.get(i + 1) & 255;
                    } else if (height > .55f && height < .95f) {
                        stem++;
                        stalkRed += red;
                    }
                }
            }
            double rim = (double) capRed / Math.max(cap, 1);
            double stalk = (double) stalkRed / Math.max(stem, 1);
            if (cap == 0 || stem == 0 || rim < stalk + 30 || capRed <= capGreen + 30L * cap) {
                throw new AssertionError("Lost fungal glow at " + pixels + " px, cap " + rim + ", stem " + stalk);
            }
        }
    }

    private void checkLight(BoardCamera camera, float diameter) throws IOException {
        var path = Path.of("captures", view.gpu().name().replaceAll("[^A-Za-z0-9-]+", "-"));
        Files.createDirectories(path);
        var reference = ByteBuffer.allocate(3 * BYTES);
        var options = view.board().switches();
        var alternate = options.with(BoardSwitch.AMBIENT_OCCLUSION, !options.on(BoardSwitch.AMBIENT_OCCLUSION));
        double near = 0;
        int[] sizes = { 320, 64, 38, 21 };
        for (int level = 0; level < sizes.length; level++) {
            int pixels = sizes[level];
            if (TreeLod.level(pixels, 0) != level) { throw new AssertionError("Wrong canopy scale for LOD" + level); }
            camera.camera.zoom = diameter / pixels;
            camera.update();
            var morning = frame(MORNING);
            if (view.board().drawsImpostors() != (level == TreeLod.IMPOSTOR)) {
                throw new AssertionError("Incorrect pine representation at LOD" + level);
            }
            reference.order(morning.order()).put(0, morning, 0, 3 * BYTES);
            VulkanBoardPreview.save(reference, path.resolve("pine-lod" + level + ".png"), SIZE, SIZE);
            int count = measure(level, reference, AFTERNOON);
            measure(level, reference, RAIN);
            // Reusing camera depth must admit the same nearest samples, including the impostor's per-texel depth.
            view.board().switches(alternate);
            if (!reference.slice(BYTES, 2 * BYTES).equals(frame(MORNING).slice(BYTES, 2 * BYTES))) {
                throw new AssertionError("Occlusion changed canopy depth or IDs at LOD" + level);
            }
            view.board().switches(options);
            if (!reference.equals(frame(MORNING))) {
                throw new AssertionError("Canopy replay diverged at LOD" + level);
            }
            double coverage = (double) count / (pixels * pixels);
            if (level == 0) { near = coverage; }
            if (coverage < .6 * near || coverage > 1.6 * near) {
                throw new AssertionError("Pine crown coverage at LOD" + level + " relative to near " + coverage / near);
            }
        }
    }

    /** Straddle each outward LOD switch including hysteresis. Average out individual edge pixels. */
    private void checkTransitions(BoardCamera camera, float diameter, String species) {
        float[] thresholds = TreeLod.pixels(species);
        for (int level = 0; level < TreeLod.IMPOSTOR; level++) {
            float threshold = thresholds[level] * (1 - TreeLod.HYSTERESIS);
            int before = 0, after = 0;
            for (int bearing = 0; bearing < 360; bearing += 45) {
                camera.orbit(bearing - camera.azimuth(), 0);
                before += crown(camera, diameter, threshold + .1f, level);
                after += crown(camera, diameter, threshold - .1f, level + 1);
            }
            double ratio = (double) after / Math.max(1, before);
            System.out.printf("%s LOD%d to LOD%d, %d to %d pixels across eight bearings%n",
                  species, level, level + 1, before, after);
            if (before == 0 || ratio < .8 || ratio > 1.2) {
                throw new AssertionError(species + " coverage jumped after LOD" + level + " by " + ratio);
            }
        }
    }

    private int crown(BoardCamera camera, float diameter, float pixels, int level) {
        camera.camera.zoom = diameter / pixels;
        camera.update();
        var sample = frame(MORNING);
        if (view.board().drawsImpostors() != (level == TreeLod.IMPOSTOR)) {
            throw new AssertionError("Missed foliage switch at " + pixels);
        }
        return measure(level, sample, null);
    }

    private int measure(int level, ByteBuffer morning, BoardAtmosphere.Settings light) {
        ByteBuffer changed = light == null ? null : frame(light);
        boolean rain = RAIN.equals(light);
        if (changed != null && !morning.slice(BYTES, 2 * BYTES).equals(changed.slice(BYTES, 2 * BYTES))) {
            throw new AssertionError("Relighting changed canopy depth or IDs at LOD" + level);
        }
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, view.board().projection(), SIZE, SIZE);
        var point = new Vector3();
        int owner = VulkanScene.id(view.board().scene(), ROOT);
        int[] values = changed == null || rain ? null : new int[SIZE * SIZE];
        int count = 0, brighter = 0, darker = 0;
        for (int p = 0; p < SIZE * SIZE; p++) {
            int i = p * Integer.BYTES;
            float depth = morning.getFloat(2 * BYTES + i);
            // Only the tree rises above the concrete. Exclude its foot and the cast shadow.
            if (depth <= 0) { continue; }
            point.set(p % SIZE + .5f, p / SIZE + .5f, depth).prj(inverse);
            if (point.z < .5f * BoardGeometry.level()) { continue; }
            if (morning.getInt(BYTES + i) != owner) { throw new AssertionError("Tree lost its owner at LOD" + level); }
            if (changed == null) {
                count++;
                continue;
            }
            int value = luma(morning, i);
            if (values != null) { values[count] = value; }
            count++;
            int delta = luma(changed, i) - value;
            if (delta > 1) { brighter++; }
            if (delta < -1) { darker++; }
        }
        if (changed == null) { return count; }
        if (rain) {
            System.out.printf("Wet pine LOD%d, %d brighter and %d darker of %d%n", level, brighter, darker, count);
            // A dry crown can brighten in the rain from changes in sky light alone.
            if (darker <= count / 5) { throw new AssertionError("Dry crown in rain at LOD" + level); }
            return count;
        }
        if (count < 24) { throw new AssertionError("Missing pine crown at LOD" + level); }
        Arrays.sort(values, 0, count);
        int low = values[count / 10], high = values[9 * count / 10];
        System.out.printf("Pine LOD%d, %d samples, luma p10/50/90 %d/%d/%d, %d brighter and %d darker%n",
              level, count, low, values[count / 2], high, brighter, darker);
        // Opposing changes above quantization noise distinguish directional shading from a global exposure shift.
        if (high - low < 12 || Math.min(brighter, darker) <= count / 12) {
            throw new AssertionError("Flat pine lighting at LOD" + level);
        }
        return count;
    }

    private static int luma(ByteBuffer rgba, int at) {
        return (54 * (rgba.get(at) & 255) + 183 * (rgba.get(at + 1) & 255) + 19 * (rgba.get(at + 2) & 255)) >> 8;
    }
}
