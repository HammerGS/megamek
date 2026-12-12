/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.model.Node;
import com.badlogic.gdx.graphics.g3d.model.NodePart;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;

/**
 * Every unit in the water cut at the water's surface: its true cross-section there (the two legs of a mech, a hull, a
 * token's base), drawn each frame from above into one small atlas, a tile a unit, with its mips. The water draws the
 * unit's waterline and the foam it piles and sheds round that shape (water-pool.glsl), where the wake map's alpha says
 * a unit's tile lies (GpuWaterWake); what it leaves behind drifts in the wake map as before.
 * <p>
 * A tile's camera looks straight down with its near plane on the water: a point of the plane lies inside the unit
 * where the faces below it count more exits than entries. The units' outline programs draw it in the stencil and
 * then in colour (GpuUnitVisibility#renderCut). No program of its own. Render thread only.
 */
final class GpuWaterCut implements Disposable {
    /** Tiles along the atlas's side (16, at least GpuWaders.MAX), and texels along a tile's side. */
    static final int TILES = 4, TILE = 128;
    /** A tile's half side, in the unit's larger footprint half-axis (GpuWaders: BODY of its extent). */
    static final float HALF = 2.25f;
    /** The waterline's width and the reach of the foam near the unit, in its mean footprint radius... */
    private static final float BAND = .1f, NEAR = .5f;
    /** ...and at least these metres. */
    private static final float BAND_METRES = .35f, NEAR_METRES = 1.2f;
    /** How far below the water a tile's camera sees, in levels: the deepest a unit stands. */
    private static final float DEPTH_LEVELS = 4;

    private FrameBuffer atlas;
    private Texture empty;
    private final OrthographicCamera camera = new OrthographicCamera();
    private final List<ModelInstance> drawn = new ArrayList<>();
    /** The waders the atlas was last drawn from, and the values that placed and posed them (#unchanged). */
    private final Array<ModelInstance> drawnFrom = new Array<>();
    private final FloatArray drawnKey = new FloatArray(), key = new FloatArray();
    private final IntArray drawnInts = new IntArray(), ints = new IntArray();
    /** Per tile: its world origin x and y, 1 / its side, the waterline's mip level. */
    final float[] tiles = new float[GpuWaders.MAX * 4];
    /**
     * Per tile: the wind's direction x and y, the surf it raises on the unit, the near foam's mip level. Tile i is
     * wader i's (the water reads the flow past it from GpuWaders#flows).
     */
    final float[] winds = new float[GpuWaders.MAX * 4];
    int count;

    /** The atlas, or one empty texel before the first cut. */
    Texture texture() {
        if (atlas != null) { return atlas.getColorBufferTexture(); }
        if (empty == null) {
            var pixels = new Pixmap(1, 1, Pixmap.Format.RGBA8888);
            try {
                pixels.setColor(0, 0, 0, 0);
                pixels.fill();
                // Asked mid-draw: made on unit 0, which ModelBatch's binder never assigns, so the draw's bound
                // samplers stay as they are (GpuLavaLighting#texture).
                Gdx.gl.glActiveTexture(GL20.GL_TEXTURE0);
                empty = new Texture(pixels);
            } finally { pixels.dispose(); }
        }
        return empty;
    }

    /** A tile's half side in world units for wader {@code i}. */
    static float half(GpuWaders waders, int i) {
        return HALF * Math.max(waders.shapes[i * 4], waders.shapes[i * 4 + 1]);
    }

