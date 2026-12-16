/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.InstancePass;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanMeshPass;

/** Each populated chunk selects detail independently. Each species still uses one draw per level across the board. */
final class VulkanTrees {
    // treeLean plus the outer branch motion in tree-crown.glsl, including vertical travel.
    private static final float MAX_LEAN = .04f;
    private static final int MESH_LEVELS = TreeLod.IMPOSTOR;
    // On Iris Xe, denser cutouts more than tripled windy forest preparation at 1080p.
    // Always allow the coarsest authored mesh, even for a very dense crown.
    private static final int MAX_SWAYING_INDICES = 3 * 2_000;
    // Rigid stems use the static cache. Keep their ribs in the light mesh when a close map resolves them.
    private static final int MAX_RIGID_INDICES = 3 * 4_000;

    private static final class Chunk {
        final VulkanLod.Group group;
        final GpuTreeInstances.Stand stand = new GpuTreeInstances.Stand(INSTANCE_FLOATS);
        float scale = Float.NaN, settles;
        int tilted;

        Chunk(VulkanLod.Group group) { this.group = group; }

        boolean update(float now, boolean rewind, boolean dissolve) {
            // An impostor can only represent an upright crown. Keep the edited stand on its meshes during a tilt.
            float pixels = tilted > 0 ? Float.MAX_VALUE : group.pixels();
            if (!rewind && pixels == scale && (settles == 0 || (dissolve && now < settles))) { return false; }
            if (rewind || now <= 0) { stand.resetLevels(); }
            scale = pixels;
            int before = stand.runs;
            settles = stand.detail(scale, now, rewind || !dissolve || now <= 0 ? 0 : TreeLod.DISSOLVE);
            return stand.runs != before;
        }
    }

    private static final class Slot {
        final String species;
        final int level, capacity;
        final boolean impostor;
        final List<GpuTreeInstances.Stand> stands;
        final FloatArray[] uploaded;
        int offset, count;

        Slot(String species, int level, FloatArray instances, boolean impostor, List<GpuTreeInstances.Stand> stands) {
            this.species = species;
            this.level = level;
            this.impostor = impostor;
            this.stands = stands;
            int first = instances.size / INSTANCE_FLOATS;
            uploaded = new FloatArray[stands.size()];
            for (var stand : stands) {
                instances.setSize(instances.size + stand.trees.get(species).size);
            }
            capacity = instances.size / INSTANCE_FLOATS - first;
        }

        /** Stand reuses unchanged runs. Only repack a draw when a contributing chunk changed this level. */
        boolean collect(FloatArray records) {
            int first = -1, end = 0, floats = 0;
            for (int i = 0; i < uploaded.length; i++) {
                var run = stands.get(i).levels(species)[level];
                var old = uploaded[i];
                if (run != old) {
                    uploaded[i] = run;
                    if (run.size > 0 || (old != null && old.size > 0)) {
                        if (first < 0) {
                            first = i;
                            offset = floats / INSTANCE_FLOATS;
                        }
                        end = i + 1;
                    }
                }
                floats += run.size;
            }
            if (first < 0) { return false; }
            // A size change shifts the remaining records. Shrinking at the tail can update just the count.
            if (floats != count * INSTANCE_FLOATS) { end = uploaded.length; }
            count = floats / INSTANCE_FLOATS;
            records.clear();
            for (int i = first; i < end; i++) { records.addAll(uploaded[i]); }
            // Flag camera-facing EID quads in the placement copy, leaving the shared stand records intact.
            if (impostor) {
                for (int at = 14; at < records.size; at += INSTANCE_FLOATS) { records.items[at] = 1; }
            }
            return true;
        }
    }

