/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.io.IOException;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;

import megamek.common.board.Coords;
import megamek.common.units.Terrains;
import megamek.server.SmokeCloud;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Check the air above a reservoir, cloud shadows and wind-driven fire and smoke over dry ground. */
final class VulkanWeatherCheck {
    static final BoardAtmosphere.Settings CLOUDS = new BoardAtmosphere.Settings(13, .6f, 0, 2, 0, 0,
          new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 1, 90));
    private static final Coords CENTER = new Coords(4, 4);
    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int COUNT = WIDTH * HEIGHT;

    private VulkanWeatherCheck() { }

    static void verify(String device) throws IOException {
        var reservoir = field(20, false);
        var lakes = List.of(field(16, false), reservoir, reservoir).iterator();
        var beforeReload = new int[1][];
        var dry = field(-1, false);
        var burning = field(-1, true);
        var lights = VulkanLightingCheck.field();
        var fields = List.of(dry, burning, dry, lights).iterator();
        var columns = List.of(dry, burning).iterator();
        var reference = new int[2][];
        var classicReference = new int[2][];
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, camera, ignored -> {
            boolean classic = !lakes.hasNext() && !fields.hasNext();
            var scene = lakes.hasNext() ? lakes.next() : classic ? columns.next() : fields.next();
            // Build the dry revisions at the same terrain LOD after the previous angled view.
            if (!scene.tile(CENTER).liquid().present()) { camera.setPerspective(false); }
            camera.setIsometric(false);
            camera.fit(scene);
            camera.center(BoardGeometry.center(CENTER, scene.tile(CENTER).elevation()));
            var atmosphere = BoardAtmosphere.DEFAULTS;
            return new VulkanScene.Load(BoardScene.Landscape.of(scene, atmosphere, null), camera, atmosphere,
                  null, false, BoardSwitches.BASE, classic).build();
        }, false, false, null, view -> {
            try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(),
                  VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
                if (view.board().scene() == lights) {
                    VulkanLightingCheck.verify(view, readback);
                    return columns.hasNext();
                }
                if (!view.board().scene().tile(CENTER).liquid().present()) {
                    checkPlumes(view, readback, camera, view.board().picking().classic() ? classicReference : reference);
                    return fields.hasNext() || columns.hasNext();
                }
                if (beforeReload[0] != null) {
                    view.board().atmosphere(wind(90));
                    if (!Arrays.equals(beforeReload[0], sample(view, readback, 64, 64))) {
                        throw new AssertionError("Water drift jumped on terrain reload after a wind turn");
                    }
                    System.out.println("Verified continuous water drift across terrain reload");
                    checkCloseWeather(view, readback, camera);
                    checkWeatherZoom(view, readback, camera);
                    // Fly inside the storm so the foreground particles wrap around the eye.
                    camera.setPerspective(true);
                    camera.setIsometric(true);
                    camera.camera.zoom = .18f;
                    camera.center(BoardGeometry.center(CENTER, 12));
                    checkWeatherZoom(view, readback, camera);
                    return true;
                }
                var clear = frame(view, readback, BoardAtmosphere.DEFAULTS, 0);
                var inverse = new Matrix4();
                VulkanCamera.pixelToWorld(inverse, view.board().projection(), WIDTH, HEIGHT);
                float depth = Float.intBitsToFloat(clear[2 * COUNT + COUNT / 2 + WIDTH / 2]);
                float z = new Vector3(WIDTH / 2f + .5f, HEIGHT / 2f + .5f, depth).prj(inverse).z;
                float water = BoardGeometry.waterZ(view.board().scene().tile(CENTER));
                if (Math.abs(z - water) > 1 || !Float.isFinite(z)) {
                    throw new AssertionError("Expected surface at " + water + ", found " + z);
                }
                for (boolean sand : new boolean[] { true, false }) {
                    String name = sand ? "Sand" : "Fog";
                    var effects = new BoardAtmosphere.Effects(0, 0, 0, sand ? 1 : 0, 0, 0, 0);
                    int[] low = null;
                    for (int height : new int[] { 1, 2, 8 }) {
                        var settings = new BoardAtmosphere.Settings(13, 0, sand ? 0 : 1, height, 0, 0, effects);
                        var pixels = frame(view, readback, settings, 0);
                        checkGeometry(clear, pixels);
                        if (height == 1) {
                            low = pixels;
                        } else if (changed(low, pixels) != (height == 8)) {
                            throw new AssertionError(name + " crossed waterline incorrectly at height " + height);
                        }
                    }
                }
                for (var kind : GpuWeatherParticles.Kind.values()) {
                    var weather = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, precipitation(kind, .5f));
                    var first = frame(view, readback, weather, 0);
                    var later = frame(view, readback, weather, .2f);
                    checkGeometry(clear, first);
                    checkGeometry(clear, later);
                    if (Arrays.equals(first, later)) { throw new AssertionError("Missing precipitation " + kind); }
                }
                checkClouds(view, readback, clear);
                if (!Arrays.equals(clear, frame(view, readback, BoardAtmosphere.DEFAULTS, 0))) {
                    throw new AssertionError("Clear weather did not restore scene");
                }
                System.out.printf("Verified fog, sand, precipitation and surface depth at z=%.2f%n", z);
                if (view.board().scene() == reservoir) {
                    checkWaves(view, readback, clear);
                    // Changing the wind late in the session must survive replacing the terrain mesh.
                    view.board().atmosphere(wind(90));
                    sample(view, readback, 32, 32);
                    beforeReload[0] = sample(view, readback, 64, 64);
                }
            }
            return fields.hasNext();
        });
    }

    /** Reinstall the same dry map before and after a fire. Keep ground animation frozen while the air moves. */
    private static void checkPlumes(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera,
          int[][] reference) {
        var board = view.board();
        var scene = board.scene();
        for (int i = 0; i < reference.length; i++) {
            camera.setPerspective(i == 1);
            camera.setIsometric(i == 1);
            camera.camera.zoom = BoardGeometry.width() / 84;
            camera.center(BoardGeometry.center(CENTER, 0));
            var first = frame(view, readback, wind(90), 0);
            if (!scene.tile(CENTER).fireSmoke().present()) {
                if (reference[i] == null) { reference[i] = first; }
                else if (!Arrays.equals(reference[i], first)) {
                    throw new AssertionError("Unexpected plumes or firelight on clear terrain");
                }
                continue;
            }
            var clear = reference[i];
            checkGeometry(clear, first);
            if (board.picking().classic()) {
                // Classic depicts the flames in the tiles. Their light reaches neighbouring ground without a plume.
                if (board.combatDraws() != 0) { throw new AssertionError("Unexpected plumes on Classic tiles"); }
                int adjacent = VulkanScene.id(scene, new Coords(4, 5));
                int warm = 0;
                for (int p = 0; p < COUNT; p++) {
                    if (first[p + COUNT] == adjacent && (first[p] & 255) > (clear[p] & 255) + 1) { warm++; }
                }
                if (warm < 64) { throw new AssertionError("Classic fire cast too little light: " + warm); }
                System.out.printf("Verified Classic firelight on %d neighbouring pixels without plumes%n", warm);
                continue;
            }
            for (int step = 0; step < 20; step++) { board.advance(.1); }
            var east = sample(view, readback, 0, 0);
            checkGeometry(clear, east);
            if (!changed(first, east)) { throw new AssertionError("Smoke did not move at its source"); }
            // The weather clock may keep running while the player pauses the action timeline.
            board.advance(.1, 0);
            if (!Arrays.equals(east, sample(view, readback, 0, 0))) {
                throw new AssertionError("Smoke or flames moved during pause");
            }
            board.atmosphere(wind(270));
            for (int step = 0; step < 20; step++) { board.advance(.1); }
            var west = sample(view, readback, 0, 0);
            checkGeometry(clear, west);
            double drift = plumeCenter(clear, east) - plumeCenter(clear, west);
            if (drift < 3) { throw new AssertionError("Plumes did not follow the wind reversal: " + drift); }
            var pick = board.pick(WIDTH / 2, HEIGHT / 2, WIDTH, HEIGHT);
            if (pick == null || !CENTER.equals(pick.coords())) { throw new AssertionError("Smoke obscured picking"); }
            System.out.printf("Verified %s fire, smoke, pause and %.1f px wind response%n",
                  i == 0 ? "overhead" : "isometric", drift);
        }
    }

    private static BoardAtmosphere.Settings wind(float degrees) {
        return new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 1, degrees));
    }

    /** Both views project east to the right. Ignore single-code differences at the edges of the volume. */
    private static double plumeCenter(int[] clear, int[] smoky) {
        int coverage = 0, sum = 0, embers = 0;
        for (int p = 0; p < COUNT; p++) {
            int red = (smoky[p] & 255) - (clear[p] & 255);
            int green = ((smoky[p] >>> 8) & 255) - ((clear[p] >>> 8) & 255);
            if (red - green > 32 && red > 12) { embers++; }
            if (Math.abs(red) + Math.abs(green) > 4) {
                sum += p % WIDTH;
                coverage++;
            }
        }
        if (coverage < 256 || embers < 8) {
            throw new AssertionError("Expected smoke and fire, got " + coverage + " changed pixels and "
                  + embers + " hot pixels");
        }
        return (double) sum / coverage;
    }

    private static BoardAtmosphere.Effects precipitation(GpuWeatherParticles.Kind kind, float wind) {
        return new BoardAtmosphere.Effects(kind == GpuWeatherParticles.Kind.RAIN ? 1 : 0,
              kind == GpuWeatherParticles.Kind.SNOW ? 1 : 0, kind == GpuWeatherParticles.Kind.HAIL ? 1 : 0,
              0, 0, wind, 45);
    }

    /** Hold the water clock fixed and suppress liquid wetness to isolate the airborne particles. */
    private static void checkCloseWeather(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera) {
        camera.camera.zoom = .06f;
        camera.center(BoardGeometry.center(CENTER, 12));
        var daylight = BoardAtmosphere.DEFAULTS;
        var clear = frame(view, readback, daylight, 0);
        for (var kind : GpuWeatherParticles.Kind.values()) {
            var weather = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, precipitation(kind, 0),
                  daylight.pressure(), 0);
            var pixels = frame(view, readback, weather, 0);
            checkGeometry(clear, pixels);
            int covered = 0;
            for (int i = 0; i < COUNT; i++) {
                if (clear[i] != pixels[i]) { covered++; }
            }
            if (covered < 100 || covered > COUNT / 4) {
                throw new AssertionError("Close-up precipitation " + kind + " covered " + covered + "/" + COUNT);
            }
            System.out.printf("Verified close-up %s covers %d/%d pixels%n", kind, covered, COUNT);
            var later = frame(view, readback, weather, 3);
            checkGeometry(clear, later);
            checkCalmPrecipitation(kind, clear, pixels, later, covered);
        }
    }

    /** A subpixel zoom must not re-wrap ten minutes of accumulated wind across the view. */
    private static void checkWeatherZoom(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera) {
        float zoom = camera.camera.zoom;
        var pressure = BoardAtmosphere.DEFAULTS.pressure();
        var air = new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .65f, 45);
        var clear = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, air, pressure, 0);
        for (var kind : GpuWeatherParticles.Kind.values()) {
            var storm = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, precipitation(kind, .65f), pressure, 0);
            frame(view, readback, storm, 0);
            var before = frame(view, readback, clear, 600);
            var first = frame(view, readback, storm, 600);
            camera.camera.zoom = zoom * 1.001f;
            camera.update();
            var after = frame(view, readback, clear, 600);
            var second = frame(view, readback, storm, 600);
            checkGeometry(before, first);
            checkGeometry(after, second);
            int covered = 0, retained = 0;
            for (int i = 0; i < COUNT; i++) {
                if (first[i] == before[i]) { continue; }
                covered++;
                if (second[i] != after[i]) { retained++; }
            }
            System.out.printf("%s %s retained %d/%d pixels after a subpixel zoom at 600 seconds%n",
                  camera.perspective() ? "Perspective" : "Overhead", kind, retained, covered);
            if (covered < 100 || retained < covered * .7) {
                throw new AssertionError(kind + " moved with the camera after sustained wind");
            }
            camera.camera.zoom = zoom;
            camera.update();
            // Render the same clear/storm pair at each zoom. Consecutive storm frames deliberately
            // reuse the previous zoom's water reflection, which can change pixels below the particles.
            if (!Arrays.equals(before, frame(view, readback, clear, 600))) {
                throw new AssertionError("Clear weather did not return to the original pose before " + kind);
            }
            if (!Arrays.equals(first, frame(view, readback, storm, 600))) {
                throw new AssertionError(kind + " did not return to the original pose");
            }
            // Wind changes rain streak angles. Ice orientation depends on the particle clock alone.
            var still = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, precipitation(kind, 0), pressure, 0);
            var stopped = frame(view, readback, still, 600);
            if (kind != GpuWeatherParticles.Kind.RAIN && !Arrays.equals(first, stopped)) {
                throw new AssertionError(kind + " moved when wind stopped on pause at pixel " + Arrays.mismatch(first, stopped));
            }
            if (!Arrays.equals(first, frame(view, readback, storm, 600))) {
                throw new AssertionError(kind + " moved when wind resumed on pause");
            }
        }
    }

    /** Even looking along the fall, ice must drift or recycle instead of leaving fixed dots on the screen. */
    private static void checkCalmPrecipitation(GpuWeatherParticles.Kind kind, int[] clear, int[] first, int[] later,
          int covered) {
        int sides = 0, tops = 0, repeated = 0;
        for (int i = WIDTH; i < COUNT; i++) {
            if (i % WIDTH == 0 || first[i] == clear[i]) { continue; }
            if (first[i - 1] == clear[i - 1]) { sides++; }
            if (first[i - WIDTH] == clear[i - WIDTH]) { tops++; }
            if (later[i] != clear[i]) { repeated++; }
        }
        System.out.printf("Windless %s has %d side and %d top edges, %d/%d repeated pixels%n",
              kind, sides, tops, repeated, covered);
        if (repeated > covered / 4) {
            throw new AssertionError("Overhead " + kind + " repeats the same paths");
        }
        if (kind == GpuWeatherParticles.Kind.RAIN && Math.abs(sides - tops) > .2 * Math.max(sides, tops)) {
            throw new AssertionError("Overhead rain is directional");
        }
    }

    /** Advance the wind while keeping both surface animation clocks frozen. A global dimmer cannot
     * uncover one part of the shore while shading another. */
    private static void checkClouds(VulkanBoardSession view, VulkanBuffer readback, int[] clear) {
        var first = frame(view, readback, CLOUDS, 0);
        for (int step = 0; step < 40; step++) { view.board().advance(.1); }
        var later = frame(view, readback, CLOUDS, 0);
        checkGeometry(clear, first);
        checkGeometry(clear, later);
        if (!Arrays.equals(later, frame(view, readback, CLOUDS, 0))) {
            throw new AssertionError("Cloud shadows changed at a fixed clock");
        }

        var wet = waterIds(view.board().scene());
        int sun = 0, shade = 0, water = 0;
        for (int p = 0; p < COUNT; p++) {
            int owner = first[COUNT + p];
            if (owner == 0) { continue; }
            // Green is common to the sand and water. Ignore single-code rounding differences.
            int change = ((later[p] >>> 8) & 255) - ((first[p] >>> 8) & 255);
            if (Math.abs(change) < 2) { continue; }
            if (wet.get(owner)) { water++; }
            else if (change > 0) { sun++; }
            else { shade++; }
        }
        System.out.printf("Cloud motion brightened %d and shaded %d dry pixels, changed %d water pixels%n",
              sun, shade, water);
        if (sun < 32 || shade < 32 || water < 32) {
            throw new AssertionError("Expected moving cloud shadows on both sand and water");
        }
    }

    private static BitSet waterIds(BoardScene scene) {
        var wet = new BitSet();
        for (var tile : scene.tiles()) {
            if (tile.liquid().present()) { wet.set(VulkanScene.id(scene, tile.coords())); }
        }
        return wet;
    }

    /** Freeze the liquid clock, then advance the whole swash while the rest of the scene stays still. */
    private static void checkShore(VulkanBoardSession view, VulkanBuffer readback, int[] first, float phase) {
        var held = sample(view, readback, 1.7f, phase);
        checkGeometry(first, held);
        var later = waveFrame(view, readback, first, phase + 1.7f);
        if (!Arrays.equals(later, sample(view, readback, 0, phase + 1.7f))) {
            throw new AssertionError("Wet shore changed while paused");
        }
        var inverse = new Matrix4();
        VulkanCamera.pixelToWorld(inverse, view.board().projection(), WIDTH, HEIGHT);
        float line = BoardGeometry.waterZ(view.board().scene().tile(CENTER));
        var point = new Vector3();
        int wet = 0;
        for (int p = 0; p < COUNT; p++) {
            if (first[COUNT + p] == 0 || first[2 * COUNT + p] != later[2 * COUNT + p]) { continue; }
            float depth = Float.intBitsToFloat(first[2 * COUNT + p]);
            float above = point.set(p % WIDTH + .5f, p / WIDTH + .5f, depth).prj(inverse).z - line;
            // The sand meets dry ground one hex-scale unit above the pool. A moving wash that
            // still has strong contrast up there leaves a hard outline where the bank mesh ends.
            if (above >= .95f * BoardGeometry.hexScale()
                  && Math.abs(((later[p] >>> 8) & 255) - ((first[p] >>> 8) & 255)) > 4) {
                throw new AssertionError("The wet edge reached the outer edge of the sand bank");
            }
            if (above > BoardRelief.metres(.02f) && above < BoardRelief.metres(1.5f)) {
                if (first[p] != held[p]) { throw new AssertionError("Wet sand advanced with the sea frozen"); }
                if (first[p] != later[p]) { wet++; }
            }
        }
        if (wet < 8) { throw new AssertionError("No moving wet edge above the waterline"); }
        System.out.printf("Verified %d bank pixels tracking liquid time with stable picks and bank depth%n", wet);
        checkFoam(view, readback, later, phase + 1.7f);
    }

    /** Reach the same breaking wave by continuous playback and by a seek with no preceding backwash. */
    private static void checkFoam(VulkanBoardSession view, VulkanBuffer readback, int[] fresh, float end) {
        for (int step = 16; step > 0; step--) {
            sample(view, readback, 0, end - step * .2f);
        }
        var carried = sample(view, readback, 0, end);
        checkGeometry(fresh, carried);
        if (!Arrays.equals(carried, sample(view, readback, 0, end))) {
            throw new AssertionError("Foam drifted while paused");
        }
        var water = waterIds(view.board().scene());
        int brighter = 0;
        for (int p = 0; p < COUNT; p++) {
            if (water.get(carried[COUNT + p]) && (carried[p] & 255) > (fresh[p] & 255) + 4) { brighter++; }
        }
        if (brighter < 8) { throw new AssertionError("No persistent foam between breakers"); }
        sample(view, readback, 0, end - 1);
        if (!Arrays.equals(fresh, sample(view, readback, 0, end))) {
            throw new AssertionError("Foam survived a liquid clock reset");
        }
        System.out.printf("Verified %d bright foam pixels retained on a still basin, pause and rewind%n", brighter);
    }

    /** Compare the turning sea with both settled winds at the same wave phase, independent of the sky clock. */
    private static void checkWaves(VulkanBoardSession view, VulkanBuffer readback, int[] clear) {
        float phase = GpuOcean.TRANSITION_SECONDS / 2;
        int[] settled = clear;
        int[] moving = waveFrame(view, readback, clear, phase);
        if (!changed(clear, moving) || !Arrays.equals(clear, waveFrame(view, readback, clear, 0))) {
            throw new AssertionError("Calm ripples must move and replay exactly");
        }
        var normal = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, .4f, 35));
        var strong = new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0,
              new BoardAtmosphere.Effects(0, 0, 0, 0, 0, 1, 120));
        var calm = BoardAtmosphere.DEFAULTS;
        for (var sky : List.of(normal, strong, calm)) {
            float wind = sky.effects().wind();
            view.board().atmosphere(sky);
            if (changed(settled, waveFrame(view, readback, clear, 0))) {
                throw new AssertionError("Waves snapped when wind changed to " + wind);
            }
            var halfway = waveFrame(view, readback, clear, phase);
            if (!Arrays.equals(settled, waveFrame(view, readback, clear, 0))
                  || !Arrays.equals(halfway, waveFrame(view, readback, clear, phase))) {
                throw new AssertionError("Wind turn did not replay at " + wind);
            }
            waveFrame(view, readback, clear, GpuOcean.TRANSITION_SECONDS);
            settled = waveFrame(view, readback, clear, 0);
            var next = waveFrame(view, readback, clear, phase);
            if (sky == strong && Arrays.equals(settled, 2 * COUNT, settled.length, next, 2 * COUNT, next.length)) {
                throw new AssertionError("Wind moved the surface shading but left the reservoir flat");
            }
            if (sky == strong) { checkShore(view, readback, next, phase); }
            if (!changed(moving, halfway) || !changed(halfway, next) || !changed(moving, next)) {
                throw new AssertionError("Missing wave transition to wind " + wind);
            }
            if (!changed(settled, next) || !Arrays.equals(settled, waveFrame(view, readback, clear, 0))) {
                throw new AssertionError("Missing or unstable waves at wind " + wind);
            }
            moving = next;
        }
        if (!Arrays.equals(clear, settled)) { throw new AssertionError("Calm sea did not return"); }
        // Interrupt a turn at a nonzero phase. The new target must start from the mixture on screen.
        view.board().atmosphere(strong);
        waveFrame(view, readback, clear, 0);
        var turning = waveFrame(view, readback, clear, phase);
        view.board().atmosphere(normal);
        if (changed(turning, waveFrame(view, readback, clear, phase))) {
            throw new AssertionError("Wind retarget snapped during a turn");
        }
        waveFrame(view, readback, clear, phase + GpuOcean.TRANSITION_SECONDS);
        if (!changed(turning, waveFrame(view, readback, clear, phase))) {
            throw new AssertionError("Wind retarget froze the waves");
        }

        // Hold the reservoir geometry fixed to test wave shutdown and reseeding in isolation.
        view.board().atmosphere(new BoardAtmosphere.Settings(13, 0, 0, 2, 0, 0, calm.effects(), calm.pressure(),
              calm.temperature(), calm.moonlight(), calm.taint(), 0));
        var still = waveFrame(view, readback, clear, 0);
        var later = waveFrame(view, readback, clear, phase);
        if (changed(still, later) || !Arrays.equals(still, 2 * COUNT, still.length, later, 2 * COUNT, later.length)) {
            throw new AssertionError("Reservoir waves persisted without gravity");
        }
        view.board().atmosphere(calm);
        if (!Arrays.equals(clear, waveFrame(view, readback, clear, 0))) {
            throw new AssertionError("Restoring gravity did not reseed calm water");
        }
        System.out.println("Verified wind transitions, retarget, replay, zero gravity, depth and water picks");
    }

    private static int[] waveFrame(VulkanBoardSession view, VulkanBuffer readback, int[] clear, float seconds) {
        var pixels = sample(view, readback, 0, seconds);
        // Straight down, the moving surface may change depth only inside the reservoir.
        if (!Arrays.equals(clear, COUNT, 2 * COUNT, pixels, COUNT, 2 * COUNT)) {
            throw new AssertionError("Waves moved the reservoir outline");
        }
        var wet = waterIds(view.board().scene());
        for (int p = 0; p < COUNT; p++) {
            if (pixels[2 * COUNT + p] == clear[2 * COUNT + p]) { continue; }
            float depth = Float.intBitsToFloat(pixels[2 * COUNT + p]);
            if (!wet.get(pixels[COUNT + p]) || !(depth > 0 && depth <= 1)) {
                throw new AssertionError("Invalid wave depth at " + p);
            }
        }
        var hit = view.board().pick(WIDTH / 2, HEIGHT / 2, WIDTH, HEIGHT);
        if (hit == null || hit.face() != null || !CENTER.equals(hit.coords())
              || pixels[COUNT + COUNT / 2 + WIDTH / 2] != VulkanScene.id(view.board().scene(), CENTER)) {
            throw new AssertionError("Lost reservoir pick at wave time " + seconds);
        }
        return pixels;
    }

    private static int[] frame(VulkanBoardSession view, VulkanBuffer readback, BoardAtmosphere.Settings settings,
          float seconds) {
        view.board().atmosphere(settings);
        return sample(view, readback, seconds, 0);
    }

    private static int[] sample(VulkanBoardSession view, VulkanBuffer readback, float seconds, float liquidSeconds) {
        var pixels = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, seconds,
              liquidSeconds);
        var result = new int[3 * COUNT];
        pixels.order(ByteOrder.nativeOrder()).asIntBuffer().get(result);
        return result;
    }

    private static boolean changed(int[] a, int[] b) {
        for (int y = HEIGHT / 2 - 16; y < HEIGHT / 2 + 16; y++) {
            int i = y * WIDTH + WIDTH / 2 - 16;
            if (!Arrays.equals(a, i, i + 32, b, i, i + 32)) { return true; }
        }
        return false;
    }

    private static void checkGeometry(int[] a, int[] b) {
        if (!Arrays.equals(a, COUNT, a.length, b, COUNT, b.length)) {
            throw new AssertionError("Weather changed picking or depth");
        }
    }

    private static BoardScene field(int depth, boolean burning) {
        var tiles = new ArrayList<BoardScene.Tile>();
        for (int x = 0; x < 9; x++) {
            for (int y = 0; y < 9; y++) {
                var at = new Coords(x, y);
                int distance = at.distance(CENTER);
                var ground = BoardScene.Tile.Ground.plain(depth >= 0 && distance <= 3 ? 12 : 0,
                      distance <= 2 ? depth : -1, BoardScene.Surface.SAND);
                var effect = BoardFireSmoke.NONE;
                if (burning && at.equals(CENTER)) { effect = new BoardFireSmoke(0, SmokeCloud.SMOKE_HEAVY); }
                if (burning && x == 4 && y == 6) {
                    effect = new BoardFireSmoke(Terrains.FIRE_LVL_NORMAL, SmokeCloud.SMOKE_NONE);
                }
                // Keep the weather receiver free of swaying shrubs. The whole depth and ID images must match.
                tiles.add(new BoardScene.Tile(at, ground, List.of(), BoardScene.Cover.NONE, true, false,
                      List.of(), null, null, effect, false, null));
            }
        }
        return new BoardScene(0, 9, 9, tiles, List.of(), List.of(), -1, "", List.of());
    }
}
