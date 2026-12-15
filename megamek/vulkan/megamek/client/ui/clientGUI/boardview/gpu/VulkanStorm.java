/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;
import static org.megamek.render.vulkan.VulkanEffects.Style.GLOW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Random;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanEffects;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanTarget;
import org.megamek.render.vulkan.VulkanVolumes;

/** A stepped leader finds the ground. The return strokes follow the same world-space channel. */
final class VulkanStorm implements AutoCloseable {
    /** Optional audio hook. Delay is relative to this event. Sheet lightning has no ground position. */
    @FunctionalInterface
    interface Thunder {
        void play(Vector3 position, float pan, float delaySeconds, float power);
        default void stop() { }
    }

    private static final float LEADER = .115f;
    private static final float FADE = 1.2f;
    private static final int STRIDE = 32; // One VulkanEffects quad.
    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanEffects bolts;
    private Thunder thunder;
    private boolean pending;
    private final Random random;
    private final Vector3 foot = new Vector3();
    private final Vector3 source = new Vector3(), screen = new Vector3();
    private final Matrix4 inverse = new Matrix4();
    private final float[] light = new float[32];
    private VulkanComposite flash;
    private float[] segments;
    private int count;
    private float age = FADE, wait = .18f, strength, echo, span;

    VulkanStorm(VulkanDevice gpu, long cache, VulkanVolumes volumes, boolean live) {
        this.gpu = gpu;
        this.cache = cache;
        bolts = new VulkanEffects(gpu, volumes);
        random = live ? new Random() : new Random(0x51a7c10dL);
    }

    void onThunder(Thunder listener) {
        if (listener != thunder) {
            stopThunder();
            thunder = listener;
        }
    }

    private void stopThunder() {
        if (pending) {
            pending = false;
            thunder.stop();
        }
    }

    void advance(float elapsed) {
        age += elapsed;
        wait -= elapsed;
    }

