/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.RenderableProvider;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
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
    private UnitPose pose;

    GpuUnitModel visual() { return visual; }

    /** The roster keeps its hierarchy until the instance is replaced on a repair or reassembly. */
    UnitPose pose() {
        if (pose == null) { pose = snapshot(this, null); }
        return pose;
    }

    static UnitPose pose(Map<String, ? extends ModelInstance> instances, BoardScene.Unit unit) {
        return unit == null ? null : pose(instances.get(unit.id() + ":" + unit.part()));
    }

    static UnitPose pose(ModelInstance instance) {
        if (instance == null) { return null; }
        return instance instanceof GpuUnitInstance drawn ? drawn.pose() : snapshot(instance, null);
    }

    /** A detached figure can acquire a fresh hierarchy on each shatter revision. */
    static UnitPose snapshot(ModelInstance instance, Node subtree) {
        var owner = instance instanceof GpuUnitInstance unit ? unit : null;
        var model = owner == null ? null : owner.visual;
        var pose = new UnitPose(instance.transform, model == null ? List.of() : model.rigs());
        if (subtree == null) {
            for (var root : instance.nodes) { bind(pose, null, root, owner); }
        } else {
            bind(pose, null, subtree, owner);
        }
        return pose;
    }

    private static void bind(UnitPose pose, UnitPose.Joint parent, Node node, GpuUnitInstance owner) {
        List<UnitPose.Part> parts = node.parts.isEmpty() ? List.of() : new ArrayList<>(node.parts.size);
        for (var part : node.parts) {
            if (part.meshPart.size > 0) { parts.add(new Surface(part, node, owner)); }
        }
        var joint = pose.new Joint(node.id, parent, node.translation, node.rotation, node.scale,
              node.localTransform, node.globalTransform, node.inheritTransform, node.isAnimated, parts);
        for (var child : node.getChildren()) { bind(pose, joint, child, owner); }
        joint.finish();
    }

    private record Surface(NodePart source, Node node, GpuUnitInstance owner) implements UnitPose.Part {
        @Override
        public boolean enabled() { return source.enabled; }

        @Override
        public void enabled(boolean shown) { source.enabled = shown; }

        /** Detach from LOD switching so zooming cannot restore a lost limb. Repairs create a fresh pose. */
        @Override
        public void remove() {
            source.enabled = false;
            if (owner != null && owner.detailParts.remove(source)) { owner.detailRevision++; }
        }

        @Override
        public void wreck() { source.material = UnitDamageDisplay.wrecked(source.material); }

        @Override
        public void lamp(boolean lit) {
            if (!"detail".equals(material())) { return; }
            var copy = source.material.copy();
            copy.set(ColorAttribute.createEmissive(GpuLinearColors.authored(copy,
                  new Color(lit ? .8f : 0, lit ? .75f : 0, lit ? .45f : 0, 1))));
            source.material = copy;
        }

        @Override
        public boolean drawn() { return enabled() && (owner == null || owner.visible(node)); }

        @Override
        public String material() { return source.material.id; }

        @Override
        public UnitGeometry geometry(UnitGeometry.Readback readback) {
            return UnitMesh.read(source.meshPart.mesh, readback);
        }

        @Override
        public int first() { return source.meshPart.offset; }

        @Override
        public int count() { return source.meshPart.size; }

        @Override
        public UnitGeometry.Finish finish() {
            var material = source.material;
            var diffuse = material.get(ColorAttribute.class, ColorAttribute.Diffuse);
            var base = diffuse == null ? Color.WHITE : diffuse.color;
            var glow = material.get(ColorAttribute.class, ColorAttribute.Emissive);
            var finish = material.get(GpuModelMaterial.class, GpuModelMaterial.TYPE);
            return new UnitGeometry.Finish(base.r, base.g, base.b, base.a,
                  glow == null ? 0 : UnitGeometry.Finish.rgb(glow.color.r, glow.color.g, glow.color.b),
                  finish == null ? .85f : finish.roughness, finish == null ? 0 : finish.metallic,
                  finish == null ? null : finish.board);
        }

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
