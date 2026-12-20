/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanComposite;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanTarget;

/** Show only the obscured parts of presented units. Reuse the camera-culled instance stream, including posed rigs. */
final class VulkanUnitVisibility implements AutoCloseable {
    private static final float DEFAULT_OUTLINE_INTENSITY = .55f;
    private static final float OUTLINE_STEP = 1.5f;
    // One occupancy bit per 32x32 screen tile skips all texture reads in gaps between separated formations.
    private static final int TILE = 32;
    private static final int DRY = Float.floatToRawIntBits(Float.MAX_VALUE);
    /** Quarter levels offset by 128, below which a unit's own grass, relief and scatter do not obscure it. */
    private static float ownHex(BoardScene.Tile tile) {
        float top = tile.elevation() + BoardRelief.decoration(tile) / BoardGeometry.level();
        return Math.clamp((float) Math.ceil(top * 4) + 128, 1, 255) / 255;
    }

    private final VulkanDevice gpu;
    private final long cache;
    private final VulkanMaterials materials;
    private final BoardCamera board;
    private final float[] parameters = new float[32];
    private final Matrix4 inverse = new Matrix4();
    private final Rectangle area = new Rectangle(), part = new Rectangle();
    private final BoundingBox moving = new BoundingBox();
    private final Vector3 corner = new Vector3();
    private BoundingBox[] settled;
    private VulkanTarget mask;
    private VulkanMeshPass capture;
    private VulkanComposite composite;
    private int firstId, unitSlots, count, coins;
    // Color and possible water plane per owner, screen coverage, then open-water bits only while wading.
    private int[] data;
    private List<BoardScene.Tile> wetTiles;
    private int wetStart;
    private int viewportWidth, viewportHeight;
    private UnitPose[] poses;
    private long version;
    private long view = -1;
    private int revision = -1;

    VulkanUnitVisibility(VulkanDevice gpu, long cache, VulkanMaterials materials, BoardCamera board) {
        this.gpu = gpu;
        this.cache = cache;
        this.materials = materials;
        this.board = board;
    }

    void begin(BoardScene scene, int coinSlots) {
        firstId = scene.tiles().size() + 1;
        int size = scene.units().size();
        if (poses == null || unitSlots != size || poses.length != size + coinSlots) {
            poses = new UnitPose[size + coinSlots];
            settled = new BoundingBox[size];
            unitSlots = size;
            data = new int[2 * size];
            wetTiles = null;
        } else {
            Arrays.fill(poses, null);
            Arrays.fill(settled, null);
            Arrays.fill(data, 0, 2 * size, 0);
        }
        count = coins = 0;
        revision = -1;
    }

    /** Markers face the camera even when no unit needs a new pose. Their RGB already travels in the token stream. */
    void beginCoins() {
        coins = 0;
        revision = -1;
    }

    void coin(UnitPose pose) { poses[unitSlots + coins++] = pose; }

    void add(int id, BoardScene.Unit unit, BoardScene.Tile under, UnitPose pose) {
        // Casemates hidden behind their own building have no independent silhouette.
        if (unit.armedBuilding()) { return; }
        int height = under == null ? 0 : Math.round(255 * ownHex(under));
        int index = id - firstId;
        data[2 * index] = height << 24 | (unit.outlineRgb() & 0xffffff);
        data[2 * index + 1] = under != null && open(under) ? Float.floatToRawIntBits(BoardGeometry.waterZ(under)) : DRY;
        poses[index] = pose;
        count++;
    }

    /** Borrow the final caster bounds so a turning marker does not remeasure every visible rig. */
    void settled(int id, BoundingBox bounds) { settled[id - firstId] = bounds; }

