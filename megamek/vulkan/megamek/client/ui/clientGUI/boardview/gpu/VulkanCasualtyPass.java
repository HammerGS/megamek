/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanSpirv.shader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Matrix4;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.vulkan.VulkanDevice;
import org.megamek.render.vulkan.VulkanMaterials;
import org.megamek.render.vulkan.VulkanMeshPass;
import org.megamek.render.vulkan.VulkanTarget;

/** Retain the cut's vertices and UVs while its pieces tumble. Only the rigid transforms and opacity move. */
final class VulkanCasualtyPass implements AutoCloseable {
    private static final int STRIDE = 12 * Float.BYTES;

    private record Source(MeepleCasualties.Casualty casualty, int revision) { }
    private record Piece(MeepleCasualties.Casualty casualty, UnitPose.Joint node, int first, int count,
          UnitDamageDisplay.Transform damage) { }

    private final VulkanDevice gpu;
    private final VulkanMeshPass pipeline;
    private final ArrayList<Source> sources = new ArrayList<>();
    private final ArrayList<Piece> pieces = new ArrayList<>();
    private final Matrix4 pose = new Matrix4();
    private final float[] parameters = new float[32];
    private ByteBuffer geometry = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder());
    private long version;

    VulkanCasualtyPass(VulkanDevice gpu, long cache, VulkanTarget target, VulkanMaterials materials) throws IOException {
        this.gpu = gpu;
        pipeline = VulkanMeshPass.fragments(gpu, cache, target, materials,
              shader("casualty.vert"), shader("casualty.frag"));
    }

    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera view, List<MeepleCasualties.Casualty> casualties,
          Function<BoardScene.Pixels, VulkanUnitRun> artwork) {
        if (changed(casualties)) {
            version++;
            geometry.clear();
            sources.clear();
            pieces.clear();
            for (var casualty : casualties) {
                sources.add(new Source(casualty, casualty.revision()));
                // The set of nodes can change when a falling figure breaks into its component meshes.
                var current = GpuUnitInstance.snapshot(casualty.instance, null);
                for (var node : current.joints()) { pack(casualty, node); }
            }
        }
        if (pieces.isEmpty()) { return 0; }
        pipeline.beginFragments(gpu, cmd, target, geometry, version);
        try {
            MeepleCasualties.Casualty active = null;
            int binding = 0;
            for (var piece : pieces) {
                var casualty = piece.casualty;
                if (active != casualty) {
                    active = casualty;
                    var image = casualty.unit.image();
                    parameters[28] = image.width();
                    parameters[29] = image.height();
                    var token = artwork.apply(image);
                    if (token != null && token.page.binding != binding) {
                        binding = token.page.binding;
                        pipeline.bindUnits(cmd, binding);
                    }
                    parameters[30] = token == null ? -1 : token.draw;
                    parameters[31] = casualty.opacity();
                }
                pose.set(casualty.instance.transform).mul(piece.node.globalTransform);
                System.arraycopy(view.camera, 0, parameters, 0, 16);
                Matrix4.mul(parameters, pose.val);
                System.arraycopy(pose.val, 0, parameters, 16, 12);
                if (piece.damage != null) {
                    // The affine basis leaves x.w and y.w free. Burnt parts carry the offsets in their unused UVs.
                    parameters[19] = piece.damage.cos();
                    parameters[23] = piece.damage.sin();
                }
                pipeline.drawFragment(cmd, piece.first, piece.count, parameters);
            }
        } finally {
            target.end(cmd);
        }
        return pieces.size();
    }

    private boolean changed(List<MeepleCasualties.Casualty> casualties) {
        if (sources.size() != casualties.size()) { return true; }
        for (int index = 0; index < casualties.size(); index++) {
            var source = sources.get(index);
            if (source.casualty != casualties.get(index) || source.revision != source.casualty.revision()) { return true; }
        }
        return false;
    }

    private void pack(MeepleCasualties.Casualty casualty, UnitPose.Joint node) {
        int first = geometry.position() / STRIDE;
        UnitDamageDisplay.Transform damage = null;
        for (var part : node.parts) {
            if (!part.drawn()) { continue; }
            boolean burnt = part.material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX);
            if (burnt && damage == null) {
                damage = UnitDamageDisplay.transform(UnitDamageDisplay.seed(casualty.unit.id(), node.id));
            }
            pack(casualty.unit, part, burnt ? damage : null);
        }
        int count = geometry.position() / STRIDE - first;
        if (count > 0) { pieces.add(new Piece(casualty, node, first, count, damage)); }
    }

    /** The original bodies use short indices. Cuts already come as non-indexed triangles. */
    private void pack(BoardScene.Unit unit, UnitPose.Part part, UnitDamageDisplay.Transform damage) {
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
        if ("paint".equals(part.material()) && VulkanUnitParts.supported(unit)) {
            var appearance = unit.model().state().appearance();
            if (appearance != null && appearance.camo() != null) {
                var paint = appearance.camo();
                Color base;
                if (paint.image() != null) { base = GpuCutout.averageColor(paint.image()); }
                else {
                    var color = new Color();
                    Color.rgb888ToColor(color, paint.rgb());
                    base = GpuColor.linear(color);
                }
                red = base.r;
                green = base.g;
                blue = base.b;
            }
        }
        float textured = damage != null ? -1 : MeepleVisual.ARTWORK.equals(part.material()) ? 1 : 0;
        for (int i = part.first(); i < part.first() + part.count(); i++) {
            int at = mesh.offset(i);
            for (int j = 0; j < 3; j++) { geometry.putFloat(vertices[at + pos + j]); }
            for (int j = 0; j < 3; j++) { geometry.putFloat(normal < 0 ? j == 2 ? 1 : 0 : vertices[at + normal + j]); }
            if (damage != null) {
                geometry.putFloat(damage.offsetU()).putFloat(damage.offsetV());
            } else {
                for (int j = 0; j < 2; j++) { geometry.putFloat(uv < 0 ? 0 : vertices[at + uv + j]); }
            }
            geometry.putFloat(red * (rgb < 0 ? 1 : vertices[at + rgb]));
            geometry.putFloat(green * (rgb < 0 ? 1 : vertices[at + rgb + 1]));
            geometry.putFloat(blue * (rgb < 0 ? 1 : vertices[at + rgb + 2]));
            geometry.putFloat(textured);
        }
    }

    @Override
    public void close() { pipeline.close(); }
}