    private final List<Chunk> chunks = new ArrayList<>();
    private final Map<String, List<GpuTreeInstances.Stand>> species = new HashMap<>();
    private final List<Slot> slots = new ArrayList<>();
    private final FloatArray records = new FloatArray();
    private int firstDraw;
    private float clock;
    private boolean initial = true;
    private int firstCaster, firstFlexible, end;
    private final Map<String, Crowns> crowns = new HashMap<>();
    private final BoundingBox crown = new BoundingBox();
    private final List<Crowns> casters = new ArrayList<>();
    private final float[] sample = new float[InstancePass.WIND_FLOATS];
    private boolean blowing, shocked;
    private VulkanIndexedBatch batch;
    private VulkanMeshPass depth;
    private BitSet transmitting;
    final Layer wide = new Layer(), near = new Layer();

    /** Placements arrive in prepared chunk order and are consumed before the caller reuses the array. */
    void add(VulkanLod.Group group, String name, float diameter, float[] placement, VulkanModel[] levels,
          Matrix4 transform) {
        var bounds = crowns.get(name);
        if (bounds == null) {
            bounds = new Crowns(name, levels);
            crowns.put(name, bounds);
        }
        if (bounds.flexible) {
            // Culling reads the optional group index before replacing the record with the crown's XY shear.
            placement[12] = 1;
            crown(bounds, transform);
        } else {
            // Rigid plants respond to a passing front but never to the ambient wind.
            placement[12] = .25f;
            bounds.span = Math.max(bounds.span, diameter);
        }
        if (chunks.isEmpty() || chunks.getLast().group != group) { chunks.add(new Chunk(group)); }
        chunks.getLast().stand.add(name, diameter, placement, 0);
    }

    /** Read only the overlapping stands at installation. Keep no per-tree collision data outside a flag's reach. */
    void obstacles(BoundingBox reach, Map<String, VulkanModel[]> models, List<BoundingBox> output) {
        var pose = new Matrix4();
        var box = new BoundingBox();
        for (var chunk : chunks) {
            if (!chunk.group.box.intersects(reach)) { continue; }
            for (var entry : chunk.stand.trees.entrySet()) {
                var local = models.get(entry.getKey())[0].box();
                var run = entry.getValue();
                float[] data = run.items;
                for (int i = 0; i < run.size; i += INSTANCE_FLOATS) {
                    // GpuTreeInstances.append stores the rotated X basis and signed horizontal scale.
                    float x = data[i + 4], y = data[i + 5], scale = data[i + 3];
                    pose.setToTranslation(data[i], data[i + 1], data[i + 2]);
                    pose.val[Matrix4.M00] = x * Math.abs(scale);
                    pose.val[Matrix4.M10] = y * Math.abs(scale);
                    pose.val[Matrix4.M01] = -y * scale;
                    pose.val[Matrix4.M11] = x * scale;
                    pose.val[Matrix4.M22] = data[i + 6];
                    VulkanModel.transformBounds(box.set(local), pose);
                    if (box.intersects(reach)) { output.add(new BoundingBox(box)); }
                }
            }
        }
    }

    /** Per-species light bounds. Account for the maximum shear even at the extreme of a gust. */
    private static final class Crowns {
        final boolean flexible;
        final FloatArray boxes = new FloatArray();
        final BoundingBox local = new BoundingBox().inf();
        float span;

        Crowns(String name, VulkanModel[] levels) {
            flexible = BoardWind.sways(name);
            if (flexible) {
                // The same conservative footprint clears all three moving meshes across resolution changes.
                for (int i = 0; i < MESH_LEVELS; i++) { local.ext(levels[i].box()); }
            }
        }
    }

    private void crown(Crowns group, Matrix4 transform) {
        var box = VulkanModel.transformBounds(crown.set(group.local), transform);
        float height = Math.max(0, box.max.z - transform.val[Matrix4.M23]);
        group.span = Math.max(group.span, height);
        float reach = MAX_LEAN * height;
        group.boxes.add(box.min.x - reach, box.min.y - reach, box.min.z - .15f * reach);
        group.boxes.add(box.max.x + reach, box.max.y + reach, box.max.z + .15f * reach);
    }

