/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.Ray;
import com.badlogic.gdx.utils.GdxNativesLoader;
import org.junit.jupiter.api.Test;

class UnitPickingTest {
    @Test
    void hiddenAttachmentLetsTheRayReachTheBodyUntilFocusRestoresIt() {
        GdxNativesLoader.load();
        var model = new Model();
        try {
            var mesh = new Mesh(Mesh.VertexDataType.VertexArray, true, 3, 3, VertexAttribute.Position());
            model.manageDisposable(mesh);
            mesh.setVertices(new float[] { 0, 0, 0, 1, 0, 0, 0, 1, 0 });
            mesh.setIndices(new short[] { 0, 1, 2 });
            var triangle = new MeshPart("triangle", mesh, 0, 3, GL20.GL_TRIANGLES);
            var body = new Node();
            body.id = "body";
            body.parts.add(new NodePart(triangle, new Material()));
            var mount = new Node();
            mount.id = "mount";
            mount.translation.z = 1;
            var panel = new Node();
            panel.id = "panel";
            panel.parts.add(new NodePart(triangle, new Material()));
            mount.addChild(panel);
            body.addChild(mount);
            model.nodes.add(body);
            model.calculateTransforms();

            var binding = new UnitEquipmentAssembly.Binding(0, body.id, mount.id, "panel", false, List.of());
            var instance = new GpuUnitInstance(new GpuUnitModel(model, null, true, List.of(binding)));
            var camera = new OrthographicCamera();
            camera.zoom = 4;
            var ray = new Ray(new Vector3(.25f, .25f, 3), new Vector3(0, 0, -1));
            var picking = new UnitPicking();
            // The two faces share a mesh. Only the nearer one belongs to the hidden subtree.
            assertEquals(4f, picking.distance(instance, ray));
            instance.equipmentDetail(camera, false);
            assertEquals(1, instance.hiddenEquipment());
            assertEquals(9f, picking.distance(instance, ray));
            instance.equipmentDetail(camera, true);
            assertEquals(4f, picking.distance(instance, ray));
        } finally {
            model.dispose();
        }
    }
}
