/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.*;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.*;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;
import static megamek.client.ui.clientGUI.boardview.gpu.UnitPlacement.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.VertexAttributes;
import com.badlogic.gdx.graphics.g3d.Attribute;
import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Material;
import com.badlogic.gdx.graphics.g3d.Model;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.graphics.g3d.Renderable;
import com.badlogic.gdx.graphics.g3d.attributes.BlendingAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.ColorAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.DepthTestAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.FloatAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.IntAttribute;
import com.badlogic.gdx.graphics.g3d.attributes.TextureAttribute;
import com.badlogic.gdx.graphics.g3d.environment.DirectionalLight;
import com.badlogic.gdx.graphics.g3d.utils.MeshBuilder;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.graphics.g3d.utils.ModelBuilder;
import com.badlogic.gdx.graphics.glutils.ImmediateModeRenderer;
import com.badlogic.gdx.graphics.glutils.ShaderProgram;
import com.badlogic.gdx.graphics.glutils.ShapeRenderer;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardTagProjection.HexTag;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.board.Coords;
import megamek.common.units.Entity;

/**
 * The board overlay: the route and its ghost, the front arc or the displayed weapon's arc and the
 * physical-attack neighbours as world meshes, with the plotted route's {@link GpuRoutePulse}
 * over them; the allied bots' routes, dashed in their banner colours with chevrons the way they go; and the marks of the units and the target hexes (side rings,
 * glows, the other targets' rings, the hovered unit's ring), drawn every frame
 * where the units stand, level as selection bands, so that the pointer lays no mark on the terrain
 * again. MegaMek's own movement envelope belongs to the tactical capture (GpuTactical), the displayed weapon's range
 * walls to GpuFireControl, and the view draws the hovered hex's ring.
 * It draws the frame's snapshots and decides no rule; the marks and meshes are made again only when what
 * they show changed. Owns its meshes, its pulse, its batch and its shape renderer on the GL thread.
 */
final class GpuBoardOverlay implements Disposable {
    /** How far the route lies over the ground it crosses, in hex radii; a pinned waypoint's number sits on it there. */
    static final float ROUTE_LIFT = GpuMoveRoute.LIFT;
    /** The vertices of every route and movement mark (Sink). */
    private static final long VERTICES = VertexAttributes.Usage.Position | VertexAttributes.Usage.ColorPacked;

    private final ModelBatch batch = new ModelBatch(GpuShaderManager.unlitProvider(),
          (camera, renderables) -> { });
    private final ModelBatch ghostBatch = new ModelBatch(GpuShaderManager.provider("Movement ghosts", GpuUnitShader::linearDisplayProvider),
          (camera, renderables) -> { });
    /** Draws the marks every frame, GpuBattleView draws its selection bands. */
    private final ShapeRenderer shapes;
    private final BoardSurface.Cache surfaces;
    /** Light for the 3D ghost: enough ambient to keep it bright, one light from above to show its shape. */
    private final Environment ghostLight = new Environment();
    private final GpuLinearOverlay ghostBlend = new GpuLinearOverlay();
    private ModelInstance overlay;
    private ModelInstance movementMarkers;
    /** The minefields at rest, under everything else the overlay draws: a route crossing one runs over its band. */
    private ModelInstance mineOverlay;
    private boolean minesTactical;
    /** Deployment's reach bands, a mesh of their own: the preview moving them rebuilds only them. */
    private ModelInstance reachOverlay;
    private final GpuBoardReach reach;
    private boolean reachTactical;
    /** The self-destruct blasts, a mesh of their own over the minefields. */
    private ModelInstance blastOverlay;
    private final GpuBoardBlasts blasts;
    private boolean blastTactical;
    /** The board's numbers: the Damage overlay's and the blasts', rebuilt when either changes. */
    private Map<Coords, Integer> numbers = Map.of();
    private Map<Coords, Integer> numbersReach = Map.of();
    private Map<Coords, Integer> numbersBlasts = Map.of();
    /** The allied bots' routes, a mesh of their own: a new selection rebuilds only them. */
    private ModelInstance botRoutes;
    private final BoardOrderGeometry orders;
    private long builds;
    private final GpuBoardMarks marks = new GpuBoardMarks();
    private final GpuBoardMarks.Incoming incoming = new GpuBoardMarks.Incoming();
    // The inputs of the shown overlay: snapshots by identity, the scene by what the overlay reads of it, view state
    // by value.
    private BoardScene scene;
    private GpuMovePlan.Snapshot move;
    private GpuFireOrders.Snapshot fire;
    private GpuPhysicalOptions.Snapshot physical;
    /** The client's movement palette, captured on the EDT for both views and the route pulse. */
    private Map<GpuMovePlan.Band, Integer> movementColors = Map.of();
    private int hoveredUnit = Entity.NONE;
    private boolean tactical;
    private boolean columns;
    private int revision = -1;
    // The ghost of the plotted route: the moving unit as the scene shows it and where the route leaves it, or null.
    private GpuMoveRoute.Ghost plotted;
    /** The ghost last drawn: a copy of {@link #ghostSource} as it looked at build {@link #ghostBuild}. */
    private ModelInstance ghost;
    private ModelInstance ghostSource;
    private long ghostBuild;
    /** Each ghost material's opacity at rest, which the pulse's surge raises. */
    private float[] ghostOpacity;
    /** The plotted route's pulse, drawn over the route each frame; the meshes above never change for it. */
    private final GpuRoutePulse pulse = new GpuRoutePulse();

