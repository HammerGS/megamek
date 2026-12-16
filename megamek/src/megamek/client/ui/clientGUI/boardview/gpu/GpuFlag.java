/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.ToDoubleFunction;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMaterial;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMesh;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMeshPart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNodePart;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardFlag;

/** One subdivided cloth surface, shared by colour, shadow and picking passes. No separate decal geometry. */
final class GpuFlag {
    static final int COLUMNS = BoardFlagCloth.COLUMNS, ROWS = BoardFlagCloth.ROWS;
    static final float WIDTH = BoardFlagCloth.WIDTH, HEIGHT = BoardFlagCloth.HEIGHT;
    static final ToDoubleFunction<Vector3> NO_GROUND = BoardFlagCloth.NO_GROUND;
    private final BoardFlagCloth cloth = new BoardFlagCloth();
    final Model model;
    final Texture paint;
    int revision;

    GpuFlag(Texture paint) {
        this.paint = paint;
        model = new Model(data(cloth.vertices()));
        try {
            model.materials.first().set(TextureAttribute.createDiffuse(paint),
                  new GpuModelMaterial(.95f, 0, null),
                  com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute.createDiffuse(Color.WHITE));
        } catch (RuntimeException | Error failure) { model.dispose(); throw failure; }
    }

    static ModelData data() { return data(BoardFlagCloth.flat()); }

    private static ModelData data(float[] vertices) {
        var mesh = new ModelMesh(); mesh.id = "flag";
        mesh.attributes = new VertexAttribute[] { VertexAttribute.Position(), VertexAttribute.Normal(), VertexAttribute.TexCoords(0) };
        mesh.vertices = vertices;
        var part = new ModelMeshPart(); part.id = "cloth"; part.primitiveType = GL20.GL_TRIANGLES;
        part.indices = BoardFlagCloth.indices();
        mesh.parts = new ModelMeshPart[] { part };
        var material = new ModelMaterial(); material.id = "flag"; material.diffuse = Color.valueOf(BoardFlag.COLOURS.getFirst());
        var nodePart = new ModelNodePart(); nodePart.meshPartId = part.id; nodePart.materialId = material.id;
        var node = new ModelNode(); node.id = "flag"; node.meshId = mesh.id; node.parts = new ModelNodePart[] { nodePart };
        var data = new ModelData(); data.meshes.add(mesh); data.materials.add(material); data.nodes.add(node);
        return data;
    }

    static BoundingBox bounds(Matrix4 transform) { return BoardFlagCloth.bounds(transform); }

    BoardFlagCloth.GroundGrid ground(Matrix4 transform, int scene, ToDoubleFunction<Vector3> source) {
        return cloth.ground(transform, scene, source);
    }

    void animate(Matrix4 transform, float phase, Vector3 wind, boolean vacuum, List<BoundingBox> obstacles,
          ToDoubleFunction<Vector3> ground) {
        if (!cloth.update(transform, phase, wind, vacuum, obstacles, ground)) { return; }
        model.meshes.first().setVertices(cloth.vertices());
        model.meshParts.forEach(part -> part.update());
        revision = cloth.revision();
    }

    static Texture texture(BoardFlag flag, BoardDecoration.Colours colours) {
        Texture texture = GpuColorTexture.create(
              () -> GpuColorTexture.pixmap(BoardFlagCloth.paint(flag, colours)), true, true);
        texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
        return texture;
    }
}
