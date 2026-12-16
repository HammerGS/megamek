/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import org.megamek.render.vulkan.VulkanMaterials;

/** Rigid parts share geometry across units. A moving joint changes an instance transform, never its mesh. */
final class VulkanUnitParts {
    // Damage transform, projection scale and layer, three rest rows, stripe and opacity (unit.vert).
    private static final int JOINT_FLOATS = 6 * 4;

    record Preview(float loss, UnitDamageDisplay.Location location) {
        static final Preview ACTUAL = new Preview(-1, UnitDamageDisplay.Location.ALL);

        BoardScene.LocationDamage damage(GpuUnitModel visual, BoardScene.UnitModel model) {
            if (loss < 0 || visual.infantry()) { return model.damage(); }
            return UnitDamageDisplay.preview(model.damage(), model.state().structure().anatomy() != null,
                  loss, visual.damageLocation(location));
        }
    }

    private record Key(int id, int part) { }
    private record Surface(UnitGeometry mesh, int start, int length, float roughness, float metal, String board) {
        static Surface of(NodePart part) {
            var range = part.meshPart;
            var material = part.material;
            var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
            return new Surface(UnitMesh.geometry(part), range.offset, range.size,
                  finish == null ? .85f : finish.roughness, finish == null ? 0 : finish.metallic,
                  finish == null ? null : finish.board);
        }

