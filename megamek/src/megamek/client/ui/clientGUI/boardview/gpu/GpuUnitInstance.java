/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.RenderableProvider;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Pool;
import megamek.logging.MMLogger;

/** The normal posed instance, with an opaque depth/outline view that borrows exactly the same mesh buffers. */
final class GpuUnitInstance extends ModelInstance {
    /** Hide a complete attachment only once its full bounding diameter is this small on screen. */
    static final float EQUIPMENT_HIDE_PIXELS = 4;
    static final float EQUIPMENT_LOD_HYSTERESIS = .15f;
    private static final class Attachment {
        final float diameter;
        boolean hidden;

        Attachment(float diameter) { this.diameter = diameter; }
    }
    private static final MMLogger LOGGER = MMLogger.create(GpuUnitInstance.class);
    private final RenderableProvider depth = this::depthParts;
    /** Only parts participating in LOD selection; other assembly geometry stays visible. */
    private final List<NodePart> detailParts = new ArrayList<>();
    private GpuUnitModel.DetailLevels levels = GpuUnitModel.DetailLevels.NONE;
    private float figureHeight;
    private int requestedLevel;
    private int detailLevel;
    private final Map<Node, Attachment> attachments = new IdentityHashMap<>();
    private final Vector3 detailPosition = new Vector3();
    private float detailPixels = Float.NaN;
    private boolean forcedDetail;
    private int detailRevision;
    private GpuUnitModel visual;

    GpuUnitModel visual() { return visual; }

    /** Bind the live transform storage once. Animation, picking and the draw calls then see the same matrices. */
    static UnitPose pose(ModelInstance instance) {
        var pose = new UnitPose(instance.transform);
        for (var root : instance.nodes) { bind(pose, null, root); }
        return pose;
    }

    private static void bind(UnitPose pose, UnitPose.Joint parent, Node node) {
        List<UnitPose.Part> parts = node.parts.isEmpty() ? List.of() : new ArrayList<>(node.parts.size);
        for (var part : node.parts) {
            if (part.meshPart.size > 0) { parts.add(new Surface(part)); }
        }
        var joint = pose.new Joint(node.id, parent, node.translation, node.rotation, node.scale,
              node.localTransform, node.globalTransform, node.inheritTransform, node.isAnimated, parts);
        for (var child : node.getChildren()) { bind(pose, joint, child); }
        joint.finish();
    }

    private record Surface(NodePart source) implements UnitPose.Part {
        @Override
        public boolean enabled() { return source.enabled; }

        @Override
        public void enabled(boolean shown) { source.enabled = shown; }

        @Override
        public void extend(BoundingBox bounds, Vector3 corner, Matrix4 frame) {
            UnitBounds.extendPart(bounds, corner, frame, source.meshPart);
        }
    }

