/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Function;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.Shader;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.utils.RenderableSorter;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Array;

/**
 * Group opaque shaders unless ground cover needs the original depth order; transparency keeps its depth ordering. Each
 * part's keys are taken once a sort (Key), and libGDX's sort orders them as DefaultRenderableSorter would the parts.
 */
final class GpuOpaqueSorter implements RenderableSorter {
    /**
     * Attributes that set only uniforms: the terrain's and the units' programs draw a material with or without them
     * (GpuTerrain drawsLayout, GpuUnitShader.Layout). Their draws still sort in runs of their own, in the order first
     * met, as when each took a program of its own: the draw order and its depth-tie winners stay.
     */
    static final long PER_DRAW = GpuBuildingPaint.TYPE | GpuModelLight.TYPE | GpuUnitCamouflage.Paint.TYPE
          | UnitDamageDisplay.Overlay.TYPE;
    private static final int RUNS = 1 << Long.bitCount(PER_DRAW);
    private boolean groupShaders = true;
    /** A shader's draws' place in the order, by their {@link #run}; -1 where none was met. */
    private final Map<Shader, int[]> shaderOrder = new IdentityHashMap<>();
    private final Map<Shader, int[]> groupOrder = new IdentityHashMap<>();
    private int groups;
    private final Function<Shader, Shader> group;
    private final Function<Material, String> variant;
    private final Map<Material, String> variants = new IdentityHashMap<>();
    private final Vector3 centre = new Vector3();
    // The parts' keys, kept from sort to sort; this sort's in its order (sorted).
    private final Array<Key> keys = new Array<>(), sorted = new Array<>();
    private final Comparator<Key> order = this::compare;

    GpuOpaqueSorter() { this(Function.identity()); }

    /** Shaders with one {@code group} sort as one shader: their draws keep their mutual order and tie winners. */
    GpuOpaqueSorter(Function<Shader, Shader> group) { this(group, null); }

    /**
     * {@code variant} names a material's place inside its group (null: none): a group's draws sort by it before
     * distance, so each of the group's programs draws in one run instead of binding once a draw. The name must not
     * depend on which of the group's programs draws the material: a program swapped in then keeps the order and the
     * depth-tie winners.
     */
    GpuOpaqueSorter(Function<Shader, Shader> group, Function<Material, String> variant) {
        this.group = group;
        this.variant = variant;
    }

    /** Materials are replaced at a terrain update: forget their names. */
    void clear() { variants.clear(); }

    /**
     * A part's sort keys, taken once a sort: whether it blends; libGDX's distance key, an int of 1000 x the squared
     * camera distance of its centre (DefaultRenderableSorter); opaque, its shader's place; blended, its exact squared
     * distance. Its paint layer, road coat, road layer, ice and variant are asked as compare first needs them, in the
     * comparisons today's compare asked them in: a first ask can register an attribute type, whose bit then follows.
     */
    private static final class Key {
        Renderable part;
        boolean blended, painted, roaded, road, layered, iced, ice;
        int shader, distance;
        float far, layer;
        GpuDecalOrder paint;
        String variant;
    }

    @Override
    public void sort(Camera camera, Array<Renderable> renderables) {
        groupShaders = true;
        shaderOrder.clear();
        groupOrder.clear();
        groups = 0;
        for (Renderable renderable : renderables) {
            if (renderable.material.has(GpuGroundCover.Wind.TYPE)) {
                // Grass intersects the ground at depth-buffer precision. Keep its original tie winners,
                // using one ordering for the whole pass so the comparator remains transitive.
                groupShaders = false;
                break;
            }
            // Allocation identity used to reshuffle groups when programs were recreated, changing depth ties
            // and early depth rejection. Encounter order is stable for the same submitted scene.
            int run = run(renderable.material);
            int[] order = shaderOrder.computeIfAbsent(renderable.shader, ignored -> unmet());
            if (order[run] < 0) {
                int[] runs = groupOrder.computeIfAbsent(group.apply(renderable.shader), ignored -> unmet());
                if (runs[run] < 0) { runs[run] = groups++; }
                order[run] = runs[run];
            }
        }
        sorted.clear();
        for (int i = 0; i < renderables.size; i++) {
            if (i == keys.size) { keys.add(new Key()); }
            Key key = keys.get(i);
            take(key, renderables.get(i), camera.position);
            sorted.add(key);
        }
        // Array#sort, as DefaultRenderableSorter#sort sorts the parts: the same comparisons give the same order.
        sorted.sort(order);
        for (int i = 0; i < sorted.size; i++) {
            Key key = sorted.get(i);
            renderables.set(i, key.part);
            key.part = null;
            key.paint = null;
            key.variant = null;
        }
        sorted.clear();
    }

