/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import megamek.logging.MMLogger;
import org.megamek.render.math.Vector3;

/** The posed unit, with per-instance equipment visibility and authored level-of-detail selection. */
final class GpuUnitInstance extends UnitPose {
    /** Hide a complete attachment only once its full bounding diameter is this small on screen. */
    static final float EQUIPMENT_HIDE_PIXELS = 4;
    static final float EQUIPMENT_LOD_HYSTERESIS = .15f;
    private static final class Attachment {
        final Joint root;
        final float diameter;
        boolean hidden;

        Attachment(Joint root) {
            this.root = root;
            diameter = root.bounds().getDimensions(new Vector3()).len();
        }
    }
    private static final MMLogger LOGGER = MMLogger.create(GpuUnitInstance.class);
    /** Only parts participating in LOD selection; other assembly geometry stays visible. */
    private final List<Part> detailParts = new ArrayList<>();
    private GpuUnitModel.DetailLevels levels = GpuUnitModel.DetailLevels.NONE;
    private float figureHeight;
    private int requestedLevel;
    private int detailLevel;
    private final List<Attachment> attachments = new ArrayList<>();
    private final Vector3 detailPosition = new Vector3();
    private float detailPixels = Float.NaN;
    private boolean forcedDetail;
    private int detailRevision;
    private final GpuUnitModel visual;

    GpuUnitModel visual() { return visual; }

    static UnitPose pose(Map<String, ? extends UnitPose> instances, BoardScene.Unit unit) {
        return unit == null ? null : instances.get(unit.id() + ":" + unit.part());
    }

    /** A detached casualty keeps its own posed hierarchy even when the live slot is reused or repaired. */
    GpuUnitInstance(GpuUnitInstance posed) {
        super(posed);
        visual = posed.visual;
    }

    GpuUnitInstance(GpuUnitModel model) {
        super(model.restPose());
        visual = model;
        for (var binding : model.equipment()) {
            var node = joint(binding.node());
            if (!binding.embedded() && node != null) { attachments.add(new Attachment(node)); }
        }
        levels = model.detailLevels();
        figureHeight = model.figureHeight();
        for (var node : joints()) {
            for (var part : node.parts) {
                var mesh = part.geometry();
                if (levels.lod0().contains(mesh) || levels.lod1().contains(mesh) || levels.lod2().contains(mesh)) {
                    detailParts.add(part);
                }
            }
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
        for (Attachment attachment : attachments) {
            float threshold = EQUIPMENT_HIDE_PIXELS * (attachment.hidden ? 1 + EQUIPMENT_LOD_HYSTERESIS : 1 - EQUIPMENT_LOD_HYSTERESIS);
            boolean next = !forceFull && attachment.diameter * pixels < threshold;
            if (next != attachment.hidden) {
                attachment.hidden = next;
                for (var node : attachment.root.subtree()) { node.hidden = next; }
                detailRevision++;
            }
        }
    }

    int hiddenEquipment() { return (int) attachments.stream().filter(attachment -> attachment.hidden).count(); }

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
        detailParts.forEach(part -> part.enabled(visible.contains(part.geometry())));
        detailRevision++;
        LOGGER.debug("[FormationLod] unit now shows LOD{} ({} pixels tall{})", next,
              Math.round(unitPixels), forceFull ? ", held at LOD0 while in focus" : "");
    }

    /** @return the numeric LOD currently drawn */
    int detailLevel() { return detailLevel; }

    int detailRevision() { return detailRevision; }
}