    void prepare(FloatArray instances, int draw) {
        firstDraw = draw;
        int size = 0;
        for (var chunk : chunks) {
            for (var entry : chunk.stand.trees.entrySet()) {
                species.computeIfAbsent(entry.getKey(), key -> new ArrayList<>()).add(chunk.stand);
                int levels = TreeLod.pixels(entry.getKey()).length + 1;
                size = Math.addExact(size, Math.multiplyExact(entry.getValue().size, levels));
            }
        }
        instances.ensureCapacity(size);
    }

    /** End of the stationary prop draws, before the first tree or shrub. */
    int firstDraw() { return firstDraw; }

    /** The camera reorders a stand by level. An edit updates the original tree and invalidates just this stand. */
    record Placement(Chunk chunk, FloatArray source, int offset) {
        void replace(float[] pose) {
            if (VulkanPlacement.fullPose(source.items[offset + 12])) { chunk.tilted--; }
            if (VulkanPlacement.fullPose(pose[12])) { chunk.tilted++; }
            System.arraycopy(pose, 0, source.items, offset, INSTANCE_FLOATS);
            chunk.stand.resetLevels();
            chunk.scale = Float.NaN;
        }
    }

    void editor(VulkanEditorInstances instances, List<String> names) {
        for (var chunk : chunks) {
            for (var data : chunk.stand.trees.values()) {
                for (int i = 0; i < data.size; i += INSTANCE_FLOATS) {
                    int name = (int) data.items[i + 8];
                    if (name == 0) { continue; }
                    data.items[i + 8] = 0;
                    instances.tree(names.get(name - 1), new Placement(chunk, data, i));
                }
            }
        }
    }

    void reserve(String name, int level, FloatArray instances, boolean impostor) {
        var slot = new Slot(name, level, instances, impostor, species.get(name));
        slots.add(slot);
        records.ensureCapacity(slot.capacity * INSTANCE_FLOATS);
    }

    /** One placement run per species. All shadow meshes reuse it, independent of the camera's dissolve. */
    int casterCount() { return species.size(); }
    int casterDraws() { return casterCount() * MESH_LEVELS; }
    int firstCaster() { return firstCaster; }
    // The light can simplify a large crown. A section uses the original mesh with that same stable placement run.
    private int[] nearDraws;
    int nearDraw(int caster) { return nearDraws[caster - firstCaster]; }
    boolean sways() { return firstFlexible < end; }

    int[] appendCasters(int[] jobs, int[] parts, int[] camera, FloatArray instances, BitSet transmitting) {
        this.transmitting = transmitting;
        firstCaster = camera.length / InstancePass.COMMAND_WORDS;
        firstFlexible = firstCaster;
        end = firstCaster + casterCount();
        if (firstCaster == end) { return camera; }
        // Wireframe preparation has already rebased the camera indices. Share those ranges verbatim.
        int[] commands = Arrays.copyOf(camera, (firstCaster + casterDraws()) * InstancePass.COMMAND_WORDS);
        // Sort the static and flexible runs separately by projected extent. Wind moves only a suffix
        // of the second run, and a light refit can choose detail independently for both runs.
        var ordered = new ArrayList<Integer>();
        for (int i = 0; i < slots.size(); i++) {
            if (slots.get(i).level == 0) { ordered.add(i); }
        }
        ordered.sort(Comparator.<Integer, Boolean>comparing(i -> crowns.get(slots.get(i).species).flexible)
              .thenComparingDouble(i -> crowns.get(slots.get(i).species).span));
        int draw = firstCaster;
        nearDraws = new int[ordered.size()];
        for (int i : ordered) {
            nearDraws[draw - firstCaster] = firstDraw + i;
            var slot = slots.get(i);
            var bounds = crowns.get(slot.species);
            casters.add(bounds);
            if (!bounds.flexible) { firstFlexible++; }
            int budget = bounds.flexible ? MAX_SWAYING_INDICES : MAX_RIGID_INDICES;
            int mesh = firstDraw + i;
            int first = instances.size / INSTANCE_FLOATS;
            for (var stand : slot.stands) { instances.addAll(stand.trees.get(slot.species)); }
            int mask = jobs[mesh * InstancePass.JOB_WORDS + 3];
            InstancePass.writeJob(jobs, draw, first, first, slot.capacity, mask);
            // Camera mesh slots are consecutive by species. Group light commands by detail instead.
            for (int level = 0; level < MESH_LEVELS; level++) {
                int choice = mesh + level;
                while (choice < mesh + MESH_LEVELS - 1
                      && camera[choice * InstancePass.COMMAND_WORDS] > budget) {
                    choice++;
                }
                int from = choice * InstancePass.COMMAND_WORDS;
                int command = draw + level * casterCount();
                if (transmitting.get(choice)) { transmitting.set(command); }
                InstancePass.writePart(parts, command, draw, 1, choice, first);
                InstancePass.writeCommand(commands, command, camera[from], slot.capacity, camera[from + 2],
                      camera[from + 3], first);
            }
            draw++;
        }
        if (draw != end) { throw new IllegalStateException("Missing vegetation shadow level"); }
        return commands;
    }