    // Without a shared program the shape renderer compiles and owns libGDX's own.
    GpuBoardOverlay() {
        this(null);
    }

    /** The marks draw with the view's shape program, which their renderer does not own. */
    GpuBoardOverlay(ShaderProgram program) {
        this(program, new BoardSurface.Cache());
    }

    /** The live view shares its installed ground with units and overlays; standalone previews may supply their own. */
    GpuBoardOverlay(ShaderProgram program, BoardSurface.Cache surfaces) {
        this.surfaces = surfaces;
        reach = new GpuBoardReach(surfaces);
        blasts = new GpuBoardBlasts(surfaces);
        orders = new BoardOrderGeometry(surfaces, reach);
        shapes = new ShapeRenderer(5000, program);
        ghostLight.set(new ColorAttribute(ColorAttribute.AmbientLight, .6f, .6f, .6f, 1));
        ghostLight.add(new DirectionalLight().set(.5f, .5f, .5f, -.4f, .3f, -1));
    }

    /** Switch ground-contact sampling with the installed terrain mode and rebuild draped marks once. */
    void columns(boolean value) {
        if (columns != value) { columns = value; surfaces.columns(value); terrainChanged(); }
    }

    /** Draped marks follow the installed geometry when a crater or a detail level finishes preparing. */
    void terrainChanged() { revision = -1; reach.invalidate(); blasts.invalidate(); orders.invalidate(); }

