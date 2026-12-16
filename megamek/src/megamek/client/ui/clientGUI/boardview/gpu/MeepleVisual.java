/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.math.collision.Ray;

/** Token-only geometry, paint and attachment points. Shared renderers still own buffers, textures and effects. */
final class MeepleVisual {
    private static final VertexAttributes ATTRIBUTES = new VertexAttributes(
          VertexAttribute.Position(), VertexAttribute.Normal(), VertexAttribute.TexCoords(0));
    static final String ROOT = "meeple";
    static final String ARTWORK = "meeple-artwork";
    static final float HEIGHT = 32;
    /** How bright the token's plain underside is, as a share of its walls' colour. */
    private static final float UNDERSIDE = .4f;
    // Reuse the four body overlays, limiting coverage so even heavy damage preserves the player's camouflage.
    static final float DAMAGE_OPACITY = .5f;
    /**
     * Unit icons' depth range ends here, nearer than anything on the board; route lines draw at it, so under them alone. The
     * scene's water and effects see the board beneath an icon: its depth follows them (GpuUnitVisibility.renderDepth).
     */
    static final float ICON_DEPTH = .001f;

    private MeepleVisual() { }

    static boolean isMeeple(ModelInstance instance) {
        return instance != null && instance.getNode(ROOT) != null;
    }

    static Vector3 nozzle(ModelInstance instance, int side) {
        var bounds = UnitBounds.local(instance);
        return new Vector3(bounds.getCenterX() + side * bounds.getWidth() * .18f, bounds.getCenterY(), bounds.min.z)
              .mul(instance.transform);
    }

    /** Rock about the grip, rather than letting a swarmer drift across the carrier's surface. */
    static void swarm(Matrix4 socket, Vector3 suitSize, float clock, int id, float grip, boolean meepleHost) {
        float pulse = Math.max(0, com.badlogic.gdx.math.MathUtils.sin(clock * 7 + id)) * 5 * grip;
        var orientation = UnitAttachments.rotation(socket);
        var scale = UnitAttachments.scale(socket);
        var reach = new Vector3(0, suitSize.z * (meepleHost ? .25f : .34f), suitSize.z * .55f);
        var anchor = socket.getTranslation(new Vector3()).add(reach.cpy().mul(orientation));
        orientation.mul(new com.badlogic.gdx.math.Quaternion(Vector3.X, pulse));
        socket.set(anchor.sub(reach.mul(orientation)), orientation, scale);
    }

    /** A null region builds a CPU-only token for placement, picking and Vulkan upload. */
    static Model build(BoardScene.Pixels pixels, TextureRegion region) { return token(pixels, region, false); }

    /** The Tactical View's token: the unit's icon alone, flat, over the board and its markers. */
    static Model icon(BoardScene.Pixels pixels, TextureRegion region) { return token(pixels, region, true); }

    /** What overdraws the whole scene but the Tactical View's unit icons: a path. */
    static DepthTestAttribute overScene() { return new DepthTestAttribute(GL20.GL_LEQUAL, ICON_DEPTH, ICON_DEPTH, false); }

    /** Links the icons' unlit program, for artwork in {@code texture}, behind the loading stage (GpuBattleView's warm-up): the first T links none. */
    static void prepareIcon(ModelBatch units, Texture texture) {
        GpuUnitShader.prepareUnlit(units, artwork(texture, true), ATTRIBUTES);
    }

    /** Whether {@code material} is one of a 3D meeple token's solid parts: its artwork cap, walls or underside. */
    static boolean solid(Material material) {
        return "paint".equals(material.id) || "underside".equals(material.id)
              || ARTWORK.equals(material.id) && !material.has(DepthTestAttribute.Type);
    }

    private static Material artwork(Texture texture, boolean icon) {
        var artwork = new Material(ARTWORK, new GpuLinearColors(), IntAttribute.createCullFace(GL20.GL_NONE));
        if (texture != null) { artwork.set(TextureAttribute.createDiffuse(texture)); }
        if (icon) { artwork.set(new DepthTestAttribute(GL20.GL_LEQUAL, 0, ICON_DEPTH, false)); }
        return artwork;
    }