    void install(VulkanIndexedBatch batch, VulkanMeshPass depth) {
        this.batch = batch;
        this.depth = depth;
    }

    /** On entry and exit only, transfer rigid and distant crowns between the static and moving shadow layers. */
    boolean fronts(VkCommandBuffer cmd, int first, float[] fronts, boolean active) {
        if (active) {
            batch.beginUpdates(cmd);
            batch.updateBounds(cmd, first, fronts);
            batch.endUpdates(cmd);
        }
        boolean changed = shocked != active;
        shocked = active;
        return changed;
    }

    void wind(float[] wind) {
        boolean changed = shocked || wind != null && (!blowing || !Arrays.equals(wind, sample));
        blowing = wind != null;
        if (changed) { System.arraycopy(wind, 0, sample, 0, sample.length); }
        wide.changed = changed && wide.active;
        near.changed = changed && near.active;
    }

    /** A stationary layer holds unresolved motion. A close layer draws its moving crowns with units and cloth. */
    final class Layer {
        final Rectangle area = new Rectangle();
        private final Rectangle projected = new Rectangle();
        private final BoundingBox box = new BoundingBox();
        boolean active, changed;
        // Each array partitions one group by size, selecting a single shadow mesh for each species.
        private final int[] rigid = new int[MESH_LEVELS + 1], flexible = new int[MESH_LEVELS + 1];
        private int mask, firstMoving;
        private float texels;

        private int split(float strength) {
            if (shocked) { return firstFlexible; }
            float scale = texels * BoardWind.peak(strength) * MAX_LEAN;
            int draw = firstFlexible;
            while (draw < end && casters.get(draw - firstCaster).span * scale < 1) { draw++; }
            return draw;
        }

        boolean refit(float strength) {
            return texels > 0 && firstMoving != split(strength);
        }

        // A filtered shadow sample spans two texels. Choose detail on light refits, independent of
        // the camera dissolve. A rigid plant has no sway, but it still has a projected silhouette.
        private void levels(int[] starts, int draw, int limit) {
            float samples = .5f * texels;
            starts[MESH_LEVELS] = draw;
            for (int level = MESH_LEVELS - 1; level >= 0; level--) {
                while (draw < limit && TreeLod.level(casters.get(draw - firstCaster).span * samples, 0) >= level) {
                    draw++;
                }
                starts[level] = draw;
            }
        }