    /**
     * Cuts every wader into its tile. {@code draw} draws the given units for a camera into the bound target
     * (GpuUnitVisibility#renderCut). The atlas is drawn again only when a wader moved, posed or changed.
     */
    void render(GpuWaders waders, float wind, float windX, float windY, float clock,
          BiConsumer<Camera, List<ModelInstance>> draw) {
        count = 0;
        if (waders.count == 0) { return; }
        for (int i = 0; i < waders.count; i++) {
            float radius = waders.bodies[i * 4 + 2], half = half(waders, i), texel = 2 * half / TILE;
            tiles[i * 4] = waders.bodies[i * 4] - half;
            tiles[i * 4 + 1] = waders.bodies[i * 4 + 1] - half;
            tiles[i * 4 + 2] = 1 / (2 * half);
            tiles[i * 4 + 3] = lod(2 * Math.max(BAND * radius, BoardRelief.metres(BAND_METRES)) / texel);
            winds[i * 4] = windX;
            winds[i * 4 + 1] = windY;
            winds[i * 4 + 2] = GpuWaterWake.surf(wind, clock, i);
            winds[i * 4 + 3] = lod(Math.max(NEAR * radius, BoardRelief.metres(NEAR_METRES)) / texel);
        }
        count = waders.count;
        // Nothing the cut is drawn from has moved: the atlas holds this frame's cut.
        boolean unchanged = unchanged(waders) && atlas != null;
        if (unchanged) { return; }
        if (atlas == null) {
            atlas = new FrameBuffer(Pixmap.Format.RGBA8888, TILES * TILE, TILES * TILE, true, true);
            Texture colour = atlas.getColorBufferTexture();
            colour.bind();
            Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
            colour.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
            colour.setWrap(Texture.TextureWrap.ClampToEdge, Texture.TextureWrap.ClampToEdge);
        }
        drawnKey.clear();
        drawnKey.addAll(key);
        drawnInts.clear();
        drawnInts.addAll(ints);
        drawnFrom.clear();
        for (int i = 0; i < waders.count; i++) { drawnFrom.add(waders.instances[i]); }
        atlas.begin();
        try {
            Gdx.gl.glClearColor(0, 0, 0, 0);
            Gdx.gl.glClearStencil(0);
            Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT | GL20.GL_DEPTH_BUFFER_BIT | GL20.GL_STENCIL_BUFFER_BIT);
            Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
            for (int i = 0; i < waders.count; i++) {
                float cx = waders.bodies[i * 4], cy = waders.bodies[i * 4 + 1];
                float level = waders.bodies[i * 4 + 3], half = half(waders, i);
                Gdx.gl.glViewport(i % TILES * TILE, i / TILES * TILE, TILE, TILE);
                Gdx.gl.glScissor(i % TILES * TILE, i / TILES * TILE, TILE, TILE);
                camera.viewportWidth = 2 * half;
                camera.viewportHeight = 2 * half;
                camera.position.set(cx, cy, level);
                camera.direction.set(0, 0, -1);
                camera.up.set(0, 1, 0);
                camera.near = 0;
                camera.far = DEPTH_LEVELS * BoardGeometry.level();
                camera.update();
                drawn.clear();
                for (int j = 0; j < waders.count; j++) {
                    float reach = half + half(waders, j);
                    float dx = waders.bodies[j * 4] - cx, dy = waders.bodies[j * 4 + 1] - cy;
                    if (Math.abs(dx) < reach && Math.abs(dy) < reach) {
                        drawn.add(waders.instances[j]);
                    }
                }
                draw.accept(camera, drawn);
            }
        } finally {
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
            atlas.end();
        }
        atlas.getColorBufferTexture().bind();
        Gdx.gl.glGenerateMipmap(GL20.GL_TEXTURE_2D);
    }

    /**
     * Whether the waders are those the atlas was last drawn from, placed and posed alike: their instances and, as
     * values, their bodies, footprints, transforms, detail revisions, every node's world transform, its parts shown and
     * their materials (alpha, cull and blend state), with the board level (the far plane) and the live shader edits'
     * revision. Leaves this frame's values in {@link #key} and {@link #ints}.
     */
    private boolean unchanged(GpuWaders waders) {
        key.clear();
        ints.clear();
        key.add(BoardGeometry.level());
        GpuShaderManager shaders = GpuShaderManager.current();
        long revision = shaders == null ? 0 : shaders.revision();
        ints.add((int) revision, (int) (revision >>> 32));
        boolean same = waders.count == drawnFrom.size;
        for (int i = 0; i < waders.count; i++) {
            ModelInstance instance = waders.instances[i];
            same = same && drawnFrom.get(i) == instance;
            key.addAll(waders.bodies, i * 4, 4);
            key.addAll(waders.shapes, i * 4, 4);
            key.addAll(instance.transform.val);
            if (instance instanceof GpuUnitInstance unit) { ints.add(unit.detailRevision()); }
            for (Node node : instance.nodes) { pose(node); }
        }
        if (!same || key.size != drawnKey.size || ints.size != drawnInts.size) { return false; }
        for (int i = 0; i < key.size; i++) {
            if (key.get(i) != drawnKey.get(i)) { return false; }
        }
        for (int i = 0; i < ints.size; i++) {
            if (ints.get(i) != drawnInts.get(i)) { return false; }
        }
        return true;
    }

    /** A node's world transform, then which of its parts show and their materials, then its children's. */
    private void pose(Node node) {
        key.addAll(node.globalTransform.val);
        for (NodePart part : node.parts) { ints.add(part.enabled ? 1 : 0, part.material.attributesHash()); }
        for (Node child : node.getChildren()) { pose(child); }
    }

    /** The mip level whose texel spans {@code texels} of the finest. */
    private static float lod(float texels) {
        return (float) (Math.log(Math.max(texels, 1)) / Math.log(2));
    }

    @Override
    public void dispose() {
        if (atlas != null) { atlas.dispose(); }
        if (empty != null) { empty.dispose(); }
        atlas = null;
        empty = null;
        drawnFrom.clear();
        drawnKey.clear();
        drawnInts.clear();
    }
}
