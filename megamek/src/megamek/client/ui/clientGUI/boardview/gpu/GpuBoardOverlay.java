/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.gdx.UiTheme.alpha;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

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
import com.badlogic.gdx.utils.TimeUtils;
import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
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
    /** One prototype pixel in hex radii at the prototype's Tactical View zoom, where 38 pixels are 1.25 radii. */
    static final float PIXEL = 1.25f / 38;
    /** How far the route lies over the ground it crosses, in hex radii; a pinned waypoint's number sits on it there. */
    static final float ROUTE_LIFT = .07f;
    /** The vertices of every route and movement mark (Sink). */
    private static final long VERTICES = VertexAttributes.Usage.Position | VertexAttributes.Usage.ColorPacked;
    // overlay.js:10-12, the selection palette of both views; movement uses the client's colours.
    private static final Color MINT = new Color(.45f, .92f, .80f, 1);
    private static final Color CORAL = new Color(1, .44f, .40f, 1);
    /** A flight's thrust turns and its way off the map: the HUD's amber. */
    private static final Color FLIGHT_AMBER = new Color(1, .72f, .30f, 1);
    private static final Color BLIP = new Color(1, .66f, .34f, 1);
    private static final Color WRECK = new Color(.3f, .3f, .3f, 1);
    /** overlay.js:66: the displayed weapon's mount arc, a wedge from .8 to 2.2 hex radii in 28 steps. */
    private static final float WEDGE_INNER = .8f;
    private static final float WEDGE_OUTER = 2.2f;
    private static final int WEDGE_SEGMENTS = 28;
    /**
     * The ghost's cyan (engine.js material kind 8, without its scanlines and rim light), the share of it that glows
     * whatever the model's own colours, and its strength.
     */
    private static final Color GHOST = new Color(.25f, .72f, .95f, 1);
    private static final Color GHOST_GLOW = new Color(.15f, .43f, .57f, 1);
    private static final Color HAZARD = Color.valueOf("FF554C");
    private static final Color HAZARD_GLOW = new Color(HAZARD.r * .5f, HAZARD.g * .3f, HAZARD.b * .3f, 1);
    /** A known minefield's hazard band, in hex radii from its centre, and its colours (mock 9 B). */
    private static final float MINE_BAND_OUTER = .93f;
    private static final float MINE_BAND_INNER = .80f;
    private static final int MINE_STRIPES = 7;
    private static final float MINE_STUD = .09f;
    /** Where its six mines lie, in hex radii east and north of the centre. */
    private static final float[][] MINE_STUDS = { { -.38f, .30f }, { .22f, .42f }, { .45f, -.08f }, { -.12f, -.12f },
          { -.42f, -.36f }, { .18f, -.44f } };
    private static final Color MINE_AMBER = new Color(240 / 255f, 180 / 255f, 60 / 255f, .92f);
    private static final Color MINE_INK = new Color(16 / 255f, 18 / 255f, 16 / 255f, .84f);
    private static final Color MINE_TINT = new Color(20 / 255f, 14 / 255f, 6 / 255f, .24f);
    private static final Color MINE_RIM = new Color(24 / 255f, 26 / 255f, 20 / 255f, .95f);
    private static final Color MINE_CASE = new Color(52 / 255f, 58 / 255f, 44 / 255f, 1);
    private static final Color MINE_PLATE = new Color(86 / 255f, 94 / 255f, 70 / 255f, 1);
    /**
     * A minefield that appears in play stamps onto its hex: the band darkens in, its stripes run round the hex, the
     * mines drop in one by one with an amber ripple, and its tag fades in last. Times are fractions of the stamp.
     */
    static final long MINE_STAMP_MILLIS = 1000;
    private static final float STAMP_STRIPES_FROM = .08f;
    private static final float STAMP_RIPPLE_FROM = .22f;
    private static final float STAMP_STRIPES_SPAN = .3f;
    private static final float STAMP_MINES_FROM = .42f;
    private static final float STAMP_MINE_STEP = .07f;
    private static final float STAMP_MINE_DROP = .14f;
    private static final float STAMP_TAG_FROM = .8f;
    private static final Color MINE_FLASH = new Color(MINE_AMBER.r, MINE_AMBER.g, MINE_AMBER.b, 1);
    private static final float GHOST_OPACITY = .75f;
    /** The marks the board hides show at this opacity (occluded selection outlines). */
    private static final float HIDDEN_OPACITY = .5f;
    // overlay.js:20-31 and 56-57: the bands of a contact, a wreck, another target and the hovered unit.
    private static final List<Band> CONTACT = List.of(new Band(.05f, .95f, alpha(BLIP, .22f)),
          new Band(.08f, .035f, alpha(BLIP, .7f)));
    private static final List<Band> WRECKED = List.of(new Band(.1f, .03f, alpha(WRECK, .6f)));
    private static final List<Band> TARGETED = List.of(new Band(.04f, .05f, alpha(CORAL, .95f)));
    private static final List<Band> HOVERED = List.of(new Band(.05f, .06f, alpha(Color.WHITE, .85f)));
    private static final MMLogger LOGGER = MMLogger.create(GpuBoardOverlay.class);
    /** An incoming artillery round's target mark: a red ring and centre, pulsing once in this many seconds. */
    private static final Color INCOMING_RED = new Color(1, .12f, .08f, 1);
    private static final float INCOMING_PULSE_SECONDS = .7f;
    /** A missed round's drift line: amber, as the flat board draws it, dashed, ending in an arrowhead. */
    private static final Color DRIFT_AMBER = new Color(1, .75f, 0, .85f);
    private static final float DRIFT_HALF_WIDTH_HEXES = .022f;
    private static final float DRIFT_DASH_HEXES = .16f;
    private static final float DRIFT_GAP_HEXES = .1f;
    private static final float DRIFT_HEAD_HEXES = .24f;
    /** The sides of a multi-hex unit's oval mark. */
    private static final int OVAL_STEPS = 96;
    /** Deployment's reach bands: short mint, medium amber, long coral; a tint over each band and its border. */
    private static final Color REACH_AMBER = new Color(1, .78f, .3f, 1);
    private static final float REACH_TINT = .3f;
    /** Weapons that reach further, artillery's map sheets, are left out of the bands. */
    private static final int REACH_LIMIT = 30;
    /** The index of each band in a record weapon's ranges (RangeType). */
    private static final int SHORT = 1;
    private static final int LONG = 3;
    /**
     * The bot routes' strength: all of them while no allied bot lance or unit is selected, else the selection's at
     * full strength and the others faded.
     */
    private static final float ROUTE_SHOWN = .85f;
    private static final float ROUTE_FADED = .55f;
    /** Every this many dashes of a bot route, from the third, is a chevron pointing the way it goes. */
    private static final int ROUTE_CHEVRON_EVERY = 5;
    /** The selected bot route's pulse, against the plotted route's. */
    private static final float ROUTE_PULSE_SHARE = .7f;

    /**
     * The deploying unit's weapon reach (deployment's Ranges and Damage overlays): the hex it stands on or would be
     * placed on, and the longest short, medium and long range of its usable weapons, in hexes. With its expected damage
     * by range ({@code damage}, empty for the bands alone) each hex in reach shades by what the unit would deal there,
     * on the hexes it would see only while {@code sight} computed its line of sight (an own unit's preview).
     */
    private record Reach(Coords from, int shortRange, int mediumRange, int longRange, List<Float> damage,
          BoardFieldOfView sight) { }

    /** The Damage overlay's heat: a hex's tint from its share of the unit's peak damage, low to high. */
    private static final Color DAMAGE_LOW = new Color(1, .86f, .35f, 1);
    private static final Color DAMAGE_HIGH = new Color(1, .2f, .16f, 1);
    private static final float DAMAGE_TINT_MIN = .14f;
    private static final float DAMAGE_TINT_MAX = .58f;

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
    /** Deployment's reach bands, a mesh of their own: the preview moving them rebuilds only them. */
    private ModelInstance reachOverlay;
    /** The reach and view the reach mesh shows. */
    private Reach reachShown;
    private boolean reachTactical;
    /** The allied bots' routes, a mesh of their own: a new selection rebuilds only them. */
    private ModelInstance botRoutes;
    /** What the route mesh shows: the routes, the selected units, the view and the terrain and geometry. */
    private List<BotRouteSpriteHandler.RouteLine> routesShown = List.of();
    private GpuBotOrderMarks.Ground groundShown = GpuBotOrderMarks.Ground.EMPTY;
    private Set<Integer> routesSelected = Set.of();
    /** The names the selected lances' role marks carry, by hex. */
    private List<HexTag> botTags = List.of();
    /** The fire mission hexes the 3D view hangs chevrons over, and how far their steps down have come. */
    private List<Strike> strikes = List.of();
    private float strikeClock;
    private boolean routesTactical;
    private Object routesTiles;
    private int routesRevision;
    /** Each hex's fill draped over its surface, the centre then the six corners; kept while the terrain is. */
    private final Map<Coords, Vector3[]> fills = new HashMap<>();
    /** The terrain (by identity) and board geometry the fills lie on. */
    private Object fillsTiles;
    private int fillsRevision;
    private long builds;
    /** The hexes with a known minefield the overlay draws its hazard band on. */
    private List<Coords> mined = List.of();
    /**
     * The minefields stamping onto their hexes ({@link #stamp}), by hex: when the stamp started, or 0 while it waits
     * for a replay to finish. They join the overlay's model once stamped.
     */
    private final Map<Coords, Long> stamps = new LinkedHashMap<>();
    /** Whether a replay plays now, which holds new minefields' stamps. */
    private boolean playing;
    /** The stamps' clock; review sheets stop it. */
    LongSupplier clock = TimeUtils::millis;
    /** The marks' bands by unit and by hex, in drawing order. */
    private Map<Integer, List<Band>> unitMarks = Map.of();
    private Map<Coords, List<Band>> hexMarks = Map.of();
    /** The hexes artillery rounds in the air are coming down on, marked until each lands. */
    private List<Coords> incomingTargets = List.of();
    private float incomingClock;
    /**
     * The strongest bands of the acting unit's, the focused target's and the hovered unit's marks once more, drawn only
     * where the terrain or a model hides them, so that a unit behind a building keeps its mark (3D only).
     */
    private Map<Integer, List<Band>> hiddenUnitMarks = Map.of();
    private Map<Coords, List<Band>> hiddenHexMarks = Map.of();
    // The inputs of the shown overlay: snapshots by identity, the scene by what the overlay reads of it, view state
    // by value.
    private BoardScene scene;
    private GpuBattleStatus.Snapshot status;
    private List<GpuBattleStatus.UnitStatus> units;
    private GpuMovePlan.Snapshot move;
    private GpuFireOrders.Snapshot fire;
    private GpuPhysicalOptions.Snapshot physical;
    /** Deployment's weapon reach on the board (#reach), or null while none shows. */
    private Reach reach;
    /** The client's movement palette, captured on the EDT for both views and the route pulse. */
    private Map<GpuMovePlan.Band, Integer> movementColors = Map.of();
    private int hoveredUnit = Entity.NONE;
    private int inspected = Entity.NONE;
    private boolean tactical;
    private boolean columns;
    private int revision = -1;
    /** The enemy the shown overlay focuses (its coral glow), or {@code Entity.NONE}. */
    private int focused = Entity.NONE;
    /** The acting unit the shown overlay marks (its mint glow), or {@code Entity.NONE}. */
    private int acting = Entity.NONE;
    /** The hex radius in world units while building. */
    private float radius;
    // The ghost of the plotted route: the moving unit as the scene shows it and where the route leaves it, or null.
    private BoardScene.Unit mover;
    private BoardScene.Waypoint arrival;
    /** The ghost last drawn: a copy of {@link #ghostSource} as it looked at build {@link #ghostBuild}. */
    private ModelInstance ghost;
    private ModelInstance ghostSource;
    private long ghostBuild;
    /** Each ghost material's opacity at rest, which the pulse's surge raises. */
    private float[] ghostOpacity;
    /** The plotted route's pulse, drawn over the route each frame; the meshes above never change for it. */
    private final GpuRoutePulse pulse = new GpuRoutePulse();
    /** The selected bot route's pulse, quieter, and still while the player plots a route of their own. */
    private final GpuRoutePulse routePulse = new GpuRoutePulse(ROUTE_PULSE_SHARE);

    /**
     * A band of a mark, level as selection bands: its outer edge {@code inset} hex radii inside the hex
     * edge, {@code width} radii wide; one that reaches the centre fills the hex.
     */
    private record Band(float inset, float width, Color color) { }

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
        shapes = new ShapeRenderer(5000, program);
        ghostLight.set(new ColorAttribute(ColorAttribute.AmbientLight, .6f, .6f, .6f, 1));
        ghostLight.add(new DirectionalLight().set(.5f, .5f, .5f, -.4f, .3f, -1));
    }

    /** Switch ground-contact sampling with the installed terrain mode and rebuild draped marks once. */
    void columns(boolean value) {
        if (columns != value) { columns = value; surfaces.columns(value); revision = -1; }
    }

    /** Draped marks follow the installed geometry when a crater or a detail level finishes preparing. */
    void terrainChanged() { revision = -1; }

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
        routePulse.advance(Gdx.graphics.getDeltaTime());
        strikeClock = (strikeClock + Gdx.graphics.getDeltaTime()) % STRIKE_STEP_SECONDS;
        // As the HUD presents it: no route or orders while the player cleared the selection in the turn.
        GpuBoardSource.Frame frame = state.presented(captured);
        GpuHudData panels = frame.panels();
        // The source captures a new scene at every refresh; one that shows the same keeps the marks and meshes.
        boolean same = sameDrawing(scene, frame.scene()) && panels.fire() == fire && panels.physical() == physical
              && view.tactical() == tactical;
        boolean sameMarks = same && frame.status() == status && state.presentedUnits() == units
              && view.hoveredUnit() == hoveredUnit && state.inspected == inspected;
        // A hovered unit hides the hover route (G3), so for the meshes only whether one is hovered counts.
        Reach nextReach = reach(frame.scene(), frame.status(), state, view.hoveredUnit());
        boolean sameMeshes = same && panels.move() == move && preferences.movementColors().equals(movementColors)
              && (view.hoveredUnit() == Entity.NONE) == (hoveredUnit == Entity.NONE)
              && revision == BoardGeometry.revision();
        List<Coords> nextMined = mined(frame.scene());
        boolean sameBoard = scene != null && frame.scene() != null && scene.boardId() == frame.scene().boardId();
        sameMeshes &= !stamp(nextMined, sameBoard, clock.getAsLong());
        sameMeshes &= nextMined.equals(mined);
        mined = nextMined;
        reach = nextReach;
        scene = frame.scene();
        status = frame.status();
        units = state.presentedUnits();
        move = panels.move();
        fire = panels.fire();
        physical = panels.physical();
        movementColors = preferences.movementColors();
        hoveredUnit = view.hoveredUnit();
        inspected = state.inspected;
        tactical = view.tactical();
        revision = BoardGeometry.revision();
        if (!sameMarks) {
            marks();
        }
        updateReach();
        GpuBotDock.Target selected = GpuBotDock.target(state);
        updateBotRoutes(panels.botRoutes(), GpuBotOrderMarks.withPlanned(panels.botGround(), state.plannedFire),
              selected == null ? Set.of() : Set.copyOf(selected.units()));
        if (sameMeshes) {
            return;
        }
        builds++;
        mover = null;
        arrival = null;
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
        return routePulse;
    }

    /**
     * The enemy the shown overlay focuses, whose glow is coral (overlay.js focusT): the declaration's focused target,
     * the physical attack's target, else the inspected enemy; {@code Entity.NONE} for none.
     */
    int focus() {
        return focused;
    }

    /**
     * The acting unit the shown overlay marks with its mint glow: the status's actor, a listed, living, friendly unit
     * outside the initiative phases; {@code Entity.NONE} for none. The Tactical View's base glows for it.
     */
    int actor() {
        return acting;
    }

    /** Whether two captures show the same overlay: the same units and terrain (by identity, as its caches compare). */
    private static boolean sameDrawing(BoardScene shown, BoardScene next) {
        return shown == next || shown != null && next != null && shown.boardId() == next.boardId()
              && shown.tiles() == next.tiles() && shown.units().equals(next.units());
    }

    /**
     * Draws the marks where the units stand this frame and on their hexes, level as selection bands, half
     * a unit above the unit's base ({@code poses} gives each scene unit's as the view placed it; a unit without one
     * shows none) or on a hex's floating plane: in 3D first the hidden bands faintly where the terrain or a model hides
     * them, then every band depth-tested; in the Tactical View flat over the board, the units' bases and their icons.
     */
    void renderMarks(Camera camera, Function<BoardScene.Unit, UnitFootprint.Pose> poses) {
        if (scene == null || unitMarks.isEmpty() && hexMarks.isEmpty() && incomingTargets.isEmpty()
              && driftLines().isEmpty()) {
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
                drawMarks(poses, hiddenUnitMarks, hiddenHexMarks, HIDDEN_OPACITY);
                Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
            }
            drawMarks(poses, unitMarks, hexMarks, 1);
        } finally {
            Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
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

    private void drawMarks(Function<BoardScene.Unit, UnitFootprint.Pose> poses, Map<Integer, List<Band>> byUnit,
          Map<Coords, List<Band>> byHex, float opacity) {
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        for (BoardScene.Unit unit : scene.units()) {
            List<Band> bands = byUnit.get(unit.id());
            UnitFootprint.Pose pose = (bands == null) ? null : poses.apply(unit);
            if (pose == null) {
                continue;
            }
            List<Coords> marked = UnitFootprint.markedHexes(scene, pose.unit());
            if (marked.size() > 1) {
                var oval = UnitFootprint.oval(pose.unit(), marked);
                for (Band band : bands) {
                    band((step, inset) -> pose.ovalPoint(oval, MathUtils.PI2 * step / OVAL_STEPS, inset), OVAL_STEPS, band, opacity);
                }
            } else {
                for (Coords occupied : marked) {
                    for (Band band : bands) {
                        band((corner, inset) -> pose.outlinePoint(occupied, corner, inset), 6, band, opacity);
                    }
                }
            }
        }
        for (Map.Entry<Coords, List<Band>> entry : byHex.entrySet()) {
            Coords hex = entry.getKey();
            Vector3 center = BoardGeometry.center(hex, 0);
            float z = BoardTacticalGeometry.floatingZ(scene, hex);
            for (Band band : entry.getValue()) {
                band((corner, inset) -> BoardGeometry.inset(BoardGeometry.corner(hex, 0, corner), center, inset)
                      .add(0, 0, z), 6, band, opacity);
            }
        }
        List<Band> incoming = incomingBands();
        for (Coords hex : incomingTargets) {
            Vector3 center = BoardGeometry.center(hex, 0);
            float planeHeight = BoardTacticalGeometry.floatingZ(scene, hex);
            for (Band band : incoming) {
                band((corner, inset) -> BoardGeometry.inset(BoardGeometry.corner(hex, 0, corner), center, inset)
                      .add(0, 0, planeHeight), 6, band, opacity);
            }
        }
        // The Tactical View draws its own drift arrows, with the rest of the flat board's art.
        if (!tactical) {
            for (BoardMarker drift : driftLines()) {
                driftArrow(drift.coords(), drift.driftTo(), opacity);
            }
        }
        shapes.end();
    }

    /** The scene's artillery drift markers: each a missed round's aimed hex and where it came down. */
    private List<BoardMarker> driftLines() {
        List<BoardMarker> lines = new ArrayList<>();
        for (BoardMarker marker : scene.markers()) {
            if ((marker.kind() == BoardMarker.Kind.ARTILLERY_DRIFT) && (marker.driftTo() != null)) {
                lines.add(marker);
            }
        }
        return lines;
    }

    /** A dashed amber line from the hex a round was aimed at to where it came down, ending in an arrowhead. */
    private void driftArrow(Coords aimed, Coords landing, float opacity) {
        Vector3 from = BoardGeometry.center(aimed, 0).add(0, 0, BoardTacticalGeometry.floatingZ(scene, aimed));
        Vector3 to = BoardGeometry.center(landing, 0).add(0, 0, BoardTacticalGeometry.floatingZ(scene, landing));
        float hex = BoardGeometry.height();
        float length = Vector3.len(to.x - from.x, to.y - from.y, 0);
        if (length < hex * .5f) {
            return;
        }
        Vector3 along = new Vector3(to).sub(from).scl(1 / length);
        Vector3 side = new Vector3(-along.y, along.x, 0).nor();
        float color = Color.toFloatBits(DRIFT_AMBER.r, DRIFT_AMBER.g, DRIFT_AMBER.b, DRIFT_AMBER.a * opacity);
        float headLength = hex * DRIFT_HEAD_HEXES;
        float lineEnd = length - headLength;
        float halfWidth = hex * DRIFT_HALF_WIDTH_HEXES;
        for (float start = 0; start < lineEnd; start += hex * (DRIFT_DASH_HEXES + DRIFT_GAP_HEXES)) {
            float end = Math.min(lineEnd, start + hex * DRIFT_DASH_HEXES);
            Vector3 dashStart = new Vector3(from).mulAdd(along, start);
            Vector3 dashEnd = new Vector3(from).mulAdd(along, end);
            Vector3 startLeft = new Vector3(dashStart).mulAdd(side, halfWidth);
            Vector3 startRight = new Vector3(dashStart).mulAdd(side, -halfWidth);
            Vector3 endLeft = new Vector3(dashEnd).mulAdd(side, halfWidth);
            Vector3 endRight = new Vector3(dashEnd).mulAdd(side, -halfWidth);
            triangle(startLeft, startRight, endRight, color);
            triangle(startLeft, endRight, endLeft, color);
        }
        Vector3 headBase = new Vector3(from).mulAdd(along, lineEnd);
        Vector3 headLeft = new Vector3(headBase).mulAdd(side, headLength * .5f);
        Vector3 headRight = new Vector3(headBase).mulAdd(side, -headLength * .5f);
        triangle(headLeft, headRight, to, color);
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

    /** A point of a mark's outline: its corner {@code corner} moved {@code inset} hex radii toward the centre. */
    private interface Outline {
        Vector3 point(int corner, float inset);
    }

    /** A band round an outline of {@code corners} points, as two triangles a side; one that reaches the centre as one. */
    private void band(Outline outline, int corners, Band band, float opacity) {
        Color color = band.color();
        float bits = Color.toFloatBits(color.r, color.g, color.b, color.a * opacity);
        float reach = Math.min(1, band.inset() + band.width());
        Vector3[] outer = new Vector3[corners];
        Vector3[] inner = new Vector3[corners];
        for (int corner = 0; corner < corners; corner++) {
            outer[corner] = outline.point(corner, band.inset());
            inner[corner] = outline.point(corner, reach);
        }
        for (int corner = 0; corner < corners; corner++) {
            int next = (corner + 1) % corners;
            triangle(outer[corner], outer[next], inner[next], bits);
            if (reach < 1) {
                triangle(outer[corner], inner[next], inner[corner], bits);
            }
        }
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
        routePulse.prepare();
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
        Renderable ordered = mover == null ? routePulse.renderable(camera) : null;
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
        return mover == null || arrival == null ? null : arrival.coords();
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
        ModelInstance source = mover == null ? null : shown.apply(mover);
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
        // Moves the shown placement from the unit's hex to the destination; facings turn clockwise, Z rotations not.
        Vector3 from = BoardGeometry.center(mover.location().coords(), mover.location().elevation());
        Vector3 to = BoardGeometry.center(arrival.coords(), arrival.elevation());
        ghost.transform.setToTranslation(to).rotate(Vector3.Z, (mover.location().facing() - arrival.facing()) * 60)
              .translate(-from.x, -from.y, -from.z).mul(source.transform);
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

    /** The scene's known minefields, by hex (BoardClientState.minefieldMarkers). */
    static List<Coords> mined(BoardScene scene) {
        if (scene == null) {
            return List.of();
        }
        List<Coords> mined = new ArrayList<>();
        for (BoardMarker marker : scene.markers()) {
            if (marker.kind() == BoardMarker.Kind.MINEFIELD) {
                mined.add(marker.coords());
            }
        }
        return mined;
    }

    /**
     * Tracks the minefields that appear in play on the shown board: each waits while a replay plays, so a mine laid at
     * a move's end lands after the unit gets there, then stamps for {@link #MINE_STAMP_MILLIS}. Those known when the
     * board first shows, or on another board, just lie there. Returns whether a stamp finished, for the overlay's model
     * to take its minefield.
     */
    private boolean stamp(List<Coords> next, boolean sameBoard, long now) {
        if (!sameBoard) {
            stamps.clear();
            return false;
        }
        for (Coords hex : next) {
            if (!mined.contains(hex)) {
                stamps.putIfAbsent(hex, 0L);
            }
        }
        stamps.keySet().retainAll(next);
        boolean finished = false;
        for (var stamp = stamps.entrySet().iterator(); stamp.hasNext(); ) {
            var entry = stamp.next();
            if (entry.getValue() == 0) {
                if (!playing) {
                    entry.setValue(now);
                }
            } else if (now - entry.getValue() >= MINE_STAMP_MILLIS) {
                stamp.remove();
                finished = true;
            }
        }
        return finished;
    }

    /**
     * Whether a minefield stamps now, or {@code next} shows a new one about to: the camera holds while it does, so a
     * mine laid at a move's end lands in view before the next unit is framed (GpuBattleView#updateCameraFocus).
     */
    boolean stamping(BoardScene next) {
        if (!stamps.isEmpty()) {
            return true;
        }
        if (scene == null || next == null || scene.boardId() != next.boardId()) {
            return false;
        }
        for (BoardMarker marker : next.markers()) {
            if (marker.kind() == BoardMarker.Kind.MINEFIELD && !mined.contains(marker.coords())) {
                return true;
            }
        }
        return false;
    }

    /** Whether a replay plays now: a new minefield's stamp waits for it. */
    void playing(boolean playing) {
        this.playing = playing;
    }

    /** How far a minefield's stamp has come, from 0 to 1; 1 for one that is not stamping. */
    float stamped(Coords hex) {
        Long start = stamps.get(hex);
        if (start == null) {
            return 1;
        }
        return start == 0 ? 0 : MathUtils.clamp((clock.getAsLong() - start) / (float) MINE_STAMP_MILLIS, 0, 1);
    }

    /** The opacity of a minefield's tag (GpuMarkers): it fades in as its stamp ends. */
    float tagOpacity(Coords hex) {
        return phase(stamped(hex), STAMP_TAG_FROM, 1 - STAMP_TAG_FROM);
    }

    /**
     * The minefields stamping onto their hexes ({@link #stamp}), as the overlay's model draws them once stamped, over
     * the ground and under the units, with an amber ripple as their bands close.
     */
    void renderStamps(Camera camera) {
        if (scene == null || stamps.values().stream().allMatch(start -> start == 0)) {
            return;
        }
        radius = BoardGeometry.WIDTH / 2;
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
            for (Coords hex : stamps.keySet()) {
                BoardScene.Tile tile = scene.tile(hex);
                float progress = stamped(hex);
                if (tile == null || progress <= 0) {
                    continue;
                }
                minefield(immediate, tile, progress);
                float since = (progress - STAMP_RIPPLE_FROM) * MINE_STAMP_MILLIS / 1000f;
                arrivalRipple(hex, BoardGeometry.center(hex, 0), BoardTacticalGeometry.floatingZ(scene, hex),
                      MINE_FLASH, since, .8f);
            }
        } finally {
            shapes.end();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_BLEND);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
        }
    }

    /** How far a part of an animation that starts at {@code from} and lasts {@code length} has come, from 0 to 1. */
    private static float phase(float progress, float from, float length) {
        return MathUtils.clamp((progress - from) / length, 0, 1);
    }

    /** The colour at {@code opacity} of its own. */
    private static Color faded(Color color, float opacity) {
        return opacity >= 1 ? color : new Color(color.r, color.g, color.b, color.a * opacity);
    }

    /**
     * A known minefield on its hex (mock 9 B): a dark band round the hex inside its edge, slanted amber hazard stripes
     * over it, the ground inside faintly darkened and six anti-tank mines seen from above. It lies flat on the hex's
     * annotation plane, as the tactical fills do: draped on the ground, its rim ran down a cliff's sloped edge and its
     * stripes sank under it. Units stand over it; GpuMarkers hangs its tag below the hex. Short of a {@code progress}
     * of 1 it is stamping ({@link #stamp}): the band darkens in, the stripes run round the hex and the mines drop in.
     */
    private void minefield(Paint paint, BoardScene.Tile tile, float progress) {
        float plane = BoardTacticalGeometry.floatingZ(scene, tile.coords());
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        center.z = plane;
        float band = phase(progress, 0, STAMP_STRIPES_FROM + STAMP_STRIPES_SPAN);
        Vector3[] inside = corners(tile, MINE_BAND_INNER, 0, plane);
        Color tint = faded(MINE_TINT, band);
        for (int corner = 0; corner < 6; corner++) {
            paint.triangle(center, inside[corner], inside[(corner + 1) % 6], tint);
        }
        ring(paint, tile, MINE_BAND_OUTER - MINE_BAND_INNER, 1 - MINE_BAND_OUTER, 0, faded(MINE_INK, band), plane);
        Vector3[] outer = corners(tile, MINE_BAND_OUTER, 0, plane);
        // The inner edge lags the outer by the band's width, so the stripes lean at about 45 degrees.
        float lean = (MINE_BAND_OUTER - MINE_BAND_INNER) / MINE_BAND_OUTER;
        int stripes = 6 * MINE_STRIPES;
        for (int corner = 0; corner < 6; corner++) {
            int next = (corner + 1) % 6;
            for (int stripe = 0; stripe < MINE_STRIPES; stripe++) {
                float shown = phase(progress, STAMP_STRIPES_FROM
                      + STAMP_STRIPES_SPAN * (corner * MINE_STRIPES + stripe) / stripes, STAMP_STRIPES_SPAN / 6);
                if (shown <= 0) {
                    continue;
                }
                float from = (float) stripe / MINE_STRIPES;
                float to = (stripe + .5f) / MINE_STRIPES;
                paint.quad(lerp(outer[corner], outer[next], from), lerp(outer[corner], outer[next], to),
                      lerp(inside[corner], inside[next], Math.max(0, to - lean)),
                      lerp(inside[corner], inside[next], Math.max(0, from - lean)), faded(MINE_AMBER, shown));
            }
        }
        for (int mine = 0; mine < MINE_STUDS.length; mine++) {
            float dropped = phase(progress, STAMP_MINES_FROM + mine * STAMP_MINE_STEP, STAMP_MINE_DROP);
            if (dropped <= 0) {
                continue;
            }
            // Each mine lands from a little larger, as if set down from above.
            float size = MINE_STUD * (1 + .7f * (1 - dropped) * (1 - dropped));
            Vector3 stud = new Vector3(center).add(MINE_STUDS[mine][0] * radius, MINE_STUDS[mine][1] * radius, 0);
            disc(paint, stud, size, 14, faded(MINE_RIM, dropped));
            disc(paint, stud, size * .85f, 14, faded(MINE_CASE, dropped));
            disc(paint, stud, size * .55f, 12, faded(MINE_PLATE, dropped));
            disc(paint, stud, size * .18f, 8, faded(MINE_AMBER, dropped));
        }
    }

    /** The prototype's layers that lie on hexes, in its drawing order; the batch keeps that order. */
    private ModelInstance build() {
        Sink sink = new Sink(material(tactical));
        // What a step says about its hex stays readable over the Tactical View's unit icons.
        Sink markers = new Sink(markerMaterial());
        // Under everything else the overlay draws: a route crossing a minefield runs over its band.
        for (Coords hex : mined) {
            BoardScene.Tile tile = scene.tile(hex);
            if (tile != null && !stamps.containsKey(hex)) {
                minefield(sink, tile, 1);
            }
        }
        Map<Integer, BoardScene.Unit> shown = new HashMap<>();
        scene.units().forEach(unit -> shown.putIfAbsent(unit.id(), unit));
        BoardScene.Unit moving = shown.get(move.entityId());
        if (GpuMovePlan.drawsRoute(move) && moving != null) {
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
        if (fire.active()) {
            if (fire.frontArc() != null) {
                outline(sink, fire.frontArc().hexes(), .03f, false, alpha(Color.WHITE, .3f));
            }
            if (fire.solution() != null && fire.solution().wedge() != null) {
                wedge(sink, fire.solution().wedge());
            }
        }
        BoardScene.Unit attacker = shown.get(physical.actorId());
        if (physical.active() && attacker != null) {
            for (int direction = 0; direction < 6; direction++) {
                BoardScene.Tile tile = scene.tile(attacker.location().coords().translated(direction));
                if (tile != null && tactical) {
                    ring(sink, tile, 1.5f * PIXEL, .08f - .75f * PIXEL, 0, alpha(Color.WHITE, .35f));
                } else if (tile != null) {
                    ring(sink, tile, .03f, .1f, .02f, alpha(Color.WHITE, .22f));
                }
            }
        }
        movementMarkers = markers.end();
        return sink.end();
    }

    /**
     * Deployment's weapon reach on the board, only with the Damage overlay on: the enemy under the pointer's damage;
     * else, in the local turn, the acting unit's damage where it sees, from where it stands, the pointer's preview or
     * the hex it was placed on; else the clicked enemy's damage. A unit without a damage curve shows its range bands.
     * Null when none of them is on the board with a usable weapon.
     */
    private static Reach reach(BoardScene scene, GpuBattleStatus.Snapshot status, GpuHudState state, int hovered) {
        if (scene == null || !GpuHud.damagePhase(status)
              || state.deployOverlay != GpuHudState.DeployOverlay.DAMAGE) {
            return null;
        }
        Reach peeked = enemyReach(scene, state, hovered);
        if (peeked != null) {
            return peeked;
        }
        if (status.myTurn()) {
            Reach own = reach(scene, status.actorId(), state.presentedRecord(status.actorId()), true,
                  scene.fieldOfView());
            if (own != null) {
                return own;
            }
        }
        return enemyReach(scene, state, state.inspected);
    }

    /** The damage reach of {@code id} when it is a listed, uncloaked unit not the player's; null otherwise. */
    private static Reach enemyReach(BoardScene scene, GpuHudState state, int id) {
        GpuBattleStatus.UnitStatus unit = state.presented(id);
        if (unit == null || unit.side() == GpuBattleStatus.Side.OWN || unit.sensorContact()) {
            return null;
        }
        return reach(scene, id, state.peekRecord.unitId() == id ? state.peekRecord : state.presentedRecord(id), true,
              null);
    }

    /**
     * {@code id}'s reach from its hex on the board by its {@code record}, with its damage curve when {@code damage}
     * asks for it and the record has one; null off the board or without a weapon.
     */
    private static Reach reach(BoardScene scene, int id, GpuUnitRecord.Snapshot record, boolean damage,
          BoardFieldOfView sight) {
        if (record.unitId() != id) {
            return null;
        }
        Coords from = null;
        for (BoardScene.Unit unit : scene.units()) {
            if (unit.id() == id && unit.attachment() == null && !unit.sensorContact()) {
                from = unit.location().coords();
                break;
            }
        }
        if (from == null) {
            return null;
        }
        int[] bands = bands(record);
        if (damage && !record.damage().isEmpty()) {
            return new Reach(from, bands[SHORT], bands[SHORT + 1], bands[LONG], record.damage(),
                  sight == null || !sight.active() ? null : sight);
        }
        return bands[LONG] > 0 ? new Reach(from, bands[SHORT], bands[SHORT + 1], bands[LONG], List.of(), null) : null;
    }

    /**
     * A record's short, medium and long reach in hexes (indexed SHORT to LONG): the farthest of its working direct-fire
     * weapons in each band; long is 0 without one.
     */
    static int[] bands(GpuUnitRecord.Snapshot record) {
        int[] bands = new int[LONG + 1];
        for (GpuUnitRecord.RecordWeapon weapon : record.weapons()) {
            List<Integer> ranges = weapon.ranges();
            if (weapon.destroyed() || weapon.crippled() || ranges.size() <= LONG || ranges.get(LONG) > REACH_LIMIT) {
                continue;
            }
            for (int band = SHORT; band <= LONG; band++) {
                bands[band] = Math.max(bands[band], ranges.get(band));
            }
        }
        return bands;
    }

    /** Rebuilds the reach mesh when the reach, the terrain, the view or the board geometry changed. */
    private void updateReach() {
        Object tiles = scene == null ? null : scene.tiles();
        int geometry = BoardGeometry.revision();
        if (tiles != fillsTiles || geometry != fillsRevision) {
            fills.clear();
            fillsTiles = tiles;
            fillsRevision = geometry;
            reachShown = null;
        }
        Reach next = scene == null ? null : reach;
        if (Objects.equals(next, reachShown) && tactical == reachTactical) {
            return;
        }
        reachShown = next;
        reachTactical = tactical;
        damageNumbers = Map.of();
        if (reachOverlay != null) {
            reachOverlay.model.dispose();
            reachOverlay = null;
        }
        if (next != null) {
            radius = BoardGeometry.WIDTH / 2;
            Sink sink = new Sink(material(tactical));
            if (next.damage().isEmpty()) {
                reachBands(sink);
            } else {
                reachDamage(sink);
            }
            reachOverlay = sink.end();
        }
    }

    /**
     * A name the board shows beside a hex; a fire mission hex's also carries its number in the mission ({@code 0} for
     * none) in the bot's colour.
     */
    record HexTag(Coords hex, String text, int number, int rgb) {
        HexTag(Coords hex, String text) {
            this(hex, text, 0, 0);
        }
    }

    /**
     * The names the bot order marks carry: where a convoy leaves, each escort place, each fire mission hex and each
     * fallback hex.
     */
    List<HexTag> botTags() {
        return botTags;
    }

    /** The rolls the drawn route needs, by hex on the shown board ({@link GpuMovePlan.Snapshot#rolls}). */
    List<GpuMovePlan.Roll> routeRolls() {
        if (scene == null || move == null || !GpuMovePlan.drawsRoute(move) || move.rolls().isEmpty()) {
            return List.of();
        }
        return move.rolls().stream()
              .filter(roll -> roll.boardId() == scene.boardId() && scene.tile(roll.coords()) != null)
              .toList();
    }

    /**
     * The hexes the drawn route's line runs through on the shown board, from the moving unit's own: the hexes the roll
     * plates stand beside. Empty without a drawn route.
     */
    List<Coords> routeLine() {
        if (scene == null || move == null || !GpuMovePlan.drawsRoute(move) || move.route().isEmpty()) {
            return List.of();
        }
        List<Coords> line = new ArrayList<>();
        scene.units().stream().filter(unit -> unit.id() == move.entityId()).findFirst()
              .ifPresent(unit -> line.add(unit.location().coords()));
        for (GpuMovePlan.Step step : move.route()) {
            if (step.boardId() == scene.boardId() && (line.isEmpty() || !line.getLast().equals(step.coords()))) {
                line.add(step.coords());
            }
        }
        return line;
    }

    /** A fire mission hex the chevrons come down on: its ground, the bot's colour and the mark's strength. */
    record Strike(Vector3 ground, int rgb, float strength) { }

    /** The fire mission hexes shown, for the chevrons over them. */
    List<Strike> strikes() {
        return strikes;
    }

    /**
     * Rebuilds the bot routes' mesh when the routes, the other orders on the ground, the selected units, the view, the
     * terrain or geometry changed, and hands the first selected route to its pulse.
     */
    private void updateBotRoutes(List<BotRouteSpriteHandler.RouteLine> routes, GpuBotOrderMarks.Ground ground,
          Set<Integer> selected) {
        Object tiles = scene == null ? null : scene.tiles();
        int geometry = BoardGeometry.revision();
        if (routes.equals(routesShown) && ground.equals(groundShown) && selected.equals(routesSelected)
              && tactical == routesTactical && tiles == routesTiles && geometry == routesRevision) {
            return;
        }
        routesShown = routes;
        groundShown = ground;
        routesSelected = selected;
        routesTactical = tactical;
        routesTiles = tiles;
        routesRevision = geometry;
        botTags = List.of();
        strikes = List.of();
        routePulse.begin(BoardGeometry.WIDTH / 2);
        if (botRoutes != null) {
            botRoutes.model.dispose();
            botRoutes = null;
        }
        if (scene == null || routes.isEmpty() && ground.isEmpty()) {
            return;
        }
        radius = BoardGeometry.WIDTH / 2;
        Sink sink = new Sink(material(tactical));
        boolean pulsing = false;
        for (BotRouteSpriteHandler.RouteLine route : routes) {
            if (route.boardId() == scene.boardId()) {
                boolean chosen = route.unitIds().stream().anyMatch(selected::contains);
                float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
                botRoute(sink, route, strength, chosen, chosen && !pulsing ? routePulse : null);
                pulsing |= chosen;
            }
        }
        List<HexTag> tags = new ArrayList<>();
        for (GpuBotOrderMarks.Leave leave : ground.leaves()) {
            boolean chosen = leave.unitIds().stream().anyMatch(selected::contains);
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (leave(sink, leave, strength, chosen) && chosen) {
                tags.add(new HexTag(leave.exit(), Messages.getString("GpuBoard.hud.botOrders.leaves")));
            }
        }
        for (GpuBotOrderMarks.Place place : ground.places()) {
            boolean chosen = selected.contains(place.place().unitId());
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (escortPlace(sink, place, strength, chosen) && chosen) {
                tags.add(new HexTag(place.place().from(),
                      Messages.getString("BotCommandPanel.Role.position." + place.place().position().name())));
            }
        }
        List<Strike> aimed = new ArrayList<>();
        // a planned hex carries the planned mission's tag, over a mission already fired at it
        Set<Coords> planned = new HashSet<>();
        ground.aims().stream().filter(GpuBotOrderMarks.Aim::planned).forEach(aim -> planned.addAll(aim.hexes()));
        for (GpuBotOrderMarks.Aim aim : ground.aims()) {
            boolean chosen = aim.planned() || aim.unitIds().stream().anyMatch(selected::contains);
            float strength = aim.planned() || selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            String order = Messages.getString("GpuBoard.hud.bots.artillery." + aim.order().name());
            String name = aim.planned() ? Messages.getString("GpuBoard.hud.bots.artillery.planned", order) : order;
            for (int index = 0; index < aim.hexes().size(); index++) {
                Coords hex = aim.hexes().get(index);
                Vector3 center = reticle(sink, hex, aim.rgb(), strength, chosen, !aim.planned());
                if (center == null) {
                    continue;
                }
                if (aim.planned() || !planned.contains(hex)) {
                    tags.add(new HexTag(hex, name, aim.numbers().get(index), aim.rgb()));
                }
                if (!aim.planned()) {
                    aimed.add(new Strike(center, aim.rgb(), strength));
                }
            }
        }
        strikes = List.copyOf(aimed);
        for (GpuBotOrderMarks.Scoot scoot : ground.scoots()) {
            boolean chosen = scoot.unitIds().stream().anyMatch(selected::contains);
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (scootHex(sink, scoot, selected, strength, chosen)) {
                tags.add(new HexTag(scoot.hex(), Messages.getString("GpuBoard.hud.botOrders.scoot")));
            }
        }
        botTags = List.copyOf(tags);
        botRoutes = sink.end();
    }

    /**
     * A convoy's way off the board after its route, as its route is drawn: from its last flag to the edge hex it
     * leaves by, then an arrowhead past the edge. False when the board does not show the hex.
     */
    private boolean leave(Sink sink, GpuBotOrderMarks.Leave leave, float strength, boolean selected) {
        BoardScene.Tile fromTile = scene.tile(leave.from());
        BoardScene.Tile exitTile = scene.tile(leave.exit());
        if (fromTile == null || exitTile == null) {
            return false;
        }
        Color color = alpha(rgb(BotRouteSpriteHandler.routeColor(leave.colorIndex()).getRGB()), strength);
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .055f : .04f;
        Vector3 from = on(fromTile, BoardGeometry.center(leave.from(), 0), .07f);
        Vector3 exit = on(exitTile, BoardGeometry.center(leave.exit(), 0), .07f);
        Vector3 off = switch (leave.edge()) {
            case NORTH -> new Vector3(0, 1, 0);
            case EAST -> new Vector3(1, 0, 0);
            case SOUTH -> new Vector3(0, -1, 0);
            default -> new Vector3(-1, 0, 0);
        };
        Vector3 edge = new Vector3(exit).mulAdd(off, .7f * radius);
        float travelled = 0;
        float length = from.dst(exit) / radius;
        if (length > .001f) {
            dashes(sink, from, exit, true, 0, length, .5f, length, halfWidth, color, null, true, tactical);
            travelled = length;
        }
        dashes(sink, exit, edge, true, travelled, .7f, length > .001f ? 0 : .3f, .7f, halfWidth, color, null,
              false, tactical);
        float arm = tactical ? 9 * PIXEL : .26f;
        Vector3 ahead = new Vector3(off).scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        Vector3 tip = point(edge, ahead, arm, across, 0);
        for (float side : new float[] { arm * .9f, -arm * .9f }) {
            segment(sink, point(edge, ahead, 0, across, side), tip, halfWidth * 1.3f, color);
        }
        return true;
    }

    /**
     * One escort's place round its convoy: its hex tinted and ringed in the escort's colour, and a thin tether to it
     * from the escort. False when the board does not show the hex.
     */
    private boolean escortPlace(Sink sink, GpuBotOrderMarks.Place place, float strength, boolean selected) {
        Coords hex = place.place().hex();
        BoardScene.Tile tile = scene.tile(hex);
        Vector3[] fill = fill(hex);
        if (tile == null || fill == null) {
            return false;
        }
        Color color = alpha(rgb(place.rgb()), strength);
        sink.fan(fill, alpha(rgb(place.rgb()), (selected ? .16f : .1f) * strength));
        if (tactical) {
            ring(sink, tile, (selected ? 2.2f : 1.5f) * PIXEL, .06f, 0, color);
        } else {
            ring(sink, tile, selected ? .07f : .05f, .06f, .03f, color);
        }
        Coords escort = place.place().from();
        BoardScene.Tile escortTile = scene.tile(escort);
        if (escortTile != null && !escort.equals(hex)) {
            tether(sink, escortTile, tile, color);
        }
        return true;
    }

    /** A thin dashed line over the ground from a unit's hex toward a hex it is meant to reach, stopping short of both. */
    private void tether(Sink sink, BoardScene.Tile fromTile, BoardScene.Tile toTile, Color color) {
        Vector3 from = on(fromTile, BoardGeometry.center(fromTile.coords(), 0), .07f);
        Vector3 to = on(toTile, BoardGeometry.center(toTile.coords(), 0), .07f);
        float length = from.dst(to) / radius;
        float halfWidth = tactical ? PIXEL : .02f;
        float start = .5f / length;
        float end = 1 - .8f / length;
        int steps = Math.max(1, MathUtils.ceil(length / .25f));
        for (int step = 0; step < steps; step++) {
            float a = MathUtils.lerp(start, end, step / (float) steps);
            float b = MathUtils.lerp(start, end, (step + 1) / (float) steps);
            if (b > a) {
                segment(sink, above(from, to, a, true), above(from, to, b, true), halfWidth, color);
            }
        }
    }

    /**
     * One fire mission hex: a reticle in the bot's colour, a circle with four ticks across it, so it does not read as
     * one of the game's own artillery markers; a fired mission's is faintly {@code filled}. Its centre on the ground,
     * or null when the board does not show the hex.
     */
    private @Nullable Vector3 reticle(Sink sink, Coords hex, int rgb, float strength, boolean selected,
          boolean filled) {
        BoardScene.Tile tile = scene.tile(hex);
        if (tile == null) {
            return null;
        }
        Color color = alpha(rgb(rgb), strength);
        Vector3 center = on(tile, BoardGeometry.center(hex, 0), .08f);
        float ringRadius = .5f;
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .045f : .035f;
        if (filled) {
            disc(sink, center, ringRadius, 32, alpha(rgb(rgb), (selected ? .16f : .1f) * strength));
        }
        annulus(sink, center, ringRadius - halfWidth, ringRadius + halfWidth, 32, color);
        for (int side = 0; side < 4; side++) {
            float angle = side * MathUtils.HALF_PI;
            Vector3 way = new Vector3(MathUtils.cos(angle), MathUtils.sin(angle), 0).scl(radius);
            segment(sink, new Vector3(center).mulAdd(way, ringRadius * .65f),
                  new Vector3(center).mulAdd(way, ringRadius * 1.35f), halfWidth, color);
        }
        return center;
    }

    /** The chevrons fall steadily, one place every this many seconds. */
    private static final float STRIKE_STEP_SECONDS = 1f;
    /** In hex radii: the chevron's half width, its arms' height, how far its point drops and how deep it is. */
    private static final float CHEVRON_HALF_WIDTH = .4f;
    private static final float CHEVRON_ARM = .13f;
    private static final float CHEVRON_DROP = .26f;
    private static final float CHEVRON_DEPTH = .1f;
    /** In hex radii: the lowest chevron's point over the ground, and the step between chevrons. */
    private static final float CHEVRON_BASE = .5f;
    private static final float CHEVRON_STEP = .32f;
    /** Three chevrons show; a fourth comes in at the top as the lowest leaves. */
    private static final int CHEVRONS = 3;

    /**
     * Over each fire mission hex, three solid chevrons in the bot's colour pointing down at it, turned to face the
     * camera and a little stronger toward the ground; they fall steadily, the lowest fading as a new one comes in at
     * the top (still with reduced motion). Solid when shown; faded only while another unit's orders are selected. 3D only: the Tactical View looks straight down, where the reticle alone
     * marks the hex.
     */
    private void renderStrikes(Camera camera) {
        if (tactical || strikes.isEmpty()) {
            return;
        }
        float moved = GUIPreferences.getInstance().getReduceMotion() ? 0 : strikeClock / STRIKE_STEP_SECONDS;
        float size = BoardGeometry.WIDTH / 2;
        Gdx.gl.glEnable(GL20.GL_BLEND);
        Gdx.gl.glBlendFunc(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        Gdx.gl.glEnable(GL20.GL_DEPTH_TEST);
        Gdx.gl.glDepthFunc(GL20.GL_LEQUAL);
        Gdx.gl.glDepthMask(false);
        shapes.setProjectionMatrix(camera.combined);
        shapes.begin(ShapeRenderer.ShapeType.Filled);
        try {
            for (Strike strike : strikes) {
                Vector3 facing = new Vector3(camera.position).sub(strike.ground());
                facing.z = 0;
                if (facing.len2() < 1e-6f) {
                    facing.set(-camera.direction.x, -camera.direction.y, 0);
                }
                if (facing.len2() < 1e-6f) {
                    facing.set(0, -1, 0);
                }
                facing.nor().scl(size);
                Vector3 across = new Vector3(facing.y, -facing.x, 0);
                Color color = rgb(strike.rgb());
                for (int slot = 0; slot <= CHEVRONS; slot++) {
                    float place = slot - moved;
                    float fade = place < 0 ? 1 + place : Math.min(1, CHEVRONS - place);
                    float near = 1 - .2f * MathUtils.clamp(place / (CHEVRONS - 1), 0, 1);
                    float opacity = Math.min(1, strike.strength() / ROUTE_SHOWN) * fade * near;
                    if (opacity > .01f) {
                        chevron(strike.ground(), facing, across, size, CHEVRON_BASE + place * CHEVRON_STEP, color,
                              opacity);
                    }
                }
            }
        } finally {
            shapes.end();
            Gdx.gl.glDepthMask(true);
            Gdx.gl.glDisable(GL20.GL_DEPTH_TEST);
            Gdx.gl.glDisable(GL20.GL_BLEND);
        }
    }

    /**
     * One chevron pointing down, its point {@code height} hex radii over {@code ground}: a V-shaped slab whose face
     * looks along {@code facing}, its faces shaded as lit from above so it reads as solid without lighting.
     */
    private void chevron(Vector3 ground, Vector3 facing, Vector3 across, float size, float height, Color color,
          float opacity) {
        float[] x = { -CHEVRON_HALF_WIDTH, 0, CHEVRON_HALF_WIDTH };
        float[] top = { CHEVRON_ARM + CHEVRON_DROP, CHEVRON_ARM, CHEVRON_ARM + CHEVRON_DROP };
        float[] bottom = { CHEVRON_DROP, 0, CHEVRON_DROP };
        Vector3[] frontTop = new Vector3[3];
        Vector3[] frontBottom = new Vector3[3];
        Vector3[] backTop = new Vector3[3];
        Vector3[] backBottom = new Vector3[3];
        for (int i = 0; i < 3; i++) {
            frontTop[i] = chevronPoint(ground, facing, across, size, x[i], height + top[i], CHEVRON_DEPTH / 2);
            frontBottom[i] = chevronPoint(ground, facing, across, size, x[i], height + bottom[i], CHEVRON_DEPTH / 2);
            backTop[i] = chevronPoint(ground, facing, across, size, x[i], height + top[i], -CHEVRON_DEPTH / 2);
            backBottom[i] = chevronPoint(ground, facing, across, size, x[i], height + bottom[i], -CHEVRON_DEPTH / 2);
        }
        float back = shade(color, .55f, 0, opacity);
        float under = shade(color, .45f, 0, opacity);
        float ends = shade(color, .7f, 0, opacity);
        float lit = shade(color, 1, .4f, opacity);
        float face = shade(color, 1, 0, opacity);
        for (int i = 0; i < 2; i++) {
            quad(backTop[i], backTop[i + 1], backBottom[i + 1], backBottom[i], back);
            quad(frontBottom[i], frontBottom[i + 1], backBottom[i + 1], backBottom[i], under);
        }
        quad(frontTop[0], frontBottom[0], backBottom[0], backTop[0], ends);
        quad(frontTop[2], frontBottom[2], backBottom[2], backTop[2], ends);
        for (int i = 0; i < 2; i++) {
            quad(frontTop[i], frontTop[i + 1], backTop[i + 1], backTop[i], lit);
            quad(frontTop[i], frontTop[i + 1], frontBottom[i + 1], frontBottom[i], face);
        }
    }

    private static Vector3 chevronPoint(Vector3 ground, Vector3 facing, Vector3 across, float size, float x,
          float height, float depth) {
        return new Vector3(ground).mulAdd(across, x).mulAdd(facing, depth).add(0, 0, height * size);
    }

    /** {@code color} darkened to {@code light}, then lifted {@code lift} of the way to white, at {@code opacity}. */
    private static float shade(Color color, float light, float lift, float opacity) {
        float r = color.r * light;
        float g = color.g * light;
        float b = color.b * light;
        return Color.toFloatBits(r + (1 - r) * lift, g + (1 - g) * lift, b + (1 - b) * lift, opacity);
    }

    private void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, float color) {
        triangle(a, b, c, color);
        triangle(a, c, d, color);
    }

    /**
     * The hex a bot's guns fall back to: tinted, with a dashed border in the bot's colour, and a tether to it from each
     * selected gun. False when the board does not show the hex.
     */
    private boolean scootHex(Sink sink, GpuBotOrderMarks.Scoot scoot, Set<Integer> selected, float strength,
          boolean chosen) {
        BoardScene.Tile tile = scene.tile(scoot.hex());
        Vector3[] fill = fill(scoot.hex());
        if (tile == null || fill == null) {
            return false;
        }
        Color color = alpha(rgb(scoot.rgb()), strength);
        sink.fan(fill, alpha(rgb(scoot.rgb()), (chosen ? .14f : .08f) * strength));
        float halfWidth = tactical ? (chosen ? 1.1f : .8f) * PIXEL : chosen ? .035f : .025f;
        for (int direction = 0; direction < 6; direction++) {
            side(sink, tile, direction, halfWidth, true, color);
        }
        for (int index = 0; index < scoot.unitIds().size(); index++) {
            Coords from = scoot.from().get(index);
            BoardScene.Tile fromTile = scene.tile(from);
            if (selected.contains(scoot.unitIds().get(index)) && fromTile != null && !from.equals(scoot.hex())) {
                tether(sink, fromTile, tile, color);
            }
        }
        return true;
    }

    /**
     * One bot route over the ground, from its lead unit through its waypoints, in the movement route's dashes and its
     * banner colour: every few dashes a chevron pointing the way it goes, and a disc on each turning point the bot
     * planned. The line stops short of the unit and of each flag; the selected route's is wider. {@code lit}, when not
     * null, pulses along it.
     */
    private void botRoute(Sink sink, BotRouteSpriteHandler.RouteLine route, float strength, boolean selected,
          @Nullable GpuRoutePulse lit) {
        Color color = alpha(rgb(route.color().getRGB()), strength);
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .055f : .04f;
        List<Coords> points = route.points();
        List<Vector3> at = new ArrayList<>();
        for (Coords coords : points) {
            BoardScene.Tile tile = scene.tile(coords);
            at.add(tile == null ? null : on(tile, BoardGeometry.center(coords, 0), .07f));
        }
        float travelled = 0;
        int hexes = 0;
        for (int i = 1; i < at.size(); i++) {
            Vector3 a = at.get(i - 1);
            Vector3 b = at.get(i);
            if (a == null || b == null) {
                continue;
            }
            float length = a.dst(b) / radius;
            if (length < .001f) {
                continue;
            }
            if (lit != null) {
                trace(lit, a, b, false, true, travelled, length, color);
            }
            float start = i == 1 && route.fromUnit() ? .6f : .3f;
            dashes(sink, a, b, true, travelled, length, start, length - .5f, halfWidth, color, lit, true, tactical);
            travelled += length;
            hexes += points.get(i - 1).distance(points.get(i));
        }
        for (Coords turn : route.turns()) {
            BoardScene.Tile tile = scene.tile(turn);
            if (tile != null) {
                disc(sink, on(tile, BoardGeometry.center(turn, 0), .07f), tactical ? 4 * PIXEL : .085f, 16, color);
            }
        }
        Vector3 last = at.isEmpty() ? null : at.getLast();
        if (lit != null && travelled > 0 && last != null) {
            lit.arrive(List.of(route.unitIds(), points), hexes, last, rgb(route.color().getRGB()));
        }
    }
    /**
     * The Damage overlay: each hex in reach, but the unit's own, tinted from pale amber to red and more opaque by the
     * unit's expected damage at its distance against the most it deals anywhere; a hex it would not see stays clear.
     * The farthest reach has its border.
     */
    private void reachDamage(Sink sink) {
        List<Float> curve = reach.damage();
        float peak = 0;
        for (float value : curve) {
            peak = Math.max(peak, value);
        }
        if (peak <= 0) {
            return;
        }
        Set<Coords> reached = new HashSet<>();
        Map<Coords, Integer> numbers = new HashMap<>();
        Color tint = new Color();
        for (Coords coords : within(reach.from(), curve.size() - 1)) {
            int distance = reach.from().distance(coords);
            float value = distance == 0 ? 0 : curve.get(distance);
            if (value <= 0) {
                continue;
            }
            reached.add(coords);
            if (!sees(reach.sight(), coords)) {
                continue;
            }
            numbers.put(coords, Math.round(value));
            Vector3[] fill = fill(coords);
            if (fill != null) {
                // Squared, so the falloff from the peak reads: most loadouts stay near it over the short ranges.
                float share = (value / peak) * (value / peak);
                tint.set(DAMAGE_LOW).lerp(DAMAGE_HIGH, share);
                tint.a = MathUtils.lerp(DAMAGE_TINT_MIN, DAMAGE_TINT_MAX, share);
                sink.fan(fill, tint.cpy());
            }
        }
        if (!reached.isEmpty()) {
            outline(sink, reached, .09f, true, alpha(DAMAGE_HIGH, 1));
        }
        damageNumbers = Map.copyOf(numbers);
    }

    /** The Damage overlay's expected damage on each hex it tints; empty while it shows none. */
    private Map<Coords, Integer> damageNumbers = Map.of();

    Map<Coords, Integer> damageNumbers() {
        return damageNumbers;
    }

    /** Whether a line of sight reaches {@code coords}: always without a computed one ({@code sight} null). */
    private static boolean sees(BoardFieldOfView sight, Coords coords) {
        if (sight == null) {
            return true;
        }
        int x = coords.getX();
        int y = coords.getY();
        if (x < 0 || y < 0 || x >= sight.width() || y >= sight.height()) {
            return false;
        }
        return sight.hexes().get(x * sight.height() + y).hasLineOfSight();
    }

    /** The reach bands as tinted hexes, nearest first, each band with its border. */
    private void reachBands(Sink sink) {
        Set<Coords> near = within(reach.from(), reach.shortRange());
        Set<Coords> middle = within(reach.from(), reach.mediumRange());
        Set<Coords> far = within(reach.from(), reach.longRange());
        Color[] colors = { MINT, REACH_AMBER, CORAL };
        List<Set<Coords>> sets = List.of(near, middle, far);
        for (int band = 0; band < sets.size(); band++) {
            Color tint = alpha(colors[band], REACH_TINT);
            for (Coords coords : sets.get(band)) {
                if (band == 0 || !sets.get(band - 1).contains(coords)) {
                    Vector3[] fill = fill(coords);
                    if (fill != null) {
                        sink.fan(fill, tint);
                    }
                }
            }
            if (!sets.get(band).isEmpty()) {
                outline(sink, sets.get(band), .09f, band == sets.size() - 1, alpha(colors[band], 1));
            }
        }
    }

    /** A hex's fill over its surface, the centre then the six corners, or null off the board. */
    private Vector3[] fill(Coords coords) {
        Vector3[] fill = fills.get(coords);
        if (fill == null) {
            BoardScene.Tile tile = scene.tile(coords);
            if (tile == null) {
                return null;
            }
            fill = new Vector3[7];
            fill[0] = on(tile, BoardGeometry.center(coords, 0), .015f);
            System.arraycopy(corners(tile, 1, .015f), 0, fill, 1, 6);
            fills.put(coords, fill);
        }
        return fill;
    }

    /** The hexes at most {@code range} from {@code from}, on the board or off it. */
    private static Set<Coords> within(Coords from, int range) {
        Set<Coords> set = new HashSet<>();
        for (int x = from.getX() - range; x <= from.getX() + range; x++) {
            for (int y = from.getY() - range; y <= from.getY() + range; y++) {
                Coords coords = new Coords(x, y);
                if (from.distance(coords) <= range) {
                    set.add(coords);
                }
            }
        }
        return set;
    }

    /** A glow needs a listed, shown, living unit that is no contact: the actor is friendly, the focus an enemy. */
    private static boolean eligible(GpuBattleStatus.UnitStatus listing, BoardScene.Unit unit, boolean enemy) {
        return listing != null && unit != null && !unit.sensorContact() && !listing.destroyed()
              && (listing.side() == GpuBattleStatus.Side.ENEMY) == enemy;
    }

    /**
     * overlay.js:20-31 and 56-57: the contacts, the wrecks, the acting and focused glows and the side rings (moved
     * units fade), a focused hex's glow, the other targets' rings and the hovered unit's ring. In the Tactical View the
     * units' bases show the side, the glows, contacts and wrecks (GpuUnitBases), so only the hex and target marks stay.
     * Glows mark the acting unit and the focused enemy outside the initiative phases (overlay.js:21-28).
     */
    private void marks() {
        Map<Integer, List<Band>> byUnit = new HashMap<>();
        Map<Coords, List<Band>> byHex = new LinkedHashMap<>();
        Map<Integer, List<Band>> hiddenByUnit = new HashMap<>();
        Map<Coords, List<Band>> hiddenByHex = new LinkedHashMap<>();
        focused = Entity.NONE;
        acting = Entity.NONE;
        if (scene != null) {
            GamePhase phase = status.phase();
            Map<Integer, GpuBattleStatus.UnitStatus> listed = units.stream()
                  .collect(Collectors.toMap(GpuBattleStatus.UnitStatus::id, unit -> unit, (a, b) -> a));
            Map<Integer, BoardScene.Unit> shown = new LinkedHashMap<>();
            scene.units().forEach(unit -> shown.putIfAbsent(unit.id(), unit));
            boolean glows = !phase.isInitiative() && !phase.isInitiativeReport();
            int actor = glows && eligible(listed.get(status.actorId()), shown.get(status.actorId()), false)
                  ? status.actorId() : Entity.NONE;
            // The local declaration's focused target; a read-only draft (H33) has none, so the inspected unit glows.
            int focusId = fire.editable() ? fire.focus().key().unitId() : physical.active() ? physical.targetId()
                  : inspected;
            focused = glows && eligible(listed.get(focusId), shown.get(focusId), true) ? focusId : Entity.NONE;
            acting = actor;
            // A focus that is no unit, a hex, a building or a minefield, glows on its hex as a focused enemy does.
            Coords focusHex = glows && fire.editable() ? fire.focus().hex() : null;
            boolean focusShown = focusHex != null && scene.tile(focusHex) != null;
            for (BoardScene.Unit unit : tactical ? List.<BoardScene.Unit>of() : shown.values()) {
                int id = unit.id();
                GpuBattleStatus.UnitStatus listing = listed.get(id);
                if (unit.sensorContact()) {
                    add(byUnit, id, CONTACT);
                } else if (listing != null && listing.destroyed()) {
                    add(byUnit, id, WRECKED);
                } else if (listing != null && (id == actor || id == focused)) {
                    glow(byUnit, hiddenByUnit, id, id == actor ? MINT : CORAL);
                } else if (listing != null) {
                    boolean enemy = listing.side() == GpuBattleStatus.Side.ENEMY;
                    float strength = phase.isMovement() && listing.done() ? .2f : enemy ? .5f : .45f;
                    add(byUnit, id, List.of(new Band(.08f, .03f, alpha(enemy ? CORAL : MINT, strength))));
                }
            }
            if (focusShown) {
                glow(byHex, hiddenByHex, focusHex, CORAL);
            }
            if (fire.active()) {
                for (GpuFireOrders.Target target : fire.targets()) {
                    if (target.key().equals(fire.focus().key())) {
                        continue;
                    }
                    if (target.hex() == null) {
                        add(byUnit, target.key().unitId(), TARGETED);
                    } else if (scene.tile(target.hex()) != null) {
                        add(byHex, target.hex(), TARGETED);
                    }
                }
            }
            if (hoveredUnit != Entity.NONE && hoveredUnit != actor) {
                add(byUnit, hoveredUnit, HOVERED);
                add(hiddenByUnit, hoveredUnit, HOVERED);
            }
        }
        unitMarks = byUnit;
        hexMarks = byHex;
        hiddenUnitMarks = hiddenByUnit;
        hiddenHexMarks = hiddenByHex;
    }

    /** overlay.js:20: a fill and three rings of rising strength; the strongest also shows where hidden. */
    private static <K> void glow(Map<K, List<Band>> marks, Map<K, List<Band>> hidden, K key, Color color) {
        Band strongest = new Band(.04f, .045f, alpha(color, 1));
        add(marks, key, List.of(new Band(.08f, .92f, alpha(color, .16f)), new Band(-.03f, .2f, alpha(color, .14f)),
              new Band(0, .1f, alpha(color, .3f)), strongest));
        add(hidden, key, List.of(strongest));
    }

    private static <K> void add(Map<K, List<Band>> marks, K key, List<Band> bands) {
        marks.computeIfAbsent(key, ignored -> new ArrayList<>()).addAll(bands);
    }

    /**
     * The plotted route, else the hover preview at half strength while no unit is hovered (overlay.js:40-47), the
     * same in both views: the Tactical View sees it from above. It follows each step's hex and floor, including
     * vertical steps in one hex, coloured by that step's band, and ends in the destination ring, facing arrow and
     * waypoints. A jump is one arc from where it starts to where it lands, as in the prototype, although MegaMek's
     * jump path lists every hex it passes. A plotted route also places the ghost and hands the pulse its line and marks.
     */
    private void route(Sink sink, Sink markers, BoardScene.Unit moving) {
        Coords origin = moving.location().coords();
        boolean plotted = !move.route().isEmpty();
        List<GpuMovePlan.Step> steps = plotted ? move.route()
              : hoveredUnit == Entity.NONE ? move.hover() : List.of();
        if (steps.isEmpty() || scene.tile(origin) == null) {
            return;
        }
        float strength = plotted ? 1 : .5f;
        List<BoardScene.Waypoint> points = new ArrayList<>(List.of(moving.location()));
        List<GpuMovePlan.Band> bands = new ArrayList<>();
        bands.add(null);
        for (GpuMovePlan.Step step : steps) {
            if (step.boardId() != scene.boardId()
                  || step.coords().equals(points.getLast().coords())
                        && step.level() == points.getLast().elevation()
                  || scene.tile(step.coords()) == null) {
                continue;
            }
            BoardScene.Waypoint point = new BoardScene.Waypoint(step.coords(), step.level(), step.facing());
            if (step.band() == GpuMovePlan.Band.JUMP && bands.getLast() == GpuMovePlan.Band.JUMP) {
                points.set(points.size() - 1, point);
            } else {
                points.add(point);
                bands.add(step.band());
            }
        }
        GpuMovePlan.Step end = steps.getLast();
        int facing = plotted && move.facing() >= 0 ? move.facing() : end.facing();
        BoardScene.Waypoint destination = points.getLast();
        if (plotted && end.boardId() == scene.boardId() && scene.tile(end.coords()) != null) {
            mover = moving;
            arrival = new BoardScene.Waypoint(end.coords(), end.level(), facing);
            // The pulse runs to the ghost; it keeps its rhythm while the plan stays the same.
            int hexes = 0;
            for (int i = 1; i < points.size(); i++) {
                hexes += Math.max(points.get(i - 1).coords().distance(points.get(i).coords()),
                      Math.round(Math.abs(points.get(i - 1).elevation() - points.get(i).elevation())));
            }
            pulse.arrive(List.of(moving.id(), origin, steps), hexes,
                  markerCenter(destination, 0),
                  moveColor(bands.getLast() == null ? end.band() : bands.getLast()));
        }
        if (points.size() == 1) {
            arrow(markers, destination, facing, 1);
            return;
        }
        boolean pulsing = mover != null;
        List<Vector3> at = new ArrayList<>();
        for (BoardScene.Waypoint point : points) {
            Vector3 center = BoardGeometry.center(point.coords(), point.elevation());
            at.add(onGround(point) ? on(scene.tile(point.coords()), center, ROUTE_LIFT)
                  : center.add(0, 0, ROUTE_LIFT * radius));
        }
        float travelled = 0;
        for (int i = 1; i < at.size(); i++) {
            Color color = alpha(moveColor(bands.get(i)), strength);
            Vector3 a = at.get(i - 1);
            Vector3 b = at.get(i);
            float length = a.dst(b) / radius;
            boolean jump = bands.get(i) == GpuMovePlan.Band.JUMP;
            boolean draped = onGround(points.get(i - 1)) && onGround(points.get(i));
            GpuRoutePulse lit = pulsing ? pulse : null;
            if (lit != null) {
                trace(lit, a, b, jump, draped, travelled, length, color);
            }
            if (jump) {
                for (int j = 1; j <= 14; j++) {
                    float t = j / 15f;
                    Vector3 dot = arc(a, b, t);
                    disc(sink, dot, .05f, 10, color);
                    if (pulsing) {
                        pulse.mark(dot, dot, .05f, travelled + t * length, color);
                    }
                }
            } else {
                dashes(sink, a, b, draped, travelled, length, .12f, length - .1f, .04f, color, lit, false, false);
            }
            if (pulsing) {
                // The step's disc at its hex's centre, drawn below.
                pulse.mark(b, b, .085f, travelled + length, color);
            }
            travelled += length;
        }
        for (int i = 1; i < at.size(); i++) {
            disc(sink, at.get(i), .085f, 16, alpha(moveColor(bands.get(i)), strength));
        }
        ring(markers, scene.tile(destination.coords()), .05f, .02f, .02f, alpha(moveColor(bands.getLast()), strength),
              markerCenter(destination, 0).z);
        arrow(markers, destination, facing, strength);
        for (GpuMovePlan.Step pin : move.pins()) {
            BoardScene.Tile tile = scene.tile(pin.coords());
            if (tile == null || pin.boardId() != scene.boardId()) {
                continue;
            }
            BoardScene.Waypoint point = new BoardScene.Waypoint(pin.coords(), pin.level(), pin.facing());
            ring(markers, tile, .06f, .2f, .02f, alpha(Color.WHITE, .95f), markerCenter(point, 0).z);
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
            outline(markers, hexes, tactical ? .03f : .05f, false, alpha(MINT, .9f));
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
            at.add(tactical || onGround(point) ? on(scene.tile(point.coords()), center, .07f)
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
                    disc(sink, above(a, b, d / length, draped), dotSize, 8, dot);
                }
            } else {
                Color color = alpha(mark == GpuFlight.Mark.FREE && marks.get(i - 1) == GpuFlight.Mark.FREE
                      ? MINT : FLIGHT_AMBER, .8f);
                Vector3 previous = above(a, b, start / length, draped);
                for (float d = start + gap; ; d += gap) {
                    Vector3 next = above(a, b, Math.min(d, length) / length, draped);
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

    /**
     * The facing arrow at the destination: overlay.js:48, a notched white head, in both views. Terrain must never
     * hide the facing cue.
     */
    private void arrow(Sink sink, BoardScene.Waypoint point, int facing, float strength) {
        Vector3 center = markerCenter(point, .09f);
        float angle = facing * 60 * MathUtils.degreesToRadians;
        Vector3 ahead = new Vector3(MathUtils.sin(angle), MathUtils.cos(angle), 0).scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        Color color = alpha(Color.WHITE, strength);
        Vector3 tip = point(center, ahead, .9f, across, 0);
        Vector3 notch = point(center, ahead, .65f, across, 0);
        sink.triangle(tip, point(center, ahead, .55f, across, .24f), notch, color);
        sink.triangle(tip, notch, point(center, ahead, .55f, across, -.24f), color);
    }

    /**
     * Interpolates between the actual step heights. Ground routes follow the terrain they cross; building floors
     * and other elevated or underground routes retain their levels instead of snapping to the ground.
     */
    private Vector3 above(Vector3 a, Vector3 b, float t, boolean draped) {
        Vector3 point = lerp(a, b, t);
        if (!draped) { return point; }
        float ground = UnitLandingSupports.surface(scene, point.x, point.y, surfaces);
        if (Float.isFinite(ground)) {
            point.z = Math.max(point.z, ground + ROUTE_LIFT * radius);
        }
        return point;
    }

    /** overlay.js:86: a point of a jump's arc, a sine 1.2 hex radii high over the line between its ends. */
    private Vector3 arc(Vector3 a, Vector3 b, float t) {
        return lerp(a, b, t).add(0, 0, MathUtils.sin(MathUtils.PI * t) * 1.2f * radius);
    }

    /**
     * A route's dashes along one leg from {@code a} to {@code b}, {@code length} hex radii long and {@code travelled}
     * radii along the route: {@code flat}, one line dashed 7 pixels on, 5 off along the whole route (flat.js:44), as
     * the Tactical View draws bot routes; else dashes .24 radii long every .42 from the leg's start, as the plotted
     * route has in both views. They start at {@code start} radii into the leg, none
     * starts at {@code end} or later, and none runs past the leg. With {@code chevrons} every
     * {@link #ROUTE_CHEVRON_EVERY}th from the third is a chevron pointing toward {@code b}. {@code lit}, when not null,
     * lights each as its head passes.
     */
    private void dashes(Sink sink, Vector3 a, Vector3 b, boolean draped, float travelled, float length, float start,
          float end, float halfWidth, Color color, @Nullable GpuRoutePulse lit, boolean chevrons, boolean flat) {
        float on = flat ? 7 * PIXEL : .24f;
        float period = flat ? 12 * PIXEL : .42f;
        float first = flat ? (float) Math.floor((travelled + start) / period) * period - travelled : start;
        int index = 0;
        for (float d = first; d < end; d += period) {
            float from = Math.max(d, start);
            float to = Math.min(d + on, flat ? end : length);
            if (to <= from) {
                continue;
            }
            if (chevrons && index++ % ROUTE_CHEVRON_EVERY == 2) {
                chevron(sink, a, b, draped, (from + to) / 2 / length, travelled + (from + to) / 2, halfWidth, color,
                      lit);
            } else {
                dash(sink, above(a, b, from / length, draped), above(a, b, to / length, draped), halfWidth,
                      travelled + (from + to) / 2, color, lit);
            }
        }
    }

    /** A chevron at {@code t} of the leg from {@code a} to {@code b}, pointing toward {@code b}. */
    private void chevron(Sink sink, Vector3 a, Vector3 b, boolean draped, float t, float distance, float halfWidth,
          Color color, @Nullable GpuRoutePulse lit) {
        float arm = tactical ? 7 * PIXEL : .2f;
        Vector3 ahead = new Vector3(b.x - a.x, b.y - a.y, 0).nor().scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        Vector3 middle = lerp(a, b, t);
        Vector3 tip = point(middle, ahead, arm / 2, across, 0);
        Vector3 tipAt = above(tip, tip, 0, draped);
        for (float side : new float[] { arm * .8f, -arm * .8f }) {
            Vector3 wing = point(middle, ahead, -arm / 2, across, side);
            dash(sink, above(wing, wing, 0, draped), tipAt, halfWidth, distance, color, lit);
        }
    }

    /** A dash of a route, {@code distance} hex radii along it; {@code lit}, when not null, lights it as it passes. */
    private void dash(Sink sink, Vector3 from, Vector3 to, float halfWidth, float distance, Color color,
          @Nullable GpuRoutePulse lit) {
        segment(sink, from, to, halfWidth, color);
        if (lit != null) {
            lit.mark(from, to, halfWidth, distance, color);
        }
    }

    /**
     * Hands the pulse the route's line from {@code a} to {@code b} as the route is drawn, kept over the ground or along
     * the jump's arc, from {@code from} hex radii along the route.
     */
    private void trace(GpuRoutePulse lit, Vector3 a, Vector3 b, boolean jump, boolean draped, float from, float length,
          Color color) {
        int steps = jump ? 24 : Math.max(1, MathUtils.ceil(length / .25f));
        for (int step = 0; step <= steps; step++) {
            float t = step / (float) steps;
            Vector3 point = jump ? arc(a, b, t) : above(a, b, t, draped);
            float ground = draped ? UnitLandingSupports.surface(scene, point.x, point.y, surfaces)
                  : lerp(a, b, t).z - ROUTE_LIFT * radius;
            lit.point(point, Float.isFinite(ground) ? ground : point.z - ROUTE_LIFT * radius, from + t * length, color);
        }
    }

    private static Vector3 point(Vector3 center, Vector3 ahead, float along, Vector3 across, float aside) {
        return new Vector3(center).mulAdd(ahead, along).mulAdd(across, aside);
    }

    /**
     * overlay.js:66: the displayed weapon's mount arc as a flat mint wedge around the actor, from its start to its
     * end clockwise, measured from the facing the weapon fires from (E3b's WeaponArc).
     */
    private void wedge(Sink sink, GpuFireOrders.WeaponArc arc) {
        BoardScene.Tile tile = scene.tile(arc.origin());
        if (tile == null) {
            return;
        }
        Vector3 center = on(tile, BoardGeometry.center(arc.origin(), 0), .08f);
        // FacingArc's end below its start wraps through 0; 0 to 360 is all around.
        int degrees = arc.end() > arc.start() ? arc.end() - arc.start() : arc.end() + 360 - arc.start();
        float from = (arc.facing() * 60 + arc.start()) * MathUtils.degreesToRadians;
        float sweep = degrees * MathUtils.degreesToRadians / WEDGE_SEGMENTS;
        Color color = alpha(MINT, .22f);
        for (int step = 0; step < WEDGE_SEGMENTS; step++) {
            float a = from + step * sweep;
            float b = a + sweep;
            sink.quad(polar(center, a, WEDGE_INNER), polar(center, a, WEDGE_OUTER), polar(center, b, WEDGE_OUTER),
                  polar(center, b, WEDGE_INNER), color);
        }
    }

    /** The point {@code distance} hex radii from {@code center}, {@code angle} radians clockwise from north. */
    private Vector3 polar(Vector3 center, float angle, float distance) {
        return new Vector3(center).add(MathUtils.sin(angle) * distance * radius,
              MathUtils.cos(angle) * distance * radius, 0);
    }

    private Color moveColor(GpuMovePlan.Band band) {
        return rgb(movementColors.get(band));
    }

    // Primitives. Sizes are in hex radii, as the prototype's (its hex radius is 1); dy lifts above the surface.

    /** Engine.js hexRing: {@code width} radii wide, its outer edge {@code inset} radii inside the hex edge. */
    private void ring(Sink sink, BoardScene.Tile tile, float width, float inset, float dy, Color color) {
        ring(sink, tile, width, inset, dy, color, Float.NaN);
    }

    private void ring(Paint sink, BoardScene.Tile tile, float width, float inset, float dy, Color color, float plane) {
        Vector3[] outer = corners(tile, 1 - inset, dy, plane);
        Vector3[] inner = corners(tile, 1 - inset - width, dy, plane);
        for (int corner = 0; corner < 6; corner++) {
            int next = (corner + 1) % 6;
            sink.quad(outer[corner], outer[next], inner[next], inner[corner], color);
        }
    }

    /** The border of a set of hexes: the sides whose neighbour is outside it (overlay.js outlineSet). */
    private void outline(Sink sink, Set<Coords> set, float halfWidth, boolean dashed, Color color) {
        for (Coords coords : set) {
            BoardScene.Tile tile = scene.tile(coords);
            if (tile == null) {
                continue;
            }
            for (int direction = 0; direction < 6; direction++) {
                if (!set.contains(coords.translated(direction))) {
                    side(sink, tile, direction, halfWidth, dashed, color);
                }
            }
        }
    }

    /** A side of a set's border, just inside the hex edge (overlay.js outlineSet). */
    private void side(Sink sink, BoardScene.Tile tile, int direction, float halfWidth, boolean dashed, Color color) {
        edge(sink, tile, direction, .97f, halfWidth, .035f, dashed, color);
    }

    /**
     * The side of a hex toward MegaMek direction {@code direction} at {@code fraction} of the radius: solid, or the
     * prototype's three dashes of 20 % every 34 %.
     */
    private void edge(Sink sink, BoardScene.Tile tile, int direction, float fraction, float halfWidth, float dy,
          boolean dashed, Color color) {
        Vector3[] corners = corners(tile, fraction, dy);
        int edge = Math.floorMod(1 - direction, 6);
        Vector3 a = corners[edge];
        Vector3 b = corners[(edge + 1) % 6];
        if (!dashed) {
            segment(sink, a, b, halfWidth, color);
            return;
        }
        for (float t = 0; t < 1; t += .34f) {
            segment(sink, lerp(a, b, t), lerp(a, b, Math.min(1, t + .2f)), halfWidth, color);
        }
    }

    /** A band from a to b; vertical floor changes use crossed ribbons so every camera bearing can see them. */
    private void segment(Sink sink, Vector3 a, Vector3 b, float halfWidth, Color color) {
        float dx = b.x - a.x;
        float dy = b.y - a.y;
        float length = (float) Math.hypot(dx, dy);
        if (length < .001f) {
            if (Math.abs(a.z - b.z) >= .001f) {
                float width = halfWidth * radius;
                sink.quad(a.cpy().add(width, 0, 0), a.cpy().add(-width, 0, 0),
                      b.cpy().add(-width, 0, 0), b.cpy().add(width, 0, 0), color);
                sink.quad(a.cpy().add(0, width, 0), a.cpy().add(0, -width, 0),
                      b.cpy().add(0, -width, 0), b.cpy().add(0, width, 0), color);
            }
            return;
        }
        float scale = halfWidth * radius / length;
        float x = -dy * scale;
        float y = dx * scale;
        sink.quad(new Vector3(a.x + x, a.y + y, a.z), new Vector3(a.x - x, a.y - y, a.z),
              new Vector3(b.x - x, b.y - y, b.z), new Vector3(b.x + x, b.y + y, b.z), color);
    }

    private void disc(Paint sink, Vector3 center, float discRadius, int segments, Color color) {
        float size = discRadius * radius;
        for (int i = 0; i < segments; i++) {
            float from = MathUtils.PI2 * i / segments;
            float to = MathUtils.PI2 * (i + 1) / segments;
            sink.triangle(center, new Vector3(center).add(MathUtils.cos(from) * size, MathUtils.sin(from) * size, 0),
                  new Vector3(center).add(MathUtils.cos(to) * size, MathUtils.sin(to) * size, 0), color);
        }
    }

    /** A flat ring round {@code center}, from {@code inner} to {@code outer} radii. */
    private void annulus(Sink sink, Vector3 center, float inner, float outer, int segments, Color color) {
        for (int i = 0; i < segments; i++) {
            float from = MathUtils.PI2 * i / segments;
            float to = MathUtils.PI2 * (i + 1) / segments;
            sink.quad(around(center, from, outer), around(center, to, outer), around(center, to, inner),
                  around(center, from, inner), color);
        }
    }

    /** The point {@code distance} radii from {@code center} at {@code angle}, flat. */
    private Vector3 around(Vector3 center, float angle, float distance) {
        return new Vector3(center).add(MathUtils.cos(angle) * distance * radius,
              MathUtils.sin(angle) * distance * radius, 0);
    }

    /** The six corners of a hex scaled by {@code fraction} about its centre, on its surface. */
    private Vector3[] corners(BoardScene.Tile tile, float fraction, float dy) {
        return corners(tile, fraction, dy, Float.NaN);
    }

    private Vector3[] corners(BoardScene.Tile tile, float fraction, float dy, float plane) {
        Vector3 center = BoardGeometry.center(tile.coords(), 0);
        Vector3[] corners = new Vector3[6];
        for (int corner = 0; corner < 6; corner++) {
            Vector3 point = BoardGeometry.inset(BoardGeometry.corner(tile.coords(), 0, corner), center, 1 - fraction);
            if (Float.isFinite(plane)) {
                point.z = plane + dy * radius;
            } else {
                on(tile, point, dy);
            }
            corners[corner] = point;
        }
        return corners;
    }

    private boolean onGround(BoardScene.Waypoint point) {
        return point.elevation() == scene.tile(point.coords()).elevation();
    }

    private Vector3 markerCenter(BoardScene.Waypoint point, float dy) {
        float z = onGround(point) ? BoardTacticalGeometry.floatingZ(scene, point.coords())
              : point.elevation() * BoardGeometry.level() + BoardTacticalGeometry.HEX_PLANE_CLEARANCE;
        return BoardGeometry.center(point.coords(), 0).add(0, 0, z + dy * radius);
    }

    /**
     * Sets a point's height to its hex's own surface there, water included, as units stand on it, lifted by
     * {@code dy} radii. In the hex's footprint that is the drawn ground, which beside a step can be the step's face
     * lying back over the hex rather than its top (the user's report of 2026-10-03: the envelope's border lay under
     * those faces). The hex's own surface keeps a ring that reaches past the hex edge at the hex's level.
     */
    private Vector3 on(BoardScene.Tile tile, Vector3 point, float dy) {
        float ground = tile.frozen() ? BoardGeometry.surfaceZ(tile)
              : BoardGeometry.contains(tile.coords(), point.x, point.y)
              ? UnitLandingSupports.surface(scene, point.x, point.y, surfaces)
              : surfaces.height(scene, tile, point.x, point.y);
        if (tile.liquid().present()) {
            ground = Math.max(ground, BoardGeometry.waterZ(tile));
        }
        point.z = ground + dy * radius;
        return point;
    }

    private static Vector3 lerp(Vector3 a, Vector3 b, float t) {
        return new Vector3(a).lerp(b, t);
    }

    private static Color rgb(int rgb) {
        return new Color(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, 1);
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
        if (reachOverlay != null) {
            reachOverlay.model.dispose();
            reachOverlay = null;
        }
        if (botRoutes != null) {
            botRoutes.model.dispose();
            botRoutes = null;
        }
        fills.clear();
        // The ghost owns no GL object: its meshes and textures are the shown model's.
        ghost = null;
        ghostSource = null;
        pulse.dispose();
        routePulse.dispose();
        batch.dispose();
        ghostBatch.dispose();
        ghostBlend.dispose();
        shapes.dispose();
    }

    /** Where a hex's decal is drawn: the overlay's model, or the shape renderer while it animates. */
    private interface Paint {
        void triangle(Vector3 a, Vector3 b, Vector3 c, Color color);

        void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Color color);
    }

    /** The shape renderer, between its begin and end. */
    private final Paint immediate = new Paint() {
        @Override
        public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color) {
            GpuBoardOverlay.this.triangle(a, b, c, color.toFloatBits());
        }

        @Override
        public void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Color color) {
            GpuBoardOverlay.this.quad(a, b, c, d, color.toFloatBits());
        }
    };

    /** One model of vertex-coloured triangles, in parts small enough for 16-bit indices. */
    private static final class Sink implements Paint {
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

        @Override
        public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color) {
            MeshPartBuilder mesh = reserve(3);
            mesh.triangle(mesh.vertex(a, null, color, null), mesh.vertex(b, null, color, null),
                  mesh.vertex(c, null, color, null));
        }

        /** A hex filled from its centre ({@code fill[0]}) to its six corners. */
        void fan(Vector3[] fill, Color color) {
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
        public void quad(Vector3 a, Vector3 b, Vector3 c, Vector3 d, Color color) {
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
