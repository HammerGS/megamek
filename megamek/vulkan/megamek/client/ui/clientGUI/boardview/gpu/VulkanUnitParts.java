/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import org.megamek.render.vulkan.VulkanMaterials;

/** Rigid parts share geometry across units. A moving joint changes an instance transform, never its mesh. */
final class VulkanUnitParts {
    // Damage transform, projection scale and layer, then three rows of the rest transform (unit.vert).
    private static final int JOINT_FLOATS = 5 * 4;

    private record Key(int id, int part) { }
    private record Surface(Mesh mesh, int start, int length, float roughness, float metal, String board) {
        static Surface of(NodePart part) {
            var range = part.meshPart;
            var material = part.material;
            var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
            return new Surface(range.mesh, range.offset, range.size,
                  finish == null ? .85f : finish.roughness, finish == null ? 0 : finish.metallic,
                  finish == null ? null : finish.board);
        }

        /** Remap only referenced vertices. Several material ranges can occupy the same source buffer. */
        float pack(FloatArray vertices, IntArray indices, int layer) {
            var data = mesh.getVerticesBuffer(false);
            var order = mesh.getIndicesBuffer(false);
            int[] remap = new int[mesh.getNumVertices()];
            Arrays.fill(remap, -1);
            int count = 0;
            float radius2 = 0;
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
                    if (layer < 0) { vertices.add(roughness, metal); }
                    else { vertices.add(data.get(at + 10), data.get(at + 11)); }
                    vertices.add(data.get(at + 6), data.get(at + 7), data.get(at + 8), layer);
                    vertices.add(0, 0, 0, -1); // Token coordinates are unused by rigid parts.
                }
                indices.add(remap[index]);
            }
            return Math.nextUp((float) Math.sqrt(radius2));
        }
    }

    private static final class Range {
        int count;
        int layer = -1;
        VulkanUnitRun run;
    }

    record Joint(Node node, NodePart part, Range range, int rgb, int emission, int damage) {
        VulkanUnitRun run() { return range.run; }
        boolean visible(GpuUnitInstance pose) { return part.enabled && pose.visible(node); }

        static Joint of(Node node, NodePart part, Range range, Map<NodePart, Integer> damage) {
            var material = part.material;
            var diffuse = material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            var glow = material.get(ColorAttribute.class, ColorAttribute.Emissive);
            int rgb = diffuse == null ? 0xffffff : VulkanRig.rgb(diffuse.color);
            int layer = material.id.endsWith(UnitDamageDisplay.WRECKED_SUFFIX) ? 1 : damage.getOrDefault(part, 0);
            return new Joint(node, part, range, "paint".equals(material.id) ? -1 : rgb,
                  glow == null ? 0 : VulkanRig.rgb(glow.color), layer);
        }
    }

    record Assembly(BoardScene.UnitModel model, VulkanRig rig, List<Joint> joints, int first, BoardScene.Pixels pattern) {
        boolean matches(BoardScene.Unit unit) {
            var next = unit.model();
            if (!model.damage().equals(next.damage())) { return false; }
            var a = model.state().appearance();
            var b = next.state().appearance();
            // A paint change must preserve the animator and its LOD hysteresis.
            return a == b || a != null && b != null && a.searchlightOn() == b.searchlightOn()
                  && a.inoperableEquipment().equals(b.inoperableEquipment());
        }
    }

    private final GpuUnitModels library;
    private final BoardSurface.Cache surfaces;
    private final HexCrowds crowds;
    private final Map<Key, Assembly> units = new HashMap<>();
    private final Matrix4 world = new Matrix4();
    private final Map<Surface, Range> ranges = new LinkedHashMap<>();
    private final Supplier<BoardScene> current;

    VulkanUnitParts(GpuUnitModels library, Supplier<BoardScene> current, BoardSurface.Cache surfaces, HexCrowds crowds) {
        this.library = library;
        this.current = current;
        this.surfaces = surfaces;
        this.crowds = crowds;
    }

    static boolean supported(BoardScene.Unit unit) {
        var model = unit.model();
        return VulkanUnits.drawable(unit) && !unit.sensorContact() && model != null && model.state() != null;
    }

    private static UnitModelState.Camo camo(BoardScene.Unit unit) {
        var appearance = unit.model().state().appearance();
        return appearance == null ? null : appearance.camo();
    }

    /** Resolve the roster before uploading artwork. All detail levels share the same fixed surface maps. */
    VulkanMaterials.UnitSurfaces prepare(List<BoardScene.Pixels> images) {
        var parameters = new FloatArray();
        parameters.add(0, 0, 0, 0); // VulkanArtwork appends the image extents and supplies their offset.
        var patterns = new HashMap<BoardScene.Pixels, Integer>();
        var visible = new HashSet<Integer>();
        for (var unit : current.get().units()) {
            if (!supported(unit)) { continue; }
            visible.add(unit.id());
            var visual = library.get(unit.model(), unit.id(), unit.part());
            var camo = camo(unit);
            var image = camo == null ? null : camo.image();
            if (image != null && patterns.putIfAbsent(image, images.size()) == null) { images.add(image); }
            int layer = image == null ? -1 : patterns.get(image);
            var assembly = dress(unit, visual, (parameters.size - 4) / JOINT_FLOATS, image);
            units.put(new Key(unit.id(), unit.part()), assembly);
            if (assembly.joints().isEmpty()) { continue; }
            // Parts of different variants can share vertices, but their rest pose and bounds belong to the unit.
            var box = UnitBounds.local(visual.instance);
            float sx = 2 / Math.max(.0001f, box.getWidth()), sy = 2 / Math.max(.0001f, box.getHeight());
            float sz = 1 / Math.max(.0001f, box.getDepth());
            for (var joint : assembly.joints()) {
                var t = UnitDamageDisplay.transform(UnitDamageDisplay.seed(unit.id(), joint.node.id));
                parameters.add(t.cos(), t.sin(), t.offsetU(), t.offsetV());
                parameters.add(sx, sy, sz, layer);
                var m = joint.node.globalTransform.val;
                parameters.add(m[Matrix4.M00], m[Matrix4.M01], m[Matrix4.M02], m[Matrix4.M03] - box.getCenterX());
                parameters.add(m[Matrix4.M10], m[Matrix4.M11], m[Matrix4.M12], m[Matrix4.M13] - box.getCenterY());
                parameters.add(m[Matrix4.M20], m[Matrix4.M21], m[Matrix4.M22], m[Matrix4.M23] - box.min.z);
            }
        }
        library.retainAssemblies(visible);
        var materials = new ArrayList<VulkanModel.Material>();
        var slots = new HashMap<String, Integer>();
        ranges.forEach((surface, range) -> {
            if (surface.board != null) {
                range.layer = slots.computeIfAbsent(surface.board, name -> {
                    materials.add(VulkanScene.boardMaterial(name));
                    return parameters.size / 4 + 2 * (materials.size() - 1);
                });
            }
        });
        if (parameters.size == 4) { return null; }
        if (materials.isEmpty()) { return new VulkanMaterials.UnitSurfaces(null, 0, null, parameters.shrink()); }
        var textures = new VulkanTextures(materials, new TerrainLoadProgress(), () -> false);
        return textures.unitSurfaces(materials, parameters);
    }

    void append(List<VulkanUnitRun> runs, FloatArray vertices, IntArray indices) {
        for (var entry : ranges.entrySet()) {
            var surface = entry.getKey();
            var range = entry.getValue();
            int vertex = vertices.size / 16, start = indices.size;
            float radius = surface.pack(vertices, indices, range.layer);
            range.run = new VulkanUnitRun(runs, range.count, vertex, start, surface.length(), radius);
        }
    }

    /** A fresh CPU pose resets removed parts on repair. All joints, including hidden ones, already have slots. */
    private Assembly dress(BoardScene.Unit unit, GpuUnitModel visual, int first, BoardScene.Pixels pattern) {
        var rig = visual == null || visual.rigs().isEmpty() ? null : new VulkanRig(visual, unit, surfaces, current, crowds);
        var joints = new ArrayList<Joint>();
        if (rig != null) {
            var damage = new IdentityHashMap<NodePart, Integer>();
            unit.model().damage().stages().forEach((location, stage) ->
                  UnitDamageDisplay.forParts(rig.instance, location, (node, part) -> damage.put(part, 2 + stage.ordinal())));
            for (var node : rig.instance.nodes) { gather(node, joints, damage); }
        }
        return new Assembly(unit.model(), rig, joints, first, pattern);
    }

    private void gather(Node node, List<Joint> joints, Map<NodePart, Integer> damage) {
        for (var part : node.parts) {
            var range = ranges.computeIfAbsent(Surface.of(part), ignored -> new Range());
            if (range.run == null) { range.count++; }
            joints.add(Joint.of(node, part, range, damage));
        }
        for (var child : node.getChildren()) { gather(child, joints, damage); }
    }

    int draws() { return ranges.size(); }

    boolean fits(BoardScene.Unit unit) {
        var camo = camo(unit);
        var assembly = units.get(new Key(unit.id(), unit.part()));
        if (assembly == null || !library.assembled(unit.model(), unit.id(), unit.part())) { return false; }
        var visual = library.loaded(unit.model(), unit.id(), unit.part());
        return visual == null || visual.rigs().isEmpty() || assembly.rig() != null && assembly.rig().instance.visual() == visual
              && (camo == null || camo.image() == null || camo.image().equals(assembly.pattern));
    }

    Assembly pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback, Vector3 door,
          float clock, float seconds, boolean instant) {
        if (!supported(unit)) { return null; }
        var key = new Key(unit.id(), unit.part());
        var assembly = units.get(key);
        if (assembly.rig() == null || library.loaded(unit.model(), unit.id(), unit.part()) == null) { return null; }
        if (!assembly.matches(unit)) {
            assembly = dress(unit, assembly.rig().instance.visual(), assembly.first, assembly.pattern);
            units.put(key, assembly);
        }
        assembly.rig().pose(camera, unit, travel, playback, door, clock, seconds, instant);
        return assembly;
    }

    /** Copy joint transforms only after the last aiming correction. */
    void write(Assembly assembly, BoardScene.Unit unit, int id, boolean thermal) {
        var rig = assembly.rig();
        float heat = GpuThermalUnits.intensity(unit.heat());
        var camo = camo(unit);
        boolean patterned = camo != null && camo.image() != null;
        float paint = camo == null ? 0xffffff : camo.rgb() & 0xffffff;
        if (patterned) {
            paint = Float.intBitsToFloat(Float.floatToFloat16(Math.floorMod(camo.rotation(), 360)) << 16
                  | Short.toUnsignedInt(Float.floatToFloat16(camo.density())));
        }
        int index = assembly.first;
        for (var joint : assembly.joints()) {
            // unit.vert decodes the joint, the damage layer and the kind of paint from one negative mode.
            int jointIndex = index++;
            int mode = -1 - (jointIndex * 16 + joint.damage) * 4;
            if (!joint.visible(rig.instance)) { continue; }
            var run = joint.run();
            int slot = run.used++;
            world.set(rig.instance.transform).mul(joint.node.globalTransform);
            if (thermal) {
                run.transform(slot, world, 5 + jointIndex, heat);
            } else if (joint.rgb < 0) {
                int kind = camo == null ? 0 : patterned ? 2 : 1;
                run.transform(slot, world, mode - kind, paint);
            } else if (joint.emission != 0) {
                run.transform(slot, world, mode - 3, joint.emission);
            } else {
                run.transform(slot, world, mode, joint.rgb);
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