        /** Remap only referenced vertices. Several material ranges can occupy the same source buffer. */
        float pack(FloatArray vertices, IntArray indices, int layer) {
            float[] data = mesh.vertices();
            int[] remap = new int[mesh.count()];
            Arrays.fill(remap, -1);
            int count = 0;
            float radius2 = 0;
            var point = new Vector3();
            for (int i = start; i < start + length; i++) {
                int index = mesh.index(i);
                if (remap[index] < 0) {
                    remap[index] = count++;
                    int at = index * mesh.stride();
                    int position = at + mesh.position(), normal = at + mesh.normal(), color = at + mesh.color();
                    point.set(data[position], data[position + 1], data[position + 2]);
                    radius2 = Math.max(radius2, point.len2());
                    vertices.add(point.x, point.y, point.z);
                    vertices.add(data[normal], data[normal + 1], data[normal + 2]);
                    if (layer < 0) { vertices.add(roughness, metal); }
                    else { vertices.add(data[at + mesh.uv()], data[at + mesh.uv() + 1]); }
                    vertices.add(data[color], data[color + 1], data[color + 2], layer);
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

    record Joint(Node node, NodePart part, Range range, int rgb, int emission, int damage, int fighter) {
        VulkanUnitRun run() { return range.run; }
        boolean visible(GpuUnitInstance pose) { return part.enabled && pose.visible(node); }

        static Joint of(Node node, NodePart part, Range range, Map<NodePart, Integer> damage, int fighter) {
            var material = part.material;
            var diffuse = material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            var glow = material.get(ColorAttribute.class, ColorAttribute.Emissive);
            int rgb = diffuse == null ? 0xffffff : VulkanRig.rgb(diffuse.color);
            int layer = material.id.endsWith(UnitDamageDisplay.WRECKED_SUFFIX) ? 1 : damage.getOrDefault(part, 0);
            return new Joint(node, part, range, "paint".equals(material.id) ? -1 : rgb,
                  glow == null ? 0 : VulkanRig.rgb(glow.color), layer, fighter);
        }
    }

    record Assembly(BoardScene.UnitModel model, VulkanRig rig, List<Joint> joints, int first, Preview preview,
          UnitModelState.Appearance projected) {
        boolean matches(BoardScene.Unit unit, Preview requested) {
            if (!requested.equals(preview)) { return false; }
            var next = unit.model();
            if (!model.damage().equals(next.damage())) { return false; }
            if (model.state().pose().dead() != unit.dead()) { return false; }
            var a = model.state().appearance();
            var b = next.state().appearance();
            // A paint change must preserve the animator and its LOD hysteresis.
            return a == b || a != null && b != null && a.searchlightOn() == b.searchlightOn()
                  && a.inoperableEquipment().equals(b.inoperableEquipment()) && a.fighters().equals(b.fighters());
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

    private static UnitModelState.Camo camo(BoardScene.UnitModel model, int fighter) {
        var appearance = model.state().appearance();
        if (appearance == null) { return null; }
        return fighter < 0 ? appearance.camo() : appearance.fighters().getOrDefault(fighter, appearance).camo();
    }

    private static BoardScene.Pixels marker(UnitModelState.Camo camo) {
        return camo == null || camo.marker() == null ? null : camo.marker().image();
    }

    private static int layer(Map<BoardScene.Pixels, Integer> patterns, BoardScene.Pixels image, int first) {
        return image == null ? -1 : patterns.computeIfAbsent(image, key -> first + patterns.size());
    }

    private static void parameters(FloatArray data, Map<BoardScene.Pixels, Integer> patterns, int first,
          UnitModelState.Camo camo, int seed, BoundingBox box, Node node) {
        var t = UnitDamageDisplay.transform(seed);
        data.add(t.cos(), t.sin(), t.offsetU(), t.offsetV());
        int layer = layer(patterns, camo == null ? null : camo.image(), first);
        if (node == null) {
            data.add(1, 1, 1, layer); // Tokens carry normalized rest coordinates on each vertex.
            data.setSize(data.size + 12);
        } else {
            data.add(2 / Math.max(.0001f, box.getWidth()), 2 / Math.max(.0001f, box.getHeight()),
                  1 / Math.max(.0001f, box.getDepth()), layer);
            var m = node.globalTransform.val;
            data.add(m[Matrix4.M00], m[Matrix4.M01], m[Matrix4.M02], m[Matrix4.M03] - box.getCenterX());
            data.add(m[Matrix4.M10], m[Matrix4.M11], m[Matrix4.M12], m[Matrix4.M13] - box.getCenterY());
            data.add(m[Matrix4.M20], m[Matrix4.M21], m[Matrix4.M22], m[Matrix4.M23] - box.min.z);
        }
        data.add(layer(patterns, marker(camo), first), node == null ? MeepleVisual.DAMAGE_OPACITY : 1, 0, 0);
    }

    /** Resolve the roster before uploading artwork. All detail levels share the same fixed surface maps. */
    VulkanMaterials.UnitSurfaces prepare(List<BoardScene.Pixels> images, List<BoardScene.Unit> roster) {
        var parameters = new FloatArray();
        parameters.add(0, 0, 0, 0); // VulkanArtwork appends the image extents and supplies their offset.
        var patterns = new LinkedHashMap<BoardScene.Pixels, Integer>();
        for (var unit : roster) {
            if (!supported(unit)) { continue; }
            var visual = library.get(unit.model(), unit.id(), unit.part());
            int first = (parameters.size - 4) / JOINT_FLOATS;
            var assembly = dress(unit, visual, first, null, Preview.ACTUAL);
            units.put(new Key(unit.id(), unit.part()), assembly);
            parameters(parameters, patterns, images.size(), camo(unit.model(), -1), unit.id(), null, null);
            if (assembly.joints().isEmpty()) { continue; }
            var box = UnitBounds.local(visual.instance);
            var members = new HashMap<Integer, BoundingBox>();
            for (var joint : assembly.joints()) {
                var area = joint.fighter < 0 ? box : members.computeIfAbsent(joint.fighter, member ->
                      visual.instance.getNode("fighter-" + member).extendBoundingBox(new BoundingBox(), true));
                parameters(parameters, patterns, images.size(), camo(unit.model(), joint.fighter),
                      UnitDamageDisplay.seed(unit.id(), joint.node.id), area, joint.node);
            }
        }
        images.addAll(patterns.keySet());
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

    void append(VulkanUnitPage page, FloatArray vertices, IntArray indices) {
        for (var entry : ranges.entrySet()) {
            var surface = entry.getKey();
            var range = entry.getValue();
            int vertex = vertices.size / 16, start = indices.size;
            float radius = surface.pack(vertices, indices, range.layer);
            range.run = new VulkanUnitRun(page, range.count, vertex, start, surface.length(), radius);
        }
    }

    /** A fresh CPU pose resets removed parts on repair. All joints, including hidden ones, already have slots. */
    private Assembly dress(BoardScene.Unit unit, GpuUnitModel visual, int first, Assembly previous, Preview preview) {
        var rig = previous == null ? null : previous.rig();
        var joints = new ArrayList<Joint>();
        if (visual != null && !visual.rigs().isEmpty()) {
            if (rig == null) { rig = new VulkanRig(surfaces, current, crowds); }
            var shown = preview.damage(visual, unit.model());
            rig.dress(visual, unit, shown);
            var instance = rig.instance;
            if (unit.dead() && UnitDamageDisplay.prepareWreck(instance, visual) == UnitDamageDisplay.Wreck.BODY) {
                shown = UnitDamageDisplay.body(UnitDamageDisplay.Stage.BODY_100);
            }
            var damage = new IdentityHashMap<NodePart, Integer>();
            shown.stages().forEach((location, stage) -> UnitDamageDisplay.forParts(instance, location,
                  (node, part) -> damage.put(part, 2 + stage.ordinal())));
            var appearance = unit.model().state().appearance();
            for (var node : rig.instance.nodes) {
                gather(node, joints, damage, appearance == null ? -1 : appearance.fighter(node.id));
            }
        }
        return new Assembly(unit.model(), rig, joints, first, preview,
              previous == null ? unit.model().state().appearance() : previous.projected());
    }

    private void gather(Node node, List<Joint> joints, Map<NodePart, Integer> damage, int fighter) {
        for (var part : node.parts) {
            var range = ranges.computeIfAbsent(Surface.of(part), ignored -> new Range());
            if (range.run == null) { range.count++; }
            joints.add(Joint.of(node, part, range, damage, fighter));
        }
        for (var child : node.getChildren()) { gather(child, joints, damage, fighter); }
    }

    int draws() { return ranges.size(); }

    boolean fits(BoardScene.Unit unit, boolean streaming) {
        var assembly = units.get(new Key(unit.id(), unit.part()));
        if (assembly == null || !streaming && !library.assembled(unit.model(), unit.id(), unit.part())) { return false; }
        var visual = library.loaded(unit.model(), unit.id(), unit.part());
        if (visual != null && !visual.rigs().isEmpty()
              && (assembly.rig == null || assembly.rig.instance.visual() != visual)) {
            return false;
        }
        var before = assembly.projected();
        var after = unit.model().state().appearance();
        if (before == after) { return true; }
        if (after != null && !after.fighters().isEmpty()
              && (before == null || !before.fighters().equals(after.fighters()))) { return false; }
        var camo = camo(unit.model(), -1);
        if (camo == null) { return true; }
        var old = before == null ? null : before.camo();
        return (camo.image() == null || old != null && camo.image().equals(old.image()))
              && java.util.Objects.equals(marker(camo), marker(old));
    }

    Assembly pose(BoardCamera camera, BoardScene.Unit unit, UnitPlacement travel, UnitPlayback playback, Vector3 door,
          float clock, float seconds, boolean instant, Preview preview) {
        if (!supported(unit)) { return null; }
        var key = new Key(unit.id(), unit.part());
        var assembly = units.get(key);
        if (assembly.rig() == null || assembly.rig().instance.visual()
              != library.loaded(unit.model(), unit.id(), unit.part())) { return null; }
        if (!assembly.matches(unit, preview)) {
            assembly = dress(unit, assembly.rig().instance.visual(), assembly.first, assembly, preview);
            units.put(key, assembly);
        }
        assembly.rig().pose(camera, unit, travel, playback, door, clock, seconds, instant, preview.loss);
        return assembly;
    }

    void writeToken(BoardScene.Unit unit, VulkanUnitRun token, Matrix4 pose, Preview preview, int id) {
        var appearance = unit.model().state().appearance();
        var stage = preview.loss >= 0 ? UnitDamageDisplay.bodyStage(preview.loss)
              : appearance == null ? null : appearance.bodyStage();
        int index = units.get(new Key(unit.id(), unit.part())).first;
        int mode = -1 - (index * 16 + (stage == null ? 0 : 2 + stage.ordinal())) * 4;
        int slot = token.used++;
        paint(token, slot, pose, mode, camo(unit.model(), -1));
        token.records[slot * INSTANCE_FLOATS + 15] = id;
    }

    private static void paint(VulkanUnitRun run, int slot, Matrix4 pose, int mode, UnitModelState.Camo camo) {
        boolean patterned = camo != null && camo.image() != null;
        float paint = camo == null ? 0xffffff : camo.rgb() & 0xffffff;
        if (patterned) {
            paint = Float.intBitsToFloat(Float.floatToFloat16(Math.floorMod(camo.rotation(), 360)) << 16
                  | Short.toUnsignedInt(Float.floatToFloat16(camo.density())));
        }
        int kind = camo == null ? 0 : patterned ? 2 : 1;
        run.transform(slot, pose, mode - kind, paint);
    }

    /** Copy joint transforms only after the last aiming correction. */
    void write(Assembly assembly, BoardScene.Unit unit, int id, boolean thermal) {
        var rig = assembly.rig();
        float heat = GpuThermalUnits.intensity(unit.heat());
        int index = assembly.first + 1;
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
                paint(run, slot, world, mode, camo(unit.model(), joint.fighter));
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