    /**
     * Shows the frame's overlay. The marks are worked out again only when what they show changed: the scene's units,
     * the status, the presented units, the fire or physical snapshot or the view state; the meshes are rebuilt only
     * when what they draw changed: the scene's units or terrain, the movement, fire or physical snapshot, the movement
     * colours or the view state; the bot routes' mesh when they, the selected bot lance or unit, the view or the
     * terrain changed. {@code view} gives the Tactical View flag and the hovered unit; {@code state} the
     * inspected unit, the presented units (C.6) and the selected bot units. Called once a frame, it also moves the route's pulse on by the
     * frame's time.
     */
    void update(GpuBoardSource.Frame captured, GpuHud.HudView view, GpuBoardSource.UiPreferences preferences,
          GpuHudState state) {
        pulse.advance(Gdx.graphics.getDeltaTime());
        orders.advance(Gdx.graphics.getDeltaTime());
        // As the HUD presents it: no route or orders while the player cleared the selection in the turn.
        GpuBoardSource.Frame frame = state.presented(captured);
        GpuHudData panels = frame.panels();
        // The source captures a new scene at every refresh; one that shows the same keeps the marks and meshes.
        boolean same = sameDrawing(scene, frame.scene()) && panels.fire() == fire && panels.physical() == physical
              && view.tactical() == tactical;
        // A hovered unit hides the hover route (G3), so for the meshes only whether one is hovered counts.
        boolean sameMeshes = same && panels.move() == move && preferences.movementColors().equals(movementColors)
              && (view.hoveredUnit() == Entity.NONE) == (hoveredUnit == Entity.NONE)
              && revision == BoardGeometry.revision();
        scene = frame.scene();
        move = panels.move();
        fire = panels.fire();
        physical = panels.physical();
        movementColors = preferences.movementColors();
        hoveredUnit = view.hoveredUnit();
        tactical = view.tactical();
        revision = BoardGeometry.revision();
        marks.update(frame, state, tactical, hoveredUnit);
        updateReach(frame, state);
        updateBlasts(frame, state);
        updateBotRoutes(panels.botRoutes(), GpuBotOrderMarks.withPlanned(panels.botGround(), state.plannedFire),
              BoardOrderGeometry.selected(state));
        if (sameMeshes) {
            return;
        }
        builds++;
        plotted = null;
        pulse.begin(BoardGeometry.WIDTH / 2);
        if (movementMarkers != null) {
            movementMarkers.model.dispose();
            movementMarkers = null;
        }
        if (overlay != null) {
            overlay.model.dispose();
            overlay = null;
        }
        if (scene == null) {
            return;
        }
        overlay = build();
    }

    /** How often the overlay was rebuilt. */
    long builds() {
        return builds;
    }

    /** The plotted route's pulse. */
    GpuRoutePulse pulse() {
        return pulse;
    }

    /** The selected bot route's pulse. */
    GpuRoutePulse routePulse() {
        return orders.pulse;
    }

    /**
     * The enemy the shown overlay focuses, whose glow is coral (overlay.js focusT): the declaration's focused target,
     * the physical attack's target, else the inspected enemy; {@code Entity.NONE} for none.
     */
    int focus() {
        return marks.focused();
    }

    /**
     * The acting unit the shown overlay marks with its mint glow: the status's actor, a listed, living, friendly unit
     * outside the initiative phases; {@code Entity.NONE} for none. The Tactical View's base glows for it.
     */
    int actor() {
        return marks.acting();
    }

    /**
     * Draws the marks where the units stand this frame and on their hexes, level as selection bands, half
     * a unit above the unit's base ({@code poses} gives each scene unit's as the view placed it; a unit without one
     * shows none) or on a hex's floating plane: in 3D first the hidden bands faintly where the terrain or a model hides
     * them, then every band depth-tested; in the Tactical View flat over the board, the units' bases and their icons.
     */
    void renderMarks(Camera camera, Function<BoardScene.Unit, UnitFootprint.Pose> poses) {
        if (scene == null || marks.empty(tactical) && incoming.empty()) {
            return;
        }
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        // Both passes compare against the scene, without adding the marks themselves to its depth.
        Gdx.gl.glDepthMask(false);
        shapes.setProjectionMatrix(camera.combined);
        try {
            if (tactical) {
                Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            } else {
                Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
                Gdx.gl.glDepthFunc(GL20.GL_GREATER);
                drawMarks(poses, true);
                Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            }
            drawMarks(poses, false);
        } finally {
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        }
    }