    private void prepare(VulkanTarget target) {
        if (flash != null) { return; }
        try {
            bolts.prepareQuad(GLOW, cache, target, shader("lightning.vert"), shader("lightning.frag"));
            flash = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("storm-light.frag"));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    void update(VulkanTarget target, BoardCamera board, VulkanScene.Picking picking, float intensity) {
        if (intensity <= 0) {
            wait = .18f;
            age = FADE;
            stopThunder();
            return;
        }
        if (wait <= 0) {
            age = Math.min(-wait, .06f);
            strike(board, target, picking, intensity);
            wait = (3.8f + random.nextFloat() * 3.6f) / (.24f + .76f * intensity);
        }
        if (age >= FADE) { return; }
        prepare(target);
        float impact = age - LEADER;
        float power = strength * intensity;
        float leader = Math.min(1, age / LEADER);
        float first = impact < 0 ? 0 : (float) Math.exp(-impact * 9);
        float second = impact < echo ? 0 : (float) Math.exp(-(impact - echo) * 12);
        float discharge = first + .62f * second;
        float sheet = impact < 0 ? .09f * leader : .68f * discharge + .32f * (float) Math.exp(-impact * 3.8f);
        light[16] = foot.x;
        light[17] = foot.y;
        light[18] = foot.z;
        light[19] = Math.max(1, span);
        light[20] = power * sheet;
        light[21] = impact;
        light[22] = power * discharge;
        light[23] = count == 0 ? 0 : 1;
        screen.set(foot).lerp(source, .48f).prj(board.camera.combined);
        light[24] = count == 0 ? .5f : .5f + .5f * screen.x;
        light[25] = count == 0 ? .2f : Math.max(.01f, .5f - .5f * screen.y);
        light[26] = strength * 40;
        if (count == 0 || impact > .83f) { return; }
        float arc = (float) Math.sqrt(power) * (impact < 0 ? .21f : 1.65f * discharge + .38f * sheet);
        for (int i = 0; i < count * STRIDE; i += STRIDE) {
            segments[i + 16] = target.width();
            segments[i + 17] = target.height();
            segments[i + 18] = arc;
            segments[i + 24] = leader;
            segments[i + 25] = impact;
            segments[i + 26] = power;
        }
    }

    void illuminate(VulkanMaterials materials) {
        float energy = age < FADE && count > 0 ? light[22] * 1.35f : 0;
        materials.lightning(foot.x, foot.y, foot.z + .78f * BoardGeometry.width(), energy);
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, float[] projection) {
        if (age >= FADE) { return 0; }
        VulkanCamera.pixelToWorld(inverse, projection, target.width(), target.height());
        System.arraycopy(inverse.val, 0, light, 0, 16);
        flash.draw(cmd, target, light);
        if (count == 0 || age - LEADER > .83f) { return 1; }
        try (var pass = bolts.begin(cmd, target, count, 0, projection)) {
            return 1 + pass.draw(GLOW, segments, 0, count);
        }
    }

    private void strike(BoardCamera board, VulkanTarget target, VulkanScene.Picking picking, float intensity) {
        count = 0;
        float pan = 0;
        var camera = board.camera;
        float width = BoardGeometry.width();
        float distance = 18;
        strength = random.nextFloat(.82f, 1.16f);
        echo = random.nextFloat(.21f, .31f);
        // Aim below the horizon. Reject empty sky and space tiles. A view away from the board gets sheet lightning.
        for (int attempt = 0; attempt < 8; attempt++) {
            float x = attempt == 7 ? .5f : random.nextFloat(.23f, .77f);
            float y = attempt == 7 ? .5f : random.nextFloat(.51f, .81f);
            var ray = VulkanCamera.ray(board, (int) (x * target.width()), (int) (y * target.height()),
                  target.width(), target.height());
            var hit = picking.hit(ray);
            if (hit == null || picking.scene().tile(hit.coords()).backdrop().present()) { continue; }
            ray.getEndPoint(foot, (float) Math.sqrt(hit.distance()));
            float viewHeight = camera.viewportHeight * BoardCamera.worldUnitsPerPixel(camera, foot);
            span = MathUtils.clamp(viewHeight, 1.6f * width, 28 * width);
            // At the overhead pole show the oblique approach to the contact, even in a parallel view.
            source.set(foot).mulAdd(camera.up, span * (.86f - .68f * camera.up.z))
                  .add(random.nextFloat(-.26f, .26f) * span, random.nextFloat(-.22f, .22f) * span, span);
            channel(source, foot, 7, 1, 1, 0, 1, 2);
            spray();
            pan = 2 * x - 1;
            distance = camera.perspective ? camera.position.dst(foot) / width : viewHeight / width;
            break;
        }
        if (thunder != null) {
            pending = true;
            thunder.play(count == 0 ? null : foot.cpy(), pan, MathUtils.clamp(distance * .0875f, .12f, 2) + LEADER - age,
                  strength * (float) Math.sqrt(intensity));
        }
    }

    /** Midpoint displacement on progressively finer scales, with a tapering tree of failed leaders. */
    private void channel(Vector3 a, Vector3 b, int level, float width, float tipWidth, float start, float end, int forks) {
        if (level == 0) {
            segment(a, b, width, start, end);
            return;
        }
        float length = a.dst(b);
        float spread = length * .19f;
        var mid = a.cpy().lerp(b, .5f).add(random.nextFloat(-spread, spread), random.nextFloat(-spread, spread),
              random.nextFloat(-spread, spread) * .48f);
        float at = (start + end) * .5f;
        float middleWidth = .5f * (width + tipWidth);
        channel(a, mid, level - 1, width, middleWidth, start, at, forks);
        channel(mid, b, level - 1, middleWidth, tipWidth, at, end, forks);
        if (forks == 0 || level < 3 || level > 6 || at > .94f || random.nextFloat() > .46f) { return; }
        float angle = random.nextFloat() * MathUtils.PI2;
        float reach = Math.min(span * .44f, length * random.nextFloat(.78f, 1.68f));
        var tip = mid.cpy().add(MathUtils.cos(angle) * reach, MathUtils.sin(angle) * reach,
              -reach * random.nextFloat(.28f, 1.26f));
        tip.z = Math.max(foot.z + .02f * span, tip.z);
        channel(mid, tip, Math.min(level, 5), middleWidth * random.nextFloat(.44f, .78f), .09f, at,
              Math.min(1, at + reach / span), forks - 1);
    }

    private void spray() {
        // Short-lived incandescent droplets. The vertex shader advances both ends of each streak.
        for (int i = 0; i < 54; i++) {
            float angle = random.nextFloat() * MathUtils.PI2;
            float speed = span * random.nextFloat(.06f, .34f);
            var velocity = new Vector3(MathUtils.cos(angle) * speed, MathUtils.sin(angle) * speed,
                  random.nextFloat(.08f, .38f) * span);
            segment(foot, velocity, -random.nextFloat(.42f, .87f), span, random.nextFloat(.24f, .69f));
        }
    }

    private void segment(Vector3 a, Vector3 b, float width, float start, float end) {
        if (segments == null) { segments = new float[512 * STRIDE]; }
        if (count * STRIDE == segments.length) { segments = java.util.Arrays.copyOf(segments, segments.length * 2); }
        int i = count++ * STRIDE;
        segments[i] = a.x;
        segments[i + 1] = a.y;
        segments[i + 2] = a.z;
        segments[i + 4] = width;
        segments[i + 5] = start;
        segments[i + 6] = end;
        segments[i + 8] = b.x;
        segments[i + 9] = b.y;
        segments[i + 10] = b.z;
    }

    @Override
    public void close() {
        stopThunder();
        if (flash != null) { flash.close(); }
        bolts.close();
    }
}