        void prepare(VkCommandBuffer cmd, VulkanCamera light, int size, int mask, float strength) {
            this.mask = mask;
            texels = size / light.lightSpan();
            firstMoving = split(strength);
            levels(rigid, firstCaster, firstFlexible);
            levels(flexible, firstFlexible, end);
            if (shocked) {
                // A front can also tip rigid plants outside the normal wind envelope. The overlay
                // owns all tree shadows until the last front subsides, including its returning swing.
                area.setBounds(0, 0, size, size);
                active = true;
                return;
            }
            // Project individual crowns only on a refit. A world-space union can span the whole near map
            // even when only a handful of trees project into its corner.
            area.setBounds(0, 0, 0, 0);
            for (int i = firstMoving; i < end; i++) {
                var run = casters.get(i - firstCaster).boxes;
                for (int at = 0; at < run.size; at += 6) {
                    box.min.set(run.items[at], run.items[at + 1], run.items[at + 2]);
                    box.max.set(run.items[at + 3], run.items[at + 4], run.items[at + 5]);
                    light.shadowArea(box, size, projected);
                    if (!projected.isEmpty()) {
                        if (area.isEmpty()) { area.setBounds(projected); }
                        else { area.add(projected); }
                    }
                }
            }
            active = !area.isEmpty();
            cull(cmd, light, rigid, firstCaster, firstFlexible, null);
            cull(cmd, light, flexible, firstFlexible, firstMoving, null);
        }

        private void cull(VkCommandBuffer cmd, VulkanCamera light, int[] starts, int first, int limit, float[] wind) {
            for (int level = 0; level < MESH_LEVELS; level++) {
                int from = Math.max(first, starts[level + 1]), to = Math.min(limit, starts[level]);
                if (to > from) {
                    batch.cullRange(cmd, light.lightPlanes, from + level * casterCount(), to - from, mask, 0, 0, wind);
                }
            }
        }

        private void draw(VkCommandBuffer cmd, VulkanMeshPass pass, int[] starts, int first, int limit) {
            for (int level = 0; level < MESH_LEVELS; level++) {
                int from = Math.max(first, starts[level + 1]), to = Math.min(limit, starts[level]);
                if (to > from) {
                    batch.drawSelected(cmd, pass, from + level * casterCount(), to - from, transmitting, pass != depth);
                }
            }
        }

        void drawStatic(VkCommandBuffer cmd, VulkanMeshPass pass) {
            if (shocked) { return; }
            draw(cmd, pass, rigid, firstCaster, firstFlexible);
            draw(cmd, pass, flexible, firstFlexible, firstMoving);
        }

        void cull(VkCommandBuffer cmd, VulkanCamera light) {
            if (shocked) { cull(cmd, light, rigid, firstCaster, firstFlexible, sample); }
            cull(cmd, light, flexible, firstMoving, end, sample);
        }

        void draw(VkCommandBuffer cmd, VulkanCamera light, int size) {
            depth.bind(cmd, size, size, light.camera);
            if (shocked) { draw(cmd, depth, rigid, firstCaster, firstFlexible); }
            draw(cmd, depth, flexible, firstMoving, end);
        }
    }

    /** Only changed levels need a transfer. The GPU advances the dissolve from the original signed start time. */
    void update(VkCommandBuffer cmd, VulkanIndexedBatch batch, float now, boolean dissolve) {
        boolean changed = initial;
        for (int i = 0; i < chunks.size(); i++) { changed |= chunks.get(i).update(now, now < clock, dissolve); }
        clock = now;
        initial = false;
        if (!changed) { return; }
        boolean updating = false;
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            if (!slot.collect(records)) { continue; }
            if (!updating) {
                batch.beginUpdates(cmd);
                updating = true;
            }
            batch.patchRun(cmd, firstDraw + i, slot.offset, slot.count, records.items, records.size);
        }
        if (updating) { batch.endUpdates(cmd); }
    }

    boolean active(int fromDraw) {
        for (int i = fromDraw - firstDraw; i < slots.size(); i++) {
            if (slots.get(i).count > 0) { return true; }
        }
        return false;
    }
}
