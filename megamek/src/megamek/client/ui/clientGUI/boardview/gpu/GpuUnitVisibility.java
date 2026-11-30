/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Mesh;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.Attributes;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.Shader;
import com.badlogic.gdx.graphics.g3d.shaders.DepthShader;
import com.badlogic.gdx.graphics.g3d.utils.DepthShaderProvider;
import com.badlogic.gdx.graphics.g3d.utils.ShaderProvider;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;

/** Occluded parts of visible units and opted-in markers. Owns GL resources; never changes scene materials or depth. */
final class GpuUnitVisibility implements Disposable {
    static final float DEFAULT_OUTLINE_INTENSITY = 0.55f;
    /** Screen-pixel sample step, also used when picking the coloured edge outside a unit's mesh. */
    static final float OUTLINE_STEP = 1.5f;
    private ShaderProgram shader;
    private final Mesh quad;
    private final ModelBatch colorBatch;
    private final Rectangle screenBounds = new Rectangle();
    private final Vector3 corner = new Vector3();
    private Texture unitDepth;
    private FrameBuffer unitColors;
    /** Outline-only building depth; the scene keeps its cutaways for fog, effects and floor labels. */
    private Texture buildingDepth;
    private FrameBuffer buildings;
    private boolean depthCurrent;
    /**
     * In the captures' pixels (x0, y0, x1, y1, the ends exclusive): where the units are this frame (screenBounds),
     * and where the unit capture was last drawn, outside which it is cleared.
     */
    private final int[] capture = new int[4], unitDirty = new int[4];
    /** The units' presentation colours, kept while renderCut draws them white. */
    private final Array<Color> cutColours = new Array<>();

    GpuUnitVisibility() {
        shader = GpuShaderManager.program(() -> GpuAtmosphere.shader("unit-visibility.frag"), next -> shader = next);
        quad = GpuAtmosphere.screenQuad();
        colorBatch = new ModelBatch(GpuShaderManager.provider("Unit outlines", GpuUnitVisibility::colorProvider),
              new GpuOpaqueSorter());
    }

    private static ShaderProvider colorProvider() {
        DepthShader.Config config = new DepthShader.Config();
        config.defaultCullFace = GL20.GL_BACK;
        config.depthBufferOnly = true;
        config.vertexShader = GpuShaderSource.read("depth.vert");
        config.fragmentShader = GpuShaderSource.read("unit-color.frag");
        return new DepthShaderProvider(config) {
            @Override
            protected Shader createShader(Renderable renderable) {
                return new DepthShader(renderable, this.config, GpuGlsl.compile("GPU unit outline",
                      DepthShader.createPrefix(renderable, this.config),
                      this.config.vertexShader, this.config.fragmentShader)) {
                    private final int outlineColor = register("u_outlineColor");

                    /** This program captures depth, also of what writes none in the scene (MeepleVisual.ICON_DEPTH). */
                    @Override
                    protected void bindMaterial(Attributes attributes) {
                        super.bindMaterial(attributes);
                        context.setDepthMask(true);
                    }

                    @Override
                    public void render(Renderable part, Attributes attributes) {
                        set(outlineColor, part.userData instanceof Color color ? color : Color.LIGHT_GRAY);
                        super.render(part, attributes);
                    }
                };
            }
        };
    }

    /** Adds the units' depth to the current target without colour: what draws after it lies under the Tactical View's icons. */
    void renderDepth(Camera camera, List<ModelInstance> units) {
        Gdx.gl.glColorMask(false, false, false, false);
        drawUnits(camera, units);
        Gdx.gl.glColorMask(true, true, true, true);
    }

