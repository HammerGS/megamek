/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Color;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanTarget;

/** Retain a cut's geometry, rest coordinates and page until the pieces finish tumbling. */
final class VulkanCasualtyPass implements AutoCloseable {
    private static final int STRIDE = 16 * Float.BYTES;

    private record Source(MeepleCasualties.Casualty casualty, int revision, VulkanUnitRun artwork, float heat) { }
    private record Piece(Source source, UnitPose.Joint node, int first, int count, float pattern, float burn)
          implements VulkanMeshPass.Fragment { }

    private final VulkanDevice gpu;
    private final VulkanMeshPass pipeline;
    private final ArrayList<Source> sources = new ArrayList<>();
    private final ArrayList<Piece> pieces = new ArrayList<>();
    private final Matrix4 pose = new Matrix4();
    private final Vector3 point = new Vector3();
    private ByteBuffer geometry = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());
    private long version;

    VulkanCasualtyPass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanMaterials materials) throws IOException {
        this.gpu = gpu;
        pipeline = VulkanMeshPass.fragments(gpu, cache, target, materials,
              shader("casualty.vert"), shader("casualty.frag"));
    }

    /** A roster replacement invalidates the bindings even if the same bodies are still falling. */
    void clear() {
        geometry.clear();
        sources.clear();
        pieces.clear();
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera view, VulkanUnits units, boolean eid, boolean tactical) {
        var casualties = units.casualties();
        if (changed(casualties)) {
            version++;
            clear();
            for (var casualty : casualties) {
                var source = new Source(casualty, casualty.revision(), units.casualtyArtwork(casualty.unit),
                      VulkanUnitParts.thermalSignature(casualty.unit));
                sources.add(source);
                pack(source);
            }
        }
        if (pieces.isEmpty()) { return 0; }
        var poses = pipeline.beginFragments(gpu, cmd, target, view.camera, geometry, version, pieces);
        try {
            int binding = 0, first = 0, calls = 0;
            for (int i = 0; i < pieces.size(); i++) {
                var piece = pieces.get(i);
                var source = piece.source;
                int next = source.artwork == null ? 0 : source.artwork.page.binding;
                if (next != binding) {
                    if (i > first) { calls += pipeline.drawFragments(cmd, pieces, first, i); }
                    first = i;
                    pipeline.bindUnits(cmd, next);
                    binding = next;
                }
                var casualty = source.casualty;
                var m = pose.set(casualty.instance.transform).mul(piece.node.globalTransform).val;
                // Unit instance columns. Their spare components carry opacity, display mode, paint or heat, and burn.
                poses.putFloat(m[12]).putFloat(m[13]).putFloat(m[14]).putFloat(casualty.opacity());
                poses.putFloat(m[0]).putFloat(m[1]).putFloat(m[2]).putFloat(eid ? 2 : tactical ? 1 : 0);
                poses.putFloat(m[4]).putFloat(m[5]).putFloat(m[6]).putFloat(eid ? source.heat : piece.pattern);
                poses.putFloat(m[8]).putFloat(m[9]).putFloat(m[10]).putFloat(piece.burn);
            }
            return calls + pipeline.drawFragments(cmd, pieces, first, pieces.size());
        } finally {
            target.end(cmd);
        }
    }

    private boolean changed(List<MeepleCasualties.Casualty> casualties) {
        if (sources.size() != casualties.size()) { return true; }
        for (int index = 0; index < casualties.size(); index++) {
            var source = sources.get(index);
            if (source.casualty != casualties.get(index) || source.revision != source.casualty.revision()) { return true; }
        }
        return false;
    }

    private void pack(Source source) {
        var casualty = source.casualty;
        var rest = casualty.instance.visual().restPose();
        var box = rest.local();
        var model = casualty.unit.model();
        var appearance = model == null || model.state() == null ? null : model.state().appearance();
        var area = box;
        UnitModelState.Camo camo = null;
        int layer = -1;
        float settings = 0;
        Color tint = null;
        var page = source.artwork == null ? null : source.artwork.page;
        for (var node : casualty.instance.joints()) {
            if (node.parent == null && appearance != null) {
                int fighter = appearance.fighter(node.id);
                var paint = VulkanUnitParts.camo(model, fighter);
                area = fighter < 0 ? box : rest.joint("fighter-" + fighter).meshBounds();
                if (paint != camo) {
                    camo = paint;
                    layer = camo == null || camo.image() == null || page == null ? -1 : page.patternLayer(camo.image());
                    settings = layer < 0 ? 0 : VulkanUnitParts.patternSettings(camo);
                    tint = camo != null && layer < 0 ? GpuColor.linear(GpuMarkers.color(camo.rgb())) : null;
                }
            }
            if (node.parts.isEmpty()) { continue; }
            // Shattering keeps the source joint's local mesh coordinates on every child.
            var original = rest.joint(node.id.startsWith(MeepleShatter.PIECE) && node.parent != null
                  ? node.parent.id : node.id);
            int first = geometry.position() / STRIDE;
            UnitDamageDisplay.Transform damage = null;
            for (var part : node.parts) {
                if (!part.drawn()) { continue; }
                boolean burnt = part.material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX);
                if (burnt && damage == null) {
                    damage = UnitDamageDisplay.transform(UnitDamageDisplay.seed(casualty.unit.id(), node.id));
                }
                pack(source, part, area, original, layer, tint, burnt ? damage : null);
            }
            int count = geometry.position() / STRIDE - first;
            if (count > 0) {
                float burn = damage == null ? 0 : Float.intBitsToFloat(Float.floatToFloat16(damage.sin()) << 16
                      | Short.toUnsignedInt(Float.floatToFloat16(damage.cos())));
                pieces.add(new Piece(source, node, first, count, settings, burn));
            }
        }
    }

    /** The original bodies use short indices. Cuts already come as non-indexed triangles. */
    private void pack(Source source, UnitPose.Part part, BoundingBox box, UnitPose.Joint rest, int layer, Color tint,
          UnitDamageDisplay.Transform damage) {
        int required = geometry.position() + part.count() * STRIDE;
        if (required > geometry.capacity()) {
            var next = ByteBuffer.allocateDirect(Math.max(required, geometry.capacity() * 2)).order(ByteOrder.nativeOrder());
            next.put(geometry.flip());
            geometry = next;
        }
        var mesh = part.geometry();
        float[] vertices = mesh.vertices();
        int pos = mesh.position(), normal = mesh.normal(), uv = mesh.uv(), rgb = mesh.color();
        var finish = part.finish();
        float red = finish.red(), green = finish.green(), blue = finish.blue();
        var token = source.artwork;
        float tag = -2, scaleU = 1, scaleV = 1;
        int surface = token == null || damage != null ? -1 : token.page.models.surfaceLayer(part);
        if (damage != null) {
            tag = -1;
        } else if (MeepleVisual.ARTWORK.equals(part.material()) && token != null) {
            tag = token.draw;
            var image = source.casualty.unit.image();
            scaleU = (float) image.width() / token.page.iconWidth;
            scaleV = (float) image.height() / token.page.iconHeight;
        } else if ("paint".equals(part.material())) {
            if (layer >= 0) {
                tag = -3 - layer;
                red = green = blue = 1;
            } else if (tint != null) {
                red = tint.r;
                green = tint.g;
                blue = tint.b;
            }
        }
        float sx = 2 / Math.max(.0001f, box.getWidth()), sy = 2 / Math.max(.0001f, box.getHeight());
        float sz = 1 / Math.max(.0001f, box.getDepth());
        for (int i = part.first(); i < part.first() + part.count(); i++) {
            int at = mesh.offset(i);
            point.set(vertices[at + pos], vertices[at + pos + 1], vertices[at + pos + 2]);
            geometry.putFloat(point.x).putFloat(point.y).putFloat(point.z);
            for (int j = 0; j < 3; j++) { geometry.putFloat(normal < 0 ? j == 2 ? 1 : 0 : vertices[at + normal + j]); }
            if (damage != null) {
                geometry.putFloat(damage.offsetU()).putFloat(damage.offsetV());
            } else if (uv >= 0 && (surface >= 0 || tag >= 0)) {
                geometry.putFloat(vertices[at + uv] * scaleU).putFloat(vertices[at + uv + 1] * scaleV);
            } else {
                geometry.putFloat(finish.roughness()).putFloat(finish.metal());
            }
            geometry.putFloat(red * (rgb < 0 ? 1 : vertices[at + rgb]));
            geometry.putFloat(green * (rgb < 0 ? 1 : vertices[at + rgb + 1]));
            geometry.putFloat(blue * (rgb < 0 ? 1 : vertices[at + rgb + 2]));
            geometry.putFloat(surface);
            if (rest != null) { point.mul(rest.globalTransform); }
            geometry.putFloat((point.x - box.getCenterX()) * sx).putFloat((point.y - box.getCenterY()) * sy)
                  .putFloat((point.z - box.min.z) * sz).putFloat(tag);
        }
    }

    @Override
    public void close() { pipeline.close(); }
}
