/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview;

import static megamek.client.ui.tileset.HexTileset.HEX_H;
import static megamek.client.ui.tileset.HexTileset.HEX_W;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.InputEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;

import jakarta.annotation.Nullable;
import megamek.MMConstants;
import megamek.client.event.BoardViewEvent;
import megamek.client.event.BoardViewListener;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.tooltip.HexTooltip;
import megamek.client.ui.tileset.TilesetManager;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.util.MegaMekController;
import megamek.common.ArtilleryModifier;
import megamek.common.Configuration;
import megamek.common.ECMInfo;
import megamek.common.Hex;
import megamek.common.Player;
import megamek.common.SpecialHexDisplay;
import megamek.common.TagInfo;
import megamek.common.actions.ArtilleryAttackAction;
import megamek.common.actions.AttackAction;
import megamek.common.actions.EntityAction;
import megamek.common.actions.PhysicalAttackAction;
import megamek.common.actions.WeaponAttackAction;
import megamek.common.board.AllowedDeploymentHelper;
import megamek.common.board.Board;
import megamek.common.board.BoardHelper;
import megamek.common.board.BoardLocation;
import megamek.common.board.Coords;
import megamek.common.board.FacingOption;
import megamek.common.compute.Compute;
import megamek.common.compute.ComputeArc;
import megamek.common.compute.ComputeECM;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.EquipmentActivation;
import megamek.common.equipment.Minefield;
import megamek.common.equipment.Mounted;
import megamek.common.equipment.WeaponType;
import megamek.common.event.GameListener;
import megamek.common.event.GameListenerAdapter;
import megamek.common.event.GameNewActionEvent;
import megamek.common.event.GamePhaseChangeEvent;
import megamek.common.event.board.BoardEvent;
import megamek.common.event.board.GameBoardChangeEvent;
import megamek.common.event.board.GameBoardNewEvent;
import megamek.common.event.entity.GameEntityChangeEvent;
import megamek.common.event.entity.GameEntityNewEvent;
import megamek.common.event.entity.GameEntityRemoveEvent;
import megamek.common.game.Game;
import megamek.common.moves.MovePath;
import megamek.common.moves.MoveStep;
import megamek.common.options.OptionsConstants;
import megamek.common.preference.ClientPreferences;
import megamek.common.preference.IPreferenceChangeListener;
import megamek.common.preference.PreferenceChangeEvent;
import megamek.common.preference.PreferenceManager;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.AbstractBuildingEntity;
import megamek.common.units.CombatVehicleEscapePod;
import megamek.common.units.DemolitionCharge;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import megamek.common.units.EntityVisibilityUtils;
import megamek.common.units.IBuilding;
import megamek.common.units.Infantry;
import megamek.common.units.Targetable;
import megamek.common.util.ImageUtil;
import megamek.common.util.fileUtils.MegaMekFile;
import megamek.logging.MMLogger;
import megamek.server.props.OrbitalBombardment;

/** Client-thread presentation state shared by board renderers. Game and phase controllers own the rules and moves. */
public final class BoardClientState implements BoardGlyphContext, AutoCloseable {
    private volatile megamek.client.ui.clientGUI.boardview.gpu.GpuBoardState gpuBoardState =
          new megamek.client.ui.clientGUI.boardview.gpu.GpuBoardState();

    /** Presentation history belongs to this board session, across native/legacy view switches. */
    public megamek.client.ui.clientGUI.boardview.gpu.GpuBoardState getGpuBoardState() { return gpuBoardState; }
    public final Game game;
    private final int boardId;
    private final FovHighlightingAndDarkening fieldOfView;
    private final ClientGUI clientgui;
    private Player localPlayer;
    private final TilesetManager tileManager;
    private final Map<Font, FontMetrics> fontMetrics = new HashMap<>();
    private BoardGlyphContext projection;
    private static final GUIPreferences GUIP = GUIPreferences.getInstance();
    private static final int HEX_WC = HEX_W - HEX_W / 4;
    private static final int[] allDirections = { 0, 1, 2, 3, 4, 5 };
    private static final Font FONT_10 = new Font(MMConstants.FONT_SANS_SERIF, Font.PLAIN, 10);
    private static final Font font_note = FONT_10;
    public static final Color DEMO_CHARGE_HAZARD_COLOR = new Color(255, 213, 0);
    public static final Color ARTILLERY_DRIFT_LINE_COLOR = new Color(255, 191, 0);
    private static final Color[] HEAT_MAP_COLOR_RAMP = {
          new Color(0, 0, 128),      // navy blue - coldest
          new Color(102, 178, 255),  // light blue
          new Color(220, 220, 220),  // light gray (neutral middle)
          new Color(255, 178, 102),  // light orange
          new Color(220, 20, 60)     // crimson red - hottest
    };
    private static final int HEAT_MAP_MAX_HEAT_UNITS = 5;
    private static final float HEAT_MAP_FILL_ALPHA = 0.55f;
    private static final MMLogger LOGGER = MMLogger.create(BoardClientState.class);
    /** The units last found tagged, so the tag markers log only when they change. */
    private Set<Integer> lastTagged = Set.of();
    public static final int BOARD_HEX_CLICK = 1, BOARD_HEX_DOUBLE_CLICK = 2, BOARD_HEX_DRAG = 3, BOARD_HEX_POPUP = 4;
    final List<BoardViewListener> listeners = new ArrayList<>();
    /** EDT: the hex pick that takes this board's clicks, or null. */
    private BoardHexPick hexPick;
    private final List<TacticalMark> published = new ArrayList<>();
    private List<TacticalMark.Step> pathSteps = List.of();
    private List<TacticalMark.FlightPath> flightPath = List.of();
    private final List<TacticalMark.C3Link> c3Links = new ArrayList<>();
    private final List<TacticalMark.VtolAttack> vtolAttacks = new ArrayList<>();
    private final List<TacticalMark.FlyOver> flyOvers = new ArrayList<>();
    private final List<TacticalMark.MovementVector> movementVectors = new ArrayList<>();
    /** The attacks shown on the board, one per declared weapon or physical attack. */
    private final List<AttackAction> attacks = new ArrayList<>();
    private Coords losStart, losEnd;
    final ArrayList<Coords> strafingCoords = new ArrayList<>();
    private Coords highlightedHex;
    private Color highlightColor = Color.WHITE;
    Entity en_Deployer;
    boolean useLOSTool = true, showAllDeployment, showLobbyPlayerDeployment, chatterBoxActive, shouldIgnoreKeys;
    Coords lastCursor, firstLOS, movementTarget;
    private BoardTactical.Ruler ruler;
    List<Coords> highlightedEntityHexes = new ArrayList<>(), demolitionChargeHighlightHexes = new ArrayList<>();
    private final Set<Integer> selectedEntities = new HashSet<>(), ecmEntities = new HashSet<>();
    /** The 3D board's E(C)CM, rebuilt by {@link #updateEcmList()}. */
    private BoardElectronicWarfare electronicWarfare = BoardElectronicWarfare.EMPTY;
    private Shape[] facingPolys, movementPolys, finalFacingPolys;
    private Shape upArrow, downArrow;
    private Coords selected;
    private Coords deploymentPreview;
    private MovePath plannedMovement;
    private BoardFocus focus = new BoardFocus(0, null);
    private Runnable changed = () -> { };
    private long revision;
    private boolean closed;
    private final boolean ownsTileset;
    private Board observedBoard;
    private Consumer<Entity> entityRenderer = entity -> { };
    private Supplier<Boolean> inputEnabled = () -> true;
    private final List<Runnable> keyRegistrations = new ArrayList<>();
    private boolean movingUnits;
    /** How long the 3D view waits at most for a minefield {@link #expectMinefield} expects. */
    private static final long MINEFIELD_WAIT_MILLIS = 1500;
    private volatile ExpectedMinefield expectedMinefield;

    private record ExpectedMinefield(Coords coords, long until) { }

    public BoardClientState(Game game, MegaMekController controller, @Nullable ClientGUI gui, int boardId,
          @Nullable TilesetManager tileset) throws IOException {
        this.game = Objects.requireNonNull(game);
        this.boardId = boardId;
        clientgui = gui;
        ownsTileset = tileset == null;
        fieldOfView = new FovHighlightingAndDarkening(this);
        initPolys();
        try {
            tileManager = ownsTileset ? new TilesetManager(game) : tileset;
        } catch (IOException | RuntimeException failure) {
            fieldOfView.die();
            throw failure;
        }
        showAllDeployment = GUIP.getBoolean(GUIPreferences.SHOW_DEPLOY_ZONES_ARTY_AUTO);
        if (controller != null) {
            keyRegistrations.add(controller.registerCommandAction(KeyCommandBind.CENTER_ON_SELECTED,
                  this::shouldReceiveKeyCommands, this::centerOnSelected));
        }
        SpecialHexDisplay.Type.ARTILLERY_MISS.init();
        SpecialHexDisplay.Type.ARTILLERY_HIT.init();
        SpecialHexDisplay.Type.ARTILLERY_DRIFT.init();
        SpecialHexDisplay.Type.ARTILLERY_INCOMING.init();
        SpecialHexDisplay.Type.ARTILLERY_TARGET.init();
        SpecialHexDisplay.Type.ARTILLERY_ADJUSTED.init();
        SpecialHexDisplay.Type.ARTILLERY_AUTO_HIT.init();
        SpecialHexDisplay.Type.BOMB_MISS.init();
        SpecialHexDisplay.Type.BOMB_HIT.init();
        SpecialHexDisplay.Type.BOMB_DRIFT.init();
        SpecialHexDisplay.Type.PLAYER_NOTE.init();
        SpecialHexDisplay.Type.ORBITAL_BOMBARDMENT.init();
        SpecialHexDisplay.Type.ORBITAL_BOMBARDMENT_INCOMING.init();
        SpecialHexDisplay.Type.NUKE_HIT.init();
        SpecialHexDisplay.Type.NUKE_INCOMING.init();
        game.addGameListener(gameListener);
        GUIP.addPreferenceChangeListener(preferenceListener);
        PreferenceManager.getClientPreferences().addPreferenceChangeListener(preferenceListener);
        observedBoard = getBoard();
        if (observedBoard != null) { observedBoard.addBoardListener(boardListener); }
    }

    public Game getGame() { return game; }
    public int getBoardId() { return boardId; }
    public Board getBoard() { return game.getBoard(boardId); }
    public Entity getDisplayedEntity() { return clientgui == null ? null : clientgui.getDisplayedUnit(); }
    public Coords getSelected() { return selected; }
    public long getRevision() { return revision; }
    public FovHighlightingAndDarkening getFieldOfView() { return fieldOfView; }

    public void setSelected(Coords coords) {
        if (!Objects.equals(selected, coords)) {
            selected = coords;
            visibilityChanged();
        }
    }

    /**
     * The hex the deploying unit is previewed on (under the pointer or pinned while it is aimed), or null: in the
     * deployment phase the field of view looks from there rather than from the unit, which has no position yet.
     */
    public void setDeploymentPreview(Coords coords) {
        if (!Objects.equals(deploymentPreview, coords)) {
            deploymentPreview = coords;
            visibilityChanged();
        }
    }

    public Coords getDeploymentPreview() { return deploymentPreview; }

