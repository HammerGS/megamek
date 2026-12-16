/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

import com.badlogic.gdx.math.Frustum;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFlag;
import megamek.common.board.Coords;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanWireframe;

/** Deformed world-space cloth in the board arena. The colour, shadow and EID passes share its vertices. */
final class VulkanFlags {
    // Opaque meshes are already two-sided and orient the normal toward the viewer.
    static final int POINTS = (BoardFlagCloth.COLUMNS + 1) * (BoardFlagCloth.ROWS + 1);
    static final int[] ORDER = order();

    private static int[] order() {
        var both = BoardFlagCloth.indices();
        var face = new int[both.length / 2];
        for (int i = 0; i < face.length; i++) { face[i] = Short.toUnsignedInt(both[i]); }
        return face;
    }

    record Artwork(BoardFlag flag, BoardDecoration.Colours colours) {
        VulkanModel.Material material() {
            // Distinguish artwork before texture layers are deduplicated. Placements never affect the paint.
            return new VulkanModel.Material("flag:" + this, new float[] { 1, 1, 1, 1 }, .95f, 0, 0,
                  null, null, null, null, 0, false, false);
        }
    }

    static final class Flag {
        final Coords owner;
        final boolean terrainOwned;
        final Matrix4 transform, normal;
        final VulkanModel.Material material;
        final BoundingBox reach;
        final BoundingBox posed = new BoundingBox();
        boolean visible;
        private final Vector3 point = new Vector3();
        final BoardFlagCloth cloth = new BoardFlagCloth();
        final List<BoundingBox> fixed = new ArrayList<>(), obstacles = new ArrayList<>();
        final float[] packed = new float[POINTS * 16];
        final VulkanBuildingPick.Faces faces = new VulkanBuildingPick.Faces(new float[POINTS * 3], ORDER);
        final BoardFlagCloth.GroundGrid floor;
        int firstVertex;

        Flag(Coords owner, boolean terrainOwned, Matrix4 transform, VulkanModel.Material material, ToDoubleFunction<Vector3> ground) {
            this.owner = owner;
            this.terrainOwned = terrainOwned;
            this.transform = transform;
            this.material = material;
            normal = new Matrix4(transform).inv().tra();
            reach = BoardFlagCloth.bounds(transform);
            floor = cloth.ground(transform, 0, ground);
        }

        void prepare(int first, int layer) {
            firstVertex = first;
            float[] local = cloth.vertices();
            for (int i = 0; i < POINTS; i++) {
                int out = i * 16;
                packed[out + 6] = local[i * 8 + 6];
                packed[out + 7] = local[i * 8 + 7];
                packed[out + 8] = packed[out + 9] = packed[out + 10] = packed[out + 11] = 1;
                packed[out + 12] = material.roughness();
                // Negative metallic factor encodes diffuse transmission through the cloth in mesh.frag.
                packed[out + 13] = -.32f;
                packed[out + 15] = layer;
            }
            pack();
        }

        private void pack() {
            float[] local = cloth.vertices();
            float[] xyz = faces.xyz();
            posed.inf();
            for (int i = 0; i < POINTS; i++) {
                int src = i * 8, out = i * 16;
                point.set(local[src], local[src + 1], local[src + 2]).mul(transform);
                posed.ext(point);
                packed[out] = xyz[i * 3] = point.x;
                packed[out + 1] = xyz[i * 3 + 1] = point.y;
                packed[out + 2] = xyz[i * 3 + 2] = point.z;
                point.set(local[src + 3], local[src + 4], local[src + 5]).rot(normal).nor();
                packed[out + 3] = point.x;
                packed[out + 4] = point.y;
                packed[out + 5] = point.z;
            }
        }

        boolean solve(float phase, Vector3 breeze, boolean vacuum, List<BoundingBox> units) {
            obstacles.clear();
            obstacles.addAll(fixed);
            for (var box : units) { if (box.intersects(reach)) { obstacles.add(box); } }
            return cloth.update(transform, phase, breeze, vacuum, obstacles, floor);
        }
    }

    final List<Flag> flags = new ArrayList<>();
    final Map<Artwork, VulkanModel.Material> paints = new LinkedHashMap<>();
    final BoundingBox bounds = new BoundingBox().inf();
    int firstDraw, firstInstance, firstIndex;
    final BitSet moved = new BitSet();
    private VulkanWireframe wire;
    private VulkanIndexedBatch batch;
    private VulkanMeshPass depth;
    private float phase;
    private Vector3 prevailing, breeze;
    private final BoundingBox projected = new BoundingBox();
    private final Vector3 offset = new Vector3();
    private boolean vacuum;
    boolean changed;

    Flag add(Coords owner, BoardDecoration object, Matrix4 transform, ToDoubleFunction<Vector3> ground) {
        var paint = new Artwork(object.flag(), object.colours());
        var flag = new Flag(owner, BoardFeatures.terrainOwned(object), transform, paints.computeIfAbsent(paint, Artwork::material), ground);
        flags.add(flag);
        bounds.ext(flag.reach);
        return flag;
    }

    void install(VulkanWireframe pages, VulkanIndexedBatch geometry, VulkanMeshPass shadow) {
        wire = pages;
        batch = geometry;
        depth = shadow;
    }

    void wind(float phase, Vector3 prevailing, Vector3 breeze, boolean vacuum) {
        this.prevailing = prevailing;
        this.phase = phase;
        this.breeze = breeze;
        this.vacuum = vacuum;
    }

    /** Include offscreen casters whose shadows can still reach the view, even in low sun. */
    void visibility(Frustum view, Vector3 sun, float floor) {
        for (var flag : flags) {
            var reach = flag.reach;
            flag.visible = view.boundsInFrustum(reach);
            if (flag.visible) { continue; }
            if (sun.z <= 0) { continue; }
            offset.set(sun).scl(-Math.max(0, reach.max.z - floor) / sun.z);
            projected.set(reach);
            projected.ext(reach.min.x + offset.x, reach.min.y + offset.y, floor);
            projected.ext(reach.max.x + offset.x, reach.max.y + offset.y, reach.max.z);
            flag.visible = view.boundsInFrustum(projected);
        }
    }

    /** Freeze the wireframe at the last displayed pose. A board opened directly in EID has an initial pose. */
    boolean update(VkCommandBuffer cmd, List<BoundingBox> units, boolean eid) {
        changed = false;
        if (eid) { return false; }
        for (var flag : flags) {
            if (!flag.visible) { continue; }
            float front = BoardWind.flagPhase(flag.transform, prevailing, phase);
            if (flag.solve(front, breeze, vacuum, units)) {
                flag.pack();
                batch.updateVertices(cmd, flag.firstVertex, flag.packed);
                changed = true;
            }
        }
        return changed;
    }

    /** Only a flag being moved needs its own transform. Batch the remaining identity runs by EID window. */
    void shadow(VkCommandBuffer cmd, int size, VulkanCamera light) {
        depth.bind(cmd, size, size, light.camera);
        for (int i = 0; i < wire.pages(); i++) {
            int from = Math.max(firstDraw, wire.first(i));
            int to = Math.min(firstDraw + flags.size(), wire.end(i));
            while (from < to) {
                int start = from - firstDraw;
                int next = moved.nextSetBit(start);
                int end = next < 0 ? to : next == start ? from + 1 : Math.min(to, firstDraw + next);
                batch.drawSource(cmd, firstIndex + start * ORDER.length, (end - from) * ORDER.length,
                      firstInstance + start, wire.base(i));
                from = end;
            }
        }
    }
}
