/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardHexGrid.*;

import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttribute;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.utils.Disposable;
import megamek.common.board.Coords;

/**
 * One hexagon instance per tile, three uses. Outside the Tactical View: the top view's grid over the completed scene,
 * and the grid on the Classic columns' tops at every angle. In the Tactical View: the ground layer, one instanced draw
 * that marks what play: cliffs, Cliff Top exits included, stroked inside the upper hex with
 * hachures into the lower one, thin lines for 1- and 2-level steps, woods and jungle tinted by density, roofs with
 * their outline, water shaded by depth, ice, magma, smoke and fire, and the hovered or focused enemy's rear and side
 * arcs, and on request each hex lightened by its level. The masks follow the existing rules (BoardRim.high is the one
 * cliff rule) over the captured tiles; the arcs are the battle status's {@code Entity.sideTable} capture. The instance
 * data is rebuilt when the tiles or the arcs change, never per frame. Water lies a hair under its surface and every
 * other mark on a plane above the board, both depth-tested without writing depth, so a bridge deck covers the water
 * under it.
 */
final class GpuHexGrid implements Disposable {
    /** Floats per instance: {@code a_hex} (x, y, elevation), {@code a_style} and {@code a_overlay}. */
    static final int FLOATS = 11;

    private final GpuInstancedMesh hex;
    private ShaderProgram shader;
    private List<BoardScene.Tile> tiles;
    private GpuBattleStatus.Arc arc = GpuBattleStatus.Arc.NONE;
    private float[] data = new float[0];
    private int capacity;
    /** The land plane, in levels. */
    private int top;
    /** The board's lowest hex level, where level shading starts. */
    private int lowest;
    private boolean space;

    GpuHexGrid() {
        shader = GpuShaderManager.program(() -> GpuGlsl.compile("GPU hex grid and ground layer",
              GpuShaderSource.read("hex-grid.vert"), GpuShaderSource.read("hex-grid.frag")), next -> shader = next);
        hex = new GpuInstancedMesh(6, 12, new VertexAttributes(VertexAttribute.Position()));
        hex.setVertices(CORNERS);
        hex.setIndices(TRIANGLES);
    }

    /**
     * Draws the grid, or in the Tactical View the ground layer with {@code arc}'s arcs. {@code columns}: the Classic
     * columns, whose tops carry the grid at every angle. Outside the Tactical View, relief shows the grid only from
     * the top view.
     */
    void render(BoardCamera camera, BoardScene scene, boolean columns, boolean tactical, GpuBattleStatus.Arc arc) {
        render(camera, scene, columns, tactical, arc, false);
    }

    /**
     * As {@link #render(BoardCamera, BoardScene, boolean, boolean, GpuBattleStatus.Arc)}; the ground layer lightens
     * each hex by its level while {@code levelShading} is on (the Overlays panel's client setting).
     */
    void render(BoardCamera camera, BoardScene scene, boolean columns, boolean tactical, GpuBattleStatus.Arc arc,
          boolean levelShading) {
        render(camera, scene, columns, tactical, arc, levelShading, null);
    }