    private void take(Key key, Renderable part, Vector3 eye) {
        key.part = part;
        var blend = part.material.get(BlendingAttribute.class, BlendingAttribute.Type);
        key.blended = blend != null && blend.blended;
        key.painted = key.roaded = key.layered = key.iced = false;
        if (key.blended) {
            // The default integer distance key saturates on large boards, losing transparent primitive order.
            key.far = centre.set(part.meshPart.center).mul(part.worldTransform).dst2(eye);
        } else if (groupShaders) {
            key.shader = shaderOrder.get(part.shader)[run(part.material)];
        }
        key.distance = (int) (1000f * eye.dst2(translation(part.worldTransform, part.meshPart.center, centre)));
    }

    /** Which of the {@link #PER_DRAW} attributes a material has, as a number below {@link #RUNS}. */
    private static int run(Material material) { return (int) Long.compress(material.getMask(), PER_DRAW); }

    private static int[] unmet() {
        int[] runs = new int[RUNS];
        Arrays.fill(runs, -1);
        return runs;
    }

    /** The point DefaultRenderableSorter measures a part's distance at. */
    private static Vector3 translation(Matrix4 worldTransform, Vector3 center, Vector3 output) {
        if (center.isZero()) {
            worldTransform.getTranslation(output);
        } else if (!worldTransform.hasRotationOrScaling()) {
            worldTransform.getTranslation(output).add(center);
        } else {
            output.set(center).mul(worldTransform);
        }
        return output;
    }

    private int compare(Key left, Key right) {
        if (left.blended && right.blended) {
            GpuDecalOrder paintA = paint(left), paintB = paint(right);
            // Authored paint follows other surface coats. Mesh centres and texture batches cannot order it.
            if ((paintA == null) != (paintB == null)) { return paintA == null ? -1 : 1; }
            if (paintA != null) {
                int layer = paintA.compareTo(paintB);
                if (layer != 0) { return layer; }
            }
            boolean roadA = road(left), roadB = road(right);
            // Road coats lie on opaque support: draw their base before wear/paint, then other transparency.
            // Chunk mesh centres cannot order overlapping coats reliably, especially after batching masks.
            if (roadA != roadB) { return roadA ? -1 : 1; }
            if (roadA) {
                int layer = Float.compare(layer(left), layer(right));
                if (layer != 0) { return layer; }
                // Coats of one layer in one mesh blend in index order, as the one merged draw of their chunk does.
                if (left.part.meshPart.mesh == right.part.meshPart.mesh) {
                    return Integer.compare(left.part.meshPart.offset, right.part.meshPart.offset);
                }
            }
            // A lake slab's margin floats over the open water beside it: blend the ice after that water.
            boolean iceA = ice(left), iceB = ice(right);
            if (iceA != iceB) { return iceA ? 1 : -1; }
            return Float.compare(right.far, left.far);
        }
        if (groupShaders && !left.blended && !right.blended) {
            int shader = Integer.compare(left.shader, right.shader);
            if (shader != 0) { return shader; }
            if (variant != null && left.part.material != right.part.material) {
                int order = variant(left).compareTo(variant(right));
                if (order != 0) { return order; }
            }
        }
        // DefaultRenderableSorter#compare.
        if (left.blended != right.blended) { return left.blended ? 1 : -1; }
        final float distance = left.distance - right.distance;
        final int result = distance < 0 ? -1 : (distance > 0 ? 1 : 0);
        return left.blended ? -result : result;
    }

    private static GpuDecalOrder paint(Key key) {
        if (!key.painted) {
            key.paint = key.part.material.get(GpuDecalOrder.class, GpuDecalOrder.TYPE);
            key.painted = true;
        }
        return key.paint;
    }

    private static boolean road(Key key) {
        if (!key.roaded) {
            key.road = key.part.material.has(GpuRoadMaterial.Mask.TYPE);
            key.roaded = true;
        }
        return key.road;
    }

    private static float layer(Key key) {
        if (!key.layered) {
            key.layer = GpuRoadMaterial.layer(key.part.material);
            key.layered = true;
        }
        return key.layer;
    }

    private static boolean ice(Key key) {
        if (!key.iced) {
            key.ice = GpuIceShader.floating(key.part.material);
            key.iced = true;
        }
        return key.ice;
    }

    private String variant(Key key) {
        if (key.variant == null) { key.variant = variants.computeIfAbsent(key.part.material, variant); }
        return key.variant;
    }
}