    /** Retains the phase controller's actual path, not a path reconstructed from rendering artifacts. */
    public void setPlannedMovement(MovePath path) {
        plannedMovement = path;
        visibilityChanged();
    }

    public MoveStep getLastMovementStep() {
        return plannedMovement == null ? null : plannedMovement.getLastStep();
    }

    public void centerOn(Coords coords, int entityId) {
        if (coords != null) {
            focus = new BoardFocus(focus.sequence() + 1, coords, entityId);
            changed.run();
        }
    }

    public boolean shouldFovHighlight() {
        return GUIPreferences.getInstance().getFovHighlight() && !game.getPhase().isReport();
    }

    public boolean shouldFovDarken() {
        return GUIPreferences.getInstance().getFovDarken() && !game.getPhase().isReport();
    }

    public void visibilityChanged() {
        fieldOfView.invalidate();
        revision++;
        changed.run();
    }

    public BoardFieldOfView captureFieldOfView(Rectangle requestedArea) {
        if (!SwingUtilities.isEventDispatchThread()) {
            throw new IllegalStateException("Field of view must be captured on the Swing event thread");
        }
        var preferences = GUIPreferences.getInstance();
        if (!shouldFovDarken() && !shouldFovHighlight()) {
            return BoardFieldOfView.EMPTY;
        }
        int width = getBoard().getWidth(), height = getBoard().getHeight();
        Rectangle area = new Rectangle(requestedArea);
        area.grow(1, 1);
        area = area.intersection(new Rectangle(0, 0, width, height));
        List<BoardFieldOfView.Hex> hexes = new ArrayList<>(Collections.nCopies(width * height, BoardFieldOfView.Hex.NONE));
        for (int x = area.x; x < area.x + area.width; x++) {
            for (int y = area.y; y < area.y + area.height; y++) {
                hexes.set(x * height + y, fieldOfView.evaluate(new Coords(x, y)));
            }
        }
        BoardFieldOfView result = new BoardFieldOfView(width, height, hexes, preferences.getFovDarkenAlpha(),
              preferences.getFovHighlightAlpha(), shouldFovDarken(), preferences.getFovGrayscale(), preferences.getFovSpottingMode());
        return result.active() ? result : BoardFieldOfView.EMPTY;
    }

    @Override
    public void close() {
        if (closed) { return; }
        closed = true;
        changed = () -> { };
        entityRenderer = entity -> { };
        projection = null;
        inputEnabled = () -> false;
        visibleArea = () -> new double[] { 0, 0, 1, 1 };
        fieldOfView.die();
        game.removeGameListener(gameListener);
        if (observedBoard != null) { observedBoard.removeBoardListener(boardListener); observedBoard = null; }
        GUIP.removePreferenceChangeListener(preferenceListener);
        PreferenceManager.getClientPreferences().removePreferenceChangeListener(preferenceListener);
        keyRegistrations.forEach(Runnable::run);
        keyRegistrations.clear();
        if (hexPick != null) { hexPick.cancel(); }
        listeners.clear();
        if (ownsTileset) { tileManager.close(); }
    }

    public ClientGUI getClientgui() { return clientgui; }
    public Player getLocalPlayer() { return localPlayer; }
    public void setLocalPlayer(Player player) { localPlayer = player; visibilityChanged(); }
    public void setLocalPlayer(int id) { setLocalPlayer(game.getPlayer(id)); }
    public Entity getSelectedEntity() { return getDisplayedEntity(); }
    public TilesetManager getTilesetManager() { return tileManager; }
    public float getScale() { return projection == null ? 1 : projection.getScale(); }
    public Dimension getHexSize() { return new Dimension((int) (HEX_W * getScale()), (int) (HEX_H * getScale())); }
    public int getVerticalOffset() { return projection == null ? 0 : projection.getVerticalOffset(); }
    public Point getHexLocation(Coords coords) {
        if (coords == null) { return null; }
        if (projection != null) { return projection.getHexLocation(coords); }
        return new Point((int) (coords.getX() * HEX_WC * getScale()),
              (int) ((coords.getY() * HEX_H + (coords.isXOdd() ? HEX_H / 2 : 0)) * getScale()));
    }
    public Point getCentreHexLocation(Coords coords) { return getCentreHexLocation(coords, false); }
    public Point getCentreHexLocation(Coords coords, boolean ignoreElevation) {
        if (projection != null) { return projection.getCentreHexLocation(coords, ignoreElevation); }
        Point point = getHexLocation(coords);
        point.translate(getHexSize().width / 2, getHexSize().height / 2);
        return point;
    }
    public Image getScaledImage(Image image, boolean cache) {
        if (projection != null) { return projection.getScaledImage(image, cache); }
        return getScale() == 1 ? image : ImageUtil.getScaledImage(image,
              Math.max(1, (int) (image.getWidth(null) * getScale())), Math.max(1, (int) (image.getHeight(null) * getScale())));
    }
    public BufferedImage createShadowMask(Image image) {
        BufferedImage mask = new BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = mask.createGraphics();
        try { graphics.drawImage(image, 0, 0, null); graphics.setComposite(AlphaComposite.SrcIn); graphics.setColor(Color.BLACK);
              graphics.fillRect(0, 0, mask.getWidth(), mask.getHeight()); } finally { graphics.dispose(); }
        return mask;
    }
    public int getDropShadowDistance() { return projection == null ? 20 : projection.getDropShadowDistance(); }
    public FontMetrics getFontMetrics(Font font) {
        return fontMetrics.computeIfAbsent(font, key -> {
            Graphics2D graphics = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
            try { return graphics.getFontMetrics(key); } finally { graphics.dispose(); }
        });
    }
    public void refreshDisplayables() { changed.run(); }
    public void repaint() { revision++; changed.run(); }
    public long getPlanarRevision() { return revision; }
    public BoardFocus getCenterRequest() { return focus; }

    /**
     * EDT: the move just sent lays a minefield in {@code coords}, a hex without one. Confirming selects the next unit
     * before the server's reveal arrives; the 3D view's camera waits up to {@link #MINEFIELD_WAIT_MILLIS} for the mine
     * to land before it frames that unit.
     */
    public void expectMinefield(@Nullable Coords coords) {
        if ((coords != null) && !game.containsMinefield(coords)) {
            expectedMinefield = new ExpectedMinefield(coords, System.currentTimeMillis() + MINEFIELD_WAIT_MILLIS);
        }
    }

    /** Any thread: the hex {@link #expectMinefield} waits for, while it still waits; null otherwise. */
    public @Nullable Coords expectedMinefield() {
        ExpectedMinefield expected = expectedMinefield;
        return ((expected != null) && (System.currentTimeMillis() < expected.until())) ? expected.coords() : null;
    }
    public void addBoardViewListener(BoardViewListener listener) { if (!listeners.contains(listener)) { listeners.add(listener); } }
    public void removeBoardViewListener(BoardViewListener listener) { listeners.remove(listener); }

    /**
     * EDT: makes {@code pick} the board's running hex pick. One pick at a time on all the client's boards, as each holds
     * the one phase display still: a running one is cancelled.
     */
    public void startHexPick(BoardHexPick pick) {
        Set<BoardClientState> boards = new LinkedHashSet<>(List.of(this));
        if (clientgui != null) { boards.addAll(clientgui.boardStates()); }
        for (BoardClientState board : boards) {
            BoardHexPick running = board.hexPick;
            board.hexPick = null;
            if ((running != null) && (running != pick)) { running.cancel(); }
        }
        hexPick = pick;
    }

    /** EDT: {@code pick} has ended; another pick that has started since stays. */
    public void endHexPick(BoardHexPick pick) {
        if (hexPick == pick) { hexPick = null; }
    }

    /** EDT: the running hex pick, or null. */
    public @Nullable BoardHexPick getHexPick() { return hexPick; }
    /** The marks handlers and dialogs published, in the order they were added. */
    public List<TacticalMark> getMarks() { return List.copyOf(published); }
    /** The planned move's shown steps: their arrows, costs and announcements. */
    public List<TacticalMark.Step> getPathSteps() { return pathSteps; }
    public List<TacticalMark.FlightPath> getFlightPath() { return flightPath; }
    public List<TacticalMark.MovementVector> getMovementVectors() { return Collections.unmodifiableList(movementVectors); }
    public List<TacticalMark.C3Link> getC3Links() { return Collections.unmodifiableList(c3Links); }
    public List<TacticalMark.VtolAttack> getVtolAttacks() { return Collections.unmodifiableList(vtolAttacks); }
    public List<TacticalMark.FlyOver> getFlyOvers() { return Collections.unmodifiableList(flyOvers); }
    public List<AttackAction> getAttacks() { return Collections.unmodifiableList(attacks); }
    public List<Coords> getStrafingCoords() { return Collections.unmodifiableList(strafingCoords); }
    public List<Coords> getHighlightedEntityHexes() { return Collections.unmodifiableList(highlightedEntityHexes); }
    public List<Coords> getDemolitionChargeHighlightHexes() {
        return Collections.unmodifiableList(demolitionChargeHighlightHexes);
    }
    /** The line-of-sight tool's ends on this board. */
    public List<TacticalMark.LosEnd> getLosEnds() {
        return Stream.of(losStart, losEnd).filter(coords -> coords != null && getBoard().contains(coords))
              .map(TacticalMark.LosEnd::new).toList();
    }
    /** Whether the board shows the units' movement vectors (advanced vector movement, Movement phase). */
    public boolean showsMovementVectors() { return game.useVectorMove() && game.getPhase().isMovement(); }
    /** Shows {@code marks} until they are removed by {@link #removeMarks} (the same instances). */
    public void addMarks(Collection<? extends TacticalMark> marks) {
        published.addAll(marks);
        repaint();
    }

    public void removeMarks(Collection<? extends TacticalMark> marks) {
        Set<TacticalMark> removed = Collections.newSetFromMap(new IdentityHashMap<>());
        removed.addAll(marks);
        published.removeIf(removed::contains);
        repaint();
    }

    public void processBoardViewEvent(BoardViewEvent event) {
        // Copy the listener list to allow concurrent modification
        for (BoardViewListener l : new ArrayList<>(listeners)) {
            switch (event.getType()) {
                case BoardViewEvent.BOARD_HEX_CLICKED:
                case BoardViewEvent.BOARD_HEX_DOUBLE_CLICKED:
                case BoardViewEvent.BOARD_HEX_DRAGGED:
                case BoardViewEvent.BOARD_HEX_POPUP:
                    l.hexMoused(event);
                    break;
                case BoardViewEvent.BOARD_HEX_CURSOR:
                    l.hexCursor(event);
                    break;
                case BoardViewEvent.BOARD_HEX_HIGHLIGHTED:
                    l.boardHexHighlighted(event);
                    break;
                case BoardViewEvent.BOARD_HEX_SELECTED:
                    l.hexSelected(event);
                    break;
                case BoardViewEvent.BOARD_FIRST_LOS_HEX:
                    l.firstLOSHex(event);
                    break;
                case BoardViewEvent.BOARD_SECOND_LOS_HEX:
                    l.secondLOSHex(event);
                    break;
                case BoardViewEvent.FINISHED_MOVING_UNITS:
                    l.finishedMovingUnits(event);
                    break;
                case BoardViewEvent.SELECT_UNIT:
                    l.unitSelected(event);
                    break;
            }
        }
    }


