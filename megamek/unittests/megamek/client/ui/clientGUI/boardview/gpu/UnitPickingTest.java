/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.List;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.MeshPart;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;
import org.junit.jupiter.api.Test;

class UnitPickingTest {
    @Test
    void partBoundsUseTheSelectedRangeIncludingUnsignedIndicesAndTransformedCutFaces() {
        int last = 40_000;
        var vertices = new float[(last + 1) * 5];
        // The first surface and the UV channel are outside the requested extent.
        System.arraycopy(new float[] { 300, 300, 100, 100, 100, 300, 300, 1, -2, 4,
              300, 300, -5, 8, 3 }, 0, vertices, 0, 15);
        System.arraycopy(new float[] { 300, 300, 7, 1, -6 }, 0, vertices, last * 5, 5);
        var indices = UnitGeometry.pack(new short[][] { { 0, 1, 2 }, { 1, 2, (short) last } });
        var mesh = new UnitGeometry(vertices, indices, 5, 2, -1, 0, -1);
        var bounds = UnitBounds.extend(new BoundingBox().inf(), mesh, 3, 3, null);
        assertEquals(new Vector3(-5, -2, -6), bounds.min);
        assertEquals(new Vector3(7, 8, 4), bounds.max);
        assertEquals(new Vector3(1, 3, -1), bounds.getCenter(new Vector3()));

        var cut = new UnitGeometry(new float[] { -99, 0, 0, 1, -2, 4, -5, 8, 3, 7, 1, -6 },
              new short[0], 3, 0, -1, -1, -1);
        UnitBounds.extend(bounds, cut, 1, 3, new Matrix4().translate(20, 0, 0).scale(-2, 1, 1));
        assertEquals(new Vector3(-5, -2, -6), bounds.min);
        assertEquals(new Vector3(30, 8, 4), bounds.max);
    }

    @Test
    void hiddenAttachmentLetsTheRayReachTheBodyUntilFocusRestoresIt() {
        var model = new Model();
        try {
            var mesh = new UnitMesh(new VertexAttributes(VertexAttribute.Position()),
                  new float[] { 0, 0, 0, 1, 0, 0, 0, 1, 0 }, new short[] { 0, 1, 2 });
            model.manageDisposable(mesh);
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
            assertEquals(4f, picking.distance(instance.pose(), ray));
            instance.equipmentDetail(camera, false);
            assertEquals(1, instance.hiddenEquipment());
            var lamp = instance.pose().joint(mount.id);
            assertTrue(lamp.emits(), "Zoom hides the housing but its light stays on");
            var ghost = new Matrix4().translate(24, 6, 3).scale(2, 2, 2);
            var preview = new Ray(new Vector3(24.5f, 6.5f, 9), new Vector3(0, 0, -1));
            assertEquals(Float.POSITIVE_INFINITY, picking.distance(instance.pose(), preview));
            assertEquals(36f, picking.distance(instance.pose(), ghost, preview));
            assertEquals(9f, picking.distance(instance.pose(), ray));
            instance.equipmentDetail(camera, true);
            assertEquals(16f, picking.distance(instance.pose(), ghost, preview));
            assertEquals(4f, picking.distance(instance.pose(), ray));
            instance.getNode(body.id).parts.first().enabled = false;
            assertFalse(instance.pose().joint(body.id).emits(), "A disabled mount has no emitter of its own");
            assertTrue(lamp.emits());
            instance.getNode(panel.id).parts.first().material.id += UnitDamageDisplay.WRECKED_SUFFIX;
            assertFalse(lamp.emits(), "Wrecked geometry cannot keep the lamp alive");
        } finally {
            model.dispose();
        }
    }

    @Test
    void intactAndFreshlyCutTokensShareTheSamePickSurface() {
        var sprite = new BufferedImage(32, 48, BufferedImage.TYPE_INT_RGB);
        var visual = GpuUnitModel.meeple(new BoardScene.Pixels(sprite), null);
        try {
            var picking = new UnitPicking();
            var ray = new Ray(new Vector3(2, 3, MeepleVisual.HEIGHT + 16), new Vector3(0, 0, -1));
            float hit = picking.distance(visual.restPose(), ray);
            assertEquals(16 * 16, hit, .001f);
            var root = visual.instance.getNode(MeepleVisual.ROOT);
            var cut = MeepleShatter.cutter(root, Vector3.Z, 3, 271).get();
            String managed = Mesh.getManagedStatus();
            var pieces = MeepleShatter.model(root.id, root, cut, true);
            assertNotNull(pieces);
            try {
                assertEquals(managed, Mesh.getManagedStatus(), "Only GL models need context restoration");
                // The intact mesh is indexed. Fragments have consecutive triangle vertices.
                assertEquals(hit, picking.distance(GpuUnitInstance.pose(new ModelInstance(pieces)), ray), .001f);
            } finally {
                pieces.dispose();
            }
        } finally {
            visual.dispose();
        }
    }
}
