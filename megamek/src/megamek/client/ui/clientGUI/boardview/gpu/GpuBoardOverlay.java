/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.*;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.disc;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.point;
import static megamek.client.ui.clientGUI.boardview.gpu.BoardOrderGeometry.rgb;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.*;
import static megamek.client.ui.clientGUI.boardview.gpu.UnitPlacement.*;
import static megamek.client.ui.gdx.UiTheme.alpha;

import java.util.ArrayList;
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
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.Disposable;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardTagProjection.HexTag;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.board.Coords;
import megamek.common.enums.MoveStepType;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;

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
    /** A flight's thrust turns and its way off the map: the HUD's amber. */
    private static final Color FLIGHT_AMBER = new Color(1, .72f, .30f, 1);
    private static final MMLogger LOGGER = MMLogger.create(GpuBoardOverlay.class);
    /** An incoming artillery round's target mark: a red ring and centre, pulsing once in this many seconds. */
    private static final Color INCOMING_RED = new Color(1, .12f, .08f, 1);
    private static final float INCOMING_PULSE_SECONDS = .7f;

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
    /** The allied bots' routes, a mesh of their own: a new selection rebuilds only them. */
    private ModelInstance botRoutes;
    private final BoardOrderGeometry orders;
    private long builds;
    private final GpuBoardMarks marks = new GpuBoardMarks();
    /** The hexes artillery rounds in the air are coming down on, marked until each lands. */
    private List<Coords> incomingTargets = List.of();
    private float incomingClock;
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
    /** The hex radius in world units while building. */
    private float radius;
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
    void terrainChanged() { revision = -1; reach.invalidate(); orders.invalidate(); }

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
        radius = BoardGeometry.WIDTH / 2;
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
        if (scene == null || marks.empty(tactical) && incomingTargets.isEmpty()) {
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

    /** When a stamping minefield's ripple starts, as its band closes, and the ripple's colour. */
    private static final float STAMP_RIPPLE_SECONDS = .22f;
    private static final Color MINE_FLASH = new Color(240 / 255f, 180 / 255f, 60 / 255f, 1);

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
            for (Coords hex : stamping) {
                if (scene.tile(hex) == null) {
                    continue;
                }
                arrivalRipple(hex, BoardGeometry.center(hex, 0), BoardTacticalGeometry.floatingZ(scene, hex), MINE_FLASH,
                      minefields.stamped(hex) * BoardMinefields.STAMP_MILLIS / 1000f - STAMP_RIPPLE_SECONDS, .8f);
            }
        } finally {
            shapes.end();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        }
    }

    /** Another player's arrival: its side's colour, enemies coral and allies blue. */
    private static final Color ARRIVAL_ENEMY = new Color(1f, .42f, .36f, 1);
    private static final Color ARRIVAL_ALLY = new Color(.45f, .72f, 1f, 1);
    /** The landing repeats while the notice lasts: the route pulse's landing (GpuRoutePulse) every cycle. */
    private static final float ARRIVAL_CYCLE = 1.5f;
    private static final float ARRIVAL_FLASH = .5f;
    private static final float ARRIVAL_RING_SECONDS = .75f;
    private static final float ARRIVAL_RING_START = .9f;
    private static final float ARRIVAL_RING_RADIUS = 1.65f;
    private static final float ARRIVAL_ECHO = .14f;
    private static final float ARRIVAL_ECHO_STRENGTH = .35f;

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
            for (GpuArrivalCues.Arrival arrival : arrivals) {
                if (arrival.boardId() != boardId || scene.tile(arrival.hex()) == null) {
                    continue;
                }
                float life = 1 - (now - arrival.start()) / (float) GpuBattleView.ARRIVAL_NOTICE_MILLIS;
                if (life <= 0) {
                    continue;
                }
                Color color = arrival.side() == GpuBattleStatus.Side.ENEMY ? ARRIVAL_ENEMY : ARRIVAL_ALLY;
                Coords hex = arrival.hex();
                Vector3 center = BoardGeometry.center(hex, 0);
                float z = BoardTacticalGeometry.floatingZ(scene, hex);
                float fade = Math.min(1, life * 4);
                float since = ((now - arrival.start()) / 1000f) % ARRIVAL_CYCLE;
                // The hex's own ring stays lit between the landings.
                hexGlow(hex, center, z, .84f, 1, color, 0, .55f * fade);
                hexGlow(hex, center, z, 1, 1.08f, color, .55f * fade, 0);
                if (since < ARRIVAL_FLASH) {
                    float rise = .06f;
                    float lit = since < rise ? since / rise : 1 - (since - rise) / (ARRIVAL_FLASH - rise);
                    lit *= lit * fade;
                    hexGlow(hex, center, z, 0, 1.1f, color, .45f * lit, 0);
                }
                arrivalRipple(hex, center, z, color, since, fade);
                arrivalRipple(hex, center, z, color, since - ARRIVAL_ECHO, fade * ARRIVAL_ECHO_STRENGTH);
            }
        } finally {
            shapes.end();
            Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    /** GpuRoutePulse#ripple about a hex: a bright edge with a soft fringe ahead and a fading wake behind. */
    private void arrivalRipple(Coords hex, Vector3 center, float z, Color color, float since, float strength) {
        if (since < 0 || since >= ARRIVAL_RING_SECONDS || strength <= 0) {
            return;
        }
        float progress = since / ARRIVAL_RING_SECONDS;
        float left = 1 - progress;
        float at = ARRIVAL_RING_START + (ARRIVAL_RING_RADIUS - ARRIVAL_RING_START) * (1 - left * left * left);
        float fade = strength * (1 - progress * progress * (3 - 2 * progress));
        float edge = .05f;
        float wake = 6 * edge * (.5f + progress);
        hexGlow(hex, center, z, at - wake, at, color, 0, .65f * fade);
        hexGlow(hex, center, z, at, at + 2 * edge, color, .7f * fade, 0);
        hexGlow(hex, center, z, at - edge, at, color, fade, fade);
    }

    /**
     * A hexagonal band around {@code hex} between {@code inner} and {@code outer} times its corners' distance, its
     * opacity running from {@code alphaIn} at the inner edge to {@code alphaOut} at the outer.
     */
    private void hexGlow(Coords hex, Vector3 center, float z, float inner, float outer, Color color, float alphaIn,
          float alphaOut) {
        float in = Color.toFloatBits(color.r, color.g, color.b, MathUtils.clamp(alphaIn, 0, 1));
        float out = Color.toFloatBits(color.r, color.g, color.b, MathUtils.clamp(alphaOut, 0, 1));
        ImmediateModeRenderer renderer = shapes.getRenderer();
        for (int corner = 0; corner < 6; corner++) {
            Vector3 a = BoardGeometry.corner(hex, 0, corner).sub(center);
            Vector3 b = BoardGeometry.corner(hex, 0, (corner + 1) % 6).sub(center);
            if (renderer.getNumVertices() + 6 > renderer.getMaxVertices()) {
                shapes.flush();
            }
            float ax = center.x + a.x * outer;
            float ay = center.y + a.y * outer;
            float bx = center.x + b.x * outer;
            float by = center.y + b.y * outer;
            float cx = center.x + b.x * inner;
            float cy = center.y + b.y * inner;
            float dx = center.x + a.x * inner;
            float dy = center.y + a.y * inner;
            renderer.color(out);
            renderer.vertex(ax, ay, z);
            renderer.color(out);
            renderer.vertex(bx, by, z);
            renderer.color(in);
            renderer.vertex(cx, cy, z);
            renderer.color(out);
            renderer.vertex(ax, ay, z);
            renderer.color(in);
            renderer.vertex(cx, cy, z);
            renderer.color(in);
            renderer.vertex(dx, dy, z);
        }
    }

    private void drawMarks(Function<BoardScene.Unit, UnitFootprint.Pose> poses, boolean hidden) {
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        float opacity = hidden ? HIDDEN_OPACITY : 1;
        marks.draw(hidden, poses, this::triangle);
        if (!incomingTargets.isEmpty()) {
            List<Band> incoming = incomingBands();
            for (Coords hex : incomingTargets) {
                GpuBoardMarks.hex(scene, hex, incoming, opacity, this::triangle);
            }
        }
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
        List<Coords> targets = incomingTargets(attacks);
        if (!targets.equals(incomingTargets)) {
            LOGGER.debug("[ArtilleryTarget] marking {} incoming target hexes: {}", targets.size(), targets);
            if (incomingTargets.isEmpty()) {
                incomingClock = 0;
            }
        }
        incomingTargets = targets;
        incomingClock += seconds;
    }

    /** The hexes the artillery rounds among {@code attacks} are coming down on, each once, while they are in the air. */
    static List<Coords> incomingTargets(List<UnitAttack> attacks) {
        List<Coords> targets = new ArrayList<>();
        for (UnitAttack attack : attacks) {
            Coords target = attack.event.destination().coords();
            if (attack.artilleryIncoming() && !targets.contains(target)) {
                targets.add(target);
            }
        }
        return targets;
    }

    /** The red ring and centre of an incoming round's mark, at this moment of its pulse: brighter and wider, then not. */
    private List<Band> incomingBands() {
        float pulse = .5f + .5f * MathUtils.sin(incomingClock * MathUtils.PI2 / INCOMING_PULSE_SECONDS);
        return List.of(new Band(.03f, .08f + .05f * pulse, alpha(INCOMING_RED, .55f + .4f * pulse)),
              new Band(.74f, .26f, alpha(INCOMING_RED, .35f + .45f * pulse)));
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
            if (move.traits().flight() != null) {
                GpuFlightActions.Landing landing = move.traits().flight().actions().landing();
                if (landing.armed() != null) {
                    strip(markers, landing.approach(landing.armed() == MoveStepType.VERTICAL_LAND));
                } else {
                    owed(sink, markers, moving, move.traits().flight());
                }
            }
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

    Map<Coords, Integer> damageNumbers() { return reach.damageNumbers(); }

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
        if (plotted != null) {
            // The pulse runs to the ghost and keeps its rhythm while the plan stays the same.
            pulse.arrive(List.of(moving.id(), moving.location().coords(), move.route()), path.hexes(),
                  path.center(), moveColor(path.band()));
        }
        if (!path.legs().isEmpty()) {
            var lit = plotted != null ? pulse : null;
            for (var leg : path.legs()) {
                Color color = alpha(moveColor(leg.band()), path.strength());
                if (lit != null) {
                    orders.trace(lit, leg.from(), leg.to(), leg.jump(), leg.draped(), leg.travelled(), leg.length(), color);
                }
                for (var mark : leg.strokes()) {
                    if (leg.jump()) {
                        disc(sink, mark.from(), GpuMoveRoute.JUMP_DOT, 10, color);
                        if (lit != null) {
                            lit.mark(mark.from(), mark.to(), GpuMoveRoute.JUMP_DOT, mark.distance(), color);
                        }
                    } else {
                        orders.dash(sink, mark.from(), mark.to(), GpuMoveRoute.DASH_WIDTH, mark.distance(), color, lit);
                    }
                }
                if (lit != null) {
                    lit.mark(leg.to(), leg.to(), GpuMoveRoute.STEP_DOT, leg.travelled() + leg.length(), color);
                }
            }
            for (var leg : path.legs()) {
                disc(sink, leg.to(), GpuMoveRoute.STEP_DOT, 16, alpha(moveColor(leg.band()), path.strength()));
            }
            ring(scene, surfaces, markers, scene.tile(path.destination().coords()), .05f, .02f, .02f,
                  alpha(moveColor(path.band()), path.strength()), path.center().z);
        }
        var arrow = path.arrow();
        Color white = alpha(Color.WHITE, path.legs().isEmpty() ? 1 : path.strength());
        markers.triangle(arrow.tip(), arrow.left(), arrow.notch(), white);
        markers.triangle(arrow.tip(), arrow.notch(), arrow.right(), white);
        if (path.legs().isEmpty()) { return; }
        for (var pin : path.pins()) {
            ring(scene, surfaces, markers, pin.tile(), .06f, .2f, .02f, alpha(Color.WHITE, .95f), pin.center().z);
        }
    }

    /**
     * An armed landing's ground (mock 7): one mint outline around the runway it rolls out on, or its own hex for a
     * vertical landing. It replaces the owed hexes, which it won't fly.
     */
    private void strip(Sink markers, GpuFlightActions.Approach approach) {
        Set<Coords> hexes = new HashSet<>();
        for (Coords coords : approach.hexes()) {
            if (scene.tile(coords) != null) {
                hexes.add(coords);
            }
        }
        if (!hexes.isEmpty()) {
            outline(scene, surfaces, markers, hexes, tactical ? .03f : .05f, false, alpha(MINT, .9f));
        }
    }

    /**
     * A flight's owed hexes: the hexes straight ahead its velocity still carries it, from the route's end (or the
     * unit) at its level. Hexes where it may not turn yet are a dotted line; where it may turn every hex, a thin solid
     * line, amber for turns paid in thrust. A gate (stubs toward the left and right turns) marks the first hex it may
     * turn and each free turn, mint; where the line leaves the map an amber head points off it.
     */
    private void owed(Sink sink, Sink markers, BoardScene.Unit moving, GpuFlight flight) {
        List<GpuMovePlan.Step> route = move.route();
        BoardScene.Waypoint from = route.isEmpty() || route.getLast().boardId() != scene.boardId()
              ? moving.location()
              : new BoardScene.Waypoint(route.getLast().coords(), route.getLast().level(), route.getLast().facing());
        if (scene.tile(from.coords()) == null) {
            return;
        }
        List<BoardScene.Waypoint> points = new ArrayList<>(List.of(from));
        List<GpuFlight.Mark> marks = new ArrayList<>(List.of(flight.turnLeft().free() || flight.turnRight().free()
              ? GpuFlight.Mark.FREE
              : flight.turnLeft().able() || flight.turnRight().able() ? GpuFlight.Mark.THRUST : GpuFlight.Mark.NONE));
        for (GpuFlight.Owed hex : flight.owed()) {
            if (hex.boardId() != scene.boardId() || scene.tile(hex.coords()) == null) {
                break;
            }
            points.add(new BoardScene.Waypoint(hex.coords(), from.elevation(), hex.facing()));
            marks.add(hex.mark());
        }
        List<Vector3> at = new ArrayList<>();
        for (BoardScene.Waypoint point : points) {
            Vector3 center = BoardGeometry.center(point.coords(), point.elevation());
            at.add(tactical || onGround(point) ? orders.on(scene.tile(point.coords()), center, .07f)
                  : center.add(0, 0, .07f * radius));
        }
        Color dot = alpha(Color.WHITE, .6f);
        float dotSize = tactical ? 1.5f * PIXEL : .035f;
        float gap = tactical ? 9 * PIXEL : .3f;
        float line = tactical ? PIXEL : .018f;
        boolean gated = marks.getFirst() != GpuFlight.Mark.NONE;
        for (int i = 1; i < at.size(); i++) {
            Vector3 a = at.get(i - 1);
            Vector3 b = at.get(i);
            float length = a.dst(b) / radius;
            boolean draped = tactical || onGround(points.get(i - 1)) && onGround(points.get(i));
            GpuFlight.Mark mark = marks.get(i);
            float start = i == 1 ? .2f : 0;
            if (mark == GpuFlight.Mark.NONE || marks.get(i - 1) == GpuFlight.Mark.NONE) {
                for (float d = start; d < length; d += gap) {
                    disc(sink, orders.above(a, b, d / length, draped), dotSize, 8, dot);
                }
            } else {
                Color color = alpha(mark == GpuFlight.Mark.FREE && marks.get(i - 1) == GpuFlight.Mark.FREE
                      ? MINT : FLIGHT_AMBER, .8f);
                Vector3 previous = orders.above(a, b, start / length, draped);
                for (float d = start + gap; ; d += gap) {
                    Vector3 next = orders.above(a, b, Math.min(d, length) / length, draped);
                    segment(sink, previous, next, line, color);
                    previous = next;
                    if (d >= length) {
                        break;
                    }
                }
            }
            if (mark != GpuFlight.Mark.NONE && (!gated || mark == GpuFlight.Mark.FREE)) {
                gated = true;
                gate(markers, b, points.get(i).facing(), mark == GpuFlight.Mark.FREE ? MINT : FLIGHT_AMBER);
            }
        }
        GpuFlight.Exit exit = flight.exit();
        if (exit != null && exit.from().equals(points.getLast().coords())) {
            Vector3 center = at.getLast();
            float angle = points.getLast().facing() * 60 * MathUtils.degreesToRadians;
            Vector3 ahead = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(radius);
            Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
            markers.triangle(point(center, ahead, 1.05f, across, 0), point(center, ahead, .6f, across, .26f),
                  point(center, ahead, .6f, across, -.26f), FLIGHT_AMBER);
        }
    }

    /**
     * A turn gate at {@code center}: two short stubs from the hex toward the hexes a left and a right turn would face
     * from {@code facing}, where a flight may turn.
     */
    private void gate(Sink sink, Vector3 center, float facing, Color color) {
        float width = tactical ? 2 * PIXEL : .045f;
        for (int side : new int[] { 1, -1 }) {
            float angle = (facing + side) * 60 * MathUtils.degreesToRadians;
            Vector3 toward = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(radius);
            segment(sink, new Vector3(center).mulAdd(toward, .16f), new Vector3(center).mulAdd(toward, .62f), width,
                  color);
        }
        disc(sink, center, tactical ? 3 * PIXEL : .085f, 12, color);
    }

    private Color moveColor(GpuMovePlan.Band band) {
        return rgb(movementColors.get(band));
    }

    private boolean onGround(BoardScene.Waypoint point) {
        return point.elevation() == scene.tile(point.coords()).elevation();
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
