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

import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix3;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import org.megamek.render.vulkan.VulkanMaterials;

/** Rigid parts share geometry across units. A moving joint changes an instance transform, never its mesh. */
final class VulkanUnitParts {
    private record Key(int id, int part) { }
    private record Surface(Mesh mesh, int start, int length, float roughness, float metal, String board) {
        static Surface of(NodePart part) {
            var range = part.meshPart;
            var material = part.material;
            var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
            return new Surface(range.mesh, range.offset, range.size,
                  finish == null ? .85f : finish.roughness, finish == null ? 0 : finish.metallic,
                  finish == null || "paint".equals(material.id) ? null : finish.board);
        }

        /** Remap only referenced vertices. Several material ranges can occupy the same source buffer. */
        float pack(FloatArray vertices, IntArray indices, Matrix4 rest, BoundingBox box, int layer) {
            var data = mesh.getVerticesBuffer(false);
            var order = mesh.getIndicesBuffer(false);
            int[] remap = new int[mesh.getNumVertices()];
            Arrays.fill(remap, -1);
            int count = 0;
            float radius2 = 0;
            float sx = 2 / Math.max(.001f, box.getWidth()), sy = 2 / Math.max(.001f, box.getHeight());
            float sz = 1 / Math.max(.001f, box.getDepth());
            var point = new Vector3();
            var normal = new Vector3();
            var normalTransform = new Matrix3().set(rest).inv().transpose();
            for (int i = start; i < start + length; i++) {
                int index = Short.toUnsignedInt(order.get(i));
                if (remap[index] < 0) {
                    remap[index] = count++;
                    int at = index * RigidGlb.STRIDE;
                    point.set(data.get(at), data.get(at + 1), data.get(at + 2));
                    radius2 = Math.max(radius2, point.len2());
                    vertices.add(point.x, point.y, point.z);
                    vertices.add(data.get(at + 3), data.get(at + 4), data.get(at + 5));
                    if (layer < 0) { vertices.add(roughness, metal); }
                    else { vertices.add(data.get(at + 10), data.get(at + 11)); }
                    vertices.add(data.get(at + 6), data.get(at + 7), data.get(at + 8), data.get(at + 9));
                    // Paint and EID use the same rest-space position. The negative layer selects a rig's
                    // projection plane from its unposed normal, matching unit-material.vert.
                    point.mul(rest);
                    normal.set(data.get(at + 3), data.get(at + 4), data.get(at + 5)).mul(normalTransform);
                    float x = Math.abs(normal.x), y = Math.abs(normal.y), z = Math.abs(normal.z);
                    float plane = x > y && x > z ? -3 : y > z ? -2 : -1;
                    vertices.add((point.x - box.getCenterX()) * sx, (point.y - box.getCenterY()) * sy,
                          (point.z - box.min.z) * sz, layer < 0 ? plane : -4 - layer);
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
        int layer = -1;
        VulkanUnitRun run;

        Range(Node node, BoundingBox box) {
            rest = node.globalTransform;
            this.box = box;
        }
    }

    record Joint(Node node, NodePart part, Range range, int rgb) {
        VulkanUnitRun run() { return range.run; }
        boolean visible(GpuUnitInstance pose) { return part.enabled && pose.visible(node); }

        static int tint(NodePart part) {
            if ("paint".equals(part.material.id)) { return -1; }
            var diffuse = part.material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            return diffuse == null ? 0xffffff : VulkanRig.rgb(diffuse.color);
        }
    }

    record Assembly(BoardScene.UnitModel model, VulkanRig rig, List<Joint> joints) {
        boolean matches(BoardScene.Unit unit) {
            var next = unit.model();
            if (!model.damage().removed().equals(next.damage().removed())
                  || !model.damage().wrecked().equals(next.damage().wrecked())) { return false; }
            var a = model.state().appearance();
            var b = next.state().appearance();
            // A paint change must preserve the animator and its LOD hysteresis.
            return a == b || a != null && b != null && a.searchlightOn() == b.searchlightOn()
                  && a.inoperableEquipment().equals(b.inoperableEquipment());
        }
    }

    private final GpuUnitModels library;
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();
    private final Map<Key, Assembly> units = new HashMap<>();
    private final Map<BoardScene.Pixels, Integer> patterns = new HashMap<>();
    private final Matrix4 world = new Matrix4();
    private final Map<Surface, Range> ranges = new LinkedHashMap<>();
    private final Supplier<BoardScene> current;

    VulkanUnitParts(GpuUnitModels library, Supplier<BoardScene> current) {
        this.library = library;
        this.current = current;
    }

    static boolean supported(BoardScene.Unit unit) {
        var model = unit.model();
        return VulkanUnits.drawable(unit) && !unit.sensorContact() && model != null && model.asset() != null
              && model.state() != null && model.state().structure().anatomy() != null;
    }

    private static UnitModelState.Camo camo(BoardScene.Unit unit) {
        var appearance = unit.model().state().appearance();
        return appearance == null ? null : appearance.camo();
    }

    /** Resolve the roster before uploading artwork. All detail levels share the same fixed surface maps. */
    VulkanMaterials.UnitSurfaces prepare(List<BoardScene.Pixels> images) {
        var visible = new HashSet<Integer>();
        for (var unit : current.get().units()) {
            if (!supported(unit)) { continue; }
            visible.add(unit.id());
            var visual = library.get(unit.model(), unit.id(), unit.part());
            units.put(new Key(unit.id(), unit.part()), dress(unit, visual));
            var camo = camo(unit);
            if (camo != null && camo.image() != null && patterns.putIfAbsent(camo.image(), images.size()) == null) {
                images.add(camo.image());
            }
        }
        library.retainAssemblies(visible);
        var materials = new ArrayList<VulkanModel.Material>();
        var slots = new HashMap<String, Integer>();
        ranges.forEach((surface, range) -> {
            if (surface.board != null) {
                range.layer = slots.computeIfAbsent(surface.board, name -> {
                    materials.add(VulkanScene.boardMaterial(name));
                    return materials.size() - 1;
                });
            }
        });
        if (materials.isEmpty()) { return null; }
        var textures = new VulkanTextures(materials, new TerrainLoadProgress(), () -> false);
        return textures.unitSurfaces(materials);
    }

    void append(List<VulkanUnitRun> runs, FloatArray vertices, IntArray indices) {
        for (var entry : ranges.entrySet()) {
            var surface = entry.getKey();
            var range = entry.getValue();
            int vertex = vertices.size / 16, start = indices.size;
            float radius = surface.pack(vertices, indices, range.rest, range.box, range.layer);
            range.run = new VulkanUnitRun(runs, range.count, vertex, start, surface.length(), radius);
        }
    }

    /** A fresh CPU pose resets removed parts on repair. All joints, including hidden ones, already have slots. */
    private Assembly dress(BoardScene.Unit unit, GpuUnitModel visual) {
        var rig = visual == null || visual.rigs().isEmpty() ? null : new VulkanRig(visual, unit, surfaces, current);
        var joints = new ArrayList<Joint>();
        if (rig != null) {
            var box = UnitBounds.local(visual.instance);
            for (var node : rig.instance.nodes) { gather(node, box, joints); }
        }
        return new Assembly(unit.model(), rig, joints);
    }

    private void gather(Node node, BoundingBox box, List<Joint> joints) {
        for (var part : node.parts) {
            var range = ranges.computeIfAbsent(Surface.of(part), ignored -> new Range(node, box));
            if (range.run == null) { range.count++; }
            joints.add(new Joint(node, part, range, Joint.tint(part)));
        }
        for (var child : node.getChildren()) { gather(child, box, joints); }
    }

    int draws() { return ranges.size(); }

    boolean fits(BoardScene.Unit unit) {
        var camo = camo(unit);
        return units.containsKey(new Key(unit.id(), unit.part()))
              && (camo == null || camo.image() == null || patterns.containsKey(camo.image()))
              && library.assembled(unit.model(), unit.id(), unit.part());
    }

    Assembly pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback, float seconds) {
        if (!supported(unit)) { return null; }
        var key = new Key(unit.id(), unit.part());
        var assembly = units.get(key);
        if (assembly.rig() == null) { return null; }
        if (!assembly.matches(unit)) {
            assembly = dress(unit, assembly.rig().instance.visual());
            units.put(key, assembly);
        }
        assembly.rig().pose(camera, unit, travel, playback, seconds);
        return assembly;
    }

    /** Copy joint transforms only after the last aiming correction. */
    void write(Assembly assembly, BoardScene.Unit unit, int id, boolean thermal) {
        var rig = assembly.rig();
        float heat = GpuThermalUnits.intensity(unit.heat());
        var camo = camo(unit);
        int mode = 0;
        float paint = (camo == null ? unit.outlineRgb() : camo.rgb()) & 0xffffff;
        if (!thermal && camo != null && camo.image() != null) {
            // unit.vert decodes both fields. Reuse the mode and tint slots without touching shared meshes.
            var image = camo.image();
            mode = -1 - 360 * patterns.get(image) - Math.floorMod(camo.rotation(), 360);
            float aspect = (float) image.width() / image.height();
            paint = Float.intBitsToFloat(Float.floatToFloat16(aspect) << 16
                  | Short.toUnsignedInt(Float.floatToFloat16(camo.density())));
        }
        for (var joint : assembly.joints()) {
            if (!joint.visible(rig.instance)) { continue; }
            var run = joint.run();
            int slot = run.used++;
            world.set(rig.instance.transform).mul(joint.node.globalTransform);
            if (thermal) {
                run.transform(slot, world, 2, heat);
            } else if (joint.rgb < 0) {
                run.transform(slot, world, mode, paint);
            } else {
                run.transform(slot, world, 0, joint.rgb);
            }
            run.records[slot * INSTANCE_FLOATS + 15] = id;
        }
    }

    boolean detailChanged(BoardCamera camera) {
        for (var assembly : units.values()) {
            if (assembly.rig != null && assembly.rig.detailChanged(camera)) { return true; }
        }
        return false;
    }
}
