/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;

/** Stable spatial batches of water, with one world-aligned field atlas per page. No uploads during camera pans. */
final class GpuWaterPages implements Disposable {
    static final int CHUNKS_PER_PAGE = GpuMeshPage.CHUNKS_PER_PAGE;
    private final Map<Integer, Page> pages = new HashMap<>();
    private final Array<Renderable> separate = new Array<>();
    private final Array<Renderable> falls = new Array<>();
    private final Array<Renderable> spray = new Array<>();
    private final Array<Renderable> previousSeparate = new Array<>();
    private long rebuilds;
    private long atlasUploads;
    private long maxBuildNanos;
    private boolean enabled = true;
    // Pooled copies of the parts a pass draws with a material of its own (depth, beyond), and how many are in use.
    private final Array<Renderable> copied = new Array<>();
    private int copies;
    private final Map<Material, Material> depthMaterials = new IdentityHashMap<>();
    private final Map<Material, Material> beyondMaterials = new IdentityHashMap<>();

    void setEnabled(boolean value) { enabled = value; }

    private static final class Page implements Disposable {
        final Array<Renderable> sources = new Array<>(), previous = new Array<>();
        final Array<Boolean> visibility = new Array<>();
        final Array<Renderable> copies = new Array<>();
        final GpuMeshPage mesh = new GpuMeshPage();
        GpuWaterShader.Field atlas;
        List<GpuWaterShader.Field.Prepared> images = List.of();
        int stableFrames;

        boolean build() {
            var fields = new IdentityHashMap<GpuWaterShader.Field, Boolean>();
            for (Renderable source : sources) { fields.put(water(source).batchField(), Boolean.TRUE); }
            // Traversal order is stable, including when source padding overlaps at a chunk boundary.
            var nextImages = new java.util.ArrayList<GpuWaterShader.Field.Prepared>();
            for (Renderable source : sources) {
                var field = water(source).batchField();
                if (fields.remove(field) != null) { nextImages.add(field.image); }
            }
            boolean changed = atlas == null || images.size() != nextImages.size();
            for (int i = 0; !changed && i < images.size(); i++) { changed = !images.get(i).samePixels(nextImages.get(i)); }
            if (changed) {
                disposeAtlas();
                atlas = GpuWaterShader.Field.atlas(nextImages).upload(false);
            }
            images = nextImages;
            for (Renderable source : sources) {
                Renderable copy = new Renderable().set(source);
                copy.material = new Material(source.material);
                copy.material.set(water(source).withField(atlas));
                copies.add(copy);
            }
            return changed;
        }

        void invalidateMesh() {
            mesh.dispose();
            copies.clear();
            stableFrames = 0;
        }

        private void disposeAtlas() {
            if (atlas != null) { atlas.dispose(); atlas = null; }
            images = List.of();
        }

        @Override
        public void dispose() { invalidateMesh(); disposeAtlas(); }
    }

    void begin() {
        separate.clear();
        falls.clear();
        spray.clear();
        for (Page page : pages.values()) { page.sources.clear(); page.visibility.clear(); }
    }

    void add(Array<Renderable> parts, int pageId, boolean shown, boolean waterVisible) {
        if (!waterVisible) { return; }
        for (Renderable part : parts) {
            GpuWaterShader water = water(part);
            if (enabled && water != null && water.batchField() != null && !part.material.has(GpuLiquidShader.Frame.TYPE)) {
                Page page = pages.computeIfAbsent(pageId, ignored -> new Page());
                page.sources.add(part);
                page.visibility.add(shown);
            } else if (shown) {
                if (water != null && water.mode == GpuWaterShader.Mode.SPRAY) { spray.add(part); }
                else if (water != null && water.mode == GpuWaterShader.Mode.FALL) { falls.add(part); }
                else { separate.add(part); }
            }
        }
    }

    void prepare() {
        boolean separateChanged = separate.size != previousSeparate.size;
        for (int i = 0; !separateChanged && i < separate.size; i++) { separateChanged = separate.get(i) != previousSeparate.get(i); }
        if (separateChanged) {
            forgetDerived(); previousSeparate.clear(); previousSeparate.addAll(separate);
        }
        if (!enabled) { return; }
        boolean built = false;
        for (Page page : pages.values()) {
            long buildStarted = 0;
            boolean changed = page.sources.size != page.previous.size;
            for (int i = 0; !changed && i < page.sources.size; i++) { changed = page.sources.get(i) != page.previous.get(i); }
            if (changed) {
                page.invalidateMesh(); page.previous.clear(); page.previous.addAll(page.sources);
                if (page.sources.size <= 1) { page.disposeAtlas(); }
                forgetDerived();
            } else {
                page.stableFrames++;
            }
            // Coalesce consecutive chunk installations. Geometry LOD usually leaves canonical field pixels intact.
            if (!built && page.copies.isEmpty() && page.stableFrames >= 2 && page.sources.size > 1 && page.visibility.contains(true, false)) {
                buildStarted = System.nanoTime();
                if (page.build()) { atlasUploads++; }
                built = true; rebuilds++;
                forgetDerived();
            }
            page.mesh.begin();
            for (int i = 0; i < page.sources.size; i++) {
                page.mesh.add(page.copies.isEmpty() ? page.sources.get(i) : page.copies.get(i), page.visibility.get(i));
            }
            page.mesh.update();
            // A water page merges at once, its installations coalesced above.
            if (!page.copies.isEmpty() && page.mesh.needsBuild()) { page.mesh.build(Long.MAX_VALUE); }
            if (buildStarted != 0) { maxBuildNanos = Math.max(maxBuildNanos, System.nanoTime() - buildStarted); }
        }
    }