    /**
     * The units' cut at the camera's near plane into the bound target, whose stencil the caller cleared and
     * scissored (GpuWaterCut). Every face below the plane counts in the stencil, an entry (a front face) -1 and an
     * exit (a back face) +1, whatever lies nearer: once with the winding as it is, once reversed, so these programs'
     * back-face culling keeps the back faces; a double-sided part counts twice. A point of the plane inside a unit
     * counts more exits than entries, also inside overlapping parts. Then every face draws colour where the count is
     * not zero: white, each unit's presentation colour (its team colour, the alpha its hex's height) set white for
     * the pass and restored after.
     */
    void renderCut(Camera camera, List<ModelInstance> units) {
        GL20 gl = Gdx.gl;
        gl.glEnable(GL20.GL_STENCIL_TEST);
        try {
            gl.glColorMask(false, false, false, false);
            gl.glStencilFunc(GL20.GL_ALWAYS, 0, 0xff);
            for (int face : new int[] { GL20.GL_CCW, GL20.GL_CW }) {
                // A front face of the winding as drawn is an entry; with the winding reversed, an exit.
                int entry = face == GL20.GL_CCW ? GL20.GL_FRONT : GL20.GL_BACK;
                int exit = face == GL20.GL_CCW ? GL20.GL_BACK : GL20.GL_FRONT;
                gl.glFrontFace(face);
                gl.glStencilOpSeparate(entry, GL20.GL_KEEP, GL20.GL_DECR_WRAP, GL20.GL_DECR_WRAP);
                gl.glStencilOpSeparate(exit, GL20.GL_KEEP, GL20.GL_INCR_WRAP, GL20.GL_INCR_WRAP);
                drawUnits(camera, units);
            }
            gl.glFrontFace(GL20.GL_CCW);
            gl.glColorMask(true, true, true, true);
            gl.glClear(GL20.GL_DEPTH_BUFFER_BIT);
            gl.glStencilFunc(GL20.GL_NOTEQUAL, 0, 0xff);
            gl.glStencilOp(GL20.GL_KEEP, GL20.GL_KEEP, GL20.GL_KEEP);
            while (cutColours.size < units.size()) { cutColours.add(new Color()); }
            for (int i = 0; i < units.size(); i++) {
                if (units.get(i).userData instanceof Color colour) {
                    cutColours.get(i).set(colour);
                    colour.set(Color.WHITE);
                }
            }
            try {
                drawUnits(camera, units);
                gl.glFrontFace(GL20.GL_CW);
                drawUnits(camera, units);
            } finally {
                for (int i = 0; i < units.size(); i++) {
                    if (units.get(i).userData instanceof Color colour) { colour.set(cutColours.get(i)); }
                }
            }
        } finally {
            gl.glFrontFace(GL20.GL_CCW);
            gl.glColorMask(true, true, true, true);
            gl.glDisable(GL20.GL_STENCIL_TEST);
        }
    }

    private void drawUnits(Camera camera, List<ModelInstance> units) {
        colorBatch.begin(camera);
        units.forEach(unit -> GpuUnitInstance.renderDepth(colorBatch, unit));
        colorBatch.end();
    }

    void render(Camera camera, List<ModelInstance> units, Texture sceneDepth, int bottom, float intensity, float scale) {
        render(camera, units, sceneDepth, bottom, intensity, scale, null);
    }

    void render(Camera camera, List<ModelInstance> units, Texture sceneDepth, int bottom, float intensity, float scale,
          UnitBounds.Frame bounds) {
        render(camera, units, sceneDepth, bottom, intensity, scale, bounds, null);
    }

    void render(Camera camera, List<ModelInstance> units, Texture sceneDepth, int bottom, float intensity, float scale,
          UnitBounds.Frame bounds, Texture effectOpacity) {
        render(camera, units, sceneDepth, bottom, intensity, scale, bounds, effectOpacity, null);
    }