    /**
     * The selected deployer's border colours on {@code coords}, in painting order: yellow where it may deploy, cyan
     * where only at a higher elevation, the warning colour where the hex is deadly; empty without a deployer.
     */
    public List<Color> deploymentColors(Coords coords) {
        Board board = game.getBoard(boardId);
        if (en_Deployer == null || !board.isLegalDeployment(coords, en_Deployer)) {
            return List.of();
        }
        List<Color> colors = new ArrayList<>();
        boolean isAirDeployGround = en_Deployer.getMovementMode().isHover() || en_Deployer.getMovementMode().isVTOL();
        boolean isWiGE = en_Deployer.getMovementMode().isWiGE();
        boolean boardProhibited = en_Deployer.isBoardProhibited(board);

        if (en_Deployer.isAero()) {
            if (en_Deployer.getAltitude() > 0) {
                // Flying Aeros are always above it all
                if (!en_Deployer.isLocationProhibited(coords, boardId, board.getMaxElevation()) && !boardProhibited) {
                    colors.add(Color.yellow);
                }
            } else if (en_Deployer.getAltitude() == 0) {
                // Show prospective Altitude 1+ hexes
                if (!en_Deployer.isLocationProhibited(coords, boardId, 1) && !boardProhibited) {
                    colors.add(Color.cyan);
                }
            }
        } else if (isAirDeployGround || isWiGE) {
            // Draw hexes that are legal at a higher deployment elevation
            Hex hex = board.getHex(coords);
            // Default to Elevation 1 if ceiling + 1 <= 0.
            int maxHeight = (isWiGE) ? 1 : (hex != null) ? Math.max(hex.ceiling() + 1, 1) : 1;
            if (!en_Deployer.isLocationProhibited(coords, boardId, maxHeight) && !boardProhibited) {
                colors.add(Color.cyan);
            }
        } else if (en_Deployer instanceof AbstractBuildingEntity) {
            var deploymentHelper = new AllowedDeploymentHelper(en_Deployer, coords, board, board.getHex(coords), game);
            FacingOption facingOption = deploymentHelper.findAllowedFacings(0);
            if (facingOption != null && facingOption.hasValidFacings()) {
                // Draw hexes that're legal if we rotate
                if (!boardProhibited) {
                    colors.add(Color.yellow);
                }
            }
            return colors;
        }

        if (!en_Deployer.isLocationProhibited(BoardLocation.of(coords, boardId)) && !boardProhibited) {
            // Draw hexes that are legal at lowest deployment elevation
            colors.add(Color.yellow);
        }

        if (!en_Deployer.isLocationProhibited(BoardLocation.of(coords, boardId))
              && en_Deployer.isLocationDeadly(coords)) {
            colors.add(GUIP.getWarningColor());
        }
        return colors;
    }

    /** Whether the board shows every player's deployment area: while setting artillery hexes, or in the lobby. */
    public boolean showsAllDeployment() {
        return (game.getPhase().isSetArtilleryAutoHitHexes() && showAllDeployment)
              || (game.getPhase().isLounge() && showLobbyPlayerDeployment);
    }

    /** The width of one player's band in {@link #drawAllDeployment}; the bands nest 2 apart. */
    public int deploymentBorderWidth() {
        return 1 + 10 / game.getNoOfPlayers();
    }

    /** The players whose deployment areas {@link #drawAllDeployment} shows, in their band order. */
    public List<Player> deploymentPlayers() {
        List<Player> players = game.getPlayersList();
        final var gameOptions = game.getOptions();

        if (gameOptions.booleanOption(OptionsConstants.BASE_SET_PLAYER_DEPLOYMENT_TO_PLAYER_0)) {
            players = players.stream()
                  .filter(player -> player.isBot() || player.getId() == 0)
                  .collect(Collectors.toList());
        }

        if (game.getPhase().isLounge()
              && !localPlayer.isGameMaster()
              && (gameOptions.booleanOption(OptionsConstants.BASE_BLIND_DROP) || gameOptions.booleanOption(
              OptionsConstants.BASE_REAL_BLIND_DROP))) {
            players = players.stream().filter(player -> !player.isEnemyOf(localPlayer)).collect(Collectors.toList());
        }
        return players;
    }

    public void drawHexBorder(Graphics2D graphics2D, Color color, double padding, double lineWidth) {
        drawHexBorder(graphics2D, new Point(0, 0), color, padding, lineWidth);
    }

    public void drawHexBorder(Graphics2D graphics2D, Point point, Color col, double pad, double lineWidth) {
        graphics2D.setColor(col);
        graphics2D.fill(AffineTransform.getTranslateInstance(point.x, point.y)
              .createTransformedShape(AffineTransform.getScaleInstance(getScale(), getScale())
                    .createTransformedShape(HexDrawUtilities.getHexFullBorderArea(lineWidth, pad))));
    }

    public void drawHexBorder(Graphics2D graphics2D, Point point, Color color) {
        drawHexBorder(graphics2D, point, color, 0, 1);
    }

    public Mounted<?> getSelectedArtilleryWeapon() {
        // We don't want to display artillery auto-hit/adjusted fire hexes during the ArtyAutoHitHexes phase. These
        // could be displayed if the player uses the /reset command in some situations
        if (game.getPhase().isSetArtilleryAutoHitHexes()) {
            return null;
        }

        Mounted<?> selectedWeapon = selectedWeapon();

        if ((getSelectedEntity() == null) || (selectedWeapon == null)) {
            return null;
        }

        if (!getSelectedEntity().getOwner().equals(getLocalPlayer())) {
            return null; // Not my business to see this
        }

        if (getSelectedEntity().getEquipmentNum(selectedWeapon) == -1) {
            return null; // inconsistent state - weapon not on entity
        }

        if (!((selectedWeapon.getType() instanceof WeaponType) && selectedWeapon.getType()
              .hasFlag(WeaponType.F_ARTILLERY))) {
            return null; // not artillery
        }

        // otherwise, a weapon is selected, and it is artillery
        return selectedWeapon;
    }

    @Nullable
    public Mounted<?> selectedWeapon() {
        return (clientgui != null) ? clientgui.getDisplayedWeapon().orElse(null) : null;
    }

    public List<BoardMarker> artilleryMarkers() {
        List<BoardMarker> result = new ArrayList<>();
        for (Enumeration<ArtilleryAttackAction> attacks = game.getArtilleryAttacks(); attacks.hasMoreElements();) {
            Targetable target = attacks.nextElement().getTarget(game);
            if (isOnThisBord(target)) {
                result.add(boardMarker(BoardMarker.Kind.ARTILLERY_INCOMING, target.getPosition(), ""));
            }
        }
        Mounted<?> weapon = getSelectedArtilleryWeapon();
        if (weapon != null) {
            for (ArtilleryModifier modifier : Objects.requireNonNull(getSelectedEntity()).aTracker.getWeaponModifiers(weapon)) {
                boolean automatic = modifier.getModifier() == TargetRoll.AUTOMATIC_SUCCESS;
                result.add(boardMarker(automatic ? BoardMarker.Kind.ARTILLERY_AUTO_HIT : BoardMarker.Kind.ARTILLERY_ADJUSTED,
                      modifier.getCoords(), automatic ? "" : Integer.toString(modifier.getModifier())));
            }
        }
        return result;
    }

    public List<BoardMarker> minefieldMarkers() {
        List<BoardMarker> result = new ArrayList<>();
        for (Enumeration<Coords> mined = game.getMinedCoords(); mined.hasMoreElements();) {
            Coords coords = mined.nextElement();
            if (!getBoard().contains(coords)) {
                continue;
            }
            String label = "";
            if (game.getNbrMinefields(coords) > 1) {
                label = Messages.getString("BoardView1.Multiple");
            } else if (game.getNbrMinefields(coords) == 1) {
                Minefield minefield = game.getMinefields(coords).getFirst();
                label = switch (minefield.getType()) {
                    case Minefield.TYPE_CONVENTIONAL -> Messages.getString("BoardView1.Conventional") + minefield.getDensity() + ")";
                    case Minefield.TYPE_INFERNO -> Messages.getString("BoardView1.Inferno") + minefield.getDensity() + ")";
                    case Minefield.TYPE_ACTIVE -> Messages.getString("BoardView1.Active") + minefield.getDensity() + ")";
                    case Minefield.TYPE_COMMAND_DETONATED -> Messages.getString("BoardView1.Command-") + "\n"
                          + Messages.getString("BoardView1.detonated") + minefield.getDensity() + ")";
                    case Minefield.TYPE_VIBRABOMB -> Messages.getString("BoardView1.Vibrabomb")
                          + (localPlayer != null && minefield.getPlayerId() == localPlayer.getId()
                                ? "\n(" + minefield.getSetting() + ")" : "");
                    case Minefield.TYPE_TRIPWIRE -> Messages.getString("BoardView1.Tripwire");
                    case Minefield.TYPE_PITFALL -> Messages.getString("BoardView1.Pitfall");
                    default -> "";
                };
            }
            BoardMarker marker = boardMarker(BoardMarker.Kind.MINEFIELD, coords, label);
            result.add(new BoardMarker(marker.kind(), coords, marker.elevation(), marker.rgb(), label,
                  minefieldDensity(coords)));
        }
        return result;
    }

    /** The combined density of the minefields in the hex, which sets how many mines the 3D board draws there. */
    private int minefieldDensity(Coords coords) {
        int density = 0;
        for (Minefield minefield : game.getMinefields(coords)) {
            density += minefield.getDensity();
        }
        return density;
    }

    /**
     * A marker on every unit a TAG has hit this round that the local player can see, where it stands now. The tags
     * arrive at the end of the Off-board phase and are cleared at the next round's Initiative, so the marker lasts
     * through the Firing phase, when homing and semi-guided rounds use it.
     */
    public List<BoardMarker> tagMarkers() {
        List<BoardMarker> result = new ArrayList<>();
        Set<Integer> tagged = new HashSet<>();
        for (TagInfo tag : game.getTagInfo()) {
            boolean isUnitTag = !tag.missed && (tag.targetType == Targetable.TYPE_ENTITY) && (tag.target != null);
            Entity unit = isUnitTag ? game.getEntity(tag.target.getId()) : null;
            if ((unit == null) || !tagged.add(unit.getId()) || !isShownTagged(unit)) {
                continue;
            }
            result.add(boardMarker(BoardMarker.Kind.TAGGED, unit.getPosition(), ""));
        }
        if (!tagged.equals(lastTagged)) {
            lastTagged = tagged;
            LOGGER.debug("[TAG] tagged units this round: {}, {} shown on this board", tagged, result.size());
        }
        return result;
    }

    /** Whether a tagged unit's marker belongs on this board: on it, placed, and seen by the local player. */
    private boolean isShownTagged(Entity unit) {
        boolean isPlaced = (unit.getPosition() != null) && (unit.getBoardId() == boardId)
              && getBoard().contains(unit.getPosition());
        return isPlaced && EntityVisibilityUtils.detectedOrHasVisual(localPlayer, game, unit);
    }

