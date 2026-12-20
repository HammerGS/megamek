/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import megamek.common.planetaryConditions.AtmosphericTaint;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;

/** Exercise a real storm without a window, an audio device or any game-state changes. */
record VulkanStormCheck(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path) {
    static void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, Path path) throws IOException {
        var check = new VulkanStormCheck(view, readback, camera, path);
        camera.setPerspective(false);
        camera.reset(view.board().scene());
        camera.camera.zoom *= .47f;
        camera.orbit(-12, 6);
        check.strike();
        check.lighting();
    }

    private ByteBuffer frame(String name, double delta) throws IOException {
        // Advance weather while holding the vegetation and surface clocks exactly at the reference pose.
        var time = view.board().time();
        view.board().advance(delta);
        view.board().resume(time);
        var frame = VulkanBoardPreview.render(view.board(), view.target(), view.commands(), readback, 0);
        if (name != null) { VulkanBoardPreview.save(frame, path.resolve(name + ".png")); }
        return frame;
    }

    private byte[] reference(String name) throws IOException {
        var frame = frame(name, 0);
        byte[] before = new byte[frame.capacity()];
        frame.get(0, before);
        return before;
    }

    private int changes(byte[] before, ByteBuffer after, String label) {
        int pixels = view.target().width() * view.target().height();
        int changed = 0;
        for (int i = 0; i < pixels * 4; i += 4) {
            if (before[i] != after.get(i) || before[i + 1] != after.get(i + 1) || before[i + 2] != after.get(i + 2)) {
                changed++;
            }
        }
        if (!ByteBuffer.wrap(before, 4 * pixels, 8 * pixels).equals(after.slice(4 * pixels, 8 * pixels))) {
            throw new AssertionError(label + " changed picking or depth");
        }
        System.out.printf("%s changed %,d / %,d pixels%n", label, changed, pixels);
        return changed;
    }

    private void strike() throws IOException {
        var board = view.board();
        var still = new BoardAtmosphere.Settings(1, 0, 0, 2, 0, 0);
        board.atmosphere(still);
        var events = new VulkanStorm.Thunder() {
            int strikes, stops;

            @Override
            public void play(Vector3 position, float pan, float delaySeconds, float power) {
                if (position == null || !(Math.abs(pan) <= 1 && delaySeconds > 0 && power > 0)) {
                    throw new AssertionError("Missing ground strike or thunder timing");
                }
                strikes++;
            }

            @Override
            public void stop() { stops++; }
        };
        board.onThunder(events);
        frame(null, 0);
        byte[] before = reference("storm-before");
        var lightning = new BoardAtmosphere.Effects(0, 0, 0, 0, 1, 0, 0);
        board.atmosphere(new BoardAtmosphere.Settings(1, 0, 0, 2, 0, 0, lightning));
        frame(null, .18);
        frame("storm-leader", .08);
        var peak = frame("storm-impact", .04);
        int pixels = view.target().width() * view.target().height();
        int hot = 0;
        for (int i = 0; i < pixels * 4; i += 4) {
            if (Byte.toUnsignedInt(peak.get(i)) > 228 && Byte.toUnsignedInt(peak.get(i + 2)) > 248
                  && Byte.toUnsignedInt(before[i]) < 170) { hot++; }
        }
        if (changes(before, peak, "Lightning") < pixels / 2 || hot < pixels / 2000) {
            throw new AssertionError("Missing flash or hot channel: " + hot);
        }
        var held = reference(null);
        if (changes(held, frame(null, 0), "Frozen stroke") != 0) { throw new AssertionError("Unstable channel"); }
        frame("storm-echo", .3);
        frame("storm-afterglow", .22);
        board.atmosphere(still);
        int remaining = changes(before, frame(null, 0), "Lightning off");
        if (remaining != 0) { throw new AssertionError("Lingering flash on " + remaining + " pixels"); }
        if (events.strikes != 1 || events.stops != 1) { throw new AssertionError("Thunder event count"); }
        board.onThunder(null);
        camera.setPerspective(true);
        camera.orbit(24, 7);
        board.atmosphere(new BoardAtmosphere.Settings(18.6f, .9f, .16f, 2, .22f, 0,
              new BoardAtmosphere.Effects(.87f, 0, 0, 0, .88f, .6f, 25)));
        frame("storm-rain", .18);
        frame("storm-rain-impact", .13);
    }

    private void lighting() throws IOException {
        var board = view.board();
        board.atmosphere(BoardAtmosphere.DEFAULTS);
        var day = reference(null);
        check(day, "Fixed sun", new GpuAtmosphere.Options(.5f, true));
        check(day, "Shadows", options(0, .2f, 1));
        check(day, "Ambient", options(1, .7f, 1));
        check(day, "Sky contribution", options(1, .2f, 0));
        var east = panorama(true);
        var west = panorama(false);
        if (!east.upwardIrradiance().equals(west.upwardIrradiance())) { throw new AssertionError("Sky mismatch"); }
        check(day, "Imported environment", environment(east));
        check(reference(null), "Directional reflections", environment(west));
        board.tuneWeather(GpuAtmosphere.Options.DEFAULTS);
        if (changes(day, frame(null, 0), "Generated light restored") != 0) {
            throw new AssertionError("Stale environment");
        }
        board.atmosphere(new BoardAtmosphere.Settings(2, 0, 0, 2, 0, 0));
        byte[] night = reference(null);
        check(night, "Moon contrast", new GpuAtmosphere.Options(.5f, false, 0, 1, 0, 0, 0, 1));
        board.tuneWeather(GpuAtmosphere.Options.DEFAULTS);
        board.atmosphere(new BoardAtmosphere.Settings(2, 0, 0, 2, 0, 0, BoardAtmosphere.Effects.NONE,
              BoardAtmosphere.DEFAULTS.pressure(), 25, false));
        if (changes(night, frame(null, 0), "Moonlight") == 0) { throw new AssertionError("Moonlight"); }
        board.atmosphere(new BoardAtmosphere.Settings(14, 0, 0, 2, 0, 0, BoardAtmosphere.Effects.NONE,
              BoardAtmosphere.DEFAULTS.pressure(), 25, true, AtmosphericTaint.TOXIC_POISON));
        check(reference(null), "Taint", new GpuAtmosphere.Options(.5f, false, 0, 1, 0, 0, 0, .3f, 0));
        board.atmosphere(new BoardAtmosphere.Settings(10, .6f, 0, 2, .1f, 0));
        board.tuneWeather(new GpuAtmosphere.Options(0, false));
        check(reference(null), "God rays", new GpuAtmosphere.Options(2, false));
        board.tuneWeather(new GpuAtmosphere.Options(0, false, 0, 1));
        byte[] brokenCloud = reference(null);
        check(brokenCloud, "Cloud shadow minimum", new GpuAtmosphere.Options(0, false, 1, 1));
        check(brokenCloud, "Cloud shadow maximum", new GpuAtmosphere.Options(0, false, 0, 0));
        camera.setFirstPerson(true);
        camera.look(camera.azimuth() + 70, 105 - camera.tilt());
        board.atmosphere(new BoardAtmosphere.Settings(7, 0, 0, 2, 0, 0));
        board.tuneWeather(new GpuAtmosphere.Options(0, false, 0, 1, 0));
        byte[] sunrise = reference("sunrise");
        check(sunrise, "Sun glare", new GpuAtmosphere.Options(0, false, 0, 1, 1));
        frame("sunrise-glare", 0);
        check(sunrise, "Lighting sky", new GpuAtmosphere.Options(0, false, 0, 1, 0, 0, 0, .3f, 1, 0, 0, 0, 1, 1,
              1, .2f, 1, null, true));
        check(reference("lighting-sky"), "Imported panorama", new GpuAtmosphere.Options(0, false, 0, 1, 0, 0, 0,
              .3f, 1, 0, 0, 0, 1, 1, 1, .2f, 1, east, true));
    }

    /** Identical gray sky and horizon. Only the lower hemisphere swaps its red and blue halves. */
    private GpuLightingEnvironment panorama(boolean east) throws IOException {
        var input = path.resolve(east ? "east.hdr" : "west.hdr");
        try (var image = new DataOutputStream(Files.newOutputStream(input))) {
            image.writeBytes("#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n-Y 4 +X 8\n");
            for (int i = 0; i < 24; i++) { image.writeInt(0x4b4b4b80); }
            for (int x = 0; x < 8; x++) { image.writeInt((x < 4) == east ? 0xdc100c82 : 0x0c10dc82); }
        }
        return GpuLightingEnvironment.load(input);
    }

    private GpuAtmosphere.Options environment(GpuLightingEnvironment image) {
        return new GpuAtmosphere.Options(.5f, false, 0, 1, .35f, 0, 0, .3f, 1, 0,
              0, 0, 1, 1, 1, .2f, 1, image, false);
    }

    private GpuAtmosphere.Options options(float shadow, float ambient, float sky) {
        return new GpuAtmosphere.Options(.5f, false, 0, 1, .35f, 0, 0, .3f, 1, 0, 0, 0, 1, 1,
              shadow, ambient, sky, null, false);
    }

    private void check(byte[] before, String label, GpuAtmosphere.Options options) throws IOException {
        view.board().tuneWeather(options);
        if (changes(before, frame(null, 0), label) < 100) { throw new AssertionError("Inactive " + label); }
    }
}