    /** The completed atmosphere is borrowed only by the display-space grid, never the tactical palette. */
    void render(BoardCamera camera, BoardScene scene, boolean columns, boolean tactical, GpuBattleStatus.Arc arc,
          boolean levelShading, GpuAtmosphere atmosphere) {
        boolean grid = BoardGeometry.gridShade() < 1;
        if (scene.tiles().isEmpty() || !tactical && !grid) {
            return;
        }
        update(scene, tactical ? arc : GpuBattleStatus.Arc.NONE);
        boolean spaceOnly = !tactical && !columns && !camera.isTopDown();
        if (spaceOnly && !space) { return; }
        if (tactical) {
            // Water a hair under its surface, the rest on a plane above the board: only a deck over water covers it.
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        } else if (columns || spaceOnly) {
            // Coplanar with the column tops: pulled toward the camera, it wins over them and loses to anything nearer.
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            Gdx.gl.glEnable(GL20.GL_POLYGON_OFFSET_FILL);
            Gdx.gl.glPolygonOffset(-1, -1);
        } else {
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        }
        Gdx.gl.glDepthMask(false);
        Gdx.gl.glEnable(GL20.GL_BLEND);
        // Source-over alpha keeps opaque terrain opaque beneath antialiased grid edges in prints.
        Gdx.gl.glBlendFuncSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE,
              GL20.GL_ONE_MINUS_SRC_ALPHA);
        try {
            shader.bind();
            shader.setUniformf("u_contrastEnabled", 0);
            if (!tactical && atmosphere != null) { atmosphere.bindContrast(shader, 0); }
            shader.setUniformMatrix("u_projTrans", camera.camera.combined);
            shader.setUniformf("u_hexSize", BoardGeometry.width(), BoardGeometry.height(), BoardGeometry.level());
            shader.setUniformf("u_gridShade", grid ? BoardGeometry.gridShade() : 1);
            shader.setUniformi("u_ground", tactical ? 1 : 0);
            shader.setUniformi("u_spaceOnly", spaceOnly ? 1 : 0);
            shader.setUniformf("u_planes", top * BoardGeometry.level(), BoardGeometry.hexScale());
            shader.setUniformf("u_levels", lowest, levelShading ? LEVEL_SHADE : 0, LEVEL_SHADE_MAX);
            hex.render(shader, GL20.GL_TRIANGLES);
        } finally {
            Gdx.gl.glDisable(GL20.GL_POLYGON_OFFSET_FILL);
            Gdx.gl.glPolygonOffset(0, 0);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    /** One render-owned instance buffer per board edit or arc change; the camera and scale only change uniforms. */
    private void update(BoardScene scene, GpuBattleStatus.Arc nextArc) {
        boolean newTiles = tiles != scene.tiles();
        if (!newTiles && arc.equals(nextArc)) { return; }
        int count = scene.tiles().size();
        if (count > capacity) {
            if (capacity > 0) { hex.disableInstancedRendering(); }
            capacity = Math.max(count, capacity * 2);
            hex.enableInstancedRendering(false, capacity,
                  new VertexAttribute(VertexAttributes.Usage.Generic, 3, "a_hex"),
                  new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_style"),
                  new VertexAttribute(VertexAttributes.Usage.Generic, 4, "a_overlay"));
        }
        if (newTiles) {
            data = new float[count * FLOATS];
            top = 0;
            lowest = Integer.MAX_VALUE;
            space = false;
            int at = 0;
            for (var tile : scene.tiles()) {
                data[at] = tile.coords().getX();
                data[at + 1] = tile.coords().getY();
                data[at + 2] = tile.elevation();
                data[at + 3] = edges(scene, tile);
                data[at + 4] = area(scene, tile);
                data[at + 5] = marks(tile);
                data[at + 6] = tile.backdrop() == BoardBackdrop.SPACE ? 1 : 0;
                space |= data[at + 6] != 0;
                at += FLOATS;
                top = Math.max(top, tile.elevation() + tile.cover().height() + PLANE_HEADROOM);
                lowest = Math.min(lowest, tile.elevation());
            }
        }
        // The previous arcs' hexes clear, then the arcs' own, in the scene's column order.
        if (!newTiles) {
            for (Coords coords : arc.sides().keySet()) {
                if (scene.tile(coords) != null) {
                    java.util.Arrays.fill(data, index(scene, coords) + 7, index(scene, coords) + 11, 0);
                }
            }
        }
        for (Coords coords : nextArc.sides().keySet()) {
            if (scene.tile(coords) != null) {
                System.arraycopy(overlay(scene, nextArc, coords), 0, data, index(scene, coords) + 7, 4);
            }
        }
        hex.setInstanceData(data);
        tiles = scene.tiles();
        arc = nextArc;
    }

    /** The first float of a hex's instance, in the scene's column order. */
    private static int index(BoardScene scene, Coords coords) {
        return (coords.getX() * scene.height() + coords.getY()) * FLOATS;
    }

    @Override
    public void dispose() {
        hex.dispose();
        tiles = null;
        GpuShaderManager.dispose(shader);
    }
}