    public List<BoardMarker> demolitionMarkers() {
        List<BoardMarker> result = new ArrayList<>();
        if (localPlayer != null) {
            for (IBuilding building : getBoard().getBuildingsVector()) {
                for (DemolitionCharge charge : building.getDemolitionCharges()) {
                    if (charge.playerId == localPlayer.getId() && getBoard().contains(charge.pos)) {
                        result.add(boardMarker(BoardMarker.Kind.DEMOLITION_CHARGE, charge.pos,
                              GUIP.getDemolitionChargeColor().getRGB(),
                              Messages.getString("BoardView1.demoChargeSet", charge.damage)));
                    }
                }
            }
        }
        return result;
    }

    /** The font of the heat map's turn label. */
    public static Font heatMapLabelFont() { return font_note; }

    /** The one turn label for a hex's heat-map markers, their distinct values merged; null for none. */
    public String heatMapTurnLabel(Collection<SpecialHexDisplay> heatMapMarkers) {
        SortedSet<Integer> firingCountdowns = new TreeSet<>();
        SortedSet<Integer> predictedTurns = new TreeSet<>();
        for (SpecialHexDisplay marker : heatMapMarkers) {
            String info = marker.getInfo();
            if ((info == null) || !info.startsWith(SpecialHexDisplay.HEAT_MAP_PREFIX)) {
                continue;
            }
            // Control token is "<turn-or-countdown>:<heat>:<kind>".
            String[] fields = heatMapToken(info).split(":");
            if (fields.length == 0) {
                continue;
            }
            try {
                int value = Integer.parseInt(fields[0]);
                if ((fields.length >= 3) && SpecialHexDisplay.HEAT_MAP_KIND_FIRING.equals(fields[2])) {
                    firingCountdowns.add(value);
                } else {
                    predictedTurns.add(value);
                }
            } catch (NumberFormatException ignored) {
                // skip a marker whose turn value is not numeric
            }
        }

        String label;
        if (!firingCountdowns.isEmpty()) {
            // A firing marker's countdown wins over a predicted label; merge distinct countdowns with '/'.
            if ((firingCountdowns.size() == 1) && (firingCountdowns.first() == 0)) {
                label = Messages.getString("BoardView.artillery.splash");
            } else {
                label = Messages.getString("BoardView.artillery.firingCountdown", joinValues(firingCountdowns));
            }
        } else if (!predictedTurns.isEmpty()) {
            label = Messages.getString("BoardView.artillery.predictedTurns", joinValues(predictedTurns));
        } else {
            return null;
        }
        return label;
    }

    public String joinValues(Collection<Integer> values) {
        StringBuilder joined = new StringBuilder();
        for (Integer value : values) {
            if (joined.length() > 0) {
                joined.append('/');
            }
            joined.append(value);
        }
        return joined.toString();
    }

    public String heatMapToken(String info) {
        int prefixLength = SpecialHexDisplay.HEAT_MAP_PREFIX.length();
        int space = info.indexOf(' ', prefixLength);
        return (space > prefixLength) ? info.substring(prefixLength, space) : info.substring(prefixLength);
    }

    public boolean isHeatMapMarker(SpecialHexDisplay specialHexDisplay) {
        String info = specialHexDisplay.getInfo();
        return (info != null) && info.startsWith(SpecialHexDisplay.HEAT_MAP_PREFIX);
    }

    public boolean isPredictedHeatMapMarker(SpecialHexDisplay specialHexDisplay) {
        String info = specialHexDisplay.getInfo();
        if ((info == null) || !info.startsWith(SpecialHexDisplay.HEAT_MAP_PREFIX)) {
            return false;
        }
        String[] fields = heatMapToken(info).split(":");
        return (fields.length >= 3) && SpecialHexDisplay.HEAT_MAP_KIND_PREDICTED.equals(fields[2]);
    }

    public int heatMapHeatUnits(String info) {
        String[] fields = heatMapToken(info).split(":");
        if (fields.length >= 2) {
            try {
                return Integer.parseInt(fields[1]);
            } catch (NumberFormatException ignored) {
                return 1;
            }
        }
        return 1;
    }

    public Color heatMapDivergingColor(int heatUnits) {
        float normalized = (float) (heatUnits - 1) / (HEAT_MAP_MAX_HEAT_UNITS - 1);
        normalized = Math.max(0.0f, Math.min(1.0f, normalized));
        float scaledPosition = normalized * (HEAT_MAP_COLOR_RAMP.length - 1);
        int lowerStop = (int) Math.floor(scaledPosition);
        int upperStop = Math.min(lowerStop + 1, HEAT_MAP_COLOR_RAMP.length - 1);
        float fraction = scaledPosition - lowerStop;
        Color from = HEAT_MAP_COLOR_RAMP[lowerStop];
        Color to = HEAT_MAP_COLOR_RAMP[upperStop];
        int red = Math.round(from.getRed() + (fraction * (to.getRed() - from.getRed())));
        int green = Math.round(from.getGreen() + (fraction * (to.getGreen() - from.getGreen())));
        int blue = Math.round(from.getBlue() + (fraction * (to.getBlue() - from.getBlue())));
        return new Color(red, green, blue);
    }

    /** A predicted-position heat-map marker's translucent hex fill, cold to hot by its heat units. */
    public Color heatMapFill(SpecialHexDisplay specialHexDisplay) {
        Color heat = heatMapDivergingColor(heatMapHeatUnits(specialHexDisplay.getInfo()));
        return new Color(heat.getRed(), heat.getGreen(), heat.getBlue(), Math.round(255 * HEAT_MAP_FILL_ALPHA));
    }

    public void drawRuler(Coords startCoords, Coords endCoords, Color startColor, Color endColor) {
        drawRuler(startCoords == null ? null : new BoardTactical.Ruler(startCoords, endCoords,
              getBoard().getHex(startCoords).getLevel() + 1,
              endCoords == null ? 0 : getBoard().getHex(endCoords).getLevel() + 1,
              null, null, startColor.getRGB(), endColor.getRGB()));
    }

    public void drawRuler(BoardTactical.Ruler measurement) {
        ruler = measurement;
        repaint();
    }

    public BoardTactical.Ruler getRuler() {
        return ruler;
    }

    public Coords getRulerStart() {
        return ruler == null ? null : ruler.start();
    }

    public Coords getRulerEnd() {
        return ruler == null ? null : ruler.end();
    }

    public void drawMovementData(Entity entity, MovePath movePath) {
        MoveStep previousStep = null;

        clearMovementData();
        setPlannedMovement(movePath);

        // Nothing to do if we don't have a MovePath
        if (movePath == null) {
            movementTarget = null;
            return;
        }
        // need to update the movement sprites based on the move path for this entity only way to do this is to clear
        // and refresh (seems wasteful)

        // first get the color for the vector
        Color color = Color.blue;
        if (movePath.getLastStep() != null) {
            color = switch (movePath.getLastStep().getMovementType(true)) {
                case MOVE_RUN, MOVE_VTOL_RUN, MOVE_OVER_THRUST -> GUIP.getMoveRunColor();
                case MOVE_SPRINT, MOVE_VTOL_SPRINT -> GUIP.getMoveSprintColor();
                case MOVE_JUMP -> GUIP.getMoveJumpColor();
                case MOVE_ILLEGAL -> GUIP.getMoveIllegalColor();
                default -> GUIP.getMoveDefaultColor();
            };
            movementTarget = movePath.getLastStep().getPosition();
        } else {
            movementTarget = null;
        }

        refreshMoveVectors(entity, movePath, color);

        List<TacticalMark.Step> steps = new ArrayList<>();
        for (ListIterator<MoveStep> i = movePath.getSteps();
              i.hasNext(); ) {
            final MoveStep step = i.next();
            boolean replacesPrevious = (step.getType() == MoveStepType.UP)
                  || (step.getType() == MoveStepType.DOWN)
                  || (step.getType() == MoveStepType.ACC)
                  || (step.getType() == MoveStepType.DEC)
                  || (step.getType() == MoveStepType.ACCELERATION)
                  || (step.getType() == MoveStepType.DECELERATION)
                  // for advanced movement, we always need to hide prior because costs will overlap, and we only
                  // want the current facing
                  || game.useVectorMove()
                  // A LAM converting from AirMek to Biped uses two convert steps, and we only want to
                  // show the last.
                  || ((previousStep != null) && (step.getType() == MoveStepType.CONVERT_MODE)
                  && (previousStep.getType() == MoveStepType.CONVERT_MODE))
                  || step.getType() == MoveStepType.BOOTLEGGER;
            if ((previousStep != null) && replacesPrevious) {
                // Drop the previous step's mark so that this one is drawn in its place without overlap.
                steps.removeLast();
            }
            steps.add(new TacticalMark.Step(step, movePath.isEndStep(step)));
            previousStep = step;
        }
        setPath(steps, flightPath(movePath));
        repaint();
    }

    /** The planned move's marks. */
    private void setPath(List<TacticalMark.Step> steps, List<TacticalMark.FlightPath> flight) {
        pathSteps = List.copyOf(steps);
        flightPath = List.copyOf(flight);
    }

    /** The flight path indicators of the remaining aerodyne velocity; none in vector movement or an illegal move. */
    private List<TacticalMark.FlightPath> flightPath(MovePath movePath) {
        List<TacticalMark.FlightPath> result = new ArrayList<>();
        // Don't attempt displaying Flight Path Indicators if using advanced aero movement.
        if (game.useVectorMove()) {
            return result;
        }

        // Don't calculate any kind of flight path indicators if the move is not legal.
        if (movePath.getLastStepMovementType() == EntityMovementType.MOVE_ILLEGAL) {
            return result;
        }

        // If the unit has remaining aerodyne velocity display the flight path indicators for remaining velocity.
        if ((movePath.getFinalVelocityLeft() > 0) && !movePath.nextForwardStepOffBoard()) {
            List<MoveStep> fpiSteps = new ArrayList<>();

            // Cloning the current movement path because we don't want to change its state.
            MovePath fpiPath = movePath.clone();

            // While velocity remains, add a forward step to the cloned movement path.
            while (fpiPath.getFinalVelocityLeft() > 0) {
                fpiPath.addStep(MoveStepType.FORWARDS);
                fpiSteps.add(fpiPath.getLastStep());

                // short circuit the flight path indicator if we are off the board.
                if (fpiPath.nextForwardStepOffBoard()) {
                    break;
                }
            }

            // For each hex in the entities forward trajectory, add a flight turn indicator.
            for (MoveStep moveStep : fpiSteps) {
                result.add(new TacticalMark.FlightPath(fpiSteps, fpiSteps.indexOf(moveStep), fpiPath.isEndStep(moveStep)));
            }
        }
        return result;
    }

    public void clearMovementData() {
        setPlannedMovement(null);
        setPath(List.of(), List.of());
        movementTarget = null;
        visibilityChanged();
        repaint();
        refreshMoveVectors();
    }

    public void addStrafingCoords(Coords coords) {
        strafingCoords.add(coords);
        repaint();
    }

    public void setStrafingCoords(Collection<Coords> coords) {
        strafingCoords.clear();
        strafingCoords.addAll(coords);
        repaint();
    }

    public void clearStrafingCoords() {
        strafingCoords.clear();
        repaint();
    }

    public Shape[] getFacingPolys() {
        return facingPolys;
    }

