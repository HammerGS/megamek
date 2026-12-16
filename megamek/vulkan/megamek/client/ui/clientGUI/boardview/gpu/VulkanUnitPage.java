/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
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
    final Map<BoardScene.Pixels, Group> groups = new LinkedHashMap<>();
    final VulkanUnitParts models;
    VulkanMaterials.Artwork artwork;
    VulkanIndexedBatch batch;
    private VulkanScene.Batch geometry;
    int binding, transitionOffset, symbolsAndTokens, draws;
    private List<BoardScene.Pixels> paint;
    private float[] extents;
    int sharedPaint = -1;
    boolean effects, clearing;

    VulkanUnitPage(VulkanUnitParts models) { this.models = models; }

    void pack(Map<BoardScene.Pixels, Integer> counts, Map<BoardMarker.Kind, Integer> needed,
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
                    resident = page.extents;
                    sharedPaint = page.binding;
                    break;
                }
            }
        }
        artwork = VulkanArtwork.pack(images, patterns, surfaces, firstId, capacity, resident);
        transitionOffset = capacity == 0 ? 0 : (int) artwork.surfaces().parameters()[1] * 4;
        if (artwork.paint() != null) {
            paint = List.copyOf(patterns);
            extents = Arrays.copyOfRange(artwork.surfaces().parameters(), surfaces.parameters().length, transitionOffset);
        }
        var vertices = new FloatArray();
        var indices = new IntArray();
        for (int draw = 0; draw < images.size(); draw++) {
            var image = images.get(draw);
            var kind = draw < counts.size() ? null : kinds.get(draw - counts.size());
            // Leave room for more of the same symbol without rebuilding the roster after each placement.
            int count = kind == null ? counts.get(image) : Math.max(4, Integer.highestOneBit(needed.get(kind)) * 2);
            var token = VulkanToken.create(image);
            var run = new VulkanUnitRun(this, count, vertices.size / 16, indices.size, token.indices().length, token.radius());
            if (kind == null) {
                groups.put(image, new Group(token.visual(), run));
                run.symbol = image == contact;
            } else {
                symbols.put(kind, new Symbol(token.visual(), run));
                run.symbol = true;
            }
            var local = UnitBounds.local(token.visual().instance);
            float sx = 2 / Math.max(.001f, local.getWidth());
            float sy = 2 / Math.max(.001f, local.getHeight());
            var tint = image == contact ? GpuColor.linear(GpuMarkers.color(GpuMarkers.SENSOR_RGB)) : null;
            float[] data = token.vertices();
            for (int i = 0; i < data.length; i += 16) {
                data[i + 6] *= (float) image.width() / artwork.tokens().width();
                data[i + 7] *= (float) image.height() / artwork.tokens().height();
                if (tint != null) {
                    // Both faces and the rim of a spinning contact carry the same solid marker color.
                    data[i + 8] = tint.r;
                    data[i + 9] = tint.g;
                    data[i + 10] = tint.b;
                }
                data[i + 12] = (data[i] - local.getCenterX()) * sx;
                data[i + 13] = (data[i + 1] - local.getCenterY()) * sy;
                data[i + 14] = data[i + 2] / MeepleVisual.HEIGHT;
                data[i + 15] = draw;
            }
            vertices.addAll(data);
            indices.addAll(token.indices());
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
