/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.fasterxml.jackson.databind.JsonNode;
import org.megamek.render.math.Vector3;

/** Shared rigid-body lifecycle for vehicle, aircraft, naval, ProtoMek and static fallback art. */
final class FamilyVisual {
    private static final float[] SIZE_SCALES = { .78f, .9f, 1, 1.12f, 1.25f };

    private FamilyVisual() { }

    static GpuUnitModel assemble(GpuUnitModels library, JsonNode descriptor, UnitModelState.Structure structure) {
        var form = structure.bodyForm();
        var forms = descriptor.get("forms");
        if (form != null && forms != null && forms.has(form.configuration())) {
            // Resolve one authored form; do not recursively follow descriptors or implement conversion rules here.
            descriptor = library.descriptor(forms.required(form.configuration()).asText());
        }
        String family = descriptor.required("family").asText();
        var body = library.modular(descriptor.required("body").asText());
        if (body == null || !"body".equals(body.descriptor().kind())) {
            throw new IllegalArgumentException("Missing family body");
        }
        UnitPose assembled = new UnitPose();
        assembled.roots.addAll(body.model().copyRoots());
        assembled.calculateTransforms();
        var bindings = UnitEquipmentAssembly.attachAll(library, descriptor, body, structure, assembled);
        float scale = 1;
        if (form != null) {
            // Keep the sockets/joints even when the unit has no turret body.
            if ("vehicle".equals(family) || "naval".equals(family)) {
                hideBody(assembled.joint("turret"), form.turrets() < 1);
                hideBody(assembled.joint("turret2"), form.turrets() < 2);
            }
            scale = SIZE_SCALES[Math.clamp(form.size() - 1, 0, SIZE_SCALES.length - 1)];
            assembled.joint(body.descriptor().joints().get("root")).scale.scl(scale);
        }
        assembled.calculateTransforms();
        var bounds = body.descriptor().bounds();
        Vector3 dimensions = UnitModelDescriptor.vector(bounds.max()).sub(UnitModelDescriptor.vector(bounds.min())).scl(scale);
        return new GpuUnitModel(assembled, null, true, bindings, dimensions,
              java.util.List.of(new UnitRig(body.descriptor())), UnitFamilyScale.forFamily(family));
    }

    private static void hideBody(UnitPose.Joint node, boolean hide) {
        if (node != null && hide) {
            node.parts.forEach(part -> part.enabled(false));
        }
    }
}