    public Shape[] getMovementPolys() {
        return movementPolys;
    }

    public Shape getUpArrow() {
        return upArrow;
    }

    public Shape getDownArrow() {
        return downArrow;
    }

    public void markDeploymentHexesFor(Entity ce) {
        en_Deployer = ce;
        repaint();
    }

    public Entity getDeployingEntity() {
        return en_Deployer;
    }

    public void addFlyOverPath(Entity entity) {
        if (entity.getPosition() == null) {
            return;
        }

        if (entity.isMakingVTOLGroundAttack()) {
            var attack = new TacticalMark.VtolAttack(entity);
            vtolAttacks.add(attack);
        }
        flyOvers.add(new TacticalMark.FlyOver(entity));
    }

    public ArrayList<Entity> getEntitiesFlyingOver(Coords coords) {
        ArrayList<Entity> entities = new ArrayList<>();
        for (TacticalMark.FlyOver flyOver : flyOvers) {
            // Space borne units shouldn't count here. They show up incorrectly in the firing display when sensors
            // are in use.
            if (flyOver.entity().getPassedThrough().contains(coords) && !flyOver.entity().isSpaceborne()) {
                entities.add(flyOver.entity());
            }
        }
        return entities;
    }

    public void addC3Link(Entity entity) {
        if (entity.getPosition() == null) {
            return;
        }

        if (entity.hasC3i()) {
            for (Entity entity1 : game.getEntitiesVector()) {
                if (entity1.getPosition() == null) {
                    return;
                }

                if (entity.onSameC3NetworkAs(entity1) && !entity1.equals(entity) && !ComputeECM.isAffectedByECM(entity,
                      entity.getPosition(),
                      entity1.getPosition())) {
                    addC3(entity, entity1);
                }
            }
        } else if (entity.hasNavalC3()) {
            for (Entity entity1 : game.getEntitiesVector()) {
                if (entity1.getPosition() == null) {
                    return;
                }

                if (entity.onSameC3NetworkAs(entity1) && !entity1.equals(entity)) {
                    addC3(entity, entity1);
                }
            }
        } else if (entity.hasNovaCEWS()) {
            // WOR Nova CEWS
            for (Entity entity1 : game.getEntitiesVector()) {
                if (entity1.getPosition() == null) {
                    return;
                }
                ECMInfo ecmInfo = ComputeECM.getECMEffects(entity,
                      entity.getPosition(),
                      entity1.getPosition(),
                      true,
                      null);
                if (entity.onSameC3NetworkAs(entity1)
                      && !entity1.equals(entity)
                      && (ecmInfo != null)
                      && !ecmInfo.isNovaECM()) {
                    addC3(entity, entity1);
                }
            }
        } else if (entity.getC3Master() != null) {
            Entity eMaster = entity.getC3Master();
            if (eMaster.getPosition() == null) {
                return;
            }

            // A unit whose C3 gear is switched off is not on the network, so neither end draws a link. The
            // non-hierarchic branches above get this from onSameC3NetworkAs(); the hierarchic branch does not
            // consult it, so the same check is applied here. Network wiring is left intact, so the links come
            // back when the gear is switched on again.
            if (EquipmentActivation.isC3SwitchedOff(entity) || EquipmentActivation.isC3SwitchedOff(eMaster)) {
                return;
            }

            // ECM cuts off the network
            boolean blocked;

            if (entity.hasBoostedC3() && eMaster.hasBoostedC3()) {
                blocked = ComputeECM.isAffectedByAngelECM(entity, entity.getPosition(), eMaster.getPosition())
                      || ComputeECM.isAffectedByAngelECM(eMaster, eMaster.getPosition(), eMaster.getPosition());
            } else {
                blocked = ComputeECM.isAffectedByECM(entity, entity.getPosition(), eMaster.getPosition())
                      || ComputeECM.isAffectedByECM(eMaster, eMaster.getPosition(), eMaster.getPosition());
            }

            if (!blocked) {
                addC3(entity, entity.getC3Master());
            }
        }
    }

    private void addC3(Entity entity, Entity master) {
        c3Links.add(new TacticalMark.C3Link(entity, master));
    }

    public void addAttack(AttackAction attackAction) {
        // Don't make sprites for unknown entities and sensor returns
        // cross-board attacks don't get attack arrows (for now, must possibly allow some A2G, O2G, A2A attacks later
        // when target/attacker hexes are not really but effectively on the same board)
        Entity weaponEntity = game.getEntity(attackAction.getEntityId());
        if (weaponEntity == null) {
            return;
        }
        Entity attacker = weaponEntity.getAttackingEntity();
        Targetable target = game.getTarget(attackAction.getTargetType(), attackAction.getTargetId());
        if ((attacker == null)
              || (target == null)
              || (target.getTargetType() == Targetable.TYPE_I_NARC_POD)
              || (target.getPosition() == null)
              || (attacker.getPosition() == null)
              || !game.onTheSameBoard(attacker, target)
              || !isOnThisBord(target)) {
            return;
        }
        if (EntityVisibilityUtils.onlyDetectedBySensors(getLocalPlayer(), attacker)) {
            return;
        }

        if (attackAction instanceof WeaponAttackAction && target.getTargetType() == Targetable.TYPE_HEX_ARTILLERY) {
            if (weaponEntity.getOwner().isEnemyOf(getLocalPlayer())) {
                return;
            }
        }
        attacks.add(attackAction);
        repaint();
    }

    public synchronized void removeAttacksFor(@Nullable Entity entity) {
        if (entity == null) {
            return;
        }

        int entityId = entity.getId();
        attacks.removeIf(attack -> attack.getEntityId() == entityId);
        repaint();
    }

    public void refreshAttacks() {
        clearAllAttacks();
        for (Enumeration<EntityAction> i = game.getActions();
              i.hasMoreElements(); ) {
            EntityAction entityAction = i.nextElement();
            if (entityAction instanceof AttackAction attackAction) {
                addAttack(attackAction);
            }
        }

        for (Enumeration<AttackAction> i = game.getDisplacementAttacks();
             i.hasMoreElements(); ) {
            AttackAction attackAction = i.nextElement();
            if (attackAction instanceof PhysicalAttackAction physicalAttackAction) {
                addAttack(physicalAttackAction);
            }
        }
        repaint();
    }

    public void refreshMoveVectors() {
        clearAllMoveVectors();
        if (game.useVectorMove()) {
            for (Entity entity : game.getEntitiesVector()) {
                if (entity.getPosition() != null) {
                    addMovementVector(entity, entity.getVectors());
                }
            }
        }
    }

    public void refreshMoveVectors(Entity entity, MovePath movePath, Color color) {
        clearAllMoveVectors();
        if (game.useVectorMove()) {
            // same as normal but when I find the active entity I used the MovePath to get vector
            for (Entity entity1 : game.getEntitiesVector()) {
                if (entity1.getPosition() != null) {
                    boolean planned = (entity != null) && (entity1.getId() == entity.getId());
                    addMovementVector(entity1, planned ? movePath.getFinalVectors() : entity1.getVectors());
                }
            }
        }
    }

    private void addMovementVector(Entity entity, int[] vectors) {
        var vector = TacticalMark.MovementVector.of(entity, vectors, game.getBoard(), GUIP.getAttackArrowTransparency());
        movementVectors.add(vector);
    }

    public void clearC3Networks() {
        c3Links.clear();
    }

    public void clearFlyOverPaths() {
        vtolAttacks.clear();
        flyOvers.clear();
    }

    public void clearAllAttacks() {
        attacks.clear();
    }

    public void clearAllMoveVectors() {
        movementVectors.clear();
    }

    /** The line-of-sight tool's endpoints on this board. */
    private void setLosEnds(Coords start, Coords end) {
        losStart = start;
        losEnd = end;
        repaint();
    }

    public void firstLOSHex(Coords coords) {
        if (useLOSTool) {
            setLosEnds(coords, null);
        }
    }

    public void secondLOSHex(Coords targetCoords, Coords attackerCoords) {
        if (useLOSTool) {
            setLosEnds(losStart, targetCoords);
            // The ruler (RulerModel) measures on the BOARD_SECOND_LOS_HEX event fired by checkLOS()
        }
    }

    public void initPolys() {
        AffineTransform facingRotate = new AffineTransform();

        // facing polygons
        Polygon facingPolyTmp = new Polygon();
        facingPolyTmp.addPoint(41, 3);
        facingPolyTmp.addPoint(35, 9);
        facingPolyTmp.addPoint(41, 7);
        facingPolyTmp.addPoint(42, 7);
        facingPolyTmp.addPoint(48, 9);
        facingPolyTmp.addPoint(42, 3);

        // create the rotated shapes
        facingPolys = new Shape[8];
        for (int direction : allDirections) {
            facingPolys[direction] = facingRotate.createTransformedShape(facingPolyTmp);
            facingRotate.rotate(Math.toRadians(60), HEX_W / 2.0f, HEX_H / 2.0f);
        }

        // final facing polygons
        Polygon finalFacingPolyTmp = new Polygon();
        finalFacingPolyTmp.addPoint(41, 3);
        finalFacingPolyTmp.addPoint(21, 18);
        finalFacingPolyTmp.addPoint(41, 14);
        finalFacingPolyTmp.addPoint(42, 14);
        finalFacingPolyTmp.addPoint(61, 18);
        finalFacingPolyTmp.addPoint(42, 3);

        // create the rotated shapes
        facingRotate.setToIdentity();
        finalFacingPolys = new Shape[8];
        for (int direction : allDirections) {
            finalFacingPolys[direction] = facingRotate.createTransformedShape(finalFacingPolyTmp);
            facingRotate.rotate(Math.toRadians(60), HEX_W / 2.0f, HEX_H / 2.0f);
        }

        // movement polygons
        Polygon movementPolyTmp = getMovementPolyTmp();

        // create the rotated shapes
        facingRotate.setToIdentity();
        movementPolys = new Shape[8];
        for (int direction : allDirections) {
            movementPolys[direction] = facingRotate.createTransformedShape(movementPolyTmp);
            facingRotate.rotate(Math.toRadians(60), HEX_W / 2.0f, HEX_H / 2.0f);
        }

        // Up and Down Arrows
        facingRotate.setToIdentity();
        facingRotate.translate(0, -31);
        upArrow = facingRotate.createTransformedShape(movementPolyTmp);

        facingRotate.setToIdentity();
        facingRotate.rotate(Math.toRadians(180), HEX_W / 2.0f, HEX_H / 2.0f);
        facingRotate.translate(0, -31);
        downArrow = facingRotate.createTransformedShape(movementPolyTmp);
    }

    public static Polygon getMovementPolyTmp() {
        Polygon movementPolyTmp = new Polygon();
        movementPolyTmp.addPoint(47, 67);
        movementPolyTmp.addPoint(48, 66);
        movementPolyTmp.addPoint(42, 62);
        movementPolyTmp.addPoint(41, 62);
        movementPolyTmp.addPoint(35, 66);
        movementPolyTmp.addPoint(36, 67);

        movementPolyTmp.addPoint(47, 67);
        movementPolyTmp.addPoint(45, 68);
        movementPolyTmp.addPoint(38, 68);
        movementPolyTmp.addPoint(38, 69);
        movementPolyTmp.addPoint(45, 69);
        movementPolyTmp.addPoint(45, 68);

        movementPolyTmp.addPoint(45, 70);
        movementPolyTmp.addPoint(38, 70);
        movementPolyTmp.addPoint(38, 71);
        movementPolyTmp.addPoint(45, 71);
        movementPolyTmp.addPoint(45, 68);
        return movementPolyTmp;
    }