    void render(Camera camera, List<ModelInstance> units, Texture sceneDepth, int bottom, float intensity, float scale,
          UnitBounds.Frame bounds, Texture effectOpacity, GpuTerrain terrain) {
        depthCurrent = false;
        if (intensity <= 0 || units.isEmpty()) {
            return;
        }
        screenBounds(camera, units, scale, bounds);
        if (screenBounds.width <= 0 || screenBounds.height <= 0) { return; }
        int width = sceneDepth.getWidth(), height = sceneDepth.getHeight();
        if (unitDepth == null || unitDepth.getWidth() != width || unitDepth.getHeight() != height) {
            disposeBuffers();
            unitColors = GpuAtmosphere.buffer(width, height, false);
            try {
                unitDepth = GpuAtmosphere.attachDepthTexture(unitColors);
            } catch (RuntimeException failure) {
                disposeBuffers();
                throw failure;
            }
            // A new capture holds anything: it is cleared whole.
            set(unitDirty, 0, 0, width, height);
        }
        // screenBounds in the captures' pixels (scene-target sized: a render scale below 100 % makes them smaller).
        float toX = width / camera.viewportWidth, toY = height / camera.viewportHeight;
        set(capture, Math.max(0, (int) Math.floor(screenBounds.x * toX) - 1),
              Math.max(0, (int) Math.floor(screenBounds.y * toY) - 1),
              Math.min(width, (int) Math.ceil((screenBounds.x + screenBounds.width) * toX) + 1),
              Math.min(height, (int) Math.ceil((screenBounds.y + screenBounds.height) * toY) + 1));
        // One capture keeps depth and team color on the same nearest surface, with the depth shader's alpha cutouts.
        unitColors.begin();
        Gdx.gl.glDepthMask(true);
        clear(unitDirty, capture, width, height);
        drawUnits(camera, units);
        unitColors.end();
        System.arraycopy(capture, 0, unitDirty, 0, 4);
        depthCurrent = true;

        boolean buildingCover = terrain != null && terrain.hasFadedBuildings();
        if (buildingCover) {
            if (buildings == null) {
                buildings = GpuAtmosphere.buffer(width, height, false);
                try {
                    buildingDepth = GpuAtmosphere.attachDepthTexture(buildings);
                } catch (RuntimeException failure) {
                    disposeBuffers();
                    throw failure;
                }
            }
            buildings.begin();
            try {
                Gdx.gl.glDepthMask(true);
                clear(capture, capture, width, height);
                // Only where a unit is does the outline pass read the buildings' depth.
                Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
                Gdx.gl.glScissor(capture[0], capture[1], capture[2] - capture[0], capture[3] - capture[1]);
                terrain.renderOutlineDepth(camera);
            } finally {
                Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
                buildings.end();
            }
        }

        HdpiUtils.glViewport(0, bottom, (int) camera.viewportWidth, (int) camera.viewportHeight);
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthMask(false);
        Gdx.gl.glDisable(GL20.GL_CULL_FACE);
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        HdpiUtils.glScissor((int) screenBounds.x, bottom + (int) screenBounds.y,
              (int) screenBounds.width, (int) screenBounds.height);
        try {
            shader.bind();
            sceneDepth.bind(0);
            unitDepth.bind(1);
            unitColors.getColorBufferTexture().bind(2);
            (effectOpacity == null ? sceneDepth : effectOpacity).bind(3);
            shader.setUniformi("u_sceneDepth", 0);
            shader.setUniformi("u_unitDepth", 1);
            shader.setUniformi("u_unitColors", 2);
            if (buildingCover) { buildingDepth.bind(4); }
            shader.setUniformi("u_buildingDepth", buildingCover ? 4 : 0);
            shader.setUniformi("u_effectOpacity", 3);
            shader.setUniformf("u_effectSize", effectOpacity == null ? 0 : effectOpacity.getWidth(),
                  effectOpacity == null ? 0 : effectOpacity.getHeight());
            // A small world-space tolerance avoids highlighting an exposed surface due to depth rounding.
            shader.setUniformf("u_bias", 0.05f * BoardGeometry.hexScale());
            shader.setUniformf("u_projectionDepth", camera.projection.val[Matrix4.M22], camera.projection.val[Matrix4.M23],
                  camera.projection.val[Matrix4.M32], camera.projection.val[Matrix4.M33]);
            // World positions and hexes of both the unit and what stands before it, for the own-hex exemption.
            shader.setUniformMatrix("u_inverseView", camera.invProjectionView);
            shader.setUniformf("u_groundBoard", 0, 0, BoardGeometry.width(), BoardGeometry.height());
            shader.setUniformf("u_levelHeight", BoardGeometry.level());
            shader.setUniformf("u_step", OUTLINE_STEP * scale / camera.viewportWidth, OUTLINE_STEP * scale / camera.viewportHeight);
            shader.setUniformf("u_intensity", MathUtils.clamp(intensity, 0, 1));
            quad.render(shader, GL20.GL_TRIANGLES);
        } finally {
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
            Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        }
    }