    static Node find(Iterable<Node> nodes, String id) {
        for (Node node : nodes) {
            if (id.equals(node.id)) {
                return node;
            }
            Node found = find(node.getChildren(), id);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    GpuUnitInstance(Model model) { super(model); }

    /** A detached casualty keeps its own posed hierarchy even when the live slot is reused or repaired. */
    GpuUnitInstance(GpuUnitInstance posed) {
        super(posed);
        visual = posed.visual;
    }

    GpuUnitInstance(GpuUnitModel model) {
        this(model.instance.model);
        visual = model;
        for (var binding : model.equipment()) {
            Node node = getNode(binding.node());
            if (!binding.embedded() && node != null) {
                attachments.put(node, new Attachment(UnitBounds.subtree(node).getDimensions(new Vector3()).len()));
            }
        }
        levels = model.detailLevels();
        figureHeight = model.figureHeight();
        sortDetailParts(nodes, levels);
    }

    /** A reused mesh can belong to several levels, without duplicated buffers or parts. */
    private void sortDetailParts(Iterable<Node> nodes, GpuUnitModel.DetailLevels levels) {
        for (Node node : nodes) {
            for (NodePart part : node.parts) {
                Mesh mesh = part.meshPart.mesh;
                if (levels.lod0().contains(mesh) || levels.lod1().contains(mesh) || levels.lod2().contains(mesh)) {
                    detailParts.add(part);
                }
            }
            sortDetailParts(node.getChildren(), levels);
        }
    }

    /**
     * Render selection only: rigs, emitters, picking, damage flags and shared mesh buffers stay intact. Small
     * equipment is hidden, and authored LOD1/LOD2 geometry is selected once the unit is small on screen.
     */
    void equipmentDetail(Camera camera, boolean forceFull) {
        if (attachments.isEmpty() && detailParts.isEmpty()) { return; }
        float pixels = BoardCamera.pixelsPerUnit(camera, transform.getTranslation(detailPosition))
              * Math.max(transform.getScaleX(), Math.max(transform.getScaleY(), transform.getScaleZ()));
        if (pixels == detailPixels && forceFull == forcedDetail) { return; }
        detailPixels = pixels;
        forcedDetail = forceFull;
        bodyDetail(pixels, forceFull);
        for (Attachment attachment : attachments.values()) {
            float threshold = EQUIPMENT_HIDE_PIXELS * (attachment.hidden ? 1 + EQUIPMENT_LOD_HYSTERESIS : 1 - EQUIPMENT_LOD_HYSTERESIS);
            boolean next = !forceFull && attachment.diameter * pixels < threshold;
            if (next != attachment.hidden) {
                attachment.hidden = next;
                detailRevision++;
            }
        }
    }

    int hiddenEquipment() { return (int) attachments.values().stream().filter(attachment -> attachment.hidden).count(); }

    /**
     * Selects detail from screen height. Missing mesh levels reuse preceding ones; units in focus use LOD0.
     *
     * @param pixelsPerModelUnit framebuffer pixels per model unit at the instance's current scale
     * @param forceFull          {@code true} for the selected unit or one in an attack
     */
    void bodyDetail(float pixelsPerModelUnit, boolean forceFull) {
        if (detailParts.isEmpty()) { return; }
        float unitPixels = figureHeight * pixelsPerModelUnit;
        requestedLevel = forceFull ? 0 : FormationLod.level(unitPixels, requestedLevel, levels.lod1Pixels(), levels.lod2Pixels());
        int next = levels.resolvedLevel(requestedLevel);
        if (next == detailLevel) { return; }
        detailLevel = next;
        var visible = levels.meshes(next);
        detailParts.forEach(part -> part.enabled = visible.contains(part.meshPart.mesh));
        detailRevision++;
        LOGGER.debug("[FormationLod] unit now shows LOD{} ({} pixels tall{})", next,
              Math.round(unitPixels), forceFull ? ", held at LOD0 while in focus" : "");
    }

    /** @return the numeric LOD currently drawn */
    int detailLevel() { return detailLevel; }

    int detailRevision() { return detailRevision; }

    /** Removed locations no longer participate in detail switching; repairs already rebuild the instance. */
    void removeDetailParts(List<NodePart> removed) {
        if (detailParts.removeAll(removed)) { detailRevision++; }
    }

    boolean hidden(Node node) {
        var attachment = attachments.get(node);
        return attachment != null && attachment.hidden;
    }

    /** Flattened draws observe the same attachment visibility as traversal of the live rig. */
    boolean visible(Node node) {
        for (Node at = node; at != null; at = at.getParent()) {
            if (hidden(at)) { return false; }
        }
        return true;
    }

    @Override
    protected void getRenderables(Node node, Array<Renderable> renderables, Pool<Renderable> pool) {
        if (!hidden(node)) { super.getRenderables(node, renderables, pool); }
    }

    static void renderDepth(ModelBatch batch, ModelInstance instance) {
        batch.render(instance instanceof GpuUnitInstance unit ? unit.depth : instance);
    }

    private void depthParts(Array<Renderable> renderables, Pool<Renderable> pool) {
        int start = renderables.size;
        super.getRenderables(renderables, pool);
        int end = start;
        for (int index = start; index < renderables.size; index++) {
            var current = renderables.get(index);
            var previous = end == start ? null : renderables.get(end - 1);
            if (previous != null && opaque(previous) && opaque(current) && previous.bones == null && current.bones == null
                  && previous.meshPart.mesh == current.meshPart.mesh
                  && previous.meshPart.primitiveType == current.meshPart.primitiveType
                  && current.meshPart.primitiveType == GL20.GL_TRIANGLES
                  && previous.meshPart.size % 3 == 0 && current.meshPart.size % 3 == 0
                  && previous.meshPart.offset + previous.meshPart.size == current.meshPart.offset
                  && java.util.Objects.equals(previous.material.get(IntAttribute.CullFace), current.material.get(IntAttribute.CullFace))
                  && java.util.Objects.equals(previous.material.get(DepthTestAttribute.Type), current.material.get(DepthTestAttribute.Type))
                  && java.util.Arrays.equals(previous.worldTransform.val, current.worldTransform.val)) {
                // ModelBatch's flushable pool still owns all obtained renderables. Only the command range changes.
                previous.meshPart.size += current.meshPart.size;
            } else {
                renderables.set(end++, current);
            }
        }
        renderables.truncate(end);
    }

    private static boolean opaque(Renderable part) {
        var blending = part.material.get(BlendingAttribute.class, BlendingAttribute.Type);
        return (blending == null || !blending.blended) && !part.material.has(FloatAttribute.AlphaTest);
    }
}