    public void setLastCursor(Coords lastCursor) {
        this.lastCursor = lastCursor;
    }

    public Coords getLastCursor() {
        return lastCursor;
    }

    public void setFirstLOS(Coords firstLOS) {
        this.firstLOS = firstLOS;
    }

    public Coords getFirstLOS() {
        return firstLOS;
    }

    public void select(Coords coords) {
        if ((coords == null) || game.getBoard(boardId).contains(coords)) {
            selectForInspection(coords);
            processBoardViewEvent(new BoardViewEvent(this, coords, BoardViewEvent.BOARD_HEX_SELECTED, 0));
        }
    }

    public void selectForInspection(Coords coords) {
        if ((coords == null) || game.getBoard(boardId).contains(coords)) {
            setSelected(coords);
            setLosEnds(null, null);
        }
    }

    public void select(int x, int y) {
        select(new Coords(x, y));
    }

    public void highlight(Coords coords) {
        if ((coords == null) || game.getBoard(boardId).contains(coords)) {
            highlightedHex = coords;
            setLosEnds(null, null);
            processBoardViewEvent(new BoardViewEvent(this, coords, BoardViewEvent.BOARD_HEX_HIGHLIGHTED, 0));
        }
    }

    public void setHighlightColor(Color color) {
        highlightColor = color;
        repaint();
    }

    public @Nullable Coords getHighlightedHex() { return highlightedHex; }

    public Color getHighlightColor() { return highlightColor; }

    public void highlight(int x, int y) {
        highlight(new Coords(x, y));
    }

    public void setHighlightedEntityHexes(List<Coords> hexes) {
        highlightedEntityHexes = new ArrayList<>(hexes);
        repaint();
    }

    public void setDemolitionChargeHighlightHexes(List<Coords> hexes) {
        demolitionChargeHighlightHexes = new ArrayList<>(hexes);
        repaint();
    }

    public void cursor(Coords coords) {
        if ((coords == null) || game.getBoard(boardId).contains(coords)) {
            if ((getLastCursor() == null) || (coords == null) || !coords.equals(getLastCursor())) {
                setLastCursor(coords);
                setLosEnds(null, null);
                processBoardViewEvent(new BoardViewEvent(this, coords, BoardViewEvent.BOARD_HEX_CURSOR, 0));
            } else {
                setLastCursor(coords);
            }
        }
    }

    public void cursor(int x, int y) {
        cursor(new Coords(x, y));
    }

    public void checkLOS(Coords c) {
        if ((c == null) || game.getBoard(boardId).contains(c)) {
            if (getFirstLOS() == null) {
                setFirstLOS(c);
                firstLOSHex(c);
                processBoardViewEvent(new BoardViewEvent(this, c, BoardViewEvent.BOARD_FIRST_LOS_HEX, 0));
            } else {
                secondLOSHex(c, getFirstLOS());
                processBoardViewEvent(new BoardViewEvent(this, c, BoardViewEvent.BOARD_SECOND_LOS_HEX, 0));
                setFirstLOS(null);
            }
        }
    }

    public void mouseAction(int x, int y, int mouseActionType, int modifiers, int mouseButton) {
        if (game.getBoard(boardId).contains(x, y)) {
            Coords coords = new Coords(x, y);
            switch (mouseActionType) {
                case BOARD_HEX_CLICK:
                    if ((modifiers & InputEvent.CTRL_DOWN_MASK) != 0) {
                        checkLOS(coords);
                    } else {
                        processBoardViewEvent(new BoardViewEvent(this,
                              coords,
                              BoardViewEvent.BOARD_HEX_CLICKED,
                              modifiers,
                              mouseButton));
                    }
                    break;
                case BOARD_HEX_DOUBLE_CLICK:
                    processBoardViewEvent(new BoardViewEvent(this,
                          coords,
                          BoardViewEvent.BOARD_HEX_DOUBLE_CLICKED,
                          modifiers,
                          mouseButton));
                    break;
                case BOARD_HEX_DRAG:
                    processBoardViewEvent(new BoardViewEvent(this,
                          coords,
                          BoardViewEvent.BOARD_HEX_DRAGGED,
                          modifiers,
                          mouseButton));
                    break;
                case BOARD_HEX_POPUP:
                    processBoardViewEvent(new BoardViewEvent(this,
                          coords,
                          BoardViewEvent.BOARD_HEX_POPUP,
                          modifiers,
                          mouseButton));
                    break;
            }
        }
    }

    public void mouseAction(Coords coords, int eventType, int modifiers, int mouseButton) {
        mouseAction(coords.getX(), coords.getY(), eventType, modifiers, mouseButton);
    }

    public boolean getChatterBoxActive() {
        return chatterBoxActive;
    }

    public void setChatterBoxActive(boolean chatterBoxActive) {
        this.chatterBoxActive = chatterBoxActive;
    }

    public void setShouldIgnoreKeys(boolean shouldIgnoreKeys) {
        this.shouldIgnoreKeys = shouldIgnoreKeys;
    }

    /**
     * The 3D board's lines from each hex an artillery round or a bomb missed to where it came down, under the same
     * conditions the flat board draws them: the drift arrows option is on and the miss is one this player sees now.
     */
    public List<BoardMarker> artilleryDriftMarkers() {
        Board board = game.getBoard(boardId);
        if (!GUIP.getShowArtilleryDriftArrows() || (board == null)) {
            return List.of();
        }
        List<BoardMarker> result = new ArrayList<>();
        board.getSpecialHexDisplayTable().forEach((aimed, displays) -> {
            for (SpecialHexDisplay display : displays) {
                Coords landing = display.getDriftHex();
                boolean isMiss = (display.getType() == SpecialHexDisplay.Type.ARTILLERY_MISS)
                      || (display.getType() == SpecialHexDisplay.Type.BOMB_MISS);
                boolean isShownNow = display.drawNow(game.getPhase(), game.getRoundCount(), getLocalPlayer(), GUIP);
                if (isMiss && (landing != null) && isShownNow) {
                    Hex hex = board.getHex(aimed);
                    result.add(new BoardMarker(BoardMarker.Kind.ARTILLERY_DRIFT, aimed, hex == null ? 0 : hex.ceiling(),
                          BoardMarker.Kind.ARTILLERY_DRIFT.rgb(), "", 0, landing));
                }
            }
        });
        return result;
    }

    public BoardMarker boardMarker(BoardMarker.Kind kind, Coords coords, String label) {
        return boardMarker(kind, coords, kind.rgb(), label);
    }

    public BoardMarker boardMarker(BoardMarker.Kind kind, Coords coords, int rgb, String label) {
        Hex hex = coords == null ? null : getBoard().getHex(coords);
        return new BoardMarker(kind, coords, hex == null ? 0 : hex.ceiling(), rgb, label);
    }

    /** The marker a published mark shows on the 3D board, or null. */
    private @Nullable BoardMarker boardMarker(TacticalMark mark) {
        return switch (mark) {
            case TacticalMark.Flag flag -> boardMarker(BoardMarker.Kind.OBJECTIVE, flag.coords(), flag.color().getRGB(),
                  (flag.label() == null ? "" : flag.label()) + (flag.progress() == null ? "" : " " + flag.progress()));
            // Cargo on the ground is a crate in its hex's scenery (BoardFeatures.withCargo).
            case TacticalMark.Cargo cargo -> null;
            case TacticalMark.Illumination light -> boardMarker(BoardMarker.Kind.FLARE, light.flare().position,
                  Integer.toString(light.flare().turnsToBurn));
            case TacticalMark.CollapseWarning warning ->
                  boardMarker(BoardMarker.Kind.COLLAPSE_WARNING, warning.coords(), "");
            case TacticalMark.SawClearing saw ->
                  boardMarker(BoardMarker.Kind.SAW_CLEARING, saw.coords(), Integer.toString(saw.turnsRemaining()));
            case TacticalMark.BridgeRepaired bridge -> boardMarker(BoardMarker.Kind.BRIDGE_REPAIRED, bridge.coords(), "");
            case TacticalMark.BridgeBuild bridge -> boardMarker(BoardMarker.Kind.BRIDGE_BUILD, bridge.coords(),
                  bridge.turnsWorked() + "/" + bridge.turnsRequired());
            case TacticalMark.DugIn dugIn -> boardMarker(BoardMarker.Kind.DUG_IN, dugIn.coords(), dugIn.label());
            case TacticalMark.Fortify fortify -> boardMarker(BoardMarker.Kind.FORTIFY_BUILD, fortify.coords(),
                  fortify.stage() + "/" + fortify.stages());
            case TacticalMark.RubbleClear rubble -> boardMarker(BoardMarker.Kind.RUBBLE_CLEAR, rubble.coords(),
                  rubble.displayTurn() + "/" + rubble.turnsRequired());
            default -> null;
        };
    }

    public List<BoardMarker> getBoardMarkers() {
        List<BoardMarker> result = new ArrayList<>();
        published.stream().map(this::boardMarker).filter(Objects::nonNull).forEach(result::add);
        result.addAll(minefieldMarkers());
        result.addAll(demolitionMarkers());
        result.addAll(artilleryMarkers());
        result.addAll(tagMarkers());
        result.addAll(artilleryDriftMarkers());
        for (Enumeration<OrbitalBombardment> attacks = game.getOrbitalBombardmentAttacks(); attacks.hasMoreElements();) {
            OrbitalBombardment attack = attacks.nextElement();
            result.add(boardMarker(BoardMarker.Kind.ORBITAL_INCOMING, new Coords(attack.getX(), attack.getY()), ""));
        }
        getBoard().getSpecialHexDisplayTable().forEach((coords, displays) -> {
            for (SpecialHexDisplay display : displays) {
                BoardMarker.Kind kind = pointMarkerKind(display);
                if (kind != null && display.drawNow(game.getPhase(), game.getRoundCount(), getLocalPlayer(), GUIP)) {
                    result.add(boardMarker(kind, coords, ""));
                }
            }
        });
        return result.stream().filter(marker -> marker.coords() != null && getBoard().contains(marker.coords()))
              .distinct().sorted(Comparator.comparingInt((BoardMarker marker) -> marker.coords().getX())
                    .thenComparingInt(marker -> marker.coords().getY()).thenComparing(BoardMarker::kind)
                    .thenComparing(BoardMarker::label).thenComparingInt(BoardMarker::rgb)).toList();
    }

