/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.Disposable;

/**
 * Blades over finished terrain: a meadow's grass and earth tundra's sward, its tussocks, and a field's wheat and
 * maize. Nothing of them is planted or stored. Each kind is drawn as instances without instance data over square tiles
 * fixed in the world: an instance's index says which tile of its run and which of the tile's candidates it is, and the
 * vertex stage places it (terrain-grass.glsl) where the ground map ({@link GpuGroundMap}) says the drawn ground grows
 * its kind, at the map's height. Here, each frame, the runs of tiles the camera sees are listed and the map is kept
 * under them. GL ownership stays here.
 */
final class GpuGroundCover implements Disposable {
    static final class Wind extends FloatAttribute {
        static final long TYPE = GpuAttributeTypes.BOARD_VEGETATION_WIND;
        Wind() { super(TYPE, 1); }
        @Override
        public Wind copy() { return new Wind(); }
    }

    static final int RANKS_PER_HEX = GroundCoverPlan.RANKS_PER_HEX;
    static final float START_PIXELS = GroundCoverPlan.START_PIXELS, FULL_PIXELS = GroundCoverPlan.FULL_PIXELS;
    static final float TUFT_START_PIXELS = GroundCoverPlan.TUFT_START_PIXELS,
          TUFT_STAND_PIXELS = GroundCoverPlan.TUFT_STAND_PIXELS, TUFT_KEEP_PIXELS = GroundCoverPlan.TUFT_KEEP_PIXELS;
    static final float MAX_HEIGHT_FRACTION = GroundCoverPlan.MAX_HEIGHT_FRACTION;

    static boolean grows(BoardScene.Tile tile) { return GroundCoverPlan.grows(tile); }

    /** One blade template's mesh: no instance data, a blade is its instance's index. */
    private static final class Template implements Disposable {
        final GpuInstancedMesh mesh;
        final ModelInstance instance;

        Template(float[][] ribbons) {
            var shape = GroundCoverPlan.ribbon(ribbons);
            mesh = new GpuInstancedMesh(shape.points().length / 7, shape.indices().length,
                  new VertexAttributes(VertexAttribute.Position(), VertexAttribute.Normal(), VertexAttribute.ColorPacked()));
            mesh.setVertices(shape.points());
            mesh.setIndices(shape.indices());
            ModelBuilder builder = new ModelBuilder();
            builder.begin();
            builder.part("living-cover", mesh, GL20.GL_TRIANGLES,
                  new Material(ColorAttribute.createDiffuse(Color.WHITE), IntAttribute.createCullFace(GL20.GL_NONE), new Wind()));
            builder.manage(mesh);
            instance = new ModelInstance(builder.end());
        }

        @Override
        public void dispose() { instance.model.dispose(); }
    }

    private final GroundCoverPlan plan = new GroundCoverPlan();
    private final Template[][] templates = new Template[plan.layers.length][2];
    /** The ground under the view; null once disposed, until the next frame that draws cover. */
    private GpuGroundMap map = new GpuGroundMap();
    private final List<ModelInstance> shown = new ArrayList<>();

    static String vertex(String source) {
        String meadow = GpuShaderSource.read("surface-noise.glsl") + GpuShaderSource.read("terrain-meadow.glsl")
              + GpuShaderSource.read("terrain-tundra-sward.glsl");
        String wind = GpuShaderSource.read("terrain-vegetation-wind.glsl");
        String blade = GroundCoverPlan.BLADE_DEFINES
              // The board's hash and its fields' parcels (terrain-hexes.glsl, terrain-crops.glsl), as the ground draws them.
              + GpuShaderSource.read("terrain-hexes.glsl") + GpuBiomeVegetation.cropSource()
              + GpuGroundDamage.shaderSource() + GpuShaderSource.read("terrain-grass.glsl");
        // A blade that does not grow leaves every vertex outside the clip volume.
        return GpuShaderSource.coverVertex(source.replace("void main() {",
              wind + meadow + blade + "\nvoid main() {\nvec3 coverPosition, coverNormal; vec4 coverColor;\n"
                    + "if (!grassBlade(a_position, coverPosition, coverNormal, coverColor)) {\n"
                    + "gl_Position = vec4(2.0, 2.0, 2.0, 1.0); return; }\n"));
    }

