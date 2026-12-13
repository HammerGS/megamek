/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/** Rigid parts share geometry across units. A moving joint changes an instance transform, never its mesh. */
final class VulkanUnitParts {
    private record Key(int id, int part) { }
    private record Surface(Mesh mesh, int start, int length, float r, float g, float b, float roughness, float metal) {
        static Surface of(NodePart part) {
            var range = part.meshPart;
            var material = part.material;
            var tint = material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            var color = tint == null ? Color.WHITE : tint.color;
            var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
            return new Surface(range.mesh, range.offset, range.size, color.r, color.g, color.b,
                  finish == null ? .85f : finish.roughness, finish == null ? 0 : finish.metallic);
        }

        /** Remap only referenced vertices. Several material ranges can occupy the same source buffer. */
        float pack(FloatArray vertices, IntArray indices, Matrix4 rest, BoundingBox box) {
            var data = mesh.getVerticesBuffer(false);
            var order = mesh.getIndicesBuffer(false);
            int[] remap = new int[mesh.getNumVertices()];
            Arrays.fill(remap, -1);
            int count = 0;
            float radius2 = 0;
            float sx = 2 / Math.max(.001f, box.getWidth()), sy = 2 / Math.max(.001f, box.getHeight());
            float sz = 1 / Math.max(.001f, box.getDepth());
            var point = new Vector3();
            for (int i = start; i < start + length; i++) {
                int index = Short.toUnsignedInt(order.get(i));
                if (remap[index] < 0) {
                    remap[index] = count++;
                    int at = index * RigidGlb.STRIDE;
                    point.set(data.get(at), data.get(at + 1), data.get(at + 2));
                    radius2 = Math.max(radius2, point.len2());
                    vertices.add(point.x, point.y, point.z);
                    vertices.add(data.get(at + 3), data.get(at + 4), data.get(at + 5));
                    vertices.add(roughness, metal);
                    vertices.add(data.get(at + 6) * r, data.get(at + 7) * g, data.get(at + 8) * b, 1);
                    // Thermal coordinates follow the skin through the pose. A negative layer selects solid material.
                    point.mul(rest);
                    vertices.add((point.x - box.getCenterX()) * sx, (point.y - box.getCenterY()) * sy,
                          (point.z - box.min.z) * sz, -1);
                }
                indices.add(remap[index]);
            }
            return Math.nextUp((float) Math.sqrt(radius2));
        }
    }

    private static final class Range {
        final Matrix4 rest;
        final BoundingBox box;
        int count;
        VulkanUnitRun run;

        Range(Node node, BoundingBox box) {
            rest = node.globalTransform;
            this.box = box;
        }
    }

    private record Joint(Node node, NodePart part, Range range) { }

    private record Assembly(BoardScene.UnitModel model, int tint, VulkanRig rig, List<Joint> joints) {
        boolean matches(BoardScene.Unit unit) {
            var next = unit.model();
            return tint == unit.outlineRgb() && model.damage().removed().equals(next.damage().removed())
                  && model.damage().wrecked().equals(next.damage().wrecked())
                  && java.util.Objects.equals(model.state().appearance(), next.state().appearance());
        }
    }

    private final GpuUnitModels library;
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();
    private final Map<Key, Assembly> units = new HashMap<>();
    private final Matrix4 world = new Matrix4();
    private int draws;

    VulkanUnitParts(GpuUnitModels library) { this.library = library; }

    static boolean supported(BoardScene.Unit unit) {
        var model = unit.model();
        return VulkanUnits.drawable(unit) && !unit.sensorContact() && model != null && model.asset() != null
              && model.state() != null && model.state().structure().anatomy() != null;
    }

    void append(BoardScene scene, Supplier<BoardScene> current, List<VulkanUnitRun> runs, FloatArray vertices,
          IntArray indices) {
        var ranges = new LinkedHashMap<Surface, Range>();
        var visible = new HashSet<Integer>();
        for (var unit : scene.units()) {
            if (!supported(unit)) { continue; }
            var model = unit.model();
            visible.add(unit.id());
            var visual = library.get(model, unit.id(), unit.part());
            var rig = visual == null || visual.rigs().isEmpty() ? null : new VulkanRig(visual, unit, surfaces, current);
            var joints = new ArrayList<Joint>();
            if (rig != null) {
                var box = UnitBounds.local(rig.instance);
                for (var node : rig.instance.nodes) { gather(node, box, ranges, joints); }
            }
            units.put(new Key(unit.id(), unit.part()), new Assembly(model, unit.outlineRgb(), rig, joints));
        }
        library.retainAssemblies(visible);
        draws = ranges.size();
        for (var entry : ranges.entrySet()) {
            var surface = entry.getKey();
            var range = entry.getValue();
            int vertex = vertices.size / 16, start = indices.size;
            float radius = surface.pack(vertices, indices, range.rest, range.box);
            range.run = new VulkanUnitRun(runs, range.count, vertex, start, surface.length(), radius);
        }
    }

    private static void gather(Node node, BoundingBox box, Map<Surface, Range> ranges, List<Joint> joints) {
        for (var part : node.parts) {
            var range = ranges.computeIfAbsent(Surface.of(part), ignored -> new Range(node, box));
            range.count++;
            joints.add(new Joint(node, part, range));
        }
        for (var child : node.getChildren()) { gather(child, box, ranges, joints); }
    }

    int draws() { return draws; }

    boolean fits(BoardScene.Unit unit) {
        if (!supported(unit)) { return true; }
        var found = units.get(new Key(unit.id(), unit.part()));
        return found != null && found.matches(unit) && library.assembled(unit.model(), unit.id(), unit.part());
    }

    GpuUnitInstance pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback,
          float seconds, int id, boolean thermal) {
        if (!supported(unit)) { return null; }
        var assembly = units.get(new Key(unit.id(), unit.part()));
        var rig = assembly.rig();
        if (rig == null) { return null; }
        rig.pose(camera, unit, travel, playback, seconds);
        float heat = GpuThermalUnits.intensity(unit.heat());
        for (var joint : assembly.joints()) {
            if (!joint.part.enabled || !rig.instance.visible(joint.node)) { continue; }
            var run = joint.range.run;
            int slot = run.used++;
            world.set(rig.instance.transform).mul(joint.node.globalTransform);
            run.transform(slot, world, thermal ? 2 : 0, heat);
            run.records[slot * INSTANCE_FLOATS + 15] = id;
        }
        return rig.instance;
    }
    boolean detailChanged(BoardCamera camera) {
        for (var assembly : units.values()) {
            if (assembly.rig != null && assembly.rig.detailChanged(camera)) { return true; }
        }
        return false;
    }
}