    public BoardMarker.Kind pointMarkerKind(SpecialHexDisplay display) {
        if (isHeatMapMarker(display)) {
            // A predicted position is a fill; a firing marker a note, its turn label the heat map's own
            return isPredictedHeatMapMarker(display) ? null : BoardMarker.Kind.PLAYER_NOTE;
        }
        return switch (display.getType()) {
            case ARTILLERY_AUTO_HIT -> BoardMarker.Kind.ARTILLERY_AUTO_HIT;
            case ARTILLERY_ADJUSTED -> BoardMarker.Kind.ARTILLERY_ADJUSTED;
            case ARTILLERY_INCOMING -> BoardMarker.Kind.ARTILLERY_INCOMING;
            case ARTILLERY_TARGET -> BoardMarker.Kind.ARTILLERY_TARGET;
            case NUKE_INCOMING -> BoardMarker.Kind.NUKE_INCOMING;
            case ORBITAL_BOMBARDMENT_INCOMING -> BoardMarker.Kind.ORBITAL_INCOMING;
            case PLAYER_NOTE -> BoardMarker.Kind.PLAYER_NOTE;
            default -> null;
        };
    }

    public List<TacticalMark.WeaponRange> getWeaponRanges() {
        return published.stream().filter(TacticalMark.WeaponRange.class::isInstance)
              .map(TacticalMark.WeaponRange.class::cast).toList();
    }

    public List<TacticalMark.RangeLabel> getRangeLabels() {
        return BoardTactical.SCROLLING_RANGE_LABELS ? List.of() : published.stream()
              .filter(TacticalMark.RangeLabel.class::isInstance).map(TacticalMark.RangeLabel.class::cast).toList();
    }

    public boolean isOnThisBord(@Nullable Targetable targetable) {
        return (targetable != null) && targetable.getBoardId() == boardId;
    }

    public boolean isOnThisBord(BoardLocation boardLocation) {
        return boardLocation.isOn(boardId);
    }

    public static Color colorAt(Map<Coords, Color> colors, Coords coords) {
        return colors == null ? null : colors.get(coords);
    }

    /** The sides (bits by direction) of {@code coords} on the edge of its 16 x 17 hex map sheet. */
    public static int mapSheetBorders(Coords coords) {
        int borders = 0;
        if (coords.getX() % 16 == 0) {
            borders |= (1 << 4) | (1 << 5);
        } else if (coords.getX() % 16 == 15) {
            borders |= (1 << 1) | (1 << 2);
        }
        if (coords.getY() % 17 == 0) {
            borders |= 1;
            if (coords.getX() % 2 == 0) {
                borders |= (1 << 1) | (1 << 5);
            }
        } else if (coords.getY() % 17 == 16) {
            borders |= 1 << 3;
            if (coords.getX() % 2 == 1) {
                borders |= (1 << 2) | (1 << 4);
            }
        }
        return borders;
    }

    public void toggleShowDeployment() {
        showAllDeployment = !showAllDeployment;
        repaint();
    }

    public void updateEcmList() {
        ecmEntities.clear();
        // Compute info about all E(C)CM on the board
        final ArrayList<ECMInfo> allEcmInfo = ComputeECM.computeAllEntitiesECMInfo(game.getEntitiesVector());
        // The 3D board's snapshot: the shown emitting units and each displayed field with its covered hexes
        List<Entity> emitters = new ArrayList<>();
        List<Map.Entry<ECMInfo, List<Coords>>> fields = new ArrayList<>();

        // First, mark the sources of E(C)CM Used for highlighting hexes and tooltips
        for (Entity entity : game.getEntitiesVector()) {
            if (entity.getPosition() == null || !isOnThisBord(entity)) {
                continue;
            }

            Player localPlayer = getLocalPlayer();
            boolean entityIsEnemy = entity.getOwner().isEnemyOf(localPlayer);

            // If this unit isn't spotted somehow, it's ECM doesn't show up
            if ((localPlayer != null)
                  && game.getOptions().booleanOption(OptionsConstants.ADVANCED_DOUBLE_BLIND)
                  && entityIsEnemy
                  && !entity.hasSeenEntity(localPlayer)
                  && !entity.hasDetectedEntity(localPlayer)) {
                continue;
            }

            // hidden enemy entities don't show their ECM bubble
            if (entityIsEnemy && entity.isHidden()) {
                continue;
            }

            if (entity.getECMInfo() != null || entity.getECCMInfo() != null) {
                emitters.add(entity);
            }
            Coords position = entity.getPosition();
            if (ComputeECM.isAffectedByECM(entity, position, position, allEcmInfo)) { ecmEntities.add(entity.getId()); }

        }

        for (ECMInfo ecmInfo : allEcmInfo) {
            // Check if ECM source is on this board
            // Entity-based ECM: check if entity is on this board
            // Entity-less ECM (e.g., EMP mines): check if position is valid on this board
            if (ecmInfo.getEntity() != null) {
                if (!isOnThisBord(ecmInfo.getEntity())) {
                    continue;
                }
            } else {
                // Entity-less ECM field (from EMP mines, etc.) - check position is on board
                if (ecmInfo.getPos() == null || !game.getBoard(boardId).contains(ecmInfo.getPos())) {
                    continue;
                }
            }

            // Can't see ECM field of unspotted unit
            Player localPlayer = getLocalPlayer();
            if ((ecmInfo.getEntity() != null) && (localPlayer != null) && game.getOptions()
                  .booleanOption(OptionsConstants.ADVANCED_DOUBLE_BLIND) && ecmInfo.getEntity()
                  .getOwner()
                  .isEnemyOf(localPlayer) && !ecmInfo.getEntity().hasSeenEntity(localPlayer) && !ecmInfo.getEntity()
                  .hasDetectedEntity(localPlayer)) {
                continue;
            }

            // hidden enemy entities don't show their ECM bubble
            if (ecmInfo.getEntity() != null
                  && ecmInfo.getEntity().getOwner().isEnemyOf(localPlayer)
                  && ecmInfo.getEntity().isHidden()) {
                continue;
            }

            final Coords ecmPos = ecmInfo.getPos();
            final int range = ecmInfo.getRange();
            List<Coords> covered = new ArrayList<>();
            fields.add(Map.entry(ecmInfo, covered));

            // Add each Coords within range to the list of ECM Coords
            for (int x = -range;
                  x <= range;
                  x++) {
                for (int y = -range;
                      y <= range;
                      y++) {
                    Coords coords = new Coords(x + ecmPos.getX(), y + ecmPos.getY());
                    int distance = ecmPos.distance(coords);
                    int direction = ecmInfo.getDirection();
                    // Direction is the facing of the owning Entity
                    boolean inArc = (direction == -1) || ComputeArc.isInArc(ecmPos,
                          direction,
                          coords,
                          Compute.ARC_NOSE);
                    if ((distance > range) || !inArc) {
                        continue;
                    }
                    covered.add(coords);
                }
            }
        }

        BoardElectronicWarfare nextWarfare = BoardElectronicWarfare.capture(getBoard(), getLocalPlayer(), fields,
              emitters, GUIP.getECMTransparency());
        boolean warfareChanged = !nextWarfare.equals(electronicWarfare);
        synchronized (this) {
            if (warfareChanged) {
                electronicWarfare = nextWarfare;
            }
        }
        if (warfareChanged) {
            visibilityChanged();
        }
        repaint();
    }

    public boolean isAffectedByECM(Entity entity) { return ecmEntities.contains(entity.getId()); }

    /** The E(C)CM fields the local player may see, as the 3D board draws them; Swing thread. */
    public BoardElectronicWarfare electronicWarfare() { return electronicWarfare; }

    /**
     * A high-altitude map's band on a hex: the stars faded and the atmosphere's tint over it (both null where neither
     * shows), and whether it is the space-atmosphere interface or the ground row.
     */
    public record AltitudeBand(@Nullable Color stars, @Nullable Color atmosphere, boolean spaceInterface,
          boolean ground) {
        /** The interface's tint over the half of the hex below it, and its dashed line. */
        public static final Color INTERFACE_TINT = new Color(0, 250, 250, 15);
        public static final Color INTERFACE_LINE = new Color(130, 130, 130, 100);
        /** The ground row's strip of ground, and its edge. */
        public static final Color GROUND = new Color(40, 80, 40);
        public static final Color GROUND_EDGE = new Color(40, 140, 40);
    }

    /** {@code coords}' band on a high-altitude map, or null off one or outside every band. */
    public @Nullable AltitudeBand altitudeBand(Coords coords) {
        Board board = getBoard();
        if (!board.isHighAltitude()) {
            return null;
        }
        boolean ground = BoardHelper.isGroundRowHex(board, coords);
        boolean spaceInterface = BoardHelper.isSpaceAtmosphereInterface(game, board, coords);
        // The atmosphere of a high-altitude map (unless planetary conditions say it is vacuum), and over the ground row
        // the lowest row's
        int atmosphericRow = BoardHelper.isAtmosphericRow(game, board, coords)
              ? BoardHelper.effectiveAtmosphericRowNumber(game, board, coords)
              : ground && !game.getPlanetaryConditions().getAtmosphere().isVacuum()
              ? BoardHelper.effectiveAtmosphericRowNumber(game, board, 1) - 1 : -1;
        if (atmosphericRow < 0 && !ground && !spaceInterface) {
            return null;
        }
        Color stars = null, atmosphere = null;
        if (atmosphericRow >= 0) {
            int spaceInterfacePosition = BoardHelper.spaceAtmosphereInterfacePosition(game);
            // First, fade out the stars, then add the atmosphere
            stars = new Color(0, 0, 0, 250 - atmosphericRow * (120 / (spaceInterfacePosition - 1)));
            atmosphere = new Color(0, 250, 250, 190 - atmosphericRow * (160 / (spaceInterfacePosition - 1)));
        }
        return new AltitudeBand(stars, atmosphere, spaceInterface, ground);
    }

    public void setShowAllDeployment(boolean show) { showAllDeployment = show; repaint(); }
    public void centerOnHex(Coords coords) { centerOn(coords, Entity.NONE); }
    public void centerOn(Entity entity) { if (entity != null) { centerOn(entity.getPosition(), entity.getId()); } }
    public void centerOnSelected() {
        Entity entity = getSelectedEntity();
        if (isOnThisBord(entity)) { if (clientgui != null) { clientgui.showBoardView(boardId); } centerOn(entity); }
    }
    public void highlightSelectedEntity(Entity entity) { highlightSelectedEntities(entity == null ? List.of() : List.of(entity)); }
    public void highlightSelectedEntities(List<Entity> entities) {
        selectedEntities.clear(); entities.forEach(entity -> selectedEntities.add(entity.getId())); repaint();
    }
    public void selectEntity(Entity entity) { visibilityChanged(); updateEcmList(); highlightSelectedEntity(entity); }
    public void clearArtwork() {
        fieldOfView.invalidate();
        repaint();
    }
    public void invalidateArtwork(Coords coords) {
        // A terrain blocker changes LOS beyond the artwork's local neighborhood, with or without a renderer.
        fieldOfView.invalidate();
    }
    private Image radarBlip;
    private Supplier<double[]> visibleArea = () -> new double[] { 0, 0, 1, 1 };

    /** Render-owned viewport, read by the minimap on the client thread. */
    public void setVisibleArea(Supplier<double[]> area) { visibleArea = area; }
    public double[] getVisibleArea() { return visibleArea.get(); }

    public Image getRadarBlipImage() {
        if (radarBlip == null) {
            radarBlip = ImageUtil.loadImageFromFile(new MegaMekFile(Configuration.miscImagesDir(), "radarBlip.png").toString());
        }
        return radarBlip;
    }

