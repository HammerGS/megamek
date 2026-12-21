/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.clientGUI.boardview.BoardMarker;
import org.megamek.render.FloatArray;
import org.megamek.render.IntArray;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanIndexedBatch;
import org.megamek.render.vulkan.VulkanInstancePass;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanUploads;

/** Independently uploaded token and model geometry. Each page has its own draw indices and texture layers. */
final class VulkanUnitPage {
    static final class Group {
        final GpuUnitModel model;
        final VulkanUnitRun run;
        final GpuUnitInstance[] poses, active;
        final VulkanUnitParts.Assembly[] assemblies;
        final BoardScene.Unit[] shown;
        final Vector3[] positions;
        int used, required;

        Group(GpuUnitModel model, VulkanUnitRun run) {
            this.model = model;
            this.run = run;
            poses = new GpuUnitInstance[run.capacity];
            active = new GpuUnitInstance[run.capacity];
            assemblies = new VulkanUnitParts.Assembly[run.capacity];
            shown = new BoardScene.Unit[run.capacity];
            positions = new Vector3[run.capacity];
        }
    }

    /** A cutout and indirect draw per kind. Each instance supplies its own colour. */
    record Symbol(GpuUnitModel model, VulkanUnitRun run) { }

    final List<VulkanUnitRun> runs = new ArrayList<>();
    final BitSet symbolDraws = new BitSet();
    final Map<BoardScene.Pixels, Group> groups = new LinkedHashMap<>();
    final VulkanUnitParts models;
    VulkanMaterials.Artwork artwork;
    VulkanIndexedBatch batch;
    private VulkanScene.Batch geometry;
    int binding, transitionOffset, symbolsAndTokens, draws;
    private List<BoardScene.Pixels> paint;
    private float[] extents;
    int sharedPaint = -1;
    int iconWidth, iconHeight;
    boolean effects, clearing;

    VulkanUnitPage(VulkanUnitParts models) { this.models = models; }

    int patternLayer(BoardScene.Pixels image) {
        return paint == null ? -1 : paint.indexOf(image);
    }

    void pack(VulkanArtwork source, Map<BoardScene.Pixels, Integer> counts, Map<BoardMarker.Kind, Integer> needed,
          Map<BoardMarker.Kind, Symbol> symbols, BoardScene.Pixels contact,
          List<BoardScene.Unit> roster, int firstId, int capacity, List<VulkanUnitPage> installed) {
        var kinds = List.copyOf(needed.keySet());
        var images = new ArrayList<>(counts.keySet());
        for (var kind : kinds) { images.add(GpuMarkers.artwork(kind)); }
        var patterns = new ArrayList<BoardScene.Pixels>();
        var surfaces = models.prepare(patterns, roster);
        // Existing paint arrays already include the complete damage mip chain. Only upload new combinations.
        float[] resident = null;
        if (surfaces != null) {
            for (var page : installed) {
                if (patterns.equals(page.paint)) {
                    paint = page.paint;
                    extents = page.extents;
                    resident = extents;
                    sharedPaint = page.binding;
                    break;
                }
            }
        }
        var tokens = source.tokens(images);
        iconWidth = tokens.layers().width();
        iconHeight = tokens.layers().height();
        artwork = source.pack(tokens.layers(), patterns, surfaces, firstId, capacity, resident);
        transitionOffset = capacity == 0 ? 0 : (int) artwork.surfaces().parameters()[1] * 4;
        if (artwork.paint() != null) {
            paint = List.copyOf(patterns);
            extents = Arrays.copyOfRange(artwork.surfaces().parameters(), surfaces.parameters().length, transitionOffset);
        }
        var vertices = new FloatArray(tokens.vertices() * 16);
        var indices = new IntArray(tokens.indices());
        for (int draw = 0; draw < images.size(); draw++) {
            var image = images.get(draw);
            var kind = draw < counts.size() ? null : kinds.get(draw - counts.size());
            // Leave room for more of the same symbol without rebuilding the roster after each placement.
            int count = kind == null ? counts.get(image) : Math.max(4, Integer.highestOneBit(needed.get(kind)) * 2);
            var token = tokens.contours().get(draw);
            int vertex = vertices.size / 16, start = indices.size;
            float radius = token.append(vertices, indices, image, artwork.tokens(), draw, image == contact);
            var run = new VulkanUnitRun(this, count, vertex, start, token.indexCount(), radius);
            if (kind == null) {
                groups.put(image, new Group(token.visual(), run));
            } else {
                symbols.put(kind, new Symbol(token.visual(), run));
            }
            if (kind != null || image == contact) { symbolDraws.set(run.draw); }
        }
        symbolsAndTokens = runs.size();
        models.append(this, vertices, indices);
        int draws = runs.size();
        int[] jobs = new int[draws * JOB_WORDS], parts = new int[draws * PART_WORDS];
        int[] commands = new int[draws * COMMAND_WORDS];
        float[] bounds = new float[draws * 4];
        for (var run : runs) {
            writeJob(jobs, run.draw, run.first, run.first, 0);
            writePart(parts, run.draw, run.draw, 1, run.draw, run.first);
            writeCommand(commands, run.draw, run.length, 0, run.start, run.vertex, run.first);
            bounds[4 * run.draw + 3] = run.radius;
        }
        geometry = new VulkanScene.Batch(vertices.shrink(), indices.shrink(), new float[runs.getLast().end() * INSTANCE_FLOATS],
              jobs, parts, bounds, commands, null);
    }

    int uploadBytes(VulkanDevice gpu) { return geometry.uploadBytes(gpu); }

    void upload(VulkanDevice gpu, VulkanInstancePass visibility, VulkanUploads uploads, boolean offsets) {
        batch = geometry.upload(gpu, visibility, uploads, offsets);
        geometry = null;
        artwork = null;
    }
}
