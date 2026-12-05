/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;

/**
 * Small ranges shared by nearby chunks: the surface scars' patches (GpuSurfaceScars). Large meshes keep their original
 * storage. Partial pages select visible ranges in their existing buffers, preserving chunk culling. Camera movement
 * never rebuilds a page. Only replacement source ranges invalidate it. Perspective passes retain the original
 * projected-detail uniforms.
 */
final class GpuTerrainPages implements Disposable {
    static final int CHUNKS_PER_PAGE = GpuMeshPage.CHUNKS_PER_PAGE;
    private static final int MAX_PART_INDICES = 8192;
    private static final int MAX_PAGE_INDICES = 65536;
    private final Predicate<Renderable> eligible;
    private final boolean perspective;
    private final Map<Integer, GpuMeshPage> pages = new HashMap<>();
    private final Array<Renderable> separate = new Array<>();
    private final BiPredicate<GpuMeshPage, Renderable> joins = this::joins;
    private boolean enabled = true, active;
    private long rebuilds;

    GpuTerrainPages(Predicate<Renderable> eligible) { this(eligible, false); }
    GpuTerrainPages(Predicate<Renderable> eligible, boolean perspective) { this.eligible = eligible; this.perspective = perspective; }

    void setEnabled(boolean value) { enabled = value; }

    void begin(Camera camera) {
        active = enabled && (perspective || camera.projection.val[Matrix4.M33] != 0);
        separate.clear();
        if (active) { pages.values().forEach(GpuMeshPage::begin); }
    }

    /** Supply every chunk, including invisible ones, so visibility cannot change a page's geometry. */
    void add(Array<Renderable> parts, int pageId, boolean visible) {
        if (!active && !visible) { return; }
        GpuMeshPage page = active ? pages.computeIfAbsent(pageId, ignored -> new GpuMeshPage()) : null;
        for (Renderable part : parts) {
            // An empty part draws nothing and copies nothing.
            if (part.meshPart.size == 0) { continue; }
            if (!(active && page.offer(part, visible, joins)) && visible) { separate.add(part); }
        }
    }

    /** Whether a part goes into the page, filled as far as it: small indexed triangles while the page has room. */
    private boolean joins(GpuMeshPage page, Renderable part) {
        return part.meshPart.mesh.getNumIndices() > 0 && part.meshPart.size % 3 == 0
              && part.meshPart.size <= MAX_PART_INDICES
              && page.indices + part.meshPart.size <= MAX_PAGE_INDICES && eligible.test(part);
    }

    /** Advance geometry preparation before submitting draws, so a busy batch cannot consume the merge budget. */
    void advance(long deadline) {
        if (active) {
            for (GpuMeshPage page : pages.values()) { if (page.advance(deadline)) { rebuilds++; } }
        }
    }

    void render(ModelBatch batch, Environment environment) {
        if (active) {
            for (GpuMeshPage page : pages.values()) { page.render(batch, environment); }
        }
        for (Renderable part : separate) {
            part.shader = null;
            part.environment = environment;
            batch.render(part);
        }
    }

    long rebuilds() { return rebuilds; }

    @Override
    public void dispose() {
        pages.values().forEach(GpuMeshPage::dispose);
        pages.clear();
        separate.clear();
    }
}