    public @Nullable Point getTerrainLightDirection() {
        Board board = getBoard();
        if (!GUIP.getShadowMap() || board == null || board.isSpace()
              || board.getBoardType() == megamek.common.board.BoardType.SKY || game.getPhase().isUnknown()) {
            return null;
        }
        var light = game.getPlanetaryConditions().getLight();
        return light.isMoonlessOrPitchBack() ? new Point(0, 0)
              : light.isDuskDawn() ? new Point(-38, 14) : new Point(-19, 7);
    }

    public String getHexTooltip(Coords coords) {
        return getHexTooltip(coords, true);
    }

    public String getHexTooltip(Coords coords, boolean showTacticalTerrainFactor) {
        if (tooltipSuspended || closed || !GUIP.getShowMapHexPopup() || coords == null) {
            return "";
        }
        Board board = getBoard();
        Hex hex = board == null ? null : board.getHex(coords);
        return hex == null ? "" : HexTooltip.getTerrainTip(hex, boardId, game, showTacticalTerrainFactor);
    }

    public List<Entity> getWrecks() {
        return Collections.list(game.getWreckedEntities()).stream().filter(entity ->
              isOnThisBord(entity) && entity.getPosition() != null && getBoard().contains(entity.getPosition())
                    && (!(entity instanceof Infantry) || entity instanceof CombatVehicleEscapePod)).toList();
    }

    public void reloadAssets() throws IOException { tileManager.reloadAssets(); repaint(); }
    public void redrawEntity(Entity entity) {
        // Remove C3 links
        c3Links.removeIf(link -> (link.entity().getId() == entity.getId()) || (link.master().getId() == entity.getId()));

        // Update C3 link, if necessary
        if (entity.hasC3() || entity.hasC3i() || entity.hasNovaCEWS() || entity.hasNavalC3()) {
            addC3Link(entity);
        }

        // The removal above also dropped the lines that this entity's hierarchic subordinates draw TO it (each
        // slave owns its own line to its master), and addC3Link(entity) only redraws the entity's own line to its
        // master. Re-add the subordinates' lines, otherwise selecting a master in the firing phase erases its
        // network on the board until the next full redraw.
        for (Entity subordinate : game.getEntitiesVector()) {
            if ((subordinate.getC3MasterId() == entity.getId())
                  && !subordinate.equals(entity)
                  && subordinate.hasC3()
                  && isOnThisBord(subordinate)) {
                addC3Link(subordinate);
            }
        }

        vtolAttacks.removeIf(attack -> attack.entity().getId() == entity.getId());

        // Remove fly-over paths
        flyOvers.removeIf(flyOver -> flyOver.entity().getId() == entity.getId());

        // Add Flyover path, if necessary
        if ((boardId == entity.getPassedThroughBoardId())
              && (entity.isAirborne() || entity.isMakingVTOLGroundAttack())
              && (entity.getPassedThrough().size() > 1)) {
            addFlyOverPath(entity);
        }

        updateEcmList();
        highlightSelectedEntity(getSelectedEntity());
        entityRenderer.accept(entity);
        repaint();
    }

    public void redrawAllEntities() {
        clearC3Networks();
        clearFlyOverPaths();
        for (Entity entity : game.getEntitiesVector()) {
            if (boardId == entity.getPassedThroughBoardId()
                  && (entity.isAirborne() || entity.isMakingVTOLGroundAttack())
                  && entity.getPassedThrough().size() > 1) {
                addFlyOverPath(entity);
            }
            if (entity.getPosition() != null && isOnThisBord(entity)
                  && EntityVisibilityUtils.detectedOrHasVisual(getLocalPlayer(), game, entity)
                  && (entity.hasC3() || entity.hasC3i() || entity.hasNovaCEWS() || entity.hasNavalC3())) {
                addC3Link(entity);
            }
        }
        updateEcmList();
        highlightSelectedEntity(getSelectedEntity());
        entityRenderer.accept(null);
        repaint();
    }

    public void updateEntityLabels() {
        game.getEntitiesVector().forEach(Entity::generateShortName);
        entityRenderer.accept(null);
        repaint();
    }
    public void clearMarkedHexes() { select(null); highlight(null); cursor(null); }
    public void clearSprites() {
        setPath(List.of(), List.of());
        setPlannedMovement(null);
        clearAllAttacks();
        clearC3Networks();
        clearFlyOverPaths();
        clearAllMoveVectors();

        published.clear();

        repaint();
    }

    public boolean isClosed() { return closed; }
    public boolean isMovingUnits() { return movingUnits; }
    public boolean isShowingAnimation() { return movingUnits; }
    public void setMovingUnits(boolean moving) {
        if (movingUnits == moving) { return; }
        movingUnits = moving;
        if (!moving) { processBoardViewEvent(new BoardViewEvent(this, BoardViewEvent.FINISHED_MOVING_UNITS)); }
    }

    public boolean shouldReceiveKeyCommands() {
        return !closed && !chatterBoxActive && !shouldIgnoreKeys && !game.getPhase().isLounge()
              && inputEnabled.get() && (clientgui == null || !clientgui.shouldIgnoreHotKeys());
    }
    private void onClientThread(Runnable action) {
        Runnable guarded = () -> { if (!closed) { action.run(); } };
        if (SwingUtilities.isEventDispatchThread()) { guarded.run(); } else { SwingUtilities.invokeLater(guarded); }
    }

    private final GameListener gameListener = new GameListenerAdapter() {
        @Override public void gameEntityNew(GameEntityNewEvent event) { onClientThread(BoardClientState.this::entitiesChanged); }
        @Override public void gameEntityRemove(GameEntityRemoveEvent event) { onClientThread(BoardClientState.this::entitiesChanged); }
        @Override public void gameEntityChange(GameEntityChangeEvent gameEntityChangeEvent) {
            onClientThread(() -> {
                Entity entity = gameEntityChangeEvent.getEntity();
                // For Entities that have converted to another mode, check for a different sprite
                if (game.getPhase().isMovement() && entity.isConvertingNow()) {
                    tileManager.reloadImage(entity);
                }

                // For units that have been blown up, damaged, ejected or handed to another player (a traitor
                // switch means the new owner's camouflage), force a reload. Without the old state we cannot tell
                // whether the damage changed, so reload to be safe; the reload reuses the cached image when
                // nothing shown in fact changed, so it costs nothing in the common case.
                final Entity oldEntity = gameEntityChangeEvent.getOldEntity();
                boolean shownStateChanged = true;
                if (oldEntity != null) {
                    boolean damageChanged = entity.getDamageLevel() != oldEntity.getDamageLevel();
                    boolean destructionChanged = entity.isDestroyed() != oldEntity.isDestroyed();
                    boolean ownerChanged = entity.getOwnerId() != oldEntity.getOwnerId();
                    boolean ejectionChanged = entity.getCrew().isEjected() != oldEntity.getCrew().isEjected();
                    shownStateChanged = damageChanged || destructionChanged || ownerChanged || ejectionChanged;
                }
                if (shownStateChanged) {
                    tileManager.reloadImage(entity);
                }


                entitiesChanged();
            });
        }
        @Override public void gameNewAction(GameNewActionEvent event) {
            onClientThread(() -> { if (event.getAction() instanceof AttackAction attack) { addAttack(attack); repaint(); } });
        }
        @Override public void gameBoardChanged(GameBoardChangeEvent event) {
            onClientThread(() -> { updateEcmList(); clearArtwork(); });
        }
        @Override public void gameBoardNew(GameBoardNewEvent event) {
            if (event.getBoardId() != boardId) { return; }
            onClientThread(() -> {
                if (observedBoard != null) { observedBoard.removeBoardListener(boardListener); }
                observedBoard = event.getNewBoard();
                gpuBoardState = new megamek.client.ui.clientGUI.boardview.gpu.GpuBoardState();
                if (observedBoard != null) { observedBoard.addBoardListener(boardListener); }
                clearArtwork();
                redrawAllEntities();
            });
        }
        @Override public void gamePhaseChange(GamePhaseChangeEvent gamePhaseChangeEvent) {
            onClientThread(() -> {
                refreshAttacks();

                // Clear some information regardless of what phase it is
                if (clientgui != null) {
                    clientgui.clearTemporarySprites();
                }

                switch (gamePhaseChangeEvent.getNewPhase()) {
                    case MOVEMENT -> refreshMoveVectors();
                    case FIRING -> clearAllMoveVectors();
                    case INITIATIVE -> clearAllAttacks();
                    case INITIATIVE_REPORT, MOVEMENT_REPORT, FIRING_REPORT, PHYSICAL_REPORT, END_REPORT ->
                          redrawAllEntities();
                    case END, VICTORY, LOUNGE -> {
                        clearArtwork();
                        clearSprites();
                        clearMarkedHexes();
                    }
                    default -> { }
                }
                for (Entity entity : game.getEntitiesVector()) {
                    if ((entity.getDamageLevel() != Entity.DMG_NONE) && ((entity.damageThisRound != 0)
                          || (entity.isBuildingEntityOrGunEmplacement()))) {
                        tileManager.reloadImage(entity);
                    }
                }

                repaint();
            });
        }
    };

    private void entitiesChanged() {
        redrawAllEntities();
        if (game.getPhase().isMovement()) { refreshMoveVectors(); }
    }

    private final megamek.common.event.board.BoardListenerAdapter boardListener = new megamek.common.event.board.BoardListenerAdapter() {
        @Override public void boardChangedHex(BoardEvent event) {
            onClientThread(() -> {
                if (event.getSource() != observedBoard) { return; }
                invalidateArtwork(event.getCoords());
                // The native source tracks the local edit; changing the tactical revision would repaint the whole view.
                changed.run();
            });
        }
        @Override public void boardChangedAllHexes(BoardEvent event) { onClientThread(BoardClientState.this::clearArtwork); }
        @Override public void boardNewBoard(BoardEvent event) { onClientThread(BoardClientState.this::clearArtwork); }
    };
    private final IPreferenceChangeListener preferenceListener = this::preferenceChanged;

    private void preferenceChanged(PreferenceChangeEvent event) {
        onClientThread(() -> {
            switch (event.getName()) {
                case GUIPreferences.SHOW_DEPLOY_ZONES_ARTY_AUTO -> showAllDeployment = (boolean) event.getNewValue();
                case ClientPreferences.MAP_TILESET -> clearArtwork();
                case GUIPreferences.BOARD_ECM_TRANSPARENCY -> updateEcmList();
                case GUIPreferences.USE_CAMO_OVERLAY -> tileManager.reloadUnitIcons();
                case GUIPreferences.INCLINES -> getBoard().initializeAllAutomaticTerrain();
                case GUIPreferences.UNIT_LABEL_STYLE -> {
                    if (clientgui != null) {
                        clientgui.systemMessage("Label style changed to " + GUIP.getUnitLabelStyle().description);
                    }
                    updateEntityLabels();
                }
                case GUIPreferences.UNIT_LABEL_BORDER, GUIPreferences.TEAM_COLORING,
                      GUIPreferences.SHOW_DAMAGE_DECAL, GUIPreferences.SHOW_DAMAGE_LEVEL -> updateEntityLabels();
            }
            repaint();
        });
    }

    private boolean tooltipSuspended;
    public void suspendTooltip() { tooltipSuspended = true; }
    public void activateTooltip() { tooltipSuspended = false; }

}