    /**
     * The minefields stamping onto their hexes, as the overlay's model draws them once stamped, over the ground and
     * under the units, with an amber ripple as their bands close.
     */
    void renderStamps(Camera camera, BoardMinefields minefields) {
        List<Coords> stamping = minefields.stamping();
        if (scene == null || stamping.isEmpty()) {
            return;
        }
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        Gdx.gl.glDepthMask(false);
        if (tactical) {
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        } else {
            Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        }
        shapes.setProjectionMatrix(camera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        try {
            minefields.drawStamps(this::triangle);
            BoardRipples.stamps(scene, minefields, stamping, this::glow);
        } finally {
            shapes.end();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        }
    }

    /**
     * Where another player just deployed or walked on a unit (GpuBattleView#trackArrivals): the hex lands as a plotted
     * route's destination does (GpuRoutePulse), a flash and a shock ring with its fainter echo, again every cycle while
     * the notice lasts, over everything so a player looking elsewhere on the screen catches it.
     */
    void renderArrivals(Camera camera, List<GpuArrivalCues.Arrival> arrivals, int boardId, long now) {
        if (scene == null || arrivals.isEmpty()) {
            return;
        }
        Gdx.gl.glEnable(GL20.GL_BLEND);
        // Added light, as the route pulse's glow.
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE);
        Gdx.gl.glDepthMask(false);
        Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        shapes.setProjectionMatrix(camera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        try {
            BoardRipples.arrivals(scene, arrivals, boardId, now, this::glow);
        } finally {
            shapes.end();
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    private void glow(float x, float y, float z, Color color, float opacity) {
        var renderer = shapes.getRenderer();
        if (renderer.getNumVertices() % 3 == 0 && renderer.getNumVertices() + 3 > renderer.getMaxVertices()) {
            shapes.flush();
        }
        renderer.color(Color.toFloatBits(color.r, color.g, color.b, opacity));
        renderer.vertex(x, y, z);
    }

    private void drawMarks(Function<BoardScene.Unit, UnitFootprint.Pose> poses, boolean hidden) {
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        float opacity = hidden ? HIDDEN_OPACITY : 1;
        marks.draw(hidden, poses, this::triangle);
        incoming.draw(scene, opacity, this::triangle);
        if (!tactical) { marks.drawDrifts(opacity, this::triangle); }
        shapes.end();
    }

    /**
     * Marks the hexes the artillery rounds now in the air are coming down on, until each lands, and moves their pulse
     * on. Called once a frame, before {@link #renderMarks}.
     *
     * @param attacks the attacks playing now
     * @param seconds the frame's time
     */
    void setIncomingTargets(List<UnitAttack> attacks, float seconds) {
        incoming.update(attacks);
        incoming.advance(seconds);
    }

    private void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float opacity) {
        triangle(a, b, c, Color.toFloatBits(color.r, color.g, color.b, opacity));
    }

    private void triangle(Vector3 a, Vector3 b, Vector3 c, float color) {
        ImmediateModeRenderer renderer = shapes.getRenderer();
        if (renderer.getNumVertices() + 3 > renderer.getMaxVertices()) {
            shapes.flush();
        }
        renderer.color(color);
        renderer.vertex(a.x, a.y, a.z);
        renderer.color(color);
        renderer.vertex(b.x, b.y, b.z);
        renderer.color(color);
        renderer.vertex(c.x, c.y, c.z);
    }

    /** The unlit programs of the route and movement marks and of the route's pulse, behind the loading stage. */
    void prepare() {
        GpuUnitShader.prepareUnlit(batch, material(true), MeshBuilder.createAttributes(VERTICES));
        batch.getShaderProvider().getShader(pulse.prepare());
        orders.pulse.prepare();
    }

    /**
     * Draws the route, pulse and movement markers through scene geometry, then the fire missions' chevrons. Other
     * overlays retain their depth policy.
     */
    void render(Camera camera) {
        if (scene == null) {
            return;
        }
        batch.begin(camera);
        if (mineOverlay != null) {
            batch.render(mineOverlay);
        }
        if (blastOverlay != null) {
            batch.render(blastOverlay);
        }
        if (reachOverlay != null) {
            batch.render(reachOverlay);
        }
        if (botRoutes != null) {
            batch.render(botRoutes);
        }
        if (overlay != null) {
            batch.render(overlay);
        }
        Renderable pulsing = pulse.renderable(camera);
        if (pulsing != null) {
            batch.render(pulsing);
        }
        Renderable ordered = plotted == null ? orders.pulse.renderable(camera) : null;
        if (ordered != null) {
            batch.render(ordered);
        }
        if (movementMarkers != null) {
            batch.render(movementMarkers);
        }
        batch.end();
        renderStrikes(camera);
    }

    /** The hex the plotted route's ghost ({@link #renderGhost}) stands on, or null without one. */
    Coords ghostHex() {
        return plotted == null ? null : plotted.arrival().coords();
    }

    /** The route's ghost as last drawn, for picking it, or null without one. */
    ModelInstance ghostInstance() {
        return ghostHex() == null ? null : ghost;
    }

    /**
     * The plotted route's ghost (rebuild plan A.7 G4): a copy of the instance the view draws for the moving unit
     * ({@code shown} gives it for a scene unit, or null), sharing its meshes, at the route's destination in the final
     * facing: a translucent cyan copy of the model, or of the icon in the Tactical View. It shows through scenery
     * without writing scene depth, drawn after the route and the units.
     * When the route's pulse lands, the ghost surges. Nothing without a plotted route of the planner.
     */
    void renderGhost(Camera camera, Function<BoardScene.Unit, ModelInstance> shown) {
        ModelInstance source = plotted == null ? null : shown.apply(plotted.mover());
        if (source == null) {
            return;
        }
        if (ghost == null || ghostSource != source || ghostBuild != builds) {
            // The copy owns copies of the shown materials; the meshes stay the shown model's.
            ghost = new ModelInstance(source);
            ghostOpacity = new float[ghost.materials.size];
            for (int index = 0; index < ghost.materials.size; index++) {
                Material material = ghost.materials.get(index);
                ghostly(material);
                ghostOpacity[index] = ((BlendingAttribute) material.get(BlendingAttribute.Type)).opacity;
            }
            ghostSource = source;
            ghostBuild = builds;
        }
        surge(pulse.surge());
        plotted.place(ghost.transform, source.transform);
        ghostBlend.begin();
        try {
            ghostBatch.begin(camera);
            ghostBatch.render(ghost, ghostLight);
            ghostBatch.end();
        } finally { ghostBlend.end(); }
    }

    /**
     * The unit being deployed under the pointer ({@code placing}, or null), drawn in the plan's cyan as the route's ghost
     * is, and in red where placing it there harms it; and each unit {@code arriving} where it was just deployed, which
     * keeps that hologram, fading as the unit materializes.
     */
    void renderGhosts(Camera camera, Map<ModelInstance, Float> arriving, ModelInstance placing, boolean hazard) {
        if (placing == null && arriving.isEmpty()) { return; }
        ghostBlend.begin();
        try {
            ghostBatch.begin(camera);
            arriving.forEach((source, progress) -> {
                var ghost = new ModelInstance(source);
                for (Material material : ghost.materials) {
                    ghostly(material);
                    ((BlendingAttribute) material.get(BlendingAttribute.Type)).opacity = GHOST_OPACITY
                          * (1 - progress);
                }
                ghostBatch.render(ghost, ghostLight);
            });
            if (placing != null) {
                var ghost = new ModelInstance(placing);
                for (Material material : ghost.materials) {
                    // Placing the unit there harms it (fire, magma, ice that may break): the ghost warns in red.
                    if (hazard) { ghostly(material, HAZARD, HAZARD_GLOW); } else { ghostly(material); }
                }
                ghostBatch.render(ghost, ghostLight);
            }
            ghostBatch.end();
        } finally { ghostBlend.end(); }
    }

    /**
     * The pulse's surge on the ghost's copied materials: its glow rises and it turns more opaque, then both ease back
     * as the surge does. It never grows: units keep their size.
     */
    private void surge(float surge) {
        float opaque = Math.min(1, surge) * GpuRoutePulse.GHOST_SURGE_OPACITY;
        Color authoredGlow = pulse.arrivalColor(new Color()).mul(surge * GpuRoutePulse.GHOST_SURGE).add(GHOST_GLOW);
        for (int index = 0; index < ghost.materials.size; index++) {
            Material material = ghost.materials.get(index);
            ((BlendingAttribute) material.get(BlendingAttribute.Type)).opacity =
                  ghostOpacity[index] + (1 - ghostOpacity[index]) * opaque;
            Color glow = ((ColorAttribute) material.get(ColorAttribute.Emissive)).color;
            glow.set(GpuLinearColors.authored(material, authoredGlow));
        }
    }

    /**
     * Turns a copied material into the ghost's: a lit, translucent cyan that keeps only a cut-out (alpha-tested)
     * texture, so that a flat sprite keeps its outline.
     */
    static void ghostly(Material material) { ghostly(material, GHOST, GHOST_GLOW); }

    /** The ghost in {@code colour}, glowing {@code glow}: the board editor's Erase preview is red. */
    static void ghostly(Material material, Color colour, Color glow) {
        Attribute alphaTest = material.get(FloatAttribute.AlphaTest);
        Attribute cutOut = alphaTest == null ? null : material.get(TextureAttribute.Diffuse);
        Attribute cullFace = material.get(IntAttribute.CullFace);
        Attribute linearColors = material.get(GpuLinearColors.TYPE);
        // A meeple's solid token is drawn without depth, so it keeps only its faces toward the camera, as the token
        // shows them; otherwise its underside, drawn last, lies over its cap and the token reads upside down.
        boolean token = MeepleVisual.solid(material);
        material.clear();
        if (linearColors != null) { material.set(linearColors); }
        material.set(ColorAttribute.createDiffuse(GpuLinearColors.authored(material, colour)),
              ColorAttribute.createEmissive(GpuLinearColors.authored(material, glow)),
              new BlendingAttribute(GHOST_OPACITY), new DepthTestAttribute(GL20.GL_ALWAYS, false));
        if (cutOut != null) {
            material.set(alphaTest, cutOut);
        }
        if (token) {
            material.set(IntAttribute.createCullFace(GL20.GL_BACK));
        } else if (cullFace != null) {
            material.set(cullFace);
        }
    }

    /** The prototype's layers that lie on hexes, in its drawing order; the batch keeps that order. */
    private ModelInstance build() {
        Sink sink = new Sink(material(tactical));
        // What a step says about its hex stays readable over the Tactical View's unit icons.
        Sink markers = new Sink(markerMaterial());
        BoardScene.Unit moving = GpuMovePlan.drawsRoute(move) ? unit(scene, move.entityId()) : null;
        if (moving != null) {
            sink.material(material(true));
            route(sink, markers, moving);
            BoardFlightGeometry.draw(scene, surfaces, move, tactical, sink, markers);
            sink.material(material(tactical));
        }
        BoardActionGeometry.draw(scene, surfaces, fire, physical, tactical, sink);
        movementMarkers = markers.end();
        return sink.end();
    }

    private void updateReach(BoardSource.Frame frame, GpuHudState state) {
        if (!reach.update(frame, state, hoveredUnit) && tactical == reachTactical) { return; }
        reachTactical = tactical;
        if (reachOverlay != null) {
            reachOverlay.model.dispose();
            reachOverlay = null;
        }
        if (reach.visible()) {
            Sink sink = new Sink(material(tactical));
            reach.draw(sink);
            reachOverlay = sink.end();
        }
    }

    /**
     * The self-destruct blasts the player knows of: announced ones always, its own armed one while the unit is hovered,
     * the focus or inspected.
     */
    private void updateBlasts(BoardSource.Frame frame, GpuHudState state) {
        boolean changed = blasts.update(frame.scene(), state.presentedUnits(),
              new HashSet<>(List.of(hoveredUnit, state.focus(), state.inspected)));
        if (!changed && tactical == blastTactical) { return; }
        blastTactical = tactical;
        if (blastOverlay != null) {
            blastOverlay.model.dispose();
            blastOverlay = null;
        }
        if (blasts.visible()) {
            Sink sink = new Sink(material(tactical));
            blasts.draw(sink, reach);
            blastOverlay = sink.end();
        } else {
            blasts.clear();
        }
    }

    /** After {@link #update}: the known minefields of the scene it showed. */
    void updateMinefields(BoardMinefields minefields, boolean playing) {
        if (!minefields.update(scene, playing) && tactical == minesTactical) { return; }
        minesTactical = tactical;
        if (mineOverlay != null) {
            mineOverlay.model.dispose();
            mineOverlay = null;
        }
        Sink sink = new Sink(material(tactical));
        minefields.draw(sink);
        mineOverlay = sink.end();
    }

    /**
     * The board's numbers: the Damage overlay's expected damage and each self-destruct ring's damage, the greater where
     * both fall on a hex. The same map while neither changes, as the HUD compares it by identity.
     */
    Map<Coords, Integer> damageNumbers() {
        Map<Coords, Integer> fromReach = reach.damageNumbers();
        Map<Coords, Integer> fromBlasts = blasts.numbers();
        if (fromReach != numbersReach || fromBlasts != numbersBlasts) {
            numbersReach = fromReach;
            numbersBlasts = fromBlasts;
            if (fromBlasts.isEmpty() || fromReach.isEmpty()) {
                numbers = fromBlasts.isEmpty() ? fromReach : fromBlasts;
            } else {
                Map<Coords, Integer> merged = new HashMap<>(fromReach);
                fromBlasts.forEach((coords, damage) -> merged.merge(coords, damage, Math::max));
                numbers = Map.copyOf(merged);
            }
        }
        return numbers;
    }

    /**
     * The names the bot order marks carry: where a convoy leaves, each escort place, each fire mission hex and each
     * fallback hex.
     */
    List<HexTag> botTags() {
        return orders.botTags();
    }

    /** The fire mission hexes shown, for the chevrons over them. */
    List<BoardOrderGeometry.Strike> strikes() {
        return orders.strikes();
    }

    /**
     * Rebuilds the bot routes' mesh when the routes, the other orders on the ground, the selected units, the view, the
     * terrain or geometry changed, and hands the first selected route to its pulse.
     */
    private void updateBotRoutes(List<BotRouteSpriteHandler.RouteLine> routes, GpuBotOrderMarks.Ground ground,
          Set<Integer> selected) {
        if (!orders.update(scene, tactical, routes, ground, selected)) { return; }
        if (botRoutes != null) {
            botRoutes.model.dispose();
            botRoutes = null;
        }
        if (orders.empty()) { return; }
        Sink sink = new Sink(material(tactical));
        orders.draw(sink);
        botRoutes = sink.end();
    }

    private void renderStrikes(Camera camera) {
        if (tactical || orders.strikes().isEmpty()) {
            return;
        }
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        Gdx.gl.glDepthMask(false);
        shapes.setProjectionMatrix(camera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        try {
            orders.drawStrikes(camera, this::triangle);
        } finally {
            shapes.end();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    /**
     * The plotted route, else the hover preview at half strength while no unit is hovered (overlay.js:40-47), the
     * same in both views: the Tactical View sees it from above. It follows each step's hex and floor, including
     * vertical steps in one hex, coloured by that step's band, and ends in the destination ring, facing arrow and
     * waypoints. A jump is one arc from where it starts to where it lands, as in the prototype, although MegaMek's
     * jump path lists every hex it passes. A plotted route also places the ghost and hands the pulse its line and marks.
     */
    private void route(Sink sink, Sink markers, BoardScene.Unit moving) {
        var path = GpuMoveRoute.build(scene, surfaces, move, moving, hoveredUnit);
        if (path == null) { return; }
        plotted = path.ghost();
        path.draw(scene, surfaces, move, movementColors, orders, pulse, sink, markers);
    }

    /**
     * Unlit vertex colours blended in drawing order, without writing depth: depth-tested against the terrain and
     * models by default, or always visible for movement previews and the flat Tactical View.
     */
    private static Material markerMaterial() {
        Material marker = material(true);
        marker.set(new DepthTestAttribute(GL20.GL_ALWAYS, false));
        return marker;
    }

    private static Material material(boolean alwaysVisible) {
        return new Material(ColorAttribute.createDiffuse(Color.WHITE),
              new BlendingAttribute(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA),
              alwaysVisible ? MeepleVisual.overScene() : new DepthTestAttribute(GL20.GL_LEQUAL, false),
              IntAttribute.createCullFace(GL20.GL_NONE));
    }

    @Override
    public void dispose() {
        if (movementMarkers != null) {
            movementMarkers.model.dispose();
            movementMarkers = null;
        }
        if (overlay != null) {
            overlay.model.dispose();
            overlay = null;
        }
        if (mineOverlay != null) {
            mineOverlay.model.dispose();
            mineOverlay = null;
        }
        if (reachOverlay != null) {
            reachOverlay.model.dispose();
            reachOverlay = null;
        }
        if (blastOverlay != null) {
            blastOverlay.model.dispose();
            blastOverlay = null;
        }
        if (botRoutes != null) {
            botRoutes.model.dispose();
            botRoutes = null;
        }
        // The ghost owns no GL object: its meshes and textures are the shown model's.
        ghost = null;
        ghostSource = null;
        pulse.dispose();
        orders.pulse.dispose();
        batch.dispose();
        ghostBatch.dispose();
        ghostBlend.dispose();
        shapes.dispose();
    }

    /** One model of vertex-coloured triangles, in parts small enough for 16-bit indices. */
    private static final class Sink implements Triangle {
        /** ModelBuilder starts a new mesh once one holds 32768 vertices, so a part may add this many more. */
        private static final int PART_VERTICES = 30000;
        private final ModelBuilder builder = new ModelBuilder();
        private Material material;
        private MeshPartBuilder part;
        private int vertices;
        private int parts;

        Sink(Material material) {
            this.material = material;
            builder.begin();
        }

        /** Starts a separate mesh part so changing depth policy cannot affect earlier triangles. */
        void material(Material next) {
            material = next;
            part = null;
        }

        void triangle(Vector3 a, Vector3 b, Vector3 c, Color color) {
            triangle(a, b, c, color, color.a);
        }

        @Override
        public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float opacity) {
            if (color.a != opacity) { color = alpha(color, opacity); }
            MeshPartBuilder mesh = reserve(3);
            mesh.triangle(mesh.vertex(a, null, color, null), mesh.vertex(b, null, color, null),
                  mesh.vertex(c, null, color, null));
        }

        /** A hex filled from its centre ({@code fill[0]}) to its six corners. */
        @Override
        public void fan(Vector3[] fill, Color color) {
            MeshPartBuilder mesh = reserve(7);
            short center = mesh.vertex(fill[0], null, color, null);
            short first = mesh.vertex(fill[1], null, color, null);
            short previous = first;
            for (int corner = 2; corner <= 6; corner++) {
                short next = mesh.vertex(fill[corner], null, color, null);
                mesh.triangle(center, previous, next);
                previous = next;
            }
            mesh.triangle(center, previous, first);
        }

        @Override
        public void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Color color, float opacity) {
            if (color.a != opacity) { color = alpha(color, opacity); }
            MeshPartBuilder mesh = reserve(4);
            short first = mesh.vertex(a, null, color, null);
            short second = mesh.vertex(b, null, color, null);
            short third = mesh.vertex(c, null, color, null);
            short fourth = mesh.vertex(d, null, color, null);
            mesh.triangle(first, second, third);
            mesh.triangle(first, third, fourth);
        }

        private MeshPartBuilder reserve(int count) {
            if (part == null || vertices + count > PART_VERTICES) {
                part = builder.part("overlay-" + parts++, GL20.GL_TRIANGLES, VERTICES, material);
                vertices = 0;
            }
            vertices += count;
            return part;
        }

        /** The finished model, or null when nothing was drawn. */
        ModelInstance end() {
            Model model = builder.end();
            if (parts == 0) {
                model.dispose();
                return null;
            }
            return new ModelInstance(model);
        }
    }
}