    /** A direct mesh miss can still lie on its outline. Reuse the last frame's screen tiles to skip empty space. */
    BoardScene.Unit pick(VulkanUnits units, int x, int y, int width, int height) {
        if (count == 0 || revision != units.poseRevision() || view != board.revision()
              || width != viewportWidth || height != viewportHeight || !area.contains(x, y)) { return null; }
        int tile = (y / TILE) * (int) parameters[27] + x / TILE;
        if ((data[2 * unitSlots + tile / Integer.SIZE] & (1 << (tile % Integer.SIZE))) == 0) { return null; }
        int step = (int) parameters[20];
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                if (dx == 0 && dy == 0) { continue; }
                var unit = units.pick(VulkanCamera.ray(board, x + dx * step, y + dy * step, width, height));
                if (unit != null) { return unit; }
            }
        }
        return null;
    }

    private static boolean open(BoardScene.Tile tile) {
        return tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
    }

    /** Cache one bit per hex across camera and pose changes. Dry banks can cross the water plane too. */
    private void water(BoardScene scene, int start) {
        var tiles = scene.tiles();
        if (wetTiles != tiles || wetStart != start) {
            wetTiles = tiles;
            wetStart = start;
            data = Arrays.copyOf(data, start + Math.ceilDiv(tiles.size(), Integer.SIZE));
            Arrays.fill(data, start, data.length, 0);
            for (int i = 0; i < tiles.size(); i++) {
                if (open(tiles.get(i))) { data[start + i / Integer.SIZE] |= 1 << (i % Integer.SIZE); }
            }
        }
        parameters[28] = scene.width();
        parameters[29] = scene.height();
        parameters[30] = start;
    }

    private void prepare(VulkanTarget target) {
        if (mask != null) {
            mask.resize(target.width(), target.height());
            return;
        }
        // Empty deployments and offscreen units need neither a mask nor an additional pair of pipelines.
        try {
            mask = new VulkanTarget(gpu, target.width(), target.height(), VulkanTarget.Mode.MASK);
            capture = VulkanMeshPass.units(gpu, cache, mask.renderPass(), materials,
                  shader("unit.vert"), shader("unit-mask.frag"));
            composite = new VulkanComposite(gpu, cache, target, shader("fov.vert"), shader("unit-outline.frag"), mask);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanTarget rendered, VulkanCamera frame, VulkanUnits units) {
        if (count == 0 && coins == 0) { return 0; }
        int width = target.width(), height = target.height();
        var camera = board.camera;
        // Outlines are composited in framebuffer pixels after scene reconstruction.
        int step = Math.max(1, Math.round(OUTLINE_STEP * board.displayScale()));
        if (revision != units.poseRevision() || view != board.revision() || viewportWidth != width
              || viewportHeight != height || parameters[20] != step) {
            int columns = Math.ceilDiv(width, TILE);
            int words = Math.ceilDiv(columns * Math.ceilDiv(height, TILE), Integer.SIZE);
            int screen = 2 * unitSlots;
            int length = screen + words;
            if (data.length < length) { data = Arrays.copyOf(data, length); }
            Arrays.fill(data, screen, length, 0);
            boolean wading = false;
            area.setBounds(0, 0, 0, 0);
            for (int i = 0; i < unitSlots + coins; i++) {
                var pose = poses[i];
                if (pose == null) { continue; }
                var box = i < unitSlots ? settled[i] : null;
                if (box == null) { box = pose.local(moving, corner).mul(pose.transform); }
                if (!camera.frustum.boundsInFrustum(box)) { continue; }
                frame.project(camera, box, width, height, 2 * step, part);
                if (part.isEmpty()) { continue; }
                // Test the settled pose, including the final joint transforms, against the actual liquid height.
                if (i < unitSlots) {
                    int at = 2 * i + 1;
                    float plane = Float.intBitsToFloat(data[at]);
                    if (box.min.z < plane && box.max.z > plane) { wading = true; }
                    else { data[at] = DRY; }
                }
                for (int y = part.y / TILE; y <= (part.y + part.height - 1) / TILE; y++) {
                    for (int x = part.x / TILE; x <= (part.x + part.width - 1) / TILE; x++) {
                        int tile = y * columns + x;
                        data[screen + tile / Integer.SIZE] |= 1 << (tile % Integer.SIZE);
                    }
                }
                if (area.isEmpty()) { area.setBounds(part); }
                else { area.add(part); }
            }
            if (wading) { water(units.scene(), length); }
            else {
                parameters[30] = 0;
                wetTiles = null;
                if (data.length != length) { data = Arrays.copyOf(data, length); }
            }
            revision = units.poseRevision();
            viewportWidth = width;
            viewportHeight = height;
            version++;
            view = board.revision();
            System.arraycopy(VulkanCamera.pixelToWorld(inverse, frame.camera, width, height), 0, parameters, 0, 16);
            parameters[16] = BoardGeometry.width();
            parameters[17] = -BoardGeometry.height();
            parameters[18] = BoardGeometry.level();
            parameters[19] = firstId;
            parameters[20] = step;
            parameters[21] = .05f * BoardGeometry.hexScale();
            parameters[22] = DEFAULT_OUTLINE_INTENSITY;
            parameters[23] = unitSlots;
            parameters[24] = camera.near;
            parameters[25] = camera.far;
            parameters[26] = camera.perspective ? 1 : 0;
            parameters[27] = columns;
        }
        if (area.isEmpty()) { return 0; }
        prepare(target);
        mask.begin(cmd);
        capture.bind(cmd, width, height, frame.camera);
        int calls = units.draw(cmd, capture, VulkanUnits.Layer.ALL);
        mask.end(cmd);
        parameters[31] = rendered.hasPlumes() ? 1 : 0;
        composite.drawMask(cmd, target, rendered, parameters, data, version, area.x, area.y, area.width, area.height);
        return calls + 1;
    }

    @Override
    public void close() {
        if (composite != null) { composite.close(); }
        if (capture != null) { capture.close(); }
        if (mask != null) { mask.close(); }
    }
}
