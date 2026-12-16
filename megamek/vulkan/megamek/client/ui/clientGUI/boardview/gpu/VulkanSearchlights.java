/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.FloatArray;
import org.megamek.render.vulkan.VulkanMaterials;

/** World-space lights from the final displayed poses. Equipment detail culling only hides the housing. */
final class VulkanSearchlights {
    private final FloatArray data = new FloatArray();
    private final Vector3 origin = new Vector3();
    private final Vector3 forward = new Vector3();
    private final Ray probe = new Ray();

    void clear() { data.clear(); }

    void write(VulkanMaterials materials) { materials.searchlights(data.items, data.size); }

    void add(VulkanScene.Picking ground, BoardScene.UnitModel model, VulkanRig rig, BoundingBox bounds) {
        var instance = rig.instance;
        var appearance = model.state().appearance();
        if (appearance == null || !appearance.searchlightOn() && appearance.fighters().isEmpty()) { return; }
        boolean fitted = false;
        for (var binding : instance.visual().equipment()) {
            for (var emitter : binding.emitters()) {
                if (!"lamp".equals(emitter.role())) { continue; }
                fitted = true;
                var owner = binding.memberId() < 0 ? appearance : appearance.fighters().get(binding.memberId());
                if (owner == null || !owner.searchlightOn() || !binding.intact(model)) { continue; }
                var node = instance.getNode(emitter.node());
                if (!UnitModelAttachment.visible(node)) { continue; }
                UnitModelAttachment.emitter(instance, node, emitter, origin, forward);
                project(ground);
            }
        }
        // Automatic searchlights have no separate fitted model or emitter.
        if (!fitted && appearance.searchlightOn() && !model.damage().wrecked().contains("*")) {
            bounds.getCenter(origin);
            origin.z = bounds.min.z + .78f * bounds.getDepth(); // Z is up on the board.
            // The light points along the facing even of troops, which are not turned to it themselves.
            forward.set(Vector3.Y).rot(instance.transform).nor()
                  .rotate(Vector3.Z, instance.visual().placedFacing(rig.facing) - rig.facing);
            if (instance.visual().turnsUpperBody()) { forward.rotate(Vector3.Z, -60f * model.twist()); }
            project(ground);
        }
    }

    private void project(VulkanScene.Picking ground) {
        if (data.size >= VulkanMaterials.MAX_SEARCHLIGHTS * 12) { return; }
        float range = 5 * BoardGeometry.width();
        data.add(origin.x, origin.y, origin.z, range);
        // Pitch the centre of the beam toward the ground. Sample obstructions at lamp height so
        // the first lit patch of flat pavement does not cut off the rest of the pool of light.
        float z = forward.z;
        forward.z -= .23f;
        forward.nor();
        data.add(forward.x, forward.y, forward.z);
        for (int i = -2; i <= 2; i++) {
            float side = i * .16f;
            probe.origin.set(origin);
            probe.direction.set(forward.x - side * forward.y, forward.y + side * forward.x, z).nor();
            var hit = ground.segment(probe, range);
            // Picking reports squared world distance.
            data.add(hit == null ? range : Math.min(range, (float) Math.sqrt(hit.distance())));
        }
    }
}