    /** Prepare the blades' program with the terrain, before any view shows a blade. */
    static void prepareMaterials(BiConsumer<Material, Mesh> consumer) {
        Template sample = new Template(GroundCoverPlan.Kind.GRASS.templates[0]);
        try {
            consumer.accept(sample.instance.materials.first(), sample.mesh);
        } finally { sample.dispose(); }
    }

    /**
     * Whether, with {@code grass}, grass or tussocks or, with {@code crops}, a field's plants can stand at this
     * scale. Orthographic detail has one scale everywhere; perspective detail still depends on each tile's depth.
     */
    static boolean visibleAtScale(Camera camera, boolean grass, boolean crops, BoardSwitches switches) {
        float pixels = BoardGeometry.width() * BoardCamera.pixelsPerUnit(camera, camera.position);
        boolean perspective = camera.projection.val[Matrix4.M33] == 0;
        // A tussock's blades stand before the meadow's.
        return grass && (perspective || GroundCoverPlan.tuftDensity(pixels) > 0)
              || crops && (perspective || GpuBiomeVegetation.cropDensity(BoardFields.Crop.MAIZE, pixels, switches) > 0);
    }

    /** The ground map, whose textures and frame the blades' vertex stage reads (terrain-grass.glsl). */
    GpuGroundMap map() {
        if (map == null) { map = new GpuGroundMap(); }
        return map;
    }

    /** A chunk or its paint was installed within these bounds: the map draws that rectangle again. */
    void installed(BoundingBox bounds) {
        if (map != null) { map.changed(bounds); }
    }

    /** How often the ground map was drawn again, whole or in part: none while the view and the terrain stand still. */
    long redraws() { return map == null ? 0 : map.redraws(); }

    /** The ground map's renders and this frame's runs and instances by kind, for measurements. */
    String stats() {
        StringBuilder text = new StringBuilder(map().stats());
        for (var layer : plan.layers) {
            int instances = 0;
            for (int run = 0; run < layer.instances.size; run++) { instances += layer.instances.get(run); }
            text.append(", ").append(layer.kind).append(' ').append(layer.instances.size).append(" runs ").append(instances);
        }
        return text.toString();
    }

    /** Reuse unchanged runs. An installed chunk can still require a partial map redraw in the same view. */
    void prepare(BoardScene scene, Camera camera, boolean grass, BoardSwitches switches, GpuGroundMap.Terrain terrain) {
        if (plan.prepare(scene, camera, grass, switches, BoardCamera.scenePixelScale())) {
            if (plan.resurveyed && map != null) { map.invalidate(); }
            shown.clear();
            int detail = plan.fine ? 1 : 0;
            for (var layer : plan.layers) {
                if (layer.instances.isEmpty()) { continue; }
                var levels = templates[layer.kind.ordinal()];
                if (levels[detail] == null) { levels[detail] = new Template(layer.kind.templates[detail]); }
                Template template = levels[detail];
                template.mesh.drawRuns("u_coverRun", layer.runs, layer.instances);
                template.instance.transform.setToTranslation((plan.minX + plan.maxX) / 2, (plan.minY + plan.maxY) / 2, plan.highest);
                shown.add(template.instance);
            }
        }
        if (plan.mapped || plan.warm) {
            map().update(plan.minX, plan.minY, plan.maxX, plan.maxY, plan.every, terrain);
        }
    }

    /** This frame's blades ({@link #prepare}): one draw a kind, for the cover's own batch. */
    List<ModelInstance> visible() { return shown; }

    @Override
    public void dispose() {
        for (var levels : templates) {
            for (int i = 0; i < levels.length; i++) {
                if (levels[i] != null) { levels[i].dispose(); }
                levels[i] = null;
            }
        }
        shown.clear();
        plan.reset();
        if (map != null) { map.dispose(); }
        map = null;
    }
}