    private static Model token(BoardScene.Pixels pixels, TextureRegion region, boolean icon) {
        var builder = new ModelBuilder();
        builder.begin();
        builder.node().id = ROOT;
        var cutout = GpuStandee.build(pixels, HEIGHT);
        if (cutout == null) { return builder.end(); }
        builder.part("cutout", mesh(cutout.front(), region), GL20.GL_TRIANGLES,
              artwork(region == null ? null : region.getTexture(), icon));
        if (icon) { return builder.end(); }
        var rgb = cutout.paint();
        builder.part("sides", mesh(cutout.walls(), region), GL20.GL_TRIANGLES,
              new Material("paint", ColorAttribute.createDiffuse(rgb[0], rgb[1], rgb[2], 1), new GpuLinearColors(),
                    IntAttribute.createCullFace(GL20.GL_NONE)));
        builder.part("underside", mesh(cutout.back(), region), GL20.GL_TRIANGLES,
              new Material("underside", ColorAttribute.createDiffuse(rgb[0] * UNDERSIDE, rgb[1] * UNDERSIDE,
                    rgb[2] * UNDERSIDE, 1), new GpuLinearColors(), IntAttribute.createCullFace(GL20.GL_NONE)));
        return builder.end();
    }

    /** Only GL uploads use an atlas. The CPU pose and Vulkan upload share normalized vertices. */
    private static Mesh mesh(GpuStandee.Part part, TextureRegion region) {
        var vertices = part.vertices();
        var indices = part.indices();
        if (region == null) { return new UnitMesh(ATTRIBUTES, vertices, indices); }
        for (int i = 6; i < vertices.length; i += GpuStandee.STRIDE) {
            vertices[i] = MathUtils.lerp(region.getU(), region.getU2(), vertices[i]);
            vertices[i + 1] = MathUtils.lerp(region.getV(), region.getV2(), vertices[i + 1]);
        }
        return new Mesh(true, vertices.length / GpuStandee.STRIDE, indices.length, ATTRIBUTES)
              .setVertices(vertices).setIndices(indices);
    }

    /** Caps already contain the tileset's clean camouflage; paint only the walls through the shared material path. */
    static void appearance(ModelInstance instance, GpuUnitModel model, UnitModelState.Appearance appearance,
          float preview, int id, GpuUnitCamouflage camouflage, UnitDamageDisplay damage) {
        if (appearance != null) { camouflage.apply(instance, model.instance, appearance); }
        var stage = preview >= 0 ? UnitDamageDisplay.bodyStage(preview) : appearance == null ? null
              : appearance.bodyStage();
        var texture = stage == null ? null : damage.overlay(stage);
        for (var part : instance.getNode(ROOT).parts) {
            if (!"paint".equals(part.material.id)) { continue; }
            part.material = part.material.copy();
            part.material.remove(UnitDamageDisplay.Overlay.TYPE);
            if (texture != null) {
                part.material.set(new UnitDamageDisplay.Overlay(texture, id, DAMAGE_OPACITY));
            }
        }
    }

    /** Actual alpha-contour grips: friendly riders use the rear, hostile swarmers the front. */
    static Matrix4 socket(UnitPose host, int index, boolean hostile, Matrix4 suit, Vector3 suitSize,
          UnitPicking picking) {
        var bounds = host.local(new BoundingBox(), new Vector3());
        var center = bounds.getCenter(new Vector3());
        float sign = hostile ? 1 : -1;
        var frame = host.transform;
        float slot = (index % 3 - 1) * .25f;
        var target = new Vector3(center.x + slot * bounds.getWidth(), center.y,
              bounds.min.z + bounds.getDepth() * (index < 3 ? .8f : .45f)).mul(frame);
        var origin = new Vector3(center.x + slot * bounds.getWidth(), center.y + sign * bounds.getHeight() * 2,
              bounds.min.z + bounds.getDepth() * (index < 3 ? .8f : .45f)).mul(frame);
        var ray = new Ray(origin, target.cpy().sub(origin).nor());
        float distance = picking.distance(host, ray);
        var point = target;
        if (Float.isFinite(distance)) { point.set(origin).mulAdd(ray.direction, (float) Math.sqrt(distance)); }
        else {
            var surface = picking.surface(host, "*", origin, index + (hostile ? 71 : 13));
            if (surface != null) { surface.world(host, point); }
        }
        var turn = UnitAttachments.rotation(frame).mul(new com.badlogic.gdx.math.Quaternion(Vector3.Z, hostile ? 180 : 0));
        point.add(new Vector3(0, -suitSize.z * .25f, -suitSize.z * .55f).mul(turn));
        return new Matrix4(point, turn, UnitAttachments.scale(suit));
    }
}