    /**
     * The see-through colour's alpha for a unit standing in tile: the height, in quarter levels offset by 128, below
     * which that hex's own relief, grass and scatter stay. The pass never counts them as hiding the unit.
     */
    static float ownHex(BoardScene.Tile tile) {
        float top = tile.elevation() + BoardRelief.decoration(tile) / BoardGeometry.level();
        return MathUtils.clamp((float) Math.ceil(top * 4) + 128, 1, 255) / 255;
    }

    /** Borrow this frame's existing unit capture; disabled/empty outlines must never expose stale camera depth. */
    Texture depthTexture() {
        return depthCurrent ? unitDepth : null;
    }

    /** Project a conservative union, including the two-sample halo and rounding on HiDPI displays. */
    private void screenBounds(Camera camera, List<ModelInstance> units, float scale, UnitBounds.Frame bounds) {
        screenBounds.set(0, 0, camera.viewportWidth, camera.viewportHeight);
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (ModelInstance unit : units) {
            var box = bounds == null ? UnitBounds.world(unit) : bounds.get(unit);
            for (int i = 0; i < 8; i++) {
                corner.set((i & 1) == 0 ? box.min.x : box.max.x, (i & 2) == 0 ? box.min.y : box.max.y,
                      (i & 4) == 0 ? box.min.z : box.max.z);
                // A perspective projection mirrors points behind the eye: keep the whole viewport for such a unit.
                if ((corner.x - camera.position.x) * camera.direction.x
                      + (corner.y - camera.position.y) * camera.direction.y
                      + (corner.z - camera.position.z) * camera.direction.z <= camera.near) { return; }
                corner.prj(camera.combined);
                float x = (corner.x + 1) * camera.viewportWidth / 2;
                float y = (corner.y + 1) * camera.viewportHeight / 2;
                minX = Math.min(minX, x); minY = Math.min(minY, y);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
            }
        }
        float margin = (float) Math.ceil(2 * OUTLINE_STEP * scale) + 2;
        minX = Math.max(0, (float) Math.floor(minX - margin));
        minY = Math.max(0, (float) Math.floor(minY - margin));
        maxX = Math.min(camera.viewportWidth, (float) Math.ceil(maxX + margin));
        maxY = Math.min(camera.viewportHeight, (float) Math.ceil(maxY + margin));
        screenBounds.set(minX, minY, maxX - minX, maxY - minY);
    }

    /**
     * Clears the bound capture's colour and depth, {@code width} by {@code height}, within the bounds of the rectangles
     * {@code a} and {@code b} (GpuAtmosphere#clearWithin).
     */
    private static void clear(int[] a, int[] b, int width, int height) {
        int mask = GL20.GL_COLOR_BUFFER_BIT | GL20.GL_DEPTH_BUFFER_BIT;
        Gdx.gl.glClearColor(0, 0, 0, 0);
        GpuAtmosphere.clearWithin(mask, Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[2], b[2]),
              Math.max(a[3], b[3]), width, height);
    }

    private static void set(int[] rectangle, int x0, int y0, int x1, int y1) {
        rectangle[0] = x0;
        rectangle[1] = y0;
        rectangle[2] = x1;
        rectangle[3] = y1;
    }

    private void disposeBuffers() {
        depthCurrent = false;
        if (unitDepth != null) { unitDepth.dispose(); unitDepth = null; }
        if (unitColors != null) { unitColors.dispose(); unitColors = null; }
        if (buildingDepth != null) { buildingDepth.dispose(); buildingDepth = null; }
        if (buildings != null) { buildings.dispose(); buildings = null; }
    }

    @Override
    public void dispose() {
        disposeBuffers();
        colorBatch.dispose();
        quad.dispose();
        GpuShaderManager.dispose(shader);
    }
}