    void render(ModelBatch batch, Environment environment, boolean depth) {
        copies = 0;
        if (enabled) {
            for (Page page : pages.values()) {
                page.mesh.forEachVisible(part -> submit(batch, environment, part, depth ? depth(part) : part.material));
            }
        }
        for (Renderable part : separate) { submit(batch, environment, part, depth ? depth(part) : part.material); }
        // Centre sorting puts the receiving pool over its own falling sheet, cutting a straight line
        // through the foot. Spray centres also describe only their origins. Composite in contact order.
        if (!depth && !falls.isEmpty()) {
            batch.flush();
            for (Renderable part : falls) { submit(batch, environment, part, part.material); }
        }
        if (!depth && !spray.isEmpty()) {
            batch.flush();
            for (Renderable part : spray) { submit(batch, environment, part, part.material); }
        }
    }

    /**
     * The far sides of the board-edge sections, for what lies beyond the board ({@link #beyondMaterial}): a page's
     * merged sections as one draw, the others as they are. After {@link #prepare}, before the water's passes.
     */
    void renderBeyond(ModelBatch batch, Environment environment) {
        copies = 0;
        BiFunction<Renderable, Material, Material> beyond = (part, material) -> beyond(material);
        if (enabled) {
            for (Page page : pages.values()) {
                page.mesh.forEachVisible((part, material) -> submit(batch, environment, part, material), beyond);
            }
        }
        for (Renderable part : separate) { submit(batch, environment, part, beyond(part.material)); }
    }

    private Material depth(Renderable part) {
        return depthMaterials.computeIfAbsent(part.material, GpuWaterPages::depthMaterial);
    }

    private Material beyond(Material material) {
        return beyondMaterials.computeIfAbsent(material, GpuWaterPages::beyondMaterial);
    }

    /** Draws {@code part} with {@code material} (none: not at all), through a pooled copy where that is not its own. */
    private void submit(ModelBatch batch, Environment environment, Renderable part, Material material) {
        if (material == null) { return; }
        if (material != part.material) {
            if (copies == copied.size) { copied.add(new Renderable()); }
            var copy = copied.get(copies++).set(part);
            copy.material = material;
            part = copy;
        }
        part.shader = null; part.environment = environment; batch.render(part);
    }

    /** The depth and beyond materials and copies, made from parts that a change of the sources replaces. */
    private void forgetDerived() {
        depthMaterials.clear(); beyondMaterials.clear(); copied.clear();
    }

    /**
     * The depth pass's material for a water surface's or board-edge section's, which bound the water: the nearest of them
     * hides the rest. Null for any other material, which the pass leaves out.
     */
    static Material depthMaterial(Material original) {
        GpuWaterShader water = original.get(GpuWaterShader.class, GpuWaterShader.TYPE);
        if (water == null || water.mode != GpuWaterShader.Mode.SURFACE && water.mode != GpuWaterShader.Mode.CUT) { return null; }
        Material material = new Material(original);
        material.set(water.depth());
        material.remove(BlendingAttribute.Type);
        material.set(new DepthTestAttribute(GL20.GL_LEQUAL, true));
        return material;
    }

    /**
     * A board-edge section's far side, seen from within the water, for what lies beyond the board
     * ({@link GpuWaterShader#beyond}). Null for any other material.
     */
    static Material beyondMaterial(Material original) {
        GpuWaterShader water = original.get(GpuWaterShader.class, GpuWaterShader.TYPE);
        if (water == null || water.mode != GpuWaterShader.Mode.CUT) { return null; }
        Material material = new Material(original);
        material.id = original.id + ":beyond";
        material.set(water.beyond());
        material.set(IntAttribute.createCullFace(GL20.GL_FRONT));
        return material;
    }

    /** The exposed water section at the board edge, also prepared for single-hex editor samples. */
    static Material cutMaterial(Material original) {
        Material material = new Material(original);
        material.id = original.id + ":cut";
        material.remove(GpuLiquidShader.Frame.TYPE);
        material.set(original.get(GpuWaterShader.class, GpuWaterShader.TYPE).cut());
        return material;
    }

    private static GpuWaterShader water(Renderable part) { return part.material.get(GpuWaterShader.class, GpuWaterShader.TYPE); }
    long rebuilds() { return rebuilds; }
    long atlasUploads() { return atlasUploads; }
    long maxBuildNanos() { return maxBuildNanos; }

    long atlasBytes() {
        long bytes = 0;
        for (Page page : pages.values()) {
            if (page.atlas != null) { bytes += (long) page.atlas.texture.getWidth() * page.atlas.texture.getHeight() * 4; }
        }
        return bytes;
    }

    @Override
    public void dispose() {
        pages.values().forEach(Page::dispose); pages.clear(); separate.clear(); falls.clear(); spray.clear();
        forgetDerived(); previousSeparate.clear();
    }
}
