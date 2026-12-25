/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuMoveContext.modeName;
import static megamek.client.ui.toolkit.UiKit.onChange;
import static megamek.client.ui.toolkit.UiKit.text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.GameCommandsMenu;
import megamek.client.ui.clientGUI.boardview.overlay.ToastLevel;
import megamek.client.ui.panels.phaseDisplay.DeploymentDisplay.DeployCommand;
import megamek.client.ui.panels.phaseDisplay.FiringDisplay.FiringCommand;
import megamek.client.ui.panels.phaseDisplay.PhysicalDisplay.PhysicalCommand;
import megamek.client.ui.panels.phaseDisplay.ReportDisplay.ReportCommand;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiConfirmation;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTip;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextButton;
import megamek.client.ui.widgets.Touchable;
import megamek.client.ui.widgets.Value;
import megamek.common.ManeuverType;
import megamek.common.ResolvedAttack;
import megamek.common.actions.AirGroundAttack.Kind;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.interfaces.IStartingPositions;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;

/**
 * Command dock, bottom centre (C.1 G6): a head line, an option row, an action row and a foot line,
 * in one variant per phase and turn (plan C.2). It presents the snapshots and runs the phase's own commands, the
 * movement, fire and physical services, the playback history and the camera's follow flag; the client keeps every
 * rule.
 */
final class GpuCommandDock implements GpuHud.Component {
    /**
     * The dock's variants (plan C.2); GENERIC is every phase and turn the prototype does not design. ENTRY is a walk-on
     * unit setting up its entry (walk-on step 1): its entry hex, facing, height, mode and setup, before it enters and
     * plans its move. STATUS holds the unit commands while the board plays a move, the local selection is cleared or
     * the forces overview is open, and says why in the waiting box. BOT_ORDERS gives orders to the selected allied bot
     * lance or unit (GpuBotDock), in any phase and turn. GAME holds Pause game and Request victory while only bots
     * have units and the local player has none (GamePause).
     */
    private enum Variant {
        INITIATIVE, ENTRY, PLAN, FLIGHT, WAITING, FIRE, PHYSICAL, NO_PHYSICAL, PLAYBACK, GENERIC, STATUS, BOT_ORDERS,
        GAME, RESULTS
    }

    /** The action awaiting an explicit choice beside its triggering button. */
    private enum Confirm {
        TWIST_LEFT, TWIST_RIGHT, RESOLVE, HOLD_ALL, REMOVE, FLEE;

        boolean twist() {
            return this == TWIST_LEFT || this == TWIST_RIGHT;
        }
    }

    /**
     * What decides the dock's cells; they are rebuilt only when it changes. {@code buttons} are the ids of the option
     * row's physical options or phase commands; {@code back} adds the Back gait and {@code context} the context slot
     * (GpuMoveContext); {@code jump} the Jump gait of a unit that has jump MP and
     * {@code elevation} the elevation stepper of a unit that flies or dives; {@code run} the Run gait of a unit faster
     * running than walking (not infantry, which move at one speed); {@code setup} the ids of the deploying unit's setup
     * tiles (GpuDeploySetup); {@code flightActions} the ids of a flight's action slots; {@code spheroid} a spheroid in
     * atmosphere's flight row, without the velocity it doesn't use; {@code transport} a carrier's chips (GpuTransport):
     * {@code u} and the id of a unit aboard, {@code l} and the id of one that can board; {@code groundActions} a ground
     * unit's action slots (GpuGroundRow).
     */
    private record Shape(Variant variant, List<String> buttons, boolean more, boolean primary, boolean secondary,
          boolean stop, boolean legend, boolean attack, boolean steps, boolean back, boolean context,
          boolean heights, boolean jump, boolean elevation, boolean run, List<String> forms, List<String> setup,
          List<List<String>> travel, List<String> flightActions, boolean spheroid, boolean space, List<String> transport,
          List<String> groundActions) { }

    /**
     * The More popover's content (plan A.7 G14, A.8 H38, C.2), which G12 shows above the More button: a title and
     * subtitle, the dock's own items, and MegaMek's other phase commands after a separator (an unavailable one says so
     * in its detail). Movement instead groups all available actions before all unavailable actions and omits the
     * subtitle, in titled {@code sections} whose commands in {@code asks} ask before they run.
     */
    record More(String title, String subtitle, List<BoardScene.Command> items, List<BoardScene.Command> commands,
          List<GpuDeploySetup.Tile> setup, List<GpuFlightActions.Maneuver> maneuvers,
          @Nullable GpuMoreDrawer.Form form, List<GpuMoreDrawer.Section> sections, Map<String, GpuMovePlan.Ask> asks) {
        More {
            items = List.copyOf(items);
            commands = List.copyOf(commands);
            setup = List.copyOf(setup);
            maneuvers = List.copyOf(maneuvers);
            sections = List.copyOf(sections);
            asks = Map.copyOf(asks);
        }

        More(String title, String subtitle, List<BoardScene.Command> items, List<BoardScene.Command> commands,
              List<GpuDeploySetup.Tile> setup, List<GpuFlightActions.Maneuver> maneuvers,
              @Nullable GpuMoreDrawer.Form form) {
            this(title, subtitle, items, commands, setup, maneuvers, form, List.of(), Map.of());
        }

        More(String title, String subtitle, List<BoardScene.Command> items, List<BoardScene.Command> commands,
              List<GpuDeploySetup.Tile> setup, List<GpuFlightActions.Maneuver> maneuvers) {
            this(title, subtitle, items, commands, setup, maneuvers, null);
        }

        More(String title, String subtitle, List<BoardScene.Command> items, List<BoardScene.Command> commands,
              List<GpuDeploySetup.Tile> setup) {
            this(title, subtitle, items, commands, setup, List.of());
        }

        More(String title, String subtitle, List<BoardScene.Command> items, List<BoardScene.Command> commands) {
            this(title, subtitle, items, commands, List.of());
        }

        /** The flight's maneuver picker: its cards, under a line with the rule they share. */
        static More maneuvers(List<GpuFlightActions.Maneuver> maneuvers) {
            return new More(text("GpuBoard.hud.flight.picker.title"),
                  text("GpuBoard.hud.flight.picker.rule"), List.of(), List.of(), List.of(), maneuvers);
        }

        /** A form such as the flight's Launch in place of the panel's grid, under {@code title}. */
        static More form(String title, GpuMoreDrawer.Form form) {
            return new More(title, form.lead(), List.of(), List.of(), List.of(), List.of(), form);
        }

        boolean picksManeuver() {
            return !maneuvers.isEmpty();
        }
    }

    /** The gap between buttons and between rows (#dock .r1, .r2). */
    private static final float GAP = 6;
    /** The size of the icon that leads the foot's line. */
    private static final float FOOT_ICON = 15;
    /** A square button (.b.sq) and the action row's height (.b.main, .b.sec, .waiting). */
    private static final float SQUARE = 42;
    private static final float ACTION = 46;
    /** The option row's height: mode buttons with their sub-labels, and plain buttons (.b). */
    private static final float TALL = 46;
    private static final float PLAIN = 36;
    /**
     * The gap between the gaits of the segmented control, and the context slot's fixed width: a tool like the twists,
     * a little wider for "Drop cargo", and narrower than a gait.
     */
    private static final float SEGMENT = 2;
    private static final float CONTEXT = 60;
    /** The torso read-out's width (#dock .r1 .torso). */
    private static final float TORSO = 76;
    /** The physical options the option row shows (the prototype's four limbs), and the generic phase commands. */
    private static final int OPTIONS = 4;
    private static final int COMMANDS = 5;
    /**
     * Deployment's compact dock: its row's commands, and those the row leaves to More (Clear, also the secondary
     * button, among them).
     */
    private static final int DEPLOY_COMMANDS = 2;
    /**
     * The deploying unit's setup tiles the option row shows (two fewer beside the height stepper), the rest in More,
     * and a tile's height: a caption over its value.
     */
    private static final int SETUP_TILES = 5;
    private static final float SETUP_TILE = GpuSetupTile.HEIGHT;
    private static final String DEPLOY_CLEAR = DeployCommand.DEPLOY_CLEAR_DEPLOY.getCmd();
    private static final Set<String> DEPLOY_MORE_ONLY = Set.of(DeployCommand.DEPLOY_NEXT.getCmd(),
          DeployCommand.DEPLOY_TURN.getCmd(), DeployCommand.DEPLOY_REMOVE.getCmd(), DEPLOY_CLEAR);
    /**
     * Deployment commands More leaves out: MegaMek's Turn (a click-to-face mode the board's arrows, drag and More's
     * Turn left and right stand for) and Clear, the dock's secondary button.
     */
    private static final Set<String> DEPLOY_SHOWN = Set.of(DeployCommand.DEPLOY_TURN.getCmd(), DEPLOY_CLEAR);
    private static final String SEPARATOR = " \u00B7 ";
    private static final Color WAITING = Color.valueOf("8A9593");
    /** The gait segments; Back only for a unit with MegaMek's back-up command. Back has no key of its own. */
    private static final List<GpuMovePlan.Mode> MODES = List.of(GpuMovePlan.Mode.WALK, GpuMovePlan.Mode.RUN,
          GpuMovePlan.Mode.JUMP, GpuMovePlan.Mode.BACK);
    private static final List<KeyCommandBind> MODE_KEYS = List.of(KeyCommandBind.MOVE_MODE_WALK,
          KeyCommandBind.MOVE_MODE_RUN, KeyCommandBind.MOVE_MODE_JUMP);
    private static final String BACK_UP = MoveCommand.MOVE_BACK_UP.getCmd();
    private static final String JUMP = MoveCommand.MOVE_JUMP.getCmd();
    private static final String GO_UP = MoveCommand.MOVE_RAISE_ELEVATION.getCmd();
    private static final String GO_DOWN = MoveCommand.MOVE_LOWER_ELEVATION.getCmd();
    private static final String ACCELERATE = MoveCommand.MOVE_ACC.getCmd();
    private static final String DECELERATE = MoveCommand.MOVE_DEC.getCmd();
    private static final String TURN = MoveCommand.MOVE_TURN.getCmd();
    private static final String FLY_OFF = MoveCommand.MOVE_FLY_OFF.getCmd();
    private static final String MANEUVER = MoveCommand.MOVE_MANEUVER.getCmd();
    private static final String EVADE = MoveCommand.MOVE_EVADE_AERO.getCmd();
    private static final String LAND = MoveCommand.MOVE_LAND.getCmd();
    private static final String VERTICAL_LAND = MoveCommand.MOVE_VERT_LAND.getCmd();
    /** A VSTOL's one landing slot, not a MegaMek command: it opens the runway or vertical choice. */
    private static final String LANDING = "dock.landing";
    private static final String GROUND_RUN = "dock.groundRun";
    private static final String EDIT_RUN = "dock.editRun";
    private static final String HOVER = MoveCommand.MOVE_HOVER.getCmd();
    private static final String RAM = MoveCommand.MOVE_RAM.getCmd();
    private static final String LAUNCH = MoveCommand.MOVE_LAUNCH.getCmd();
    /** A flight action's height: its caption over a short sub-label, lower than the row above. */
    private static final float FLIGHT_ACTION = 40;
    /** A carrier's chips a line, and the width of the caption before them (mock 8). */
    private static final int TRANSPORT_CHIPS = 2;
    private static final float TRANSPORT_CAPTION = 58;
    /** The velocity read-out's least width, wide enough for "3→4". */
    private static final float VELOCITY = 44;
    /** A flight's Turn button: "↰ TURN" over its price, narrower than Accelerate so the row fits a 1280 screen. */
    private static final float TURN_BUTTON = 66;
    /** Below this width a flight's row says Decel and Accel. */
    private static final float NARROW_FLIGHT = 560;
    /** The elevation read-out's least width, for its short caption, and the spinner's width beside it. */
    private static final float ELEVATION = 34;
    private static final float SPINNER = 30;
    /**
     * MegaMek commands that a control of the dock, the forces panel's "Next pending" or the weapons panel stands for;
     * More lists every other phase command but the context slot's.
     */
    private static final Set<String> MOVE_SHOWN = Stream.of(MoveCommand.MOVE_WALK, MoveCommand.MOVE_JUMP,
          MoveCommand.MOVE_BACK_UP, MoveCommand.MOVE_TURN, MoveCommand.MOVE_NEXT).map(MoveCommand::getCmd)
          .collect(Collectors.toUnmodifiableSet());
    private static final Set<String> FIRE_SHOWN = Stream.of(FiringCommand.FIRE_TWIST, FiringCommand.FIRE_FIRE,
          FiringCommand.FIRE_SKIP, FiringCommand.FIRE_NEXT, FiringCommand.FIRE_NEXT_TARG, FiringCommand.FIRE_MODE,
          FiringCommand.FIRE_CALLED, FiringCommand.FIRE_CANCEL).map(FiringCommand::getCmd)
          .collect(Collectors.toUnmodifiableSet());
    /**
     * The physical attacks the options stand for (E4) and Next. Dodge, laying explosives, clearing woods, the
     * searchlight and the twist take no target and no roll: they stay MegaMek commands in More.
     */
    private static final Set<String> PHYSICAL_SHOWN = Stream.of(PhysicalCommand.PHYSICAL_NEXT,
          PhysicalCommand.PHYSICAL_PUNCH, PhysicalCommand.PHYSICAL_KICK, PhysicalCommand.PHYSICAL_CLUB,
          PhysicalCommand.PHYSICAL_BRUSH_OFF, PhysicalCommand.PHYSICAL_THRASH, PhysicalCommand.PHYSICAL_PUSH,
          PhysicalCommand.PHYSICAL_TRIP, PhysicalCommand.PHYSICAL_GRAPPLE, PhysicalCommand.PHYSICAL_JUMP_JET,
          PhysicalCommand.PHYSICAL_PROTO, PhysicalCommand.PHYSICAL_VIBRO, PhysicalCommand.PHYSICAL_PHEROMONE,
          PhysicalCommand.PHYSICAL_TOXIN).map(PhysicalCommand::getCmd).collect(Collectors.toUnmodifiableSet());
    private static final String REROLL = ReportCommand.REPORT_REROLL_INITIATIVE.getCmd();

    private final UiKit ui;
    private final GpuBoardSource source;
    private final GpuHudState state;
    private final BoardCamera camera;
    private final GpuContextMenu menu;
    private final Table root;
    private final Table head = new Table();
    private final Label title;
    private final Label span;
    private final UiButton stop;
    /** Walk-on step 2's way back to step 1: the head's Setup mini, in its cell after the span. */
    private final UiButton entrySetup;
    private Cell<UiButton> entrySetupCell;
    /** The plan head's "Next to move: Marauder [Tab]": the unit MegaMek's next-unit key selects, at the head's right. */
    private final Table nextUp = new Table();
    private final Label nextName;
    private final Label nextKey;
    private Cell<Table> nextUpCell;
    private final Table row1 = new Table();
    private final Table row2 = new Table();
    private final Table foot = new Table();
    private final Cell<Table> footCell;
    /** The paused game's band over a bot's orders: Game paused and its Continue, so Continue is never hidden. */
    private final Table pausedBand = new Table();
    private final Label pausedNote;
    private final Cell<Actor> pausedCell;
    private final Cell<Table> headCell;
    private final Cell<Actor> row1Cell;
    private final Cell<Actor> row2Cell;
    /** A bot lance's travel tiles (BOT_ORDERS), a table per row, under the action rows. */
    private final Table travelRow = new Table();
    private final Cell<Actor> travelCell;
    private final Map<String, GpuSetupTile> travelTiles = new LinkedHashMap<>();
    private final UiButton main;
    private final UiButton secondary;
    /** Why Move to and Add waypoint are off for an escort's unit; attached only then. */
    private final UiTip mainTip;
    private final UiTip secondaryTip;
    private final UiButton more;
    /** The More panel that slides out beside the dock, or above it where the window has no room beside it. */
    private final GpuMoreDrawer drawer;
    // Movement plan.
    private final List<UiButton> modes = new ArrayList<>();
    /**
     * The context slot (GpuMoveContext): one MegaMek command for the unit's situation or stance, Stand up while it is
     * down, as a glyph over a short caption like the twists. Its width is fixed, so a change of command moves nothing.
     */
    private final UiButton context;
    private final UiTip contextTip;
    /** The context slot's second line while it stands a Mek up: the stand's MP and roll ("2 MP · 7+"). */
    private final Label contextCost;
    private final Cell<Label> contextCostCell;
    /** A down Mek's stand, Normal or Careful (TO:AR careful stand), in the head where the game offers both. */
    private final Table standChoice = new Table();
    private final UiButton standNormal;
    private final UiButton standCareful;
    private Cell<Table> standChoiceCell;
    /**
     * What the stand means, above Confirm: its cost before it is planned, what a failed roll does once it is, or why
     * the Mek can't stand. Hidden while there is nothing to say.
     */
    private final Table standNote = new Table();
    private final Table attackSummary = new Table();
    private final Label attackOdds;
    private final Label attackDamage;
    private final Label attackRisk;
    private final Cell<Actor> attackCell;
    private final UiKit.Icon standNoteIcon;
    private final Label standNoteText;
    private final Cell<Actor> standNoteCell;
    /** The note's color as last shown, so its look is built only when it changes. */
    private Color standNoteColor;
    /**
     * A carrier's passengers (mock 8): ABOARD, a chip per unit aboard with its Unload, a toggle that stays lit in mint
     * once planned; AT MOVEMENT END, a chip per unit that can board there with its Load. Hidden without either.
     */
    private final Table transportBox = new Table();
    private final Cell<Actor> transportCell;
    private final Map<String, TransportChip> transportChips = new LinkedHashMap<>();
    /** A planned load or unload: outlined and captioned in mint. */
    private final TextButton.TextButtonStyle armedStyle;
    private final TextButton.TextButtonStyle secondaryStyle;
    private final TextButton.TextButtonStyle leadingStyle;
    /** Hold position's twin where the route ends on a hex the unit can flee from: outlined in amber. */
    private final TextButton.TextButtonStyle fleeStyle;
    private final TextButton.TextButtonStyle plainStyle;
    private final TextButton.TextButtonStyle autoStyle;
    /**
     * The elevation stepper of a unit that flies or dives: MegaMek's Go down and Go up beside the plan's elevation, as
     * the torso read-out sits between the twists.
     */
    private final UiButton goDown;
    private final UiButton goUp;
    private final UiTip goDownTip;
    private final UiTip goUpTip;
    private final Table elevation = new Table();
    private final Label elevationCaption;
    private final UiTip elevationTip;
    private final Label elevationValue;
    /**
     * Flight (FLIGHT): MegaMek's Decelerate and Accelerate beside the velocity, as the elevation stepper sits beside
     * its read-out, then Turn left and Turn right with their price and the altitude stepper. The meters under the row
     * show the thrust spent and the hexes flown.
     */
    private final UiButton decelerate;
    private final UiButton accelerate;
    private final UiTip decelerateTip;
    private final UiTip accelerateTip;
    private final UiButton turnLeft;
    private final UiButton turnRight;
    private final UiTip turnLeftTip;
    private final UiTip turnRightTip;
    private final UiButton spaceAdvance;
    private final UiTip spaceAdvanceTip;
    private final Table spaceButtons = new Table();
    private final Table entryVelocity = new Table();
    private final Label initialVelocity;
    private final Table spaceReadout = new Table();
    private final Label spaceThrustCaption;
    private final Label spaceFacing;
    private final Label spaceTravel;
    private final Label spaceTravelCaption;
    private final Label spaceVelocity;
    private final Label spaceThrust;
    private final Label spaceSafe;
    private final Label spaceTurnCost;
    private final Label spaceRightCost;
    private final Label spaceEnd;
    private final Label spaceEndCaption;
    private final Table velocity = new Table();
    private final Label velocityValue;
    private final Label velocityHexes;
    private final Table meters = new Table();
    private final Cell<Actor> metersCell;
    private final GpuFlightMeter thrustMeter;
    private final GpuFlightMeter flownMeter;
    private final Label thrustCaption;
    private final Label thrustMax;
    private final Label flownCaption;
    private final Label flownToGo;
    /**
     * The flight's actions row under the meters (GpuFlightActions): Maneuver, Evade, the landing slot (Land, with
     * V-Land beside it, V-Land alone, or Hover), Ram and a carrier's Launch. A slot that applies to the unit stays in
     * place, disabled with a short reason, while it can't be used.
     */
    private final Table flightActions = new Table();
    private final Cell<Actor> flightActionsCell;
    private final UiButton maneuver;
    private final UiTip maneuverTip;
    private final UiButton evade;
    private final UiTip evadeTip;
    /** Evade while the path evades: outlined and captioned in amber, as a mode it is in. */
    private final TextButton.TextButtonStyle evadingStyle;
    private final UiButton land;
    private final UiTip landTip;
    private final UiButton verticalLand;
    private final UiTip verticalLandTip;
    /** A VSTOL's landing slot, which opens {@link #landingForm} with Land and V-Land side by side. */
    private final UiButton landChoice;
    private final UiTip landChoiceTip;
    private final LandingForm landingForm;
    private final UiButton hover;
    private final UiTip hoverTip;
    private final UiButton ram;
    private final UiTip ramTip;
    private final UiButton launch;
    private final UiButton groundRun;
    private final Map<Kind, UiButton> groundModes = new LinkedHashMap<>();
    private final UiButton shorter;
    private final UiButton longer;
    private final UiButton runTarget;
    private final UiButton runItem;
    private final UiButton runToggle;
    private final UiTip runTargetTip;
    private final UiTip runItemTip;
    private final UiTip launchTip;
    /** The Launch slot's form in the drawer. */
    private final GpuLaunchForm launchForm;
    /** A ground unit's actions row (Evade, the searchlight, Lay mine) and Lay mine's form in the drawer. */
    private final GpuGroundRow groundRow;
    private final Cell<Actor> groundActionsCell;
    private final GpuMineForm mineForm;
    /** The thrust Evade would spend, which the thrust meter previews while the pointer is over it. */
    private int evadePreview;
    private final UiButton undo;
    private final UiButton waypoint;
    private final UiButton clearRoute;
    private final UiTip clearRouteTip;
    private final UiButton holdAll;
    // Weapon declaration.
    private final UiButton twistLeft;
    private final UiButton twistRight;
    private final Table torso = new Table();
    private final Label torsoCaption;
    private final Label torsoValue;
    private final UiButton clear;
    private final UiButton resolve;
    private final UiConfirmation confirmation;
    // Deployment and walk-on step 1: the placed unit's height stepper.
    private final GpuDeployHeight deployHeight;
    private final UiButton heightDown;
    private final UiButton height;
    private final UiButton heightUp;
    private final UiTip heightDownTip;
    private final UiTip heightTip;
    private final UiTip heightUpTip;
    /**
     * Deployment: the setup tiles of the shape (GpuDeploySetup), a changed one framed in amber, and the main button's
     * sub-line, where the unit stands and how many setup choices changed.
     */
    private final Map<String, GpuSetupTile> setupTiles = new LinkedHashMap<>();
    private final Label mainLine;
    private final Cell<Label> mainLineCell;
    // Another player's turn.
    private final Container<Label> waiting;
    private final Label waitingLabel;
    // Playback and review.
    private final UiButton previous;
    private final UiButton play;
    private final UiButton next;
    private final Label counter;
    private final UiButton replay;
    private final UiButton follow;
    // Foot line.
    private final Table footLine = new Table();
    private final UiKit.Icon footIcon;
    private final Cell<UiKit.Icon> footIconCell;
    private final Label footBold;
    private final Label footText;
    /** The GAME variant's foot note at the right: the opponents who conceded to the local player's victory. */
    private final Table concededNote = new Table();
    private final Cell<Image> concededDotCell;
    private final Label concededText;
    private final Table legend = new Table();
    private final Label legendWalk;
    private final Label legendRun;
    /** Run's legend sample and word, closed for a unit without a run (infantry). */
    private final Actor legendRunStroke;
    private final Cell<Actor> legendRunStrokeCell;
    private final Cell<Actor> legendRunCell;
    private final Label legendText;
    private final Table footRight = new Table();
    private final UiButton steps;
    /** The mode buttons' tooltips, each on its button only while that mode is chosen. */
    private final List<UiTip> modeTips = new ArrayList<>();
    private final UiTip stepsTip;
    /** The option row's physical options (PHYSICAL) or phase commands (GENERIC), rebuilt with the shape. */
    private final List<UiButton> choices = new ArrayList<>();
    /** The head's mode switch of a unit that converts, in the order of the plan's forms. */
    private final List<UiButton> forms = new ArrayList<>();
    /** The mode switch's tooltips: why a mode is disabled, or what choosing it costs. */
    private final List<UiTip> formTips = new ArrayList<>();
    /** The chosen physical options, for the actor and target they were chosen against. */
    private final Set<String> chosen = new LinkedHashSet<>();
    private int chosenActor = Entity.NONE;
    private int chosenTarget = Entity.NONE;
    private Confirm open;
    private int confirmActor = Entity.NONE;
    /** Where Flee's confirmation was asked: the card closes when the route stops ending there. */
    private @Nullable GpuGroundActions.Flee confirmFlee;
    /** The flight's main button holds the unit (MegaMek's Skip): nothing is plotted, see showFlight. */
    private boolean flightHolds;
    private int confirmTurn;
    private int confirmRound;
    private GamePhase confirmPhase;
    private GpuHud.Inputs inputs;
    private Variant variant = Variant.GENERIC;
    private GpuBattleResults results;
    private Shape shown;

    /**
     * {@code camera} holds the playback's "Follow camera" flag (J6); {@code menu} shows the More popover above the
     * More button (A.7 G14, G12).
     */
    GpuCommandDock(GpuHudKit kit, GpuBoardSource source, GpuHudState state, BoardCamera camera, GpuContextMenu menu,
          GpuDeployHeight deployHeight) {
        ui = kit.ui;
        this.source = source;
        this.state = state;
        this.camera = camera;
        this.menu = menu;
        this.deployHeight = deployHeight;
        root = ui.panel();
        root.setName("command-dock");
        // #dock padding 9 12 8, inside the 2-unit rails and the transparent side borders.
        root.pad(11, 14, 10, 14);

        // .dh: the upper-case title, and the span at the right. A Label's color tints its style's, so the colors
        // these two change per variant are set on white styles.
        title = ui.label("", "hud-title", 13, Color.WHITE);
        title.setEllipsis(true);
        title.setName("dock-title");
        span = ui.label("", "hud-small", 11.5f, Color.WHITE);
        span.setEllipsis(true);
        span.setName("dock-span");
        nextUp.setName("dock-next-up");
        nextUp.add(ui.label(text("GpuBoard.hud.dock.nextUp"), "hud-small", 11.5f, UiTheme.MUTED));
        nextName = ui.label("", "hud-medium", 11.5f, UiTheme.TEXT);
        nextName.setEllipsis(true);
        nextName.setName("dock-next-name");
        nextUp.add(nextName).padLeft(4).minWidth(0);
        nextKey = ui.chip("", UiKit.Tone.NORMAL);
        nextUp.add(nextKey).padLeft(6);
        stop = button("hud-mini", null, text("GpuBoard.hud.dock.stop"), null, "dock-stop");
        onChange(stop, this::stop);
        entrySetup = button("hud-mini", null, text("GpuBoard.hud.move.entry.setup"), null, "dock-entry-setup");
        onChange(entrySetup, () -> {
            if (inputs != null) {
                source.setEntered(inputs.frame().panels().move().entityId(), false);
            }
        });
        ui.tip(entrySetup).setText(text("GpuBoard.hud.move.entry.setupTip"));
        head.pad(0, 2, 0, 2);

        main = button("hud-main", null, "", "", "dock-main");
        mainLine = main.details.getFirst();
        mainLine.setName("dock-main-line");
        mainLineCell = main.getCell(mainLine);
        mainLineCell.height(0).padTop(0);

        onChange(main, this::mainButton);
        secondary = button("hud", null, "", null, "dock-secondary");
        secondary.pad(0, 14, 0, 14);
        onChange(secondary, this::secondary);
        secondaryStyle = secondary.getStyle();
        // A Mek that can't stand holds: Hold position takes the main button's fill at its own size.
        leadingStyle = new TextButton.TextButtonStyle(ui.skin.get("hud-main", TextButton.TextButtonStyle.class));
        leadingStyle.font = secondaryStyle.font;
        fleeStyle = new TextButton.TextButtonStyle(secondaryStyle);
        fleeStyle.up = ui.skin.newDrawable("button-auto", UiTheme.AMBER);
        fleeStyle.fontColor = UiTheme.AMBER;
        mainTip = ui.tip(main);
        main.removeListener(mainTip);
        secondaryTip = ui.tip(secondary);
        secondary.removeListener(secondaryTip);
        more = button("hud", "more", null, null, "dock-more");
        more.pad(0, 8, 0, 8);
        onChange(more, this::openMore);
        drawer = new GpuMoreDrawer(ui, more, this::chooseSetup, type -> source.moves().maneuver(type));
        launchForm = new GpuLaunchForm(ui, drawer::close, (bays, collars) -> {
            drawer.close();
            source.moves().launch(bays, collars);
        });
        mineForm = new GpuMineForm(ui, drawer::close, (index, setting) -> {
            drawer.close();
            source.moves().layMine(index, setting);
        }, () -> {
            drawer.close();
            source.moves().cancelMine();
        });

        // Movement: .b.mode buttons at 14 units with their MP, the tall squares and the undo square.
        plainStyle = ui.skin.get("hud", TextButton.TextButtonStyle.class);
        autoStyle = new TextButton.TextButtonStyle(plainStyle);
        // .b.mode.auto: the route's effective mode, outlined in white without a fill.
        autoStyle.up = ui.skin.getDrawable("button-auto");
        autoStyle.fontColor = Color.WHITE;
        for (GpuMovePlan.Mode mode : MODES) {
            UiButton button = button("hud", null, modeName(mode, false), "",
                  "dock-mode-" + mode.name().toLowerCase(Locale.ROOT));
            UiKit.size(button.getLabel(), "hud-button", 14);
            onChange(button, () -> source.moves().setMode(mode));
            modes.add(button);
            modeTips.add(ui.tip(button));
        }
        context = button("hud", GpuMoveContext.icon(GpuMoveContext.GET_UP), null, "", "dock-context");
        context.pad(0, 4, 0, 4);
        UiKit.size(context.details.getFirst(), "hud-sub", 9);
        contextCost = ui.label("", "hud-sub", 8.5f, Color.WHITE);
        contextCost.setName("dock-context-cost");
        contextCost.setEllipsis(true);
        context.details.add(contextCost);
        context.row();
        contextCostCell = context.add((Label) null).minWidth(0);
        onChange(context, this::pressContext);
        contextTip = ui.tip(context);
        standNormal = button("hud-mini", null, "", null, "dock-stand-normal");
        onChange(standNormal, () -> source.moves().standCarefully(false));
        standCareful = button("hud-mini", null, "", null, "dock-stand-careful");
        onChange(standCareful, () -> source.moves().standCarefully(true));
        standChoice.add(ui.label(text("GpuBoard.hud.stand.choice"), "hud-small", 11, UiTheme.MUTED)).padRight(6);
        standChoice.add(standNormal);
        standChoice.add(standCareful).padLeft(SEGMENT);
        attackOdds = ui.label("", "hud-button", 12, Color.WHITE);
        attackDamage = ui.label("", "hud-medium", 12, UiTheme.TEXT);
        attackDamage.setAlignment(Align.right);
        attackDamage.setWrap(true);
        attackRisk = ui.label("", "hud-small", 11.5f, UiTheme.AMBER);
        attackRisk.setWrap(true);
        attackSummary.add(attackOdds).left().padRight(10);
        attackSummary.add(attackDamage).growX().minWidth(0).row();
        attackSummary.add(attackRisk).colspan(2).growX().minWidth(0).padTop(4);
        standNoteIcon = ui.icon("info", 13, UiTheme.MUTED);
        standNoteText = ui.label("", "hud-small", 11.5f, UiTheme.ACCENT);
        standNoteText.setName("dock-stand-note");
        standNoteText.setWrap(true);
        standNote.pad(5, 9, 5, 9);
        standNote.add(standNoteIcon).top().padTop(1).padRight(7);
        standNote.add(standNoteText).growX().minWidth(0).left();
        goDown = button("hud", "chevron-down", null, null, "dock-go-down");
        goDown.pad(0);
        goDownTip = ui.tip(goDown);
        onChange(goDown, () -> run(GO_DOWN));
        goUp = button("hud", "chevron-up", null, null, "dock-go-up");
        goUp.pad(0);
        goUpTip = ui.tip(goUp);
        onChange(goUp, () -> run(GO_UP));
        elevationCaption = ui.label(UiTheme.upper(text("GpuBoard.hud.dock.elevationShort")), "hud-caption",
              9.5f, UiTheme.MUTED);
        elevationValue = ui.label("", "hud-title", 13, UiTheme.MINT);
        elevationValue.setName("dock-elevation-value");
        elevation.setName("dock-elevation");
        elevation.setTouchable(Touchable.enabled);
        elevation.add(elevationCaption).row();
        elevation.add(elevationValue);
        elevationTip = ui.tip(elevation);
        elevationTip.setText(text("GpuBoard.hud.dock.elevationTip"));
        decelerate = button("hud", null, text("GpuBoard.hud.dock.decelerate"), "", "dock-decelerate");
        decelerate.pad(0, 6, 0, 6);
        decelerateTip = ui.tip(decelerate);
        onChange(decelerate, () -> run(DECELERATE));
        accelerate = button("hud", null, text("GpuBoard.hud.dock.accelerate"), "", "dock-accelerate");
        accelerate.pad(0, 6, 0, 6);
        accelerateTip = ui.tip(accelerate);
        onChange(accelerate, () -> run(ACCELERATE));
        for (UiButton button : List.of(decelerate, accelerate)) {
            UiKit.size(button.details.getFirst(), "hud-sub", 9);
        }
        turnLeft = button("hud", null, text("GpuBoard.hud.flight.turn"), "", "dock-turn-left");
        inlineIcon(turnLeft, "turn-left", true);
        turnLeft.pad(0, 6, 0, 6);
        turnLeftTip = ui.tip(turnLeft);
        onChange(turnLeft, () -> source.moves().turn(-1));
        turnRight = button("hud", null, text("GpuBoard.hud.flight.turn"), "", "dock-turn-right");
        inlineIcon(turnRight, "turn-right", false);
        turnRight.pad(0, 6, 0, 6);
        turnRightTip = ui.tip(turnRight);
        onChange(turnRight, () -> source.moves().turn(1));
        for (UiButton button : List.of(turnLeft, turnRight)) {
            UiKit.size(button.details.getFirst(), "hud-sub", 9);
        }
        spaceAdvance = button("hud", null, text("SpaceFlight.move"), "", "dock-space-advance");
        spaceAdvance.pad(0, 3, 0, 3);
        spaceAdvanceTip = ui.tip(spaceAdvance);
        initialVelocity = ui.label("", "hud-title", 13, UiTheme.TEXT);
        initialVelocity.setName("dock-initial-velocity");
        entryVelocity.add(initialVelocity).padLeft(6).padRight(6).row();
        entryVelocity.add(ui.label(text("SpaceFlight.coast"), "hud-small", 11, UiTheme.MUTED)).padTop(2);
        ui.tip(entryVelocity).setText(text("SpaceFlight.initialTip"));
        onChange(spaceAdvance, () -> {
            GpuFlight flight = shownFlight();
            if (flight != null && flight.space() != null) {
                source.moves().advanceSpace(flight.vector());
            }
        });
        spaceTravelCaption = ui.label("", "hud-small", 11, UiTheme.MUTED);
        spaceEndCaption = ui.label("", "hud-small", 11, UiTheme.MUTED);
        spaceFacing = ui.label("", "hud-title", 14, UiTheme.TEXT);
        spaceVelocity = ui.label("", "hud-title", 15, UiTheme.MINT);
        spaceVelocity.setName("dock-space-velocity");
        spaceTravel = ui.label("", "hud-small", 11, UiTheme.ACCENT);
        spaceTravel.setName("dock-space-travel");
        spaceThrust = ui.label("", "hud-title", 15, Color.WHITE);
        spaceThrust.setName("dock-space-thrust");
        spaceSafe = ui.label("", "hud-small", 11, UiTheme.MUTED);
        spaceSafe.setName("dock-space-safe");
        Table thrustValues = new Table();
        thrustValues.add(spaceThrust);
        thrustValues.add(spaceSafe).padLeft(5).padTop(2);
        spaceTurnCost = ui.label("", "hud-small", 11, Color.WHITE);
        spaceTurnCost.setName("dock-space-turn-cost");
        spaceRightCost = ui.label("", "hud-small", 11, Color.WHITE);
        spaceRightCost.setName("dock-space-right-cost");
        Table turnCosts = new Table();
        turnCosts.add(spaceTurnCost);
        turnCosts.add(spaceRightCost).padLeft(6);
        turnCosts.add().expandX();
        spaceEnd = ui.label("", "hud-title", 14, UiTheme.TEXT);
        spaceEnd.setName("dock-space-end");
        spaceReadout.add(ui.label(text("SpaceFlight.facing"), "hud-small", 11, UiTheme.MUTED)).left().padRight(12)
              .expandX();
        spaceReadout.add(spaceTravelCaption).left();
        spaceThrustCaption = ui.label("", "hud-small", 11, UiTheme.MUTED);
        spaceReadout.add(spaceThrustCaption).left();
        spaceReadout.add(spaceEndCaption).right().expandX().row();
        spaceReadout.add(spaceFacing).left();
        spaceReadout.add(spaceVelocity).left().padTop(2);
        spaceReadout.add(thrustValues).left().padTop(2);
        spaceReadout.add(spaceEnd).right().row();
        spaceReadout.add();
        spaceReadout.add(spaceTravel).left().prefWidth(116).expandX();
        spaceReadout.add(turnCosts).left().prefWidth(96).expandX();
        Label velocityCaption = ui.label(UiTheme.upper(text("GpuBoard.hud.dock.velocityShort")), "hud-caption",
              9.5f, UiTheme.MUTED);
        velocityValue = ui.label("", "hud-title", 13, UiTheme.MINT);
        velocityValue.setName("dock-velocity-value");
        velocityHexes = ui.label("", "hud-sub", 9, UiTheme.MUTED);
        velocityHexes.setName("dock-velocity-hexes");
        velocity.setName("dock-velocity");
        velocity.setTouchable(Touchable.enabled);
        velocity.add(velocityCaption).row();
        velocity.add(velocityValue).row();
        velocity.add(velocityHexes);
        ui.tip(velocity).setText(text("GpuBoard.hud.dock.velocityTip"));
        thrustMeter = new GpuFlightMeter(ui, GpuFlightMeter.Kind.THRUST, "dock-thrust-meter");
        flownMeter = new GpuFlightMeter(ui, GpuFlightMeter.Kind.FLOWN, "dock-flown-meter");
        thrustCaption = ui.label("", "hud-small", 11, UiTheme.MUTED);
        thrustCaption.setName("dock-thrust");
        thrustMax = ui.label("", "hud-small", 11, UiTheme.MUTED);
        flownCaption = ui.label("", "hud-small", 11, UiTheme.MUTED);
        flownCaption.setName("dock-flown");
        flownToGo = ui.label("", "hud-small", 11, UiTheme.MUTED);
        flownToGo.setName("dock-flown-togo");
        Table thrust = new Table();
        thrust.add(thrustCaption).left().minWidth(0);
        thrust.add().expandX();
        thrust.add(thrustMax).right();
        thrust.row();
        thrust.add(thrustMeter).colspan(3).growX().height(10).padTop(3);
        Table flown = new Table();
        flown.add(flownCaption).left().minWidth(0);
        flown.add().expandX();
        flown.add(flownToGo).right();
        flown.row();
        flown.add(flownMeter).colspan(3).growX().height(10).padTop(3);
        meters.add(thrust).growX().uniformX().minWidth(0);
        meters.add(flown).growX().uniformX().minWidth(0).padLeft(18);
        maneuver = flightAction("maneuver", "GpuBoard.hud.flight.act.maneuver", "dock-maneuver", true);
        maneuverTip = ui.tip(maneuver);
        onChange(maneuver, this::openManeuvers);
        evade = flightAction("evade", "GpuBoard.hud.flight.act.evade", "dock-evade", false);
        evadeTip = ui.tip(evade);
        // MegaMek never re-enables its Evade after an undo, so the dock plans it itself.
        onChange(evade, this::toggleEvade);
        evadingStyle = new TextButton.TextButtonStyle(ui.skin.get("hud", TextButton.TextButtonStyle.class));
        evadingStyle.up = ui.skin.newDrawable("button-auto", UiTheme.AMBER);
        evadingStyle.fontColor = UiTheme.AMBER;
        armedStyle = new TextButton.TextButtonStyle(ui.skin.get("hud", TextButton.TextButtonStyle.class));
        armedStyle.up = ui.skin.newDrawable("button-auto", UiTheme.MINT);
        armedStyle.fontColor = UiTheme.MINT;
        groundRow = new GpuGroundRow(ui, this::flightAction, plainStyle, evadingStyle, armedStyle,
              () -> source.moves().groundEvade(), () -> source.moves().searchlight(), this::openMine);
        thrustMeter.preview(() -> evade.isOver() && !evade.isDisabled() ? evadePreview : 0);
        land = flightAction("land", "GpuBoard.hud.flight.act.land", "dock-land", false);
        landTip = ui.tip(land);
        onChange(land, () -> land(false));
        verticalLand = flightAction("vertical-land", "GpuBoard.hud.flight.act.verticalLand", "dock-vertical-land",
              false);
        verticalLandTip = ui.tip(verticalLand);
        onChange(verticalLand, () -> land(true));
        landChoice = flightAction("land", "GpuBoard.hud.flight.act.land", "dock-landing", true);
        landChoiceTip = ui.tip(landChoice);
        onChange(landChoice, this::openLanding);
        landingForm = new LandingForm();
        hover = flightAction("hover", "GpuBoard.hud.flight.act.hover", "dock-hover", false);
        hoverTip = ui.tip(hover);
        onChange(hover, () -> run(HOVER));
        ram = flightAction("ram", "GpuBoard.hud.flight.act.ram", "dock-ram", false);
        ramTip = ui.tip(ram);
        onChange(ram, () -> source.moves().ram());
        flightPreview(land, MoveStepType.LAND);
        flightPreview(landChoice, MoveStepType.LAND);
        flightPreview(verticalLand, MoveStepType.VERTICAL_LAND);
        flightPreview(ram, MoveStepType.RAM);
        launch = flightAction("rocket", "GpuBoard.hud.flight.act.launch", "dock-launch", false);
        launchTip = ui.tip(launch);
        onChange(launch, this::openLaunch);
        groundRun = flightAction("target", "GroundRun.action", "dock-ground-run", true);
        actionSub(groundRun, text("GroundRun.preview"));
        ui.tip(groundRun).setText(text("GroundRun.pickTip"));
        onChange(groundRun, () -> source.moves().groundRun());
        for (Kind kind : Kind.values()) {
            UiButton mode = button("hud", null, text("GroundRun." + kind), text("GroundRun." + kind + ".sub"),
                  "dock-run-" + kind.name().toLowerCase(Locale.ROOT));
            mode.pad(0, 2, 0, 2);
            UiKit.size(mode.getLabel(), "hud-button", 11);
            UiKit.size(mode.details.getFirst(), "hud-sub", 9);
            onChange(mode, () -> source.moves().groundMode(kind));
            groundModes.put(kind, mode);
        }
        shorter = runEdit("-", null, GpuGroundRun.Edit.SHORTER);
        longer = runEdit("+", null, GpuGroundRun.Edit.LONGER);
        runTarget = runEdit("", "", GpuGroundRun.Edit.NEXT_TARGET);
        runTargetTip = ui.tip(runTarget);
        runItem = runEdit("", "", GpuGroundRun.Edit.NEXT_ITEM);
        runItemTip = ui.tip(runItem);
        runToggle = runEdit("", null, GpuGroundRun.Edit.TOGGLE);
        ui.tip(shorter).setText(text("GroundRun.shorten"));
        ui.tip(longer).setText(text("GroundRun.extend"));
        undo = button("hud", "undo", null, null, "dock-undo");
        undo.pad(0, 8, 0, 8);
        onChange(undo, () -> source.moves().undo());
        waypoint = button("hud-mini", null, text("GpuBoard.hud.dock.waypoint"), null, "dock-waypoint");
        onChange(waypoint, () -> source.moves().pinDestination());
        ui.tip(waypoint).setText(text("GpuBoard.hud.dock.waypointTip"));
        clearRoute = button("hud-mini", null, "X", null, "dock-clear-route");
        onChange(clearRoute, () -> source.moves().clearOrWithdraw());
        clearRouteTip = ui.tip(clearRoute);
        clearRouteTip.setText(text("GpuBoard.hud.dock.clearRoute"));
        holdAll = button("hud-mini", null, text("GpuBoard.hud.dock.holdAllButton"), null, "dock-hold-all");
        onChange(holdAll, () -> requestConfirmation(Confirm.HOLD_ALL));
        ui.tip(holdAll).setText(text("GpuBoard.hud.dock.holdAll"));

        // Weapons: .b.wide with the icon before (left) or after (right) the caption, 7 units apart, the torso
        // read-out between them.
        twistLeft = button("hud", "twist-left", text("GpuBoard.hud.dock.twistLeft"), null, "dock-twist-left");
        twistLeft.getCell(twistLeft.getLabel()).padLeft(7);
        twistRight = button("hud", null, text("GpuBoard.hud.dock.twistRight"), null, "dock-twist-right");
        trailingIcon(twistRight, "twist-right", 17, 7);
        onChange(twistLeft, () -> twist(-1));
        onChange(twistRight, () -> twist(1));
        torsoCaption = ui.label("", "hud-caption", 9.5f, UiTheme.MUTED);
        torsoCaption.setName("dock-torso");
        torsoValue = ui.label("", "hud-title", 13, UiTheme.MINT);
        torsoValue.setName("dock-torso-value");
        torso.add(torsoCaption).row();
        torso.add(torsoValue);
        clear = button("hud", null, text("GpuBoard.hud.dock.clear"), null, "dock-clear");
        clear.pad(0, 12, 0, 12);
        onChange(clear, this::clearOrders);
        resolve = button("hud", null, text("GpuBoard.hud.dock.resolvePhase"), null, "dock-resolve");
        resolve.pad(0, 14, 0, 14);
        onChange(resolve, this::resolve);
        ui.tip(resolve).setText(text("GpuBoard.hud.dock.resolvePhaseTip"));

        // A floating card on the popover layer, separate from the dock's layout.
        confirmation = new UiConfirmation(ui, "dock-confirm", () -> open = null);

        // Deployment, and walk-on step 1: the placed unit's height, lower and higher beside it; a click on it steps up
        // and wraps.
        heightDown = button("hud", "chevron-down", null, null, "dock-height-down");
        heightDown.pad(0, 8, 0, 8);
        heightDownTip = ui.tip(heightDown);
        onChange(heightDown, () -> deployHeight.step(placingActor(), -1, false));
        height = button("hud", null, "", null, "dock-height");
        heightTip = ui.tip(height);
        onChange(height, () -> deployHeight.step(placingActor(), 1, true));
        heightUp = button("hud", "chevron-up", null, null, "dock-height-up");
        heightUp.pad(0, 8, 0, 8);
        heightUpTip = ui.tip(heightUp);
        onChange(heightUp, () -> deployHeight.step(placingActor(), 1, false));

        waitingLabel = ui.label(UiTheme.upper(text("GpuBoard.hud.dock.waitingForOpponent")), "hud-main",
              17, WAITING);
        waitingLabel.setEllipsis(true);
        waitingLabel.setName("dock-waiting-text");
        waitingLabel.setAlignment(Align.center);
        waiting = new Container<>(waitingLabel).fillX().minWidth(0);
        waiting.setName("dock-waiting");
        waiting.setBackground(ui.skin.getDrawable("waiting"));

        // Playback: the transport over the round's playback history (G11), which also takes the playback keys.
        previous = button("hud", null, "\u2039", null, "dock-previous");
        next = button("hud", null, "\u203A", null, "dock-next");
        onChange(previous, () -> state.history.step(-1));
        onChange(next, () -> state.history.step(1));
        play = button("hud", "play", "", null, "dock-play");
        play.getCell(play.getLabel()).padLeft(7);
        onChange(play, state.history::togglePaused);
        counter = ui.label("", "hud-medium", 12, UiTheme.MUTED);
        counter.setEllipsis(true);
        counter.setName("dock-counter");
        replay = button("hud", "rewind", text("GpuBoard.hud.common.replay"), null, "dock-replay");
        replay.pad(0, 12, 0, 12);
        // The dock's Replay replays the current playback, or in the review the whole round (J8).
        onChange(replay, () -> state.history.replay(null));
        follow = button("hud-mini", null, text("GpuBoard.hud.dock.followCamera"), null, "dock-follow");
        onChange(follow, () -> camera.animateCombatPlayback = !camera.animateCombatPlayback);

        // .foot: a muted line with a white condensed part (the route's cost) or the route legend, minis at the right.
        footBold = ui.label("", "hud-phase", 11.5f, Color.WHITE);
        footBold.setEllipsis(true);
        footText = ui.label("", "hud-small", 11.5f, UiTheme.MUTED);
        footText.setEllipsis(true);
        footBold.setName("dock-foot-bold");
        footText.setName("dock-foot");
        footIcon = ui.icon("flag", FOOT_ICON, UiTheme.MUTED);
        footIcon.setName("dock-foot-icon");
        footIconCell = footLine.add(footIcon).size(0);
        footLine.add(footBold).minWidth(0);
        footLine.add(footText).growX().minWidth(0);
        Image concededDot = new Image(ui.skin.getDrawable("unit-disc-6"));
        concededDot.setColor(UiTheme.CORAL);
        concededDotCell = concededNote.add(concededDot).size(0);
        concededText = ui.label("", "hud-small", 11.5f, UiTheme.MUTED);
        concededText.setName("dock-conceded");
        concededNote.add(concededText);
        legendText = ui.label("", "hud-small", 11.5f, UiTheme.MUTED);
        legendText.setEllipsis(true);
        legendText.setName("dock-legend");
        legendWalk = legend(text("GpuBoard.hud.dock.walk"), UiTheme.MINT);
        legendRun = legend(text("GpuBoard.hud.dock.run"), UiTheme.AMBER);
        legendRunCell = legend.getCell((Actor) legendRun);
        legendRunStroke = legend.getCells().get(legend.getCells().indexOf(legendRunCell) - 1).getActor();
        legendRunStrokeCell = legend.getCell(legendRunStroke);
        legend.add(legendText).growX().minWidth(0);
        steps = button("hud-mini", null, text("GpuBoard.hud.dock.steps"), null, "dock-steps");
        trailingIcon(steps, "chevron-down", 13, 5);
        // The steps are read-only lines, which the tooltip lists (plan C.2 "Steps").
        stepsTip = ui.tip(steps);
        foot.pad(6, 2, 0, 2);
        footRight.defaults().minWidth(0);

        Label pausedLabel = ui.label(UiTheme.upper(text("GpuBoard.hud.dock.game.paused")), "hud-caption", 11.5f,
              UiTheme.AMBER);
        pausedLabel.setName("dock-paused");
        UiButton resume = button("hud-confirm", null, text("GpuBoard.hud.dock.game.continue"), null,
              "dock-paused-continue");
        onChange(resume, this::togglePause);
        pausedBand.setBackground(ui.skin.newDrawable("button-auto", UiTheme.AMBER));
        pausedBand.pad(4, 10, 4, 6);
        pausedNote = ui.label("", "hud-small", 12, UiTheme.ACCENT);
        pausedNote.setEllipsis(true);
        pausedNote.setName("dock-paused-note");
        pausedBand.add(pausedLabel).left();
        pausedBand.add(pausedNote).growX().minWidth(0).left().padLeft(6);
        pausedBand.add(resume).padLeft(8);
        pausedCell = root.add((Actor) null).growX();
        root.row();
        headCell = root.add(head).growX().padBottom(7);
        root.row();
        row1Cell = root.add((Actor) null).growX();
        root.row();
        metersCell = root.add((Actor) null).growX();
        root.row();
        flightActionsCell = root.add((Actor) null).growX();
        root.row();
        groundActionsCell = root.add((Actor) null).growX();
        root.row();
        attackCell = root.add((Actor) null).growX();
        root.row();
        standNoteCell = root.add((Actor) null).growX();
        root.row();
        transportCell = root.add((Actor) null).growX();
        root.row();
        row2Cell = root.add((Actor) null).growX();
        root.row();
        travelCell = root.add((Actor) null).growX();
        root.row();
        footCell = root.add(foot).growX().minHeight(26);
    }

    /** A named button whose caption and sub-label end in an ellipsis instead of widening the dock. */
    private UiButton button(String style, String icon, String text, String sub, String name) {
        UiButton button = ui.button(style, icon, text, sub);
        button.setName(name);
        if (text != null) {
            button.getLabel().setEllipsis(true);
            button.getCell(button.getLabel()).minWidth(0);
        }
        for (Label detail : button.details) {
            detail.setEllipsis(true);
            button.getCell(detail).minWidth(0);
        }
        return button;
    }

    private UiButton runEdit(String caption, @Nullable String sub, GpuGroundRun.Edit edit) {
        UiButton item = button("hud", null, caption, sub, "dock-run-" + edit.name().toLowerCase(Locale.ROOT));
        item.pad(0, 3, 0, 3);
        onChange(item, () -> source.moves().editGroundRun(edit));
        return item;
    }

    /** An icon after the caption, in the caption's color. */
    private void trailingIcon(UiButton button, String icon, float size, float gap) {
        UiKit.Icon image = ui.icon(icon, size, Color.WHITE);
        button.icons.add(image);
        button.add(image).padLeft(gap);
    }

    /** An icon on the caption's line of a button with a sub-label, before or after the caption, in its color. */
    private void inlineIcon(UiButton button, String icon, boolean leading) {
        UiKit.Icon image = ui.icon(icon, 15, Color.WHITE);
        button.icons.add(image);
        Label sub = button.details.getFirst();
        button.clearChildren();
        Table line = new Table();
        if (leading) {
            line.add(image).padRight(4);
        }
        line.add(button.getLabel()).minWidth(0);
        if (!leading) {
            line.add(image).padLeft(4);
        }
        button.add(line).minWidth(0).row();
        button.add(sub).minWidth(0).padTop(2);
    }

    /**
     * A flight action (the actions row): its glyph at the left, the caption over a short sub-label, and a chevron at
     * the right for one that opens a picker.
     */
    private UiButton flightAction(String icon, String key, String name, boolean opens) {
        UiButton button = button("hud", null, text(key), "", name);
        Label caption = button.getLabel();
        Label sub = button.details.getFirst();
        UiKit.size(sub, "hud-sub", 9);
        caption.setAlignment(Align.left);
        sub.setAlignment(Align.left);
        button.clearChildren();
        UiKit.Icon glyph = ui.icon(icon, 17, Color.WHITE);
        button.icons.add(glyph);
        button.add(glyph).padRight(5);
        Table lines = new Table();
        lines.add(caption).growX().minWidth(0).row();
        lines.add(sub).growX().minWidth(0).padTop(1);
        button.add(lines).growX().minWidth(0);
        if (opens) {
            UiKit.Icon chevron = ui.icon("chevron-right", 12, Color.WHITE);
            button.icons.add(chevron);
            button.add(chevron).padLeft(2);
        }
        button.pad(0, 6, 0, 6);
        return button;
    }

    /** One legend sample (.leg): a 14-unit dashed stroke and its word, in the band's color. Returns the word. */
    private Label legend(String text, Color color) {
        Table stroke = new Table();
        stroke.add(new Image(ui.skin.newDrawable("white", color))).size(5, 2);
        stroke.add(new Image(ui.skin.newDrawable("white", color))).size(5, 2).padLeft(4);
        legend.add(stroke).padRight(5);
        Label word = ui.label(text, "hud-small", 11.5f, color);
        legend.add(word).padRight(10);
        return word;
    }

    @Override
    public Actor actor() {
        return root;
    }

    @Override
    public void update(GpuHud.Inputs inputs) {
        if (drawer.isMenu() && drawer.isOpen() && this.inputs != null
              && (this.inputs.frame().panels().move().entityId() != inputs.frame().panels().move().entityId()
              || this.inputs.frame().status().turnIndex() != inputs.frame().status().turnIndex()
              || this.inputs.frame().status().phase() != inputs.frame().status().phase())) {
            drawer.close();
        }
        this.inputs = inputs;
        if (results == null && inputs.frame().status().phase().isVictory() && source != null) {
            var model = source.results;
            if (model != null) {
                results = new GpuBattleResults(ui, model);
            }
        }
        variant = variant();
        forget();
        GpuHudData panels = inputs.frame().panels();
        GamePhase phase = inputs.frame().status().phase();
        boolean attack = variant == Variant.PLAN && panels.move().attacks().shown() != null;
        boolean armed = attack && panels.move().attacks().planned();
        if (attack != (attackCell.getActor() != null)) {
            attackCell.setActor(attack ? attackSummary : null).padBottom(attack ? GAP : 0);
        }
        List<String> buttons = switch (variant) {
            case PHYSICAL -> rowOptions().stream().map(GpuPhysicalOptions.Option::id).toList();
            case GENERIC -> rowCommands().stream().map(BoardScene.Command::id).toList();
            case BOT_ORDERS -> botRow().stream().map(GpuBotDock.Action::id).toList();
            default -> List.of();
        };
        boolean secondaryShown = switch (variant) {
            case INITIATIVE -> enabled(command(REROLL));
            case ENTRY, PHYSICAL, GAME -> true;
            // The movement plan's main button holds the unit while nothing is planned: the second is Flee's alone.
            case PLAN -> !attack && fleeing() != null;
            // An escort lance keeps its place round the convoy, so it has no route to set.
            case BOT_ORDERS -> botRoutes();
            // A flight owing hexes ahead offers Fly on; with nothing plotted the main button holds it.
            case FLIGHT -> panels.move().traits().flight().actions().run() != null
                  || flyingOn(panels.move().traits().flight(), panels.move().traits().entering());
            // Without MegaMek's Skip, its Done both moves and holds: the main button is that command already.
            // Deployment has no Skip: Clear takes its place.
            case GENERIC -> deployClear() != null || skip() != null && !skipIsDone();
            default -> false;
        };
        boolean stopShown = phase.isMovement() && panels.move().holdingRemaining() > 0
              || (phase.isFiring() || phase.isTargeting()) && panels.fire().autoDeclareRemaining() > 0;
        // The movement plan and walk-on step 1 keep their More in place, disabled while nothing in it can be used, so
        // their row never moves.
        More content = variant == Variant.STATUS || variant == Variant.GAME || variant == Variant.RESULTS ? null : more();
        boolean planned = variant == Variant.PLAN || variant == Variant.FLIGHT;
        boolean entry = variant == Variant.ENTRY;
        GpuDeploySetup.Choice setup = variant == Variant.GENERIC || entry ? setupChoice() : null;
        boolean editingRun = variant == Variant.FLIGHT && panels.move().traits().flight().actions().run() != null;
        Shape shape = new Shape(variant, buttons, !editingRun && (planned && !armed || entry && hasMore() || content != null),
              variant != Variant.STATUS && variant != Variant.WAITING
              && (variant != Variant.GENERIC || done() != null) && (variant != Variant.BOT_ORDERS || botRoutes()),
              secondaryShown, stopShown,
              variant == Variant.PLAN && !attack && panels.move().route().isEmpty(), attack, stepsShown(),
              variant == Variant.PLAN && command(BACK_UP) != null,
              variant == Variant.PLAN && !armed && (contextCommand() != null || stand() != null),
              (variant == Variant.GENERIC || entry) && deployHeight.choice(placingActor()) != null,
              variant == Variant.PLAN && jumpShown(), planned && !armed && elevationShown(),
              variant == Variant.PLAN && panels.move().traits().runs(),
              planned && !armed ? panels.move().traits().forms().stream().map(GpuMovePlan.Form::label).toList()
                    : (variant == Variant.GENERIC || entry) && startForms() != null ? startForms().labels()
                    : variant == Variant.BOT_ORDERS ? botRoles().stream().map(GpuBotDock.RoleOption::label).toList()
                    : List.of(),
              setup == null ? List.of() : setup.tiles().stream().map(GpuDeploySetup.Tile::id).toList(),
              variant == Variant.BOT_ORDERS ? botTravelRows().stream()
                    .map(row -> row.stream().map(GpuDeploySetup.Tile::id).toList()).toList() : List.of(),
              variant == Variant.FLIGHT ? flightSlots() : List.of(),
              variant == Variant.FLIGHT && panels.move().traits().flight().spheroid() != null,
              variant == Variant.FLIGHT && panels.move().traits().flight().space() != null || vectorEntry(),
              variant == Variant.PLAN && !armed ? transportIds(panels.move().traits().transport()) : List.of(),
              variant == Variant.PLAN && !armed ? GpuGroundRow.slots(panels.move().traits().ground()) : List.of());
        if (!shape.equals(shown)) {
            shown = shape;
            layout(shape);
        }
        more.setDisabled(content == null);
        if (variant != Variant.BOT_ORDERS) {
            tip(main, mainTip, null);
            tip(secondary, secondaryTip, null);
        }
        if (variant != Variant.GENERIC && !entry) {
            mainLine("");
        }
        footIcon(null, null);
        if (variant != Variant.PLAN) {
            showStand(null, "", null);
        }
        switch (variant) {
            case INITIATIVE -> showInitiative();
            case ENTRY -> showEntry();
            case PLAN -> showPlan();
            case FLIGHT -> showFlight();
            case WAITING -> showWaiting();
            case FIRE -> showFire();
            case PHYSICAL -> showPhysical();
            case NO_PHYSICAL -> showNoPhysical();
            case PLAYBACK -> showPlayback();
            case GENERIC -> showGeneric();
            case RESULTS -> {
                results.update(root.getWidth() - root.getPadX());
                boolean waiting = panels.players().players().stream().anyMatch(player -> player.local() && player.done());
                main(text(waiting ? "ClientGUI.results.waiting" : "GpuBoard.hud.menu.lobby"),
                      !waiting && enabled(done()) && !results.saving());
            }
            case STATUS -> showStatus();
            case BOT_ORDERS -> showBotOrders();
            case GAME -> showGame();
        }
        boolean band = variant == Variant.BOT_ORDERS && pause().paused();
        if (band != (pausedCell.getActor() != null)) {
            pausedCell.setActor(band ? pausedBand : null).padBottom(band ? 10 : 0);
        }
        if (band) {
            pausedNote.setText(victory().pending() ? "\u00B7 " + victoryWhen(victory()) : "");
        }
        // The hold and auto-declare modes (A.7 G15, A.8 H6) replace the span with their count, beside Stop.
        if (phase.isMovement() && panels.move().holdingRemaining() > 0) {
            span(text("GpuBoard.hud.dock.holding", panels.move().holdingRemaining()), UiTheme.AMBER);
        } else if (stopShown) {
            span(text("GpuBoard.hud.dock.autoDeclaring", panels.fire().autoDeclareRemaining()), UiTheme.AMBER);
        }
        if (shape.steps()) {
            stepsTip.setText(String.join("\n", panels.phase().turnDetails()));
        }
        // Wrapped labels (an unavailable option's reason) measure their height at their
        // width: laid out at its current width, the dock gives the HUD its settled height in this very frame.
        if (root.getWidth() > 0) {
            root.validate();
        }
        if (variant == Variant.STATUS || variant == Variant.GAME || variant == Variant.RESULTS) { drawer.close(); }
        drawer.update(!drawer.isOpen() ? null : drawer.form() == landingForm ? landings()
              : drawer.form() == mineForm ? mining()
              : drawer.form() != null ? launching() : drawer.isPicking() ? maneuvers() : more());
        more.pressed(drawer.isOpen() && drawer.isMenu());
    }

    Actor phaseHeading(Actor normal) {
        return variant == Variant.RESULTS ? results.announcement : normal;
    }

    /** The variant of the phase and turn (plan C.2). */
    private Variant variant() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        if (status.phase().isVictory() && results != null) { return Variant.RESULTS; }
        GpuHudData panels = inputs.frame().panels();
        GamePhase phase = playbackPhase();
        // Orders for an allied bot go out at once, outside the local turn too, but not while a move plays.
        if (!state.playbackBusy() && botTarget() != null) { return Variant.BOT_ORDERS; }
        // A game only bots play: the dock holds the game's own controls. The board sends the local player's Done in a
        // report once it has shown it (GamePause.paceToPlayback).
        if (pause().offered()) { return Variant.GAME; }
        if (state.overview || state.turnLocked(status) && !phase.isReport()) { return Variant.STATUS; }
        boolean turns = phase.isMovement() || phase.isFiring() || phase.isTargeting() || phase.isPhysical();
        if (phase.isInitiativeReport()) {
            return Variant.INITIATIVE;
        } else if (phase.isFiringReport() || phase.isPhysicalReport() || phase.isEndReport()) {
            return Variant.PLAYBACK;
        } else if (turns && !status.myTurn()) {
            return current() == null ? Variant.GENERIC : Variant.WAITING;
        } else if (phase.isMovement() && panels.move().active() && stranded(panels.move().entityId())) {
            // A walk-on unit no edge hex takes, an aerospace unit too: it can only leave the game.
            return Variant.ENTRY;
        } else if (phase.isMovement() && panels.move().active()
              && settingUpEntry(panels.move().entityId())) {
            // A walk-on unit sets up its entry first: its entry hex, facing, height, mode and setup are free. An
            // aerospace unit too, though MegaMek's clicks, not the planner, plot its flight once it entered.
            return Variant.ENTRY;
        } else if (phase.isMovement() && panels.move().active()
              && (panels.move().planner() || panels.move().traits().entering()
                    && panels.move().traits().flight() == null)) {
            // A walk-on unit before its entry hex has the plan's layout, so nothing moves once it enters.
            return Variant.PLAN;
        } else if (phase.isMovement() && panels.move().active() && panels.move().traits().flight() != null) {
            return Variant.FLIGHT;
        } else if ((phase.isFiring() || phase.isTargeting()) && panels.fire().active() && panels.fire().editable()) {
            return Variant.FIRE;
        } else if (phase.isPhysical() && panels.physical().active()) {
            return panels.physical().adjacentTargets().isEmpty() ? Variant.NO_PHYSICAL : Variant.PHYSICAL;
        }
        return Variant.GENERIC;
    }

    /** Whether {@code unitId} is still to walk on and no hex of its edge takes it (DeploymentReach). */
    private boolean stranded(int unitId) {
        GpuBattleStatus.UnitStatus unit = state.presented(unitId);
        return unit != null && unit.stranded() && unit.position() == null;
    }

    private boolean vectorEntry() {
        var flight = inputs.frame().panels().move().traits().flight();
        return variant == Variant.ENTRY && flight != null && flight.vector() && flight.space().plan() != null
              && flight.space().plan().placing();
    }

    /** Whether the walk-on unit {@code unitId} is setting up its entry (walk-on step 1). */
    private boolean settingUpEntry(int unitId) {
        GpuBoardSource.WalkOnEntry entry = walkOnEntry();
        return entry.stage() == GpuBoardSource.EntryStage.SETTING_UP && entry.unitId() == unitId;
    }

    /** Where the walk-on unit moving now stands in its entry, NONE without a source that knows. */
    private GpuBoardSource.WalkOnEntry walkOnEntry() {
        GpuBoardSource.WalkOnEntry entry = source == null ? null : source.walkOnEntry();
        return entry == null ? GpuBoardSource.WalkOnEntry.NONE : entry;
    }

    /**
     * The phase the dock shows: a running report plays under its transport, while the rest of the HUD holds the phase before
     * it until the playback ends (GpuHudState#presented).
     */
    private GamePhase playbackPhase() {
        GamePhase latest = state.latestPhase();
        return state.history.running() && (latest.isFiringReport() || latest.isPhysicalReport() || latest.isEndReport())
              ? latest : inputs.frame().status().phase();
    }

    /** The turn slot that acts now, or null. */
    private GpuBattleStatus.Slot current() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        int index = status.turnIndex();
        return index >= 0 && index < status.turns().size() ? status.turns().get(index) : null;
    }

    /**
     * Drops a confirmation and chosen options that no longer belong to the shown actor, target and orders: a twist
     * without queued attacks, the resolve disclosure without another unit to declare, or Hold all when the
     * movement turn changes or holding becomes unavailable.
     */
    private void forget() {
        GpuFireOrders.Snapshot fire = inputs.frame().panels().fire();
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        // The Tuning panel and the bot sheet stay open beside play; the other dialogs cover the board.
        boolean dialog = state.dialog != GpuHudState.Dialog.NONE && state.dialog != GpuHudState.Dialog.TUNING
              && state.dialog != GpuHudState.Dialog.BOTS;
        if (open != null && (inputs.dialog() != null || dialog || state.overview
              || inputs.frame().status().turnIndex() != confirmTurn
              || inputs.frame().status().round() != confirmRound
              || inputs.frame().status().phase() != confirmPhase)) {
            cancel();
        }
        if (open == Confirm.HOLD_ALL) {
            if (variant != Variant.PLAN || move.entityId() != confirmActor || !enabled(skip())
                  || move.holdingRemaining() > 0) {
                cancel();
            }
        } else if (open == Confirm.REMOVE) {
            if (variant != Variant.ENTRY || move.entityId() != confirmActor || !stranded(confirmActor)) {
                cancel();
            }
        } else if (open == Confirm.FLEE) {
            if (variant != Variant.PLAN || move.entityId() != confirmActor || !Objects.equals(fleeing(), confirmFlee)) {
                cancel();
            }
        } else if (variant != Variant.FIRE || fire.actorId() != confirmActor
              || open != null && (open.twist() ? fire.attacks().isEmpty() : othersToDeclare(fire) == 0)) {
            cancel();
        }
        GpuPhysicalOptions.Snapshot physical = inputs.frame().panels().physical();
        if (variant != Variant.PHYSICAL || physical.actorId() != chosenActor || physical.targetId() != chosenTarget) {
            chosen.clear();
        }
        chosenActor = physical.actorId();
        chosenTarget = physical.targetId();
        chosen.removeIf(id -> physical.options().stream().noneMatch(option -> option.id().equals(id)
              && option.available()));
    }

    /** Rebuilds the cells from the shape: the head's parts, the variant's rows, their dynamic buttons and the foot. */
    private void layout(Shape shape) {
        headCell.setActor(head).padBottom(7);
        head.clearChildren();
        head.add(title).left().minWidth(0);
        head.add().expandX();
        head.add(span).right().minWidth(shape.space() ? Value.PREF_WIDTH : Value.fixed(0));
        standChoiceCell = head.add((Table) null).right();
        nextUpCell = head.add((Table) null).right().minWidth(0);
        // Walk-on step 2: Setup takes the unit back to setting up its entry; showPlan fills the cell.
        entrySetupCell = head.add((UiButton) null).padLeft(0);
        // A unit that converts (a LAM, a QuadVee, a Mek with tracks) chooses its mode in the head, before it moves,
        // at the head's right edge, in line with More below.
        forms.clear();
        formTips.clear();
        for (int i = 0; i < shape.forms().size(); i++) {
            UiButton button = button("hud-mini", null, UiTheme.upper(shape.forms().get(i)), null, "dock-form-" + i);
            int index = i;
            onChange(button, () -> convert(index));
            forms.add(button);
            formTips.add(ui.tip(button));
            head.add(button).padLeft(i == 0 ? 10 : SEGMENT);
        }
        if (shape.stop()) {
            head.add(stop).padLeft(8);
        }
        row1.clearChildren();
        footRight.clearChildren();
        spaceButtons.clearChildren();
        if (shape.space()) {
            if (shape.more()) {
                head.add(more).width(SQUARE).height(26).padLeft(GAP);
            }
            row1.add(spaceReadout).growX().minWidth(0);
            Actor middle = shape.variant() == Variant.ENTRY ? entryVelocity : spaceAdvance;
            for (Actor button : List.of(turnLeft, middle, turnRight)) {
                var cell = spaceButtons.add(button).growX().height(TALL).padLeft(button == turnLeft ? 0 : SEGMENT);
                if (button == entryVelocity) {
                    cell.minWidth(Value.PREF_WIDTH);
                } else {
                    cell.uniformX().minWidth(0);
                }
            }
        }
        flightActions.clearChildren();
        row2.clearChildren();
        choices.clear();
        row1.defaults().padLeft(GAP);
        row2.defaults().padLeft(GAP).height(ACTION);
        switch (shape.variant()) {
            case PLAN -> {
                // The gaits as one segmented control, the elevation stepper, then the context slot at a fixed width.
                // The unit turns on the board (its arrows, a drag) or from More.
                boolean first = true;
                for (int i = 0; i < MODES.size(); i++) {
                    GpuMovePlan.Mode mode = MODES.get(i);
                    if ((mode != GpuMovePlan.Mode.BACK || shape.back())
                          && (mode != GpuMovePlan.Mode.RUN || shape.run())
                          && (mode != GpuMovePlan.Mode.JUMP || shape.jump())) {
                        row1.add(modes.get(i)).growX().uniformX().minWidth(0).height(TALL)
                              .padLeft(first ? GAP : SEGMENT);
                        first = false;
                    }
                }
                if (shape.elevation()) {
                    // A compact spinner: the elevation, then Go up over Go down.
                    row1.add(elevation).minWidth(ELEVATION).height(TALL);
                    Table spinner = new Table();
                    spinner.add(goUp).width(SPINNER).height((TALL - SEGMENT) / 2).row();
                    spinner.add(goDown).width(SPINNER).height((TALL - SEGMENT) / 2).padTop(SEGMENT);
                    row1.add(spinner).width(SPINNER).height(TALL).padLeft(SEGMENT);
                }
                if (shape.context()) {
                    row1.add(context).width(CONTEXT).height(TALL);
                }
                row2.add(undo).width(SQUARE);
            }
            case FLIGHT -> {
                if (shape.flightActions().contains(EDIT_RUN)) {
                    for (UiButton mode : groundModes.values()) {
                        row1.add(mode).growX().uniformX().minWidth(0).height(TALL);
                    }
                    row2.add(undo).width(SQUARE);
                    break;
                }
                // Decelerate and Accelerate around the velocity, Turn left and Turn right with their price, then the
                // altitude stepper. A spheroid in atmosphere has no velocity to change: its turns take the row.
                if (shape.space()) {
                    head.add(clearRoute).padLeft(GAP);
                } else if (!shape.spheroid()) {
                    row1.add(decelerate).growX().uniformX().minWidth(0).height(TALL);
                    row1.add(velocity).minWidth(VELOCITY).height(TALL);
                    row1.add(accelerate).growX().uniformX().minWidth(0).height(TALL);
                    row1.add(turnLeft).width(TURN_BUTTON).height(TALL);
                    row1.add(turnRight).width(TURN_BUTTON).height(TALL);
                } else {
                    row1.add(turnLeft).growX().uniformX().minWidth(0).height(TALL);
                    row1.add(turnRight).growX().uniformX().minWidth(0).height(TALL);
                }
                if (shape.elevation()) {
                    row1.add(elevation).minWidth(ELEVATION).height(TALL);
                    Table spinner = new Table();
                    spinner.add(goUp).width(SPINNER).height((TALL - SEGMENT) / 2).row();
                    spinner.add(goDown).width(SPINNER).height((TALL - SEGMENT) / 2).padTop(SEGMENT);
                    row1.add(spinner).width(SPINNER).height(TALL).padLeft(SEGMENT);
                }
                row2.add(undo).width(SQUARE);
            }
            case FIRE -> {
                row1.add(twistLeft).growX().uniformX().minWidth(0).height(PLAIN);
                row1.add(torso).minWidth(TORSO).height(PLAIN);
                row1.add(twistRight).growX().uniformX().minWidth(0).height(PLAIN);
                row2.add(clear).minWidth(0);
            }
            case PHYSICAL -> {
                for (GpuPhysicalOptions.Option option : rowOptions()) {
                    UiButton button = button("hud", null, option.label(), "",
                          "dock-option-" + option.id());
                    // The sub-label of an unavailable option wraps under its label (#dock .r1.opts .b.opt small).
                    Label sub = button.details.getFirst();
                    sub.setEllipsis(false);
                    sub.setWrap(true);
                    sub.setAlignment(Align.center);
                    button.getCell(sub).growX();
                    onChange(button, () -> choose(option.id()));
                    choices.add(button);
                    row1.add(button).growX().uniformX().minWidth(0).minHeight(ACTION).fillY();
                }
            }
            case PLAYBACK -> {
                row1.add(previous).width(SQUARE).height(PLAIN);
                // The play button takes the rest (.b.wide: flex 1); the speeds live in the utility row (the user's
                // decision of 2026-11-14).
                row1.add(play).growX().height(PLAIN);
                row1.add(next).width(SQUARE).height(PLAIN);
                row1.add(counter).minWidth(0).height(PLAIN).padLeft(GAP + 6).padRight(6);
                row2.add(replay).minWidth(0);
            }
            case RESULTS -> {
                headCell.setActor(results.heading).padBottom(10);
                row1.add(results.exports).growX().minWidth(0);
            }
            case WAITING, STATUS -> row2.add(waiting).growX().minWidth(0);
            case BOT_ORDERS -> {
                // The bot's actions; they go out at once. Move to and Add waypoint start a pick on the board.
                for (GpuBotDock.Action action : botRow()) {
                    UiButton button = button("hud", null, action.label(), null, "dock-bot-" + action.id());
                    onChange(button, () -> botAction(action.id()));
                    choices.add(button);
                    row1.add(button).growX().uniformX().minWidth(0).height(PLAIN);
                }
            }
            case ENTRY, GENERIC -> {
                // The placement row, deployment's and walk-on step 1's alike (battle HUD layout, zone 2): the height
                // stepper (lower, the height, higher) among the heights the unit could deploy at there, then its
                // starting setup, a tile per choice, the rest in More. Beside setup tiles it is as high as they are.
                // Another phase's generic row holds its first commands.
                float rowHeight = shape.setup().isEmpty() ? PLAIN : SETUP_TILE;
                if (shape.heights()) {
                    row1.add(heightDown).width(SQUARE).height(rowHeight);
                    row1.add(height).growX().minWidth(0).height(rowHeight);
                    row1.add(heightUp).width(SQUARE).height(rowHeight);
                }
                addSetupTiles(shape.setup(), setupRoom(shape.heights()));
                for (BoardScene.Command command : shape.variant() == Variant.GENERIC ? rowCommands()
                      : List.<BoardScene.Command>of()) {
                    UiButton button = button("hud", null, command.label(), null,
                          "dock-command-" + command.id());
                    onChange(button, () -> run(command.id()));
                    choices.add(button);
                    // MegaMek's labels differ in length: each button takes its caption's width and a share of the rest.
                    row1.add(button).growX().minWidth(0).height(PLAIN);
                }
            }
            default -> { }
        }
        // Without an option row (no adjacent enemy), or a placement or generic row with nothing in it, More closes the
        // action row.
        boolean moreInRow2 = shape.variant() == Variant.NO_PHYSICAL
              || (shape.variant() == Variant.GENERIC || shape.variant() == Variant.ENTRY) && shape.buttons().isEmpty()
              && !shape.space() && !shape.heights() && shape.setup().isEmpty();
        if (shape.more() && !moreInRow2 && !shape.space()) {
            row1.add(more).width(SQUARE).fillY();
        }
        if (shape.primary()) {
            row2.add(main).growX().minWidth(0);
        }
        if (shape.secondary()) {
            row2.add(secondary).minWidth(0);
        }
        if (shape.variant() == Variant.FIRE) {
            row2.add(resolve).minWidth(0);
        }
        if (shape.more() && moreInRow2) {
            row2.add(more).width(SQUARE);
        }
        // The first button of a row starts at its edge.
        for (Table row : List.of(row1, row2)) {
            if (!row.getCells().isEmpty()) {
                row.getCells().getFirst().padLeft(0);
            }
        }
        row1Cell.setActor(row1.getCells().isEmpty() ? null : row1).padBottom(row1.getCells().isEmpty() ? 0 : GAP);
        row2Cell.setActor(row2.getCells().isEmpty() ? null : row2);
        boolean flight = shape.variant() == Variant.FLIGHT && !shape.flightActions().contains(EDIT_RUN);
        standNoteCell.minHeight(shape.space() && shape.flightActions().contains(ACCELERATE)
              ? Value.fixed(40) : Value.MIN_HEIGHT);
        metersCell.setActor(shape.space() ? spaceButtons : flight ? meters : null)
              .padBottom(flight || shape.space() ? GAP + 2 : 0);
        layoutFlightActions(shape.flightActions());
        Table ground = groundRow.layout(shape.groundActions(), FLIGHT_ACTION, GAP);
        groundActionsCell.setActor(ground).padBottom(ground == null ? 0 : GAP);
        layoutTransport(shape.transport());
        // A bot lance's travel tiles: a row of tiles per group, each setting sent at once.
        travelRow.clearChildren();
        travelTiles.clear();
        for (List<String> ids : shape.travel()) {
            Table tiles = new Table();
            tiles.defaults().padLeft(GAP);
            for (String id : ids) {
                GpuSetupTile tile = new GpuSetupTile(ui, "dock-bot-travel-" + id, face -> chooseTravel(id, face));
                travelTiles.put(id, tile);
                // Each tile takes its value's width and a share of the rest, so "Wedge · Atlas" reads whole beside
                // "Walk".
                tiles.add(tile.button()).growX().minWidth(0).height(GpuSetupTile.HEIGHT);
            }
            if (!tiles.getCells().isEmpty()) {
                tiles.getCells().getFirst().padLeft(0);
            }
            travelRow.add(tiles).growX().minWidth(0).padTop(travelRow.getCells().isEmpty() ? 0 : GAP).row();
        }
        travelCell.setActor(travelRow.getCells().isEmpty() ? null : travelRow)
              .padTop(travelRow.getCells().isEmpty() ? 0 : GAP);

        foot.clearChildren();
        boolean hasFoot = shape.variant() != Variant.RESULTS && (!shape.space() || shape.steps());
        footCell.setActor(hasFoot ? foot : null).minHeight(hasFoot ? 26 : 0);
        foot.add(shape.legend() ? legend : footLine).growX().minWidth(0);
        if (shape.variant() == Variant.PLAN && !shape.attack()) {
            footRight.add(holdAll).padLeft(8);
            footRight.add(waypoint).padLeft(8);
            footRight.add(clearRoute).padLeft(8);
        } else if (shape.variant() == Variant.FLIGHT && !shape.space() && !shape.flightActions().contains(EDIT_RUN)) {
            footRight.add(clearRoute).padLeft(8);
        } else if (shape.variant() == Variant.PLAYBACK) {
            footRight.add(follow).padLeft(8);
        } else if (shape.variant() == Variant.GAME) {
            footRight.add(concededNote).padLeft(8);
        }
        if (shape.steps()) {
            footRight.add(steps).padLeft(8);
        }
        foot.add(footRight);
    }

    // ------------------------------------------------------------------ variants

    /** INITIATIVE_REPORT (B8, B10): who won and who moves first; Continue and the Tactical Genius reroll. */
    private void showInitiative() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        // The start-of-game deployment's initiative belongs to no round.
        head(status.round() > 0 ? text("GpuBoard.hud.dock.initiativeHead", status.round())
              : text("GpuBoard.hud.phase.deploymentOrder"), false);
        span(initiativeResult(status), UiTheme.MINT);
        main(text("GpuBoard.hud.dock.continue"), enabled(done()));
        secondary(text("GpuBoard.hud.dock.rerollInitiative"), true);
        foot("", "");
    }

    /**
     * The initiative result, "{winner} won, {first} moves first" with "you" for the local side (B8), by the status's
     * one winner and moves-first rules. Empty while the turn order is hidden (double blind) or not known.
     */
    private static String initiativeResult(GpuBattleStatus.Snapshot status) {
        GpuBattleStatus.InitiativeSide winner = GpuBattleStatus.winner(status.initiative());
        GpuBattleStatus.InitiativeSide first = GpuBattleStatus.movesFirst(status);
        if (winner == null || first == null) {
            return "";
        }
        boolean youWon = winner.side() == GpuBattleStatus.Side.OWN;
        boolean youFirst = first.side() == GpuBattleStatus.Side.OWN;
        String prefix = "GpuBoard.hud.dock." + (status.round() > 0 ? "initiative" : "deployment");
        if (youWon && youFirst) {
            return text(prefix + "YouWonFirst");
        } else if (youWon) {
            return text(prefix + "YouWon", first.name());
        } else if (youFirst) {
            return text(prefix + "YouFirst", winner.name());
        }
        return text(prefix + "Result", winner.name(), first.name());
    }

    /** The local movement plan (A.7 G2, G9-G16): modes, undo, confirm, hold and the route's foot line. */
    private void showPlan() {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuBattleStatus.UnitStatus unit = state.presented(move.entityId());
        GpuMoveAttack attack = move.attacks().shown();
        boolean armed = move.attacks().planned();
        boolean route = !move.route().isEmpty();
        head(text("GpuBoard.hud.dock.movementPlan", name(unit)), false);
        // A walk-on unit enters first: MegaMek's click on an entry hex places it, then the gaits plan.
        boolean entering = move.traits().entering();
        // A walk-on unit that entered names its entry hex, and goes back to setting it up with Setup.
        boolean entered = walkOnEntry().stage() == GpuBoardSource.EntryStage.ENTERED
              && walkOnEntry().unitId() == move.entityId();
        span(entering ? walkOnPrompt(unit) : entered ? entryHex(unit) : standSpan(move.traits().stand()),
              entering ? UiTheme.AMBER : UiTheme.MUTED);
        GpuStandUp stand = entering ? null : move.traits().stand();
        boolean choosing = stand != null && stand.able() && stand.carefulRoll() != null;
        boolean down = stand != null && !stand.able();
        GpuMovePlan.Step end = route ? move.route().getLast() : attack != null && !move.hover().isEmpty()
              ? move.hover().getLast() : null;
        showStand(stand, name(unit), end == null ? null
              : GpuUnitConditions.blastNote(state.presentedUnits(), move.entityId(), end.coords(), end.boardId()));
        showNextUp(entering || entered || choosing || attack != null ? null
              : nextToMove(inputs.frame().status(), move.entityId()));
        if ((entrySetupCell.getActor() != null) != entered) {
            entrySetupCell.setActor(entered ? entrySetup : null).padLeft(entered ? 8 : 0);
        }
        GpuMovePlan.Band band = end == null ? null : end.band();
        BoardScene.Command jump = command(JUMP);
        boolean vehicle = move.traits().vehicle();
        BoardScene.Command back = command(BACK_UP);
        for (int i = 0; i < MODES.size(); i++) {
            GpuMovePlan.Mode mode = MODES.get(i);
            UiButton button = modes.get(i);
            button.setText(UiTheme.upper(modeName(mode, vehicle)));
            String mp = unit == null ? "" : switch (mode) {
                case WALK, BACK -> String.valueOf(move.traits().walk() >= 0 ? move.traits().walk() : unit.walk());
                case RUN -> unit.run();
                default -> String.valueOf(unit.jump());
            };
            boolean explicit = move.explicit() && move.mode() == mode;
            button.pressed(explicit);
            // Why a gait the unit has is out this turn (immobile, stuck, down for Jump), written in place of its MP.
            String why = GpuMoveContext.modeReason(move, mode);
            boolean disabled = !GpuMoveContext.modeEnabled(move, mode, unit, jump, back);
            button.setDisabled(armed || disabled);
            button.details.getFirst().setText(disabled && why != null && !entering && !down ? why
                  : text("GpuBoard.hud.dock.mp", mp));
            // The route's last band is outlined (plan G2); Run covers boosted running and sprinting.
            boolean auto = !move.explicit() && band != null && switch (mode) {
                case WALK -> band == GpuMovePlan.Band.WALK;
                case BACK -> band == GpuMovePlan.Band.BACK;
                case RUN -> band == GpuMovePlan.Band.RUN || band == GpuMovePlan.Band.BOOST
                      || band == GpuMovePlan.Band.SPRINT;
                default -> band == GpuMovePlan.Band.JUMP;
            };
            TextButton.TextButtonStyle style = auto ? autoStyle : plainStyle;
            if (button.getStyle() != style) {
                button.setStyle(style);
            }
            // Only the chosen mode has a tooltip: a second click returns to the automatic mode.
            UiTip tip = modeTips.get(i);
            if (explicit) {
                tip.setText(i < MODE_KEYS.size() ? text("GpuBoard.hud.dock.modeAutoTip",
                      GpuHintLine.key(inputs.preferences(), MODE_KEYS.get(i)))
                      : text("GpuBoard.hud.dock.modeAutoTipNoKey"));
                button.addListener(tip);
            } else if (button.removeListener(tip)) {
                tip.hide();
            }
        }
        undo.setDisabled(!move.canUndo());
        showForms(move, entering);
        if (shown.elevation()) {
            showElevation(move);
        }
        if (shown.context()) {
            showContext();
        }
        GpuTransport transport = move.traits().transport();
        boolean carrying = transport != null && transport.planned();
        if (!shown.transport().isEmpty()) {
            showTransport(transport);
        }
        GpuGroundActions ground = move.traits().ground();
        boolean acting = (ground != null) && ground.planned();
        if (!shown.groundActions().isEmpty()) {
            groundRow.show(ground, name(unit));
        }
        List<String> line = new ArrayList<>();
        if (carrying) {
            line.add(transportLine(transport));
        }
        if (acting) {
            line.add(groundLine(ground));
        }
        if (!line.isEmpty()) {
            mainLine(String.join(" \u00B7 ", line));
        }
        // One button, named for what it does: Confirm move once anything is planned, else Hold position (as Fire
        // weapons and Hold fire share one in the firing phase).
        boolean planning = planning(move);
        if (attack != null) {
            Color accent = attack.accent();
            span(text(armed ? "GpuBoard.hud.attack.planned" : "GpuBoard.hud.attack.preview",
                  attack.label(), attack.name()), accent);
            attackOdds.setText(text("GpuBoard.hud.attack.hit", attack.roll(), attack.odds()));
            attackOdds.setColor(accent);
            attackDamage.setText(text("GpuBoard.hud.attack.onHit", attack.deals(), attack.name(), attack.takes()));
            attackRisk.setText(attack.dfa()
                  ? text("GpuBoard.hud.attack.dfaRisk", attack.landing(), attack.landingOdds())
                  : text("GpuBoard.hud.attack.chargeRisk"));
            main(armed ? text("GpuBoard.hud.attack.confirm", attack.label(), attack.name())
                  : text("GpuBoard.hud.dock.confirmMove"), armed && move.legal());
        } else {
            main(text(planning ? "GpuBoard.hud.dock.confirmMove" : "GpuBoard.hud.dock.holdPosition"),
                  planning ? enabled(done()) : enabled(command(holdId())));
        }
        GpuGroundActions.Flee flee = fleeing();
        if (flee != null) {
            secondary(fleeCaption(flee), true);
            if ((secondary.getStyle() != fleeStyle)) {
                secondary.setStyle(fleeStyle);
            }
        }
        tip(secondary, secondaryTip, flee != null ? text("GpuBoard.hud.ground.fleeTip", name(unit)) : null);
        waypoint.setDisabled(!move.canPin());
        clearRoute.setDisabled(!route && !carrying && !acting && !move.walkedOn());
        clearRouteTip.setText(text(route ? "GpuBoard.hud.dock.clearRoute"
              : entered ? "GpuBoard.hud.move.entry.setupTip"
              : move.walkedOn() ? "GpuBoard.hud.dock.withdrawWalkOn" : "GpuBoard.hud.dock.clearRoute"));
        holdAll.setDisabled(armed || !enabled(skip()) || move.holdingRemaining() > 0);
        if (open == Confirm.HOLD_ALL) {
            confirmation.text(text("GpuBoard.hud.dock.holdAllTitle"), text("GpuBoard.hud.dock.holdAllConfirm"),
                  text("GpuBoard.hud.dock.holdAllButton"), text("Cancel"));
        } else if ((open == Confirm.FLEE) && (flee != null)) {
            confirmation.text(text("GpuBoard.hud.ground.fleeTitle", name(unit)), text("GpuBoard.hud.ground.fleeConfirm",
                  name(unit)), fleeCaption(flee), text("Cancel"));
        }
        // The plan's facing: the route's last, or the unit's own without a route (E2b).
        String facing = GpuHudKit.facing(move.facing());
        legendWalk.setText(modeName(GpuMovePlan.Mode.WALK, vehicle));
        legendRun.setText(modeName(GpuMovePlan.Mode.RUN, vehicle));
        boolean runs = move.traits().runs();
        legendRunStrokeCell.setActor(runs ? legendRunStroke : null).padRight(runs ? 5 : 0);
        legendRunCell.setActor(runs ? legendRun : null).padRight(runs ? 10 : 0);
        if (route || attack != null) {
            String type = move.auto() && attack == null ? text("GpuBoard.hud.dock.modeAuto", move.typeLabel())
                  : move.typeLabel();
            // A unit without heat (a vehicle) has no heat to show.
            String rest = unit != null && unit.heatCapacity().isEmpty()
                  ? text("GpuBoard.hud.dock.moveFootNoHeat", type, facing)
                  : text("GpuBoard.hud.dock.moveFoot", type, facing, GpuHudKit.signed(move.heat()));
            foot(text("GpuBoard.hud.dock.moveCost", move.cost(), move.budget()), SEPARATOR + rest);
        } else {
            // The explicit mode's own word (E2b gearLabel): "walk", "run", "jump" or "Walk backwards".
            legendText.setText(move.explicit() ? text("GpuBoard.hud.dock.legendOnly", move.gearLabel(), facing)
                  : text("GpuBoard.hud.dock.legendAuto", facing));
        }
    }

    /**
     * Walk-on step 1 (Core Rulebook p. 224): the unit picks its entry hex, then turns, changes its height, mode and
     * setup, all free; Enter settles them and the plan takes over. Clear takes it back off its entry hex.
     */
    private void showEntry() {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuBattleStatus.UnitStatus unit = state.presented(move.entityId());
        if (stranded(move.entityId())) {
            showStranded(unit);
            return;
        }
        boolean placed = walkOnEntry().placed();
        String edge = unit == null || !unit.walksOn() ? ""
              : text("GpuBoard.hud.move.entry.from", IStartingPositions.getDisplayName(unit.walkOnZone()));
        // Enter follows Done: a setup that makes the entry step illegal can't enter.
        showPlacement(new Placement(unit, false, placed, placed ? edge : walkOnPrompt(unit),
              text("GpuBoard.hud.move.entry.enter"),
              placed && enabled(command(holdId())), text("GpuBoard.hud.move.entry.clear"), placed,
              text("GpuBoard.hud.move.entry.then"), placed ? text("GpuBoard.hud.move.entry.footReady",
              GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE)) : text("GpuBoard.hud.move.entry.footPick")));
        if (vectorEntry()) {
            showVectorEntry(move);
        }
    }

    private void showVectorEntry(GpuMovePlan.Snapshot move) {
        GpuFlight flight = move.traits().flight();
        var space = flight.space();
        spaceFacing.setText(GpuHudKit.facing(move.facing()));
        spaceTravelCaption.setText(text("SpaceFlight.drift"));
        spaceVelocity.setText(space.drift());
        spaceTravel.setText("");
        spaceThrustCaption.setText(text("SpaceFlight.entryHex"));
        spaceThrust.setText(space.plan().origin().getBoardNum());
        spaceThrust.setColor(UiTheme.TEXT);
        spaceSafe.setText("");
        spaceTurnCost.setText("");
        spaceRightCost.setText("");
        showSpaceEnd(space, true);
        entryFacing(turnLeft, turnLeftTip, (move.facing() + 5) % 6);
        entryFacing(turnRight, turnRightTip, (move.facing() + 1) % 6);
        initialVelocity.setText(UiTheme.upper(text("SpaceFlight.initial", flight.velocity())));
        var setup = setupChoice();
        if (setup != null && !setup.consequences().isEmpty()) {
            note(String.join(SEPARATOR, setup.consequences()), UiTheme.AMBER, "warn");
        } else if (space.offBoard()) {
            note(text("SpaceFlight.entryOff"), UiTheme.AMBER, "fly-off");
        } else {
            note(text(flight.velocity() == 0 ? "SpaceFlight.entryRest" : "SpaceFlight.entryMove",
                  space.end().getBoardNum()), UiTheme.MINT, "info");
        }
    }

    private static void entryFacing(UiButton button, UiTip tip, int facing) {
        button.setDisabled(false);
        button.setText(UiTheme.upper(text("SpaceFlight.face", GpuHudKit.facing(facing))));
        button.details.getFirst().setText(text("GpuBoard.hud.flight.turn.free"));
        tip.setText(text("SpaceFlight.entryFacing"));
    }

    /**
     * A walk-on unit no hex of its edge takes (a submarine on an edge without water): its turn can't end by entering,
     * so the main button removes it from the game, behind a confirmation, as deployment's Remove does.
     */
    private void showStranded(GpuBattleStatus.UnitStatus unit) {
        String edge = IStartingPositions.getDisplayName(unit.walkOnZone());
        showPlacement(new Placement(unit, false, false, "", text("GpuBoard.hud.move.entry.remove"), true,
              text("GpuBoard.hud.move.entry.clear"), false, "", text("GpuBoard.hud.move.entry.footStranded")));
        span(text("GpuBoard.hud.status.noEntry", edge), UiTheme.CORAL);
        if (open == Confirm.REMOVE) {
            confirmation.text(text("GpuBoard.hud.move.entry.removeTitle"),
                  text("GpuBoard.hud.move.entry.removeConfirm", name(unit), edge),
                  text("GpuBoard.hud.move.entry.remove"), text("Cancel"));
        }
    }

    /**
     * What a placement says, deployment's or walk-on step 1's: the unit, whether it deploys (else enters), whether it
     * stands on the board yet, the head's span (a prompt in amber until placed), the main button and whether it is ready, Clear and whether it clears, what follows the
     * main button once placed (empty for nothing) and the foot.
     */
    private record Placement(GpuBattleStatus.UnitStatus unit, boolean deploying, boolean placed, String span,
          String main, boolean ready, String clear, boolean clears, String then, String foot) { }

    /**
     * The placement's dock, deployment's and walk-on step 1's alike: the head ("ATLAS · Deploy", "ATLAS · Enter") and
     * its span, the height stepper, the start forms and the setup tiles; the main button and Clear; the placed hex, its facing and the setup's changes under the main button, then
     * what follows; the setup's consequences in amber in the foot, else how to go on.
     */
    private void showPlacement(Placement placement) {
        headCell.setActor(head).padBottom(7);
        head(text(placement.deploying() ? "GpuBoard.hud.deploy.head" : "GpuBoard.hud.move.entry.head",
              name(placement.unit())), false);
        span(placement.span(), placement.placed() ? UiTheme.MUTED : UiTheme.AMBER);
        showHeight(placement.deploying());
        showStartForms(startForms());
        GpuDeploySetup.Choice setup = shown.setup().isEmpty() ? null : setupChoice();
        showSetup(setup);
        main(placement.main(), placement.ready());
        secondary(placement.clear(), placement.clears());
        String line = deployLine(placement.unit(), setup);
        String then = placement.placed() ? placement.then() : "";
        mainLine(then.isEmpty() ? line : line.isEmpty() ? then : line + SEPARATOR + then);
        if (setup != null && !setup.consequences().isEmpty()) {
            // What the setup costs the unit, such as heat each turn, in amber.
            foot("", "\u25B2 " + String.join(SEPARATOR, setup.consequences()));
            footText.getStyle().fontColor = UiTheme.AMBER;
        } else {
            foot("", placement.foot());
        }
    }

    /**
     * An airborne aerospace unit's flight (TW aerospace movement): MegaMek plots the path from board clicks, and the
     * dock sets its velocity, turns, altitude and confirmation. The meters show the thrust spent and the hexes flown, the
     * note band what matters most next. A fighter flies its whole velocity: until it has, the main button says how many
     * hexes are owed and Fly on flies them straight ahead; at the map's edge it flies off. A walk-on unit enters first,
     * as in the plan.
     */
    private void showFlight() {
        flightHolds = false;
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuFlight flight = move.traits().flight();
        GpuBattleStatus.UnitStatus unit = state.presented(move.entityId());
        boolean entering = move.traits().entering();
        if (flight.actions().run() != null) {
            showGroundRun(flight.actions().run(), name(unit));
            return;
        }
        head(text("GpuBoard.hud.dock.flightPlan", name(unit)), false);
        GpuFlight.Spheroid spheroid = flight.spheroid();
        span(entering ? walkOnPrompt(unit) : spheroid != null ? text("GpuBoard.hud.flight.spheroid")
              : flight.scale() > 1 ? text("GpuBoard.hud.flight.scale", flight.scale())
              : "", entering ? UiTheme.AMBER : UiTheme.MUTED);
        flightStep(decelerate, decelerateTip, command(DECELERATE), entering, move.canUndo(), flight,
              flight.space() == null ? null : flight.space().decelerate());
        flightStep(accelerate, accelerateTip, command(ACCELERATE), entering, move.canUndo(), flight,
              flight.space() == null ? null : flight.space().accelerate());
        // A 1280 screen's dock is too narrow for the whole words beside the turns and the altitude.
        boolean narrow = inputs.metrics().dock() < NARROW_FLIGHT;
        decelerate.setText(UiTheme.upper(text(narrow ? "GpuBoard.hud.flight.decelShort"
              : "GpuBoard.hud.dock.decelerate")));
        accelerate.setText(UiTheme.upper(text(narrow ? "GpuBoard.hud.flight.accelShort"
              : "GpuBoard.hud.dock.accelerate")));
        String sub = flight.thrust() >= flight.max() ? "SpaceFlight.noThrust"
              : narrow ? "GpuBoard.hud.flight.velocityStepShort" : "GpuBoard.hud.flight.velocityStep";
        decelerate.details.getFirst().setText(UiTheme.upper(text(sub, "-1")));
        accelerate.details.getFirst().setText(UiTheme.upper(text(sub, "+1")));
        String turn = UiTheme.upper(text(flight.vector() ? "SpaceFlight.rotate" : "GpuBoard.hud.flight.turn"));
        turnLeft.setText(turn);
        turnRight.setText(turn);
        turnStep(turnLeft, turnLeftTip, flight.turnLeft(), !entering && (flight.vector()
              ? enabled(command(MoveCommand.MOVE_TURN_LEFT.getCmd())) : command(TURN) != null));
        turnStep(turnRight, turnRightTip, flight.turnRight(), !entering && (flight.vector()
              ? enabled(command(MoveCommand.MOVE_TURN_RIGHT.getCmd())) : command(TURN) != null));
        velocityValue.setText(flight.start() == flight.velocity() ? String.valueOf(flight.velocity())
              : flight.start() + "\u2192" + flight.velocity());
        velocityHexes.setText(flight.scale() > 1 ? text("GpuBoard.hud.flight.hexes", flight.velocity() * flight.scale())
              : "");
        if (flight.space() != null) {
            showSpace(flight, move, name(unit));
        } else {
            showMeters(flight);
        }
        showFlightActions(flight, move);
        undo.setDisabled(!move.canUndo());
        showForms(move, entering);
        if (shown.elevation()) {
            showElevation(move);
        }
        GpuFlightActions.Ramming ramming = flight.actions().ramming();
        if (flight.actions().landing().armed() != null) {
            hold(text("GpuBoard.hud.flight.landHeld"), List.of(land, verticalLand, landChoice));
        } else if (ramming.picking()) {
            hold(text("GpuBoard.hud.flight.ramPicking"), List.of(ram));
        } else if (ramming.armed() != null) {
            hold(text("GpuBoard.hud.flight.ramHeld"), List.of(ram));
        } else if (flight.actions().launching().planned() > 0) {
            hold(text("GpuBoard.hud.flight.launchHeld"), List.of(launch));
        }
        if (entering) {
            note(null, UiTheme.MUTED, "info");
            main(text("GpuBoard.hud.dock.confirmMove"), false);
        } else {
            showFlightNote(flight, name(unit));
            GpuFlightActions.Landing landing = flight.actions().landing();
            if (landing.armed() != null) {
                GpuFlightActions.Approach approach = landing.approach(landing.armed() == MoveStepType.VERTICAL_LAND);
                main(text("GpuBoard.hud.flight.landNow", approach.label(), approach.odds()),
                      enabled(done()) && approach.able());
            } else if (ramming.armed() != null) {
                GpuFlightActions.Ram armed = ramming.armed();
                main(text("GpuBoard.hud.flight.ramNow", armed.odds()), enabled(done()) && armed.able());
                tip(main, mainTip, armed.rolls());
            } else if (flight.actions().launching().planned() > 0) {
                main(text("GpuBoard.hud.flight.launchNow", flight.actions().launching().planned()), enabled(done()));
            } else if (ramming.preview() != null && !ramming.picking()) {
                main(text("GpuBoard.hud.flight.ramPreviewTitle", ramming.preview().odds()), false);
            } else if (ramming.picking()) {
                main(text("GpuBoard.hud.flight.ramPick"), false);
                tip(main, mainTip, text("GpuBoard.hud.flight.ramPickTip"));
            } else if (flyingOff(flight)) {
                BoardScene.Command off = command(FLY_OFF);
                main(off == null ? text("GpuBoard.hud.flight.flyOff") : off.label(), enabled(off));
            } else if (flight.left() > 0) {
                main(flight.space() != null ? text("SpaceFlight.confirm")
                      : text("GpuBoard.hud.flight.flyMore", flight.togo()), false);
                tip(main, mainTip, text("GpuBoard.hud.move.flightOwes", flight.togo()));
            } else {
                // Even without edits, Done must commit a walk-on unit's deployment.
                flightHolds = !move.walkedOn() && !move.canUndo() && enabled(skip()) && !skipIsDone();
                String action = flightHolds ? "GpuBoard.hud.dock.holdPosition" : "GpuBoard.hud.dock.confirmMove";
                if (flight.vector()) {
                    action = flight.space().offBoard() ? "GpuBoard.hud.flight.flyOff"
                          : flight.velocity() == 0 ? "SpaceFlight.stay" : "GpuBoard.hud.dock.confirmMove";
                }
                main(text(action), flightHolds || enabled(done()));
            }
        }
        if (flyingOn(flight, entering)) {
            GpuFlight.FlyOn on = flight.flyOn();
            String key = switch (on.stop()) {
                case TURN -> "GpuBoard.hud.flight.flyToTurn";
                case FREE_TURN -> "GpuBoard.hud.flight.flyToFreeTurn";
                case STRAIGHT -> "GpuBoard.hud.flight.flyOn";
            };
            secondary(text(flight.space() == null ? key : "SpaceFlight.moveOn", on.hexes()) + " \u2191", true);
            tip(secondary, secondaryTip, text(key + "Tip", on.hexes()));
            if (secondary.getStyle() != leadingStyle) {
                secondary.setStyle(leadingStyle);
            }
        }
        clearRoute.setDisabled(!move.canUndo() && !move.walkedOn());
        clearRouteTip.setText(text(!move.canUndo() && move.walkedOn()
              ? "GpuBoard.hud.dock.withdrawWalkOn" : "GpuBoard.hud.dock.clearRoute"));
        String fuel = flight.fuel() < 0 ? "" : flight.fuelUsed() > 0
              ? text("GpuBoard.hud.flight.fuelBurns", flight.fuel(), flight.fuelUsed())
              : text("GpuBoard.hud.flight.fuel", flight.fuel());
        if (flight.space() == null) {
            foot("", text("GpuBoard.hud.flight.foot", GpuHudKit.facing(move.facing()))
                  + (fuel.isEmpty() ? "" : SEPARATOR + fuel));
        } else {
            span(flight.overThrust() ? text("SpaceFlight.over") + (fuel.isEmpty() ? "" : SEPARATOR + fuel) : fuel,
                  flight.overThrust() ? UiTheme.AMBER : UiTheme.MUTED);
            foot("", "");
        }
    }

    private void showGroundRun(GpuGroundRun.View run, String name) {
        head(text("GroundRun.title", name), false);
        span(run.altitude(), run.kind().loss > 0 ? UiTheme.AMBER : UiTheme.MUTED);
        groundModes.forEach((kind, button) -> button.pressed(kind == run.kind()));
        shorter.setDisabled(run.length() <= 1);
        longer.setDisabled(run.length() >= run.limit());
        boolean multi = run.choices() > 1;
        runTarget.setDisabled(!multi);
        runTarget.setText(run.kind() == Kind.STRAFE ? text("GroundRun.max", run.length())
              : run.kind() == Kind.ALTITUDE ? text("GroundRun.drop", run.target()) : run.target());
        actionSub(runTarget, multi ? text(run.kind() == Kind.ALTITUDE ? "GroundRun.nextHex" : "GroundRun.nextTarget")
              : text("GroundRun.hexes", run.preview().hexes().size()));
        runTargetTip.setText(run.target());
        runItem.setText(run.item());
        actionSub(runItem, run.store());
        runItemTip.setText(text("GroundRun.itemTip", run.item(), run.store()));
        runItem.setDisabled(run.items() < 2);
        runToggle.setText(text(run.selected() ? "GroundRun.remove" : "GroundRun.add"));
        runToggle.pressed(run.selected());
        runToggle.setDisabled(run.items() == 0);
        note(run.note(), run.warning() ? UiTheme.AMBER : UiTheme.MINT, run.warning() ? "warn" : "info");
        undo.setDisabled(false);
        clearRoute.setDisabled(true);
        main(text(run.pinned() ? "GroundRun.confirm" : "GroundRun.pin"), enabled(done()) && run.ready());
        tip(main, mainTip, run.ready() ? text("GroundRun.commitTip", run.attackPhase()) : run.note());
        secondary(text("GroundRun.back"), true);
        tip(secondary, secondaryTip, text("GroundRun.backTip"));
        foot(run.summary(), SEPARATOR + (run.pinned() ? text("GroundRun.resolve", run.attackPhase()) : text("GroundRun.hover")));
    }

    /**
     * An armed landing or ram ends the move, and picking a ram's target holds the flight, so its other controls wait,
     * each saying why ({@code held}), all but {@code kept}; the evade preview goes with them.
     */
    private void hold(String held, List<UiButton> kept) {
        List<UiButton> buttons = List.of(decelerate, accelerate, turnLeft, turnRight, goUp, goDown, maneuver, evade,
              land, verticalLand, landChoice, hover, ram, launch, spaceAdvance);
        List<UiTip> tips = List.of(decelerateTip, accelerateTip, turnLeftTip, turnRightTip, goUpTip, goDownTip,
              maneuverTip, evadeTip, landTip, verticalLandTip, landChoiceTip, hoverTip, ramTip, launchTip, spaceAdvanceTip);
        for (int i = 0; i < buttons.size(); i++) {
            if (!kept.contains(buttons.get(i))) {
                buttons.get(i).setDisabled(true);
                tips.get(i).setText(held);
            }
        }
        evadePreview = 0;
    }

    private void showSpace(GpuFlight flight, GpuMovePlan.Snapshot move, String name) {
        GpuFlight.Space space = flight.space();
        boolean vector = space.vector();
        String facing = GpuHudKit.facing(move.facing());
        head(text(vector ? "SpaceFlight.vector" : "SpaceFlight.standard", name), false);
        spaceFacing.setText(facing);
        spaceTravelCaption.setText(text(vector ? "SpaceFlight.drift" : "SpaceFlight.velocity"));
        spaceVelocity.setText(vector ? space.drift() : flight.start() == flight.velocity()
              ? String.valueOf(flight.velocity()) : text("SpaceFlight.change", flight.start(), flight.velocity()));
        spaceTravel.setText(vector ? "" : flight.velocity() == 0 ? text("SpaceFlight.stationary")
              : flight.togo() == 0 ? text("SpaceFlight.complete")
              : text(flight.flown() == 0 ? "GpuBoard.hud.move.flightOwes" : "SpaceFlight.left", flight.togo()));
        spaceThrustCaption.setText(text("SpaceFlight.thrustLabel"));
        spaceThrust.setText(text("SpaceFlight.spent", flight.thrust(), flight.max()));
        spaceThrust.setColor(flight.overThrust() ? UiTheme.AMBER : UiTheme.TEXT);
        spaceSafe.setText(text("SpaceFlight.safe", flight.safe()));
        int left = flight.turnLeft().cost();
        int right = flight.turnRight().cost();
        spaceTurnCost.setText(left != right ? text("SpaceFlight.leftCost", left)
              : text(vector ? "SpaceFlight.rotateCost" : "SpaceFlight.currentCost", left));
        spaceTurnCost.setColor(left > flight.remaining() ? UiTheme.AMBER : UiTheme.ACCENT);
        spaceRightCost.setText(left != right ? text("SpaceFlight.rightCost", right) : "");
        spaceRightCost.setColor(right > flight.remaining() ? UiTheme.AMBER : UiTheme.ACCENT);
        showSpaceEnd(space, vector || flight.left() == 0);
        boolean able = space.next() != null && (!vector || enabled(command(MoveCommand.MOVE_THRUST.getCmd())));
        spaceAdvance.setDisabled(!able || move.traits().entering());
        spaceAdvance.setText(UiTheme.upper(vector ? text("SpaceFlight.thrust", facing) : text("SpaceFlight.move")));
        String next = !able ? (!vector && flight.left() == 0 ? "" : text("GpuBoard.hud.flight.act.unavailable"))
              : vector ? text("SpaceFlight.burn",
              space.nextOffBoard() ? text("SpaceFlight.off") : space.next().getBoardNum()) : text("SpaceFlight.coast");
        spaceAdvance.details.getFirst().setText(UiTheme.upper(next));
        spaceAdvanceTip.setText(text(vector ? "SpaceFlight.thrustTip" : "SpaceFlight.moveTip"));
    }

    private void showSpaceEnd(GpuFlight.Space space, boolean finalHex) {
        spaceEndCaption.setText(text(finalHex ? "SpaceFlight.end" : "SpaceFlight.straight"));
        spaceEnd.setText(space.offBoard() ? text("SpaceFlight.off") : space.end().getBoardNum());
        spaceEnd.setColor(space.offBoard() ? UiTheme.AMBER : space.vector() ? UiTheme.MINT : UiTheme.TEXT);
    }

    /** The thrust meter (spent of the safe thrust, the maximum) and the flown one (hexes flown of the velocity's). */
    private void showMeters(GpuFlight flight) {
        thrustMeter.set(flight.thrust(), flight.safe(), flight.max());
        GpuFlightActions.Evade evading = flight.actions().evade();
        thrustCaption.setText(text("GpuBoard.hud.flight.thrust", flight.thrust(), flight.safe())
              + (evading.planned() ? " " + text("GpuBoard.hud.flight.thrustEvade", evading.cost()) : ""));
        thrustCaption.setColor(flight.overThrust() ? UiTheme.AMBER : UiTheme.MUTED);
        thrustMax.setText(text("GpuBoard.hud.flight.max", flight.max()));
        GpuFlightActions.Landing landing = flight.actions().landing();
        if (landing.shown() != null) {
            boolean vertical = landing.shown() == MoveStepType.VERTICAL_LAND;
            GpuFlightActions.Approach approach = landing.approach(vertical);
            int required = vertical ? 1 : approach.length();
            int clear = approach.able() ? required : Math.max(0, approach.distance() - 1);
            flownMeter.set(clear, 0, required);
            flownCaption.setText(vertical ? text("GpuBoard.hud.flight.act.landVertical")
                  : text("GpuBoard.hud.flight.runway", approach.length()));
            flownToGo.setText(approach.able() ? text("GpuBoard.hud.flight.landPreview", approach.label(),
                  approach.odds()) : text("GpuBoard.hud.flight.blocked"));
            flownToGo.setColor(approach.able() ? UiTheme.MINT : UiTheme.CORAL);
            return;
        }
        flownToGo.setColor(UiTheme.MUTED);
        GpuFlight.Spheroid spheroid = flight.spheroid();
        if (spheroid != null) {
            // A spheroid's flown meter is its hexes of the reach 1 thrust buys.
            flownMeter.set(Math.min(flight.flown(), spheroid.reach()), 0, spheroid.reach());
            flownCaption.setText(flight.flown() == 0 ? text("GpuBoard.hud.flight.movedNone", spheroid.reach())
                  : text("GpuBoard.hud.flight.moved", flight.flown(), spheroid.reach()));
            flownToGo.setText("");
            return;
        }
        flownMeter.set(flight.flown(), 0, flight.total());
        flownCaption.setText(flight.total() == 0 ? text("GpuBoard.hud.flight.flownNone")
              : text("GpuBoard.hud.flight.flown", flight.flown(), flight.total()));
        flownToGo.setText(flight.togo() > 0 ? text("GpuBoard.hud.flight.toGo", flight.togo()) : "");
    }

    /**
     * The flight's action slots that apply to the unit, while MegaMek offers their commands: Maneuver for a unit with
     * maneuvers, Evade, its landing slot, Ram and a carrier's Launch. None while a walk-on unit sets up its entry.
     */
    private List<String> flightSlots() {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuFlight flight = move.traits().flight();
        if (flight == null || move.traits().entering()) {
            return List.of();
        }
        GpuFlightActions actions = flight.actions();
        if (actions.run() != null) {
            return List.of(EDIT_RUN);
        }
        List<String> slots = new ArrayList<>();
        boolean standardSpace = flight.space() != null && !flight.vector();
        if (standardSpace) {
            slots.add(DECELERATE);
            slots.add(ACCELERATE);
        }
        if (!actions.maneuvers().isEmpty() && command(MANEUVER) != null) {
            slots.add(MANEUVER);
        }
        if (command(EVADE) != null) {
            slots.add(EVADE);
        }
        if (flight.space() == null) {
            slots.addAll(landingSlots(actions.landing()));
        }
        if (actions.ground()) {
            slots.add(GROUND_RUN);
        }
        // MegaMek's Ram may be disabled once its step is plotted, so a ram in progress keeps its slot itself.
        if (!standardSpace && (command(RAM) != null || actions.ramming().picking() || actions.ramming().armed() != null)) {
            slots.add(RAM);
        }
        if (actions.carrier() && (command(LAUNCH) != null || actions.launching().planned() > 0)) {
            slots.add(LAUNCH);
        }
        return slots;
    }

    /**
     * The landing slot: Land, V-Land for a spheroid, or for a VSTOL one slot that opens the choice of both; a VSTOL
     * that can't land now hovers instead.
     */
    private List<String> landingSlots(GpuFlightActions.Landing landing) {
        // MegaMek's Land is disabled once a step is plotted, so an armed landing keeps its slot itself.
        boolean armed = landing.armed() != null;
        boolean horizontal = landing.horizontal() && (armed || command(LAND) != null);
        boolean vertical = landing.vertical() && (armed || command(VERTICAL_LAND) != null);
        boolean lands = armed || horizontal && enabled(command(LAND)) || vertical && enabled(command(VERTICAL_LAND));
        if (landing.hovers() && !lands && command(HOVER) != null) {
            return List.of(HOVER);
        }
        // A VSTOL gets one slot that opens the choice: two halves of a slot cut both captions short.
        if (horizontal && vertical) {
            return List.of(LANDING);
        }
        List<String> slots = new ArrayList<>();
        if (horizontal) {
            slots.add(LAND);
        }
        if (vertical) {
            slots.add(VERTICAL_LAND);
        }
        return slots;
    }

    /** The flight's actions row: a slot per action. */
    private void layoutFlightActions(List<String> slots) {
        if (slots.contains(EDIT_RUN)) {
            flightActions.add(shorter).width(28).height(FLIGHT_ACTION);
            flightActions.add(runTarget).growX().prefWidth(72).minWidth(0).height(FLIGHT_ACTION).padLeft(SEGMENT);
            flightActions.add(longer).width(28).height(FLIGHT_ACTION).padLeft(SEGMENT);
            flightActions.add(runItem).growX().prefWidth(104).minWidth(0).height(FLIGHT_ACTION).padLeft(GAP);
            flightActions.add(runToggle).width(64).height(FLIGHT_ACTION).padLeft(SEGMENT);
            flightActionsCell.setActor(flightActions).padBottom(GAP);
            return;
        }
        // The landing choice renames Land and V-Land while it holds them.
        land.setText(UiTheme.upper(text("GpuBoard.hud.flight.act.land")));
        verticalLand.setText(UiTheme.upper(text("GpuBoard.hud.flight.act.verticalLand")));
        for (String slot : slots) {
            var cell = flightActions.add(flightActionButton(slot)).growX().minWidth(0).height(FLIGHT_ACTION).padLeft(GAP);
            if (slots.contains(ACCELERATE)) {
                // Leave room for Evade's modifier beside the shorter speed controls.
                cell.prefWidth(slot.equals(ACCELERATE) || slot.equals(DECELERATE) ? 82 : 130);
            } else {
                cell.uniformX();
            }
        }
        if (!flightActions.getCells().isEmpty()) {
            flightActions.getCells().getFirst().padLeft(0);
        }
        boolean any = !flightActions.getCells().isEmpty();
        flightActionsCell.setActor(any ? flightActions : null).padBottom(any ? GAP : 0);
    }

    /** The Confirm's sub-line for a carrier's plan: "UNLOAD 2", "LOAD 1", or both. */
    private String transportLine(GpuTransport transport) {
        List<String> parts = new ArrayList<>();
        if (transport.unloads() > 0) {
            parts.add(text("GpuBoard.hud.transport.unloadCount", transport.unloads()));
        }
        if (transport.loads() > 0) {
            parts.add(text("GpuBoard.hud.transport.loadCount", transport.loads()));
        }
        return UiTheme.upper(String.join(SEPARATOR, parts));
    }

    /** A carrier's chip: the button, and the check it shows once planned. */
    private record TransportChip(UiButton button, UiKit.Icon check, Cell<Label> sub) { }

    /** The chips of a carrier's dock rows (Shape#transport): those aboard, then those that can board. */
    private static List<String> transportIds(@Nullable GpuTransport transport) {
        if ((transport == null) || !transport.shows()) {
            return List.of();
        }
        return Stream.concat(transport.cargo().stream().map(cargo -> "u" + cargo.id()),
              transport.riders().stream().map(rider -> "l" + rider.id())).toList();
    }

    /** The carrier's rows, ABOARD and AT MOVEMENT END, a strip caption then two chips a line. */
    private void layoutTransport(List<String> ids) {
        transportBox.clearChildren();
        transportChips.clear();
        transportStrip(ids.stream().filter(id -> id.startsWith("u")).toList(), "GpuBoard.hud.transport.aboard");
        transportStrip(ids.stream().filter(id -> id.startsWith("l")).toList(), "GpuBoard.hud.transport.atMoveEnd");
        boolean any = !ids.isEmpty();
        transportCell.setActor(any ? transportBox : null).padBottom(any ? GAP : 0);
    }

    private void transportStrip(List<String> ids, String key) {
        for (int first = 0; first < ids.size(); first += TRANSPORT_CHIPS) {
            float top = transportBox.getCells().isEmpty() ? 0 : GAP;
            if (top > 0) {
                transportBox.row();
            }
            Label caption = ui.label(first == 0 ? UiTheme.upper(text(key)) : "", "hud-caption", 9.5f, UiTheme.MUTED);
            caption.setWrap(true);
            transportBox.add(caption).width(TRANSPORT_CAPTION).left().padRight(GAP).padTop(top);
            Table chips = new Table();
            for (int i = first; i < first + TRANSPORT_CHIPS; i++) {
                Cell<Actor> cell;
                if (i < ids.size()) {
                    String id = ids.get(i);
                    TransportChip chip = transportChip(id);
                    transportChips.put(id, chip);
                    cell = chips.add((Actor) chip.button());
                } else {
                    // A lone last chip keeps the width of those above it
                    cell = chips.add((Actor) null);
                }
                cell.growX().uniformX().minWidth(0).height(FLIGHT_ACTION).padLeft(i == first ? 0 : GAP);
            }
            transportBox.add(chips).growX().minWidth(0).padTop(top);
        }
    }

    /** A chip: the unit's glyph, its name over what it does, and the action word (UNLOAD, LOAD) at the right. */
    private TransportChip transportChip(String id) {
        boolean aboard = id.startsWith("u");
        int unitId = Integer.parseInt(id.substring(1));
        UiButton button = button("hud", null, "", "", "dock-transport-" + id);
        Label name = button.getLabel();
        Label sub = button.details.getFirst();
        UiKit.size(name, "hud-small", 12);
        UiKit.size(sub, "hud-sub", 9);
        name.setAlignment(Align.left);
        sub.setAlignment(Align.left);
        button.clearChildren();
        UiKit.Icon glyph = ui.icon(aboard ? "unit" : "add", 17, Color.WHITE);
        button.icons.add(glyph);
        button.add(glyph).padRight(7);
        Table lines = new Table();
        lines.add(name).growX().minWidth(0).row();
        Cell<Label> subCell = lines.add(sub).growX().minWidth(0).padTop(1);
        button.add(lines).growX().minWidth(0);
        UiKit.Icon check = ui.icon("check", 13, Color.WHITE);
        button.icons.add(check);
        button.add(check).padLeft(6).padRight(2);
        Label word = ui.label(UiTheme.upper(text(aboard ? "GpuBoard.hud.transport.unload"
              : "GpuBoard.hud.transport.load")), "hud-caption", 10.5f, Color.WHITE);
        button.icons.add(word);
        button.add(word);
        button.pad(0, 8, 0, 8);
        onChange(button, () -> {
            if (aboard) {
                source.moves().unload(unitId);
            } else {
                source.moves().load(unitId);
            }
        });
        return new TransportChip(button, check, subCell);
    }

    /**
     * The carrier's chips: a planned load or unload lit in mint with a check, pressed again to take it back; the unit
     * whose hex is being picked outlined in white; a unit that can't leave now disabled, saying why.
     */
    private void showTransport(@Nullable GpuTransport transport) {
        if (transport == null) {
            return;
        }
        int picking = (transport.pick() == null) ? Entity.NONE : transport.pick().unitId();
        for (GpuTransport.Cargo cargo : transport.cargo()) {
            TransportChip chip = transportChips.get("u" + cargo.id());
            if (chip == null) {
                continue;
            }
            boolean open = cargo.id() == picking;
            // The caption, the check and the mint fill already say what a plain load or unload does
            String sub = open ? text("GpuBoard.hud.transport.sub.picking")
                  : !cargo.able() ? GpuMovePlan.capitalised(cargo.why())
                  : cargo.planned() ? (cargo.to() == null ? "" : text("GpuBoard.hud.transport.sub.unloadsBeside"))
                  : cargo.beside() ? text("GpuBoard.hud.transport.sub.pickBeside") : "";
            showChip(chip, cargo.name(), sub, cargo.planned(), open, !cargo.able() && !cargo.planned());
        }
        for (GpuTransport.Rider rider : transport.riders()) {
            TransportChip chip = transportChips.get("l" + rider.id());
            if (chip != null) {
                showChip(chip, rider.name(), "", rider.planned(), false, false);
            }
        }
    }

    private void showChip(TransportChip chip, String name, String sub, boolean planned, boolean open,
          boolean disabled) {
        UiButton button = chip.button();
        button.setText(name);
        actionSub(button, sub);
        // A chip with nothing to add under its name centres the name
        Label subLabel = button.details.getFirst();
        boolean hasSub = !sub.isEmpty();
        if ((chip.sub().getActor() != null) != hasSub) {
            chip.sub().setActor(hasSub ? subLabel : null).padTop(hasSub ? 1 : 0);
            chip.sub().getTable().invalidateHierarchy();
        }
        button.setDisabled(disabled);
        TextButton.TextButtonStyle style = planned ? armedStyle : open ? autoStyle : plainStyle;
        if (button.getStyle() != style) {
            button.setStyle(style);
        }
        chip.check().setVisible(planned);
    }

    private UiButton flightActionButton(String slot) {
        if (slot.equals(DECELERATE)) {
            return decelerate;
        } else if (slot.equals(ACCELERATE)) {
            return accelerate;
        }
        if (slot.equals(GROUND_RUN)) {
            return groundRun;
        }
        if (slot.equals(MANEUVER)) {
            return maneuver;
        } else if (slot.equals(EVADE)) {
            return evade;
        } else if (slot.equals(LAND)) {
            return land;
        } else if (slot.equals(VERTICAL_LAND)) {
            return verticalLand;
        } else if (slot.equals(LANDING)) {
            return landChoice;
        } else if (slot.equals(HOVER)) {
            return hover;
        } else if (slot.equals(RAM)) {
            return ram;
        }
        return launch;
    }

    /**
     * The flight's actions: each slot's state and a short sub-label, the reason it can't be used when it can't, and
     * Evade pressed in amber while the path evades.
     */
    private void showFlightActions(GpuFlight flight, GpuMovePlan.Snapshot move) {
        GpuFlightActions actions = flight.actions();
        List<String> slots = shown.flightActions();
        evadePreview = 0;
        if (slots.contains(MANEUVER)) {
            showManeuver(actions);
        }
        if (slots.contains(EVADE)) {
            showEvade(actions.evade());
        }
        GpuFlightActions.Landing landing = actions.landing();
        for (UiButton button : List.of(land, verticalLand)) {
            showLand(button, landing, button == verticalLand, move.canUndo());
        }
        if (slots.contains(LANDING)) {
            showLandChoice(landing);
        }
        BoardScene.Command hoverCommand = command(HOVER);
        hover.setDisabled(!enabled(hoverCommand));
        hover.pressed(landing.hovering());
        actionSub(hover, text(landing.hovering() ? "GpuBoard.hud.flight.act.hovering"
              : enabled(hoverCommand) ? "GpuBoard.hud.flight.act.hoverReady" : "GpuBoard.hud.flight.act.unavailable"));
        hoverTip.setText(hoverCommand == null ? "" : hoverCommand.label());
        BoardScene.Command ramCommand = command(RAM);
        showRam(actions.ramming(), ramCommand);
        showLaunch(actions.launching(), command(LAUNCH));
    }

    /**
     * Launch (mock 7): pressed while the path launches craft, saying how many, or while its form is open; a carrier
     * launches only once its velocity is flown, and the tooltip says so until then.
     */
    private void showLaunch(GpuFlightActions.Launching launching, @Nullable BoardScene.Command command) {
        int planned = launching.planned();
        launch.pressed((planned > 0) || (drawer.form() == launchForm));
        if (planned > 0) {
            launch.setDisabled(false);
            actionSub(launch, text("GpuBoard.hud.flight.act.launching", planned));
            launchTip.setText(text("GpuBoard.hud.flight.act.launchArmedTip"));
        } else if (launching.able() == 0) {
            launch.setDisabled(true);
            actionSub(launch, text("GpuBoard.hud.flight.act.launchNone"));
            launchTip.setText(command == null ? "" : command.label());
        } else {
            launch.setDisabled((launching.why() != null) || (command == null));
            actionSub(launch, text("GpuBoard.hud.flight.act.launchReady", launching.able()));
            launchTip.setText(launching.why() != null ? launching.why()
                  : text("GpuBoard.hud.flight.act.launchTip"));
        }
    }

    /**
     * Ram (mock 7): pressed while the map picks its target, saying how many it can reach, and once armed, naming it;
     * a second click leaves the ram either way. Outside the picker it needs at least one legal target.
     */
    private void showRam(GpuFlightActions.Ramming ramming, @Nullable BoardScene.Command command) {
        GpuFlightActions.Ram armed = ramming.armed();
        ram.pressed(ramming.picking() || armed != null);
        if (armed != null) {
            ram.setDisabled(false);
            actionSub(ram, text("GpuBoard.hud.flight.act.ramArmed", armed.name(), armed.odds()));
            ramTip.setText(text("GpuBoard.hud.flight.act.ramArmedTip"));
        } else if (ramming.searching() && !ramming.picking()) {
            ram.setDisabled(true);
            actionSub(ram, text("GpuBoard.hud.flight.act.ramChecking"));
            ramTip.setText(text("GpuBoard.hud.flight.act.ramChecking"));
        } else if (ramming.picking() || enabled(command)) {
            int able = ramming.able();
            ram.setDisabled(!ramming.picking() && able == 0);
            actionSub(ram, able == 0 ? text("GpuBoard.hud.flight.act.ramNone")
                  : text("GpuBoard.hud.flight.act.ramInReach", able));
            if (ramming.picking()) {
                ramTip.setText(text("GpuBoard.hud.flight.act.ramPickingTip"));
            } else if (able > 0) {
                ramTip.setText(text("GpuBoard.hud.flight.act.ramReadyTip"));
            } else {
                String reasons = ramming.targets().stream().map(GpuFlightActions.Ram::why).distinct().limit(3)
                      .collect(Collectors.joining("\n"));
                ramTip.setText(reasons.isEmpty() ? text("GpuBoard.hud.flight.act.ramEmpty") : reasons);
            }
        } else {
            ram.setDisabled(true);
            actionSub(ram, text("GpuBoard.hud.flight.act.unavailable"));
            ramTip.setText(command == null ? "" : command.label());
        }
    }

    /**
     * Land or V-Land: pressed once armed, where a second click cancels; ready with its strip and control roll;
     * blocked, how far ahead, with MegaMek's reason in the tooltip; or why it can't land now.
     */
    private void showLand(UiButton button, GpuFlightActions.Landing landing, boolean down, boolean moved) {
        BoardScene.Command command = command(down ? VERTICAL_LAND : LAND);
        GpuFlightActions.Approach approach = landing.approach(down);
        boolean armed = landing.armed() == (down ? MoveStepType.VERTICAL_LAND : MoveStepType.LAND);
        boolean able = armed || approach.able() && (enabled(command) || landing.armed() != null);
        button.setDisabled(!able);
        button.pressed(armed);
        String sub;
        String tip;
        if (armed) {
            sub = text("GpuBoard.hud.flight.act.landArmed", approach.label());
            tip = text("GpuBoard.hud.flight.act.landArmedTip");
        } else if (able) {
            sub = down ? text("GpuBoard.hud.flight.act.landHere", approach.label())
                  : text("GpuBoard.hud.flight.act.landStrip", approach.length(), approach.label());
            tip = text("GpuBoard.hud.flight.act.landReadyTip", approach.label(), approach.odds());
        } else if (approach.why() != null) {
            sub = approach.distance() > 0 ? text("GpuBoard.hud.flight.act.landBlocked", approach.distance())
                  : text("GpuBoard.hud.flight.act.landBlockedHere");
            tip = approach.why();
        } else {
            sub = text(moved ? "GpuBoard.hud.flight.act.landFirst"
                  : landing.altitude() != 1 ? "GpuBoard.hud.flight.act.landAltitude"
                  : "GpuBoard.hud.flight.act.unavailable");
            tip = command == null ? "" : text("GpuBoard.hud.flight.act.landTip", command.label());
        }
        actionSub(button, sub);
        (down ? verticalLandTip : landTip).setText(tip);
    }

    /**
     * A VSTOL's landing slot: pressed while a landing is armed, naming its kind and roll, or while its choice is open;
     * otherwise ready while either kind can land, or why neither can now.
     */
    private void showLandChoice(GpuFlightActions.Landing landing) {
        MoveStepType armed = landing.armed();
        landChoice.pressed((armed != null) || (drawer.form() == landingForm));
        if (armed != null) {
            boolean down = armed == MoveStepType.VERTICAL_LAND;
            landChoice.setDisabled(false);
            actionSub(landChoice, text(down ? "GpuBoard.hud.flight.act.landArmedVertical"
                  : "GpuBoard.hud.flight.act.landArmedRunway", landing.approach(down).label()));
            landChoiceTip.setText(text("GpuBoard.hud.flight.act.landArmedTip"));
            return;
        }
        boolean able = !land.isDisabled() || !verticalLand.isDisabled();
        landChoice.setDisabled(!able);
        actionSub(landChoice, able ? text("GpuBoard.hud.flight.act.landChoose")
              : land.details.getFirst().getText().toString());
        landChoiceTip.setText(able ? text("GpuBoard.hud.flight.act.landChooseTip")
              : landTip.text());
    }

    /** Maneuver: how many are open now, or the one planned; the picker it opens says why the others are closed. */
    private void showManeuver(GpuFlightActions actions) {
        if (actions.planned() != ManeuverType.MAN_NONE) {
            String name = GpuFlightActions.name(actions.planned());
            maneuver.setDisabled(true);
            actionSub(maneuver, text("GpuBoard.hud.flight.act.maneuverPlanned", name));
            maneuverTip.setText(text("GpuBoard.hud.flight.act.maneuverPlannedTip", name));
            return;
        }
        int open = actions.open();
        maneuver.setDisabled(open == 0 || !enabled(command(MANEUVER)));
        actionSub(maneuver, open == 0 ? text("GpuBoard.hud.flight.act.maneuverNone")
              : text("GpuBoard.hud.flight.act.maneuverOpen", open, actions.maneuvers().size()));
        maneuverTip.setText(text("GpuBoard.hud.flight.act.maneuverTip"));
    }

    /** Evade: a toggle that shows its price, amber while the path evades; the thrust meter previews it on hover. */
    private void showEvade(GpuFlightActions.Evade evading) {
        boolean on = evading.planned();
        evade.setDisabled(!on && evading.why() != null);
        TextButton.TextButtonStyle style = on ? evadingStyle : plainStyle;
        if (evade.getStyle() != style) {
            evade.setStyle(style);
        }
        evade.setText(UiTheme.upper(text(on ? "GpuBoard.hud.flight.act.evading" : "GpuBoard.hud.flight.act.evade")));
        actionSub(evade, !on && evading.why() != null ? evading.why()
              : text("GpuBoard.hud.flight.act.evadeSub", evading.cost(), evading.bonus()));
        evadeTip.setText(on ? text("GpuBoard.hud.flight.act.evadeOffTip", evading.cost())
              : evading.why() != null ? evading.why()
              : text(evading.fires() ? "GpuBoard.hud.flight.act.evadeTipFires" : "GpuBoard.hud.flight.act.evadeTip",
                    evading.cost(), evading.bonus()));
        evadePreview = on ? 0 : evading.cost();
    }

    private static void actionSub(UiButton button, String text) {
        button.details.getFirst().setText(text);
    }

    /** Evade's click: the path evades, or stops evading. */
    private void toggleEvade() {
        GpuFlight flight = inputs == null ? null : inputs.frame().panels().move().traits().flight();
        if (flight != null) {
            source.moves().evade(!flight.actions().evade().planned());
        }
    }

    private void flightPreview(UiButton button, MoveStepType type) {
        button.addListener(new InputListener() {
            private int actor = Entity.NONE;

            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                GpuFlight flight = shownFlight();
                if (pointer == -1 && flight != null && !ends(flight)) {
                    actor = inputs.frame().panels().move().entityId();
                    source.moves().previewFlight(actor, type);
                }
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
                if (pointer == -1 && actor != Entity.NONE) {
                    source.moves().previewFlight(actor, null);
                    actor = Entity.NONE;
                }
            }
        });
    }

    /** Only the main button commits a landing. */
    private void land(boolean down) {
        GpuFlight flight = inputs == null ? null : inputs.frame().panels().move().traits().flight();
        if (flight == null) {
            return;
        }
        if (flight.actions().landing().armed() == (down ? MoveStepType.VERTICAL_LAND : MoveStepType.LAND)) {
            source.moves().undo();
        } else {
            source.moves().land(down);
            if (drawer.form() == landingForm) {
                drawer.close();
            }
        }
    }

    /**
     * The flight's note, the most pressing first: an armed landing or ram, picking a ram's target, a stall, the control
     * rolls the move brings, evading (what it costs the unit {@code name}), the overthrust that makes rolls harder,
     * leaving the map, then where it may turn.
     */
    private void showFlightNote(GpuFlight flight, String name) {
        List<GpuFlight.Roll> rolls = flight.rolls().stream()
              .filter(roll -> roll.risk() != GpuFlight.Risk.STALL).toList();
        GpuFlightActions.Evade evading = flight.actions().evade();
        GpuFlightActions.Ramming ramming = flight.actions().ramming();
        GpuFlightActions.Landing landing = flight.actions().landing();
        if (landing.armed() != null) {
            note(text("GpuBoard.hud.flight.noteLand"), UiTheme.MINT, "land");
        } else if (ramming.armed() != null) {
            GpuFlightActions.Ram target = ramming.armed();
            note(text("GpuBoard.hud.flight.noteRam", target.name(), target.id(), target.deals(), target.takes()),
                  UiTheme.AMBER, "ram");
        } else if (ramming.picking() && ramming.preview() != null) {
            GpuFlightActions.Ram target = ramming.preview();
            long choices = ramming.targets().stream()
                  .filter(t -> t.able() && t.coords().equals(target.coords())).count();
            if (choices > 1) {
                note(text("GpuBoard.hud.flight.ramOptions", choices), UiTheme.MINT, "ram");
            } else {
                note(target.able() ? text("GpuBoard.hud.flight.ramPreview", target.name(), target.odds(),
                      target.deals(), target.takes()) : text("GpuBoard.hud.flight.ramRefused", target.name(),
                      target.why()), target.able() ? UiTheme.MINT : UiTheme.CORAL, "ram");
            }
        } else if (ramming.picking()) {
            note(text(ramming.able() == 0 ? "GpuBoard.hud.flight.noteRamNone" : "GpuBoard.hud.flight.noteRamPick"),
                  UiTheme.MINT, "ram");
        } else if (flight.vector() && flight.space().offBoard()) {
            note(text(inputs.frame().panels().move().canUndo() ? "SpaceFlight.recover" : "SpaceFlight.leaving"),
                  UiTheme.AMBER, "fly-off");
        } else if (flight.actions().launching().planned() > 0) {
            GpuFlightActions.Launching launching = flight.actions().launching();
            int checks = launching.rolls();
            String launchNote = checks == 0 ? text("GpuBoard.hud.flight.noteLaunch", launching.planned(), name)
                  : text("GpuBoard.hud.flight.noteLaunchRolls", checks);
            if (launching.damages()) {
                launchNote += " " + text("GpuBoard.hud.flight.launch.damages");
            }
            note(launchNote, checks > 0 || launching.damages() ? UiTheme.AMBER : UiTheme.MINT, "rocket");
        } else if (flight.stalls()) {
            note(text("GpuBoard.hud.flight.noteStall"), UiTheme.CORAL, "cancel");
        } else if (flight.spheroid() != null && flight.spheroid().sinks()) {
            note(text("GpuBoard.hud.flight.noteSpheroidSinks", flight.spheroid().reach()), UiTheme.AMBER, "warn");
        } else if (flight.actions().facing() != ManeuverType.MAN_NONE) {
            note(text("GpuBoard.hud.flight.noteFacing", GpuFlightActions.name(flight.actions().facing())),
                  UiTheme.MINT, "turn-right");
        } else if (flight.space() != null && !flight.vector()) {
            showStandardNote(flight, name);
        } else if (!rolls.isEmpty()) {
            GpuFlight.Roll roll = rolls.getFirst();
            String note = text("GpuBoard.hud.flight.roll." + roll.risk().name().toLowerCase(Locale.ROOT),
                  roll.label(), roll.odds(), flight.thrust(), flight.safe());
            if (rolls.size() > 1) {
                note += " " + text("GpuBoard.hud.flight.moreRolls", rolls.size() - 1);
            }
            note(note, UiTheme.AMBER, "warn");
        } else if (evading.planned()) {
            note(text(evading.fires() ? "GpuBoard.hud.flight.noteEvadeFires" : "GpuBoard.hud.flight.noteEvade",
                  evading.bonus(), name), UiTheme.AMBER, "evade");
        } else if (flight.overThrust()) {
            note(text("GpuBoard.hud.flight.noteOverThrust", flight.thrust(), flight.safe()), UiTheme.AMBER, "warn");
        } else if (flight.exit() != null) {
            GpuFlight.Exit exit = flight.exit();
            note(flight.owed().isEmpty()
                  ? text("GpuBoard.hud.flight.noteAtEdge", exit.edge().label(), exit.unused())
                  : text("GpuBoard.hud.flight.noteExit", exit.edge().label(), flight.owed().size() + 1),
                  UiTheme.AMBER, "fly-off");
        } else if (flight.vector()) {
            GpuMovePlan.Snapshot move = inputs.frame().panels().move();
            var space = flight.space();
            String end = space.end().getBoardNum();
            if (flight.velocity() == 0) {
                note(text(space.changed() ? "SpaceFlight.stopped" : "SpaceFlight.rest", end), UiTheme.MINT, "info");
            } else if (space.changed()) {
                var plan = space.plan();
                note(text("SpaceFlight.changed", plan.thrustLabel(),
                      plan.offBoard() ? text("SpaceFlight.off") : plan.unpowered().getBoardNum(), end),
                      UiTheme.MINT, "info");
            } else {
                note(text(move.route().isEmpty() ? "SpaceFlight.explain" : "SpaceFlight.rotated",
                      GpuHudKit.facing(move.facing()), end), UiTheme.MINT, "turn-right");
            }
        } else if (flight.left() > 0 && (flight.turnLeft().free() || flight.turnRight().free())) {
            note(text("GpuBoard.hud.flight.noteFreeTurn"), UiTheme.MINT, "turn-right");
        } else if (flight.left() > 0 && (flight.turnLeft().able() || flight.turnRight().able())) {
            int cost = Math.min(flight.turnLeft().able() ? flight.turnLeft().cost() : Integer.MAX_VALUE,
                  flight.turnRight().able() ? flight.turnRight().cost() : Integer.MAX_VALUE);
            int free = flight.nextFree();
            note(text("GpuBoard.hud.flight.noteTurnCost", cost) + (free > 0
                  ? " " + text("GpuBoard.hud.flight.noteNextFree", free) : ""), UiTheme.MUTED, "turn-right");
        } else if (flight.left() > 0 && flight.turnLeft().why() != null) {
            note(flight.turnLeft().why(), UiTheme.MUTED, "turn-right");
        } else if (flight.spheroid() != null) {
            note(text("GpuBoard.hud.flight.noteSpheroid", flight.spheroid().reach()), UiTheme.MUTED, "info");
        } else {
            note(null, UiTheme.MUTED, "info");
        }
    }

    private void showStandardNote(GpuFlight flight, String name) {
        GpuFlight.Speed preview = accelerate.isOver() && !accelerate.isDisabled() ? flight.space().accelerate()
              : decelerate.isOver() && !decelerate.isDisabled() ? flight.space().decelerate() : null;
        if (preview != null) {
            boolean blocked = preview.remaining() < Math.min(preview.leftCost(), preview.rightCost());
            boolean over = flight.max() - preview.remaining() > flight.safe();
            String message = text("SpaceFlight.preview", flight.velocity(), preview.velocity(), preview.remaining())
                  + (over ? SEPARATOR + text("SpaceFlight.over") : "") + "\n"
                  + turnPrice(preview.leftCost(), preview.rightCost())
                  + (blocked ? " " + text("SpaceFlight.cannotTurn") : "");
            note(message, blocked || over ? UiTheme.AMBER : UiTheme.MINT, blocked || over ? "warn" : "info");
            return;
        }
        boolean straight = flight.left() > 0
              && Math.min(flight.turnLeft().cost(), flight.turnRight().cost()) > flight.remaining();
        List<String> checks = inputs.frame().panels().move().rolls().stream()
              .flatMap(plate -> plate.checks().stream()).map(GpuMovePlan.Check::damageCheck)
              .filter(Objects::nonNull).collect(Collectors.toCollection(ArrayList::new));
        for (GpuFlight.Roll roll : flight.rolls()) {
            if (roll.risk() == GpuFlight.Risk.OVER_SI) {
                checks.add(text("SpaceFlight.control", roll.label()));
            }
        }
        String message;
        if (flight.exit() != null) {
            message = text(straight ? "SpaceFlight.exitStraight" : "SpaceFlight.exit", flight.exit().edge().label());
        } else if (straight) {
            message = text("SpaceFlight.straightOnly");
        } else if (flight.actions().evade().planned()) {
            var evade = flight.actions().evade();
            message = text(evade.fires() ? "GpuBoard.hud.flight.noteEvadeFires" : "GpuBoard.hud.flight.noteEvade",
                  evade.bonus(), name);
        } else if (flight.left() == 0) {
            message = text("SpaceFlight.ready");
        } else if (flight.flown() == 0) {
            message = text("SpaceFlight.first");
        } else {
            message = text("SpaceFlight.heading");
        }
        if (!checks.isEmpty()) {
            message += "\n" + String.join(SEPARATOR, checks);
        }
        boolean warning = straight || flight.exit() != null || !checks.isEmpty() || flight.overThrust()
              || flight.actions().evade().planned();
        note(message, warning ? UiTheme.AMBER : flight.left() == 0 ? UiTheme.MINT : UiTheme.MUTED,
              warning ? "warn" : "info");
    }

    private static String turnPrice(int left, int right) {
        return left == right ? text("SpaceFlight.turnCost", left) : text("SpaceFlight.turnCosts", left, right);
    }

    /** Whether the flight stands at the map's edge with hexes still owed: its main button flies it off. */
    private static boolean flyingOff(GpuFlight flight) {
        return flight.left() > 0 && flight.owed().isEmpty() && flight.exit() != null && !ends(flight);
    }

    /** Whether the secondary button is Fly on: hexes are owed straight ahead of a unit that entered and won't land. */
    private static boolean flyingOn(@Nullable GpuFlight flight, boolean entering) {
        return flight != null && !entering && flight.left() > 0 && !flight.owed().isEmpty() && !ends(flight)
              && (flight.space() == null || flight.flyOn().hexes() > 1);
    }

    /** Whether the flight's move ends where it is (an armed landing or ram) or waits for a ram's target. */
    private static boolean ends(GpuFlight flight) {
        GpuFlightActions.Ramming ramming = flight.actions().ramming();
        return flight.actions().landing().armed() != null || ramming.picking() || ramming.armed() != null
              || flight.actions().launching().planned() > 0;
    }

    /**
     * A flight button: MegaMek's command, its label in the tooltip; disabled while the unit has not entered. Velocity
     * changes come before any other step (TW), so once the path has one, the tooltip says why it is disabled.
     */
    private static void flightStep(UiButton button, UiTip tip, BoardScene.Command command, boolean entering,
          boolean moved, GpuFlight flight, @Nullable GpuFlight.Speed preview) {
        boolean standard = flight.space() != null && !flight.vector();
        boolean spent = flight.thrust() >= flight.max();
        button.setDisabled(entering || spent || !enabled(command) || (standard && preview == null));
        if (spent) {
            tip.setText(text("SpaceFlight.noThrustTip", flight.max()));
        } else if (!button.isDisabled() && preview != null) {
            tip.setText("");
        } else if (command != null && !entering && moved && button.isDisabled()) {
            tip.setText(text("GpuBoard.hud.dock.velocityFirst", command.label()));
        } else {
            tip.setText(command == null ? text("GpuBoard.hud.dock.unavailable") : command.label());
        }
    }

    /** A flight's turn button: its price (free or thrust) or, while it can't, why in brief and in the tooltip. */
    private static void turnStep(UiButton button, UiTip tip, GpuFlight.Turn turn, boolean shown) {
        Label sub = button.details.getFirst();
        if (!shown) {
            button.setDisabled(true);
            sub.setText("");
            tip.setText(text("GpuBoard.hud.dock.unavailable"));
            return;
        }
        button.setDisabled(!turn.able());
        if (turn.able()) {
            sub.setText(UiTheme.upper(turn.free() ? text("GpuBoard.hud.flight.turn.free")
                  : text("GpuBoard.hud.flight.turn.cost", turn.cost())));
            tip.setText(turn.free() ? text("GpuBoard.hud.flight.turn.freeTip")
                  : text("GpuBoard.hud.flight.turn.costTip", turn.cost()));
        } else {
            sub.setText(UiTheme.upper(turn.brief() == null ? "" : turn.brief()));
            tip.setText(turn.why() == null ? text("GpuBoard.hud.dock.unavailable") : turn.why());
        }
    }
    /**
     * The context slot: the command's glyph over its short caption, MegaMek's full label in the tooltip. A command for
     * the unit's situation is outlined as the route's gait is, so what the unit needs stands out.
     */
    private void showContext() {
        GpuStandUp stand = stand();
        if (stand != null) {
            showStandSlot(stand);
            return;
        }
        if (contextCostCell.getActor() != null) {
            contextCostCell.setActor(null);
        }
        context.pressed(false);
        BoardScene.Command command = contextCommand();
        if (command == null) {
            return;
        }
        boolean getUp = command.id().equals(GpuMoveContext.GET_UP);
        ((Image) context.icons.getFirst()).setDrawable(ui.skin.getDrawable("icon-"
              + GpuMoveContext.icon(command.id())));
        context.details.getFirst().setText(GpuMoveContext.caption(command));
        context.setDisabled(!command.enabled());
        TextButton.TextButtonStyle style = GpuMoveContext.pressing(command) ? autoStyle : plainStyle;
        if (context.getStyle() != style) {
            context.setStyle(style);
        }
        contextTip.setText(getUp ? text("GpuBoard.hud.dock.standUpTip")
              : command.enabled() ? command.label() : text("GpuBoard.hud.dock.unavailable"));
    }

    /** The plan's stand of a down Mek, or null: then the context slot shows a MegaMek command. */
    private @Nullable GpuStandUp stand() {
        return variant == Variant.PLAN && inputs != null ? inputs.frame().panels().move().traits().stand() : null;
    }

    /** The context slot: a down Mek's stand in the plan, else the MegaMek command GpuMoveContext picks. */
    private void pressContext() {
        if (stand() != null) {
            source.moves().toggleStand();
        } else {
            run(contextCommand());
        }
    }

    /**
     * The context slot of a down Mek: Stand up (Rise from hull down) with its MP and roll; Standing, pressed, once the
     * plan stands; disabled with why while it can't stand. The tooltip breaks the roll down.
     */
    private void showStandSlot(GpuStandUp stand) {
        String icon = !stand.able() ? "cancel" : stand.planned() ? "check" : stand.rise() ? "arrow-up" : "stand-up";
        ((Image) context.icons.getFirst()).setDrawable(ui.skin.getDrawable("icon-" + icon));
        context.details.getFirst().setText(text(stand.planned() ? "GpuBoard.hud.stand.standing"
              : stand.rise() ? "GpuBoard.hud.stand.rise" : "GpuBoard.hud.stand.standUp"));
        contextCost.setText(stand.able() ? standCost(stand) : text("GpuBoard.hud.stand.cant"));
        if (contextCostCell.getActor() == null) {
            contextCostCell.setActor(contextCost);
        }
        context.setDisabled(!stand.able());
        context.pressed(stand.planned());
        TextButton.TextButtonStyle style = stand.able() && !stand.planned() ? autoStyle : plainStyle;
        if (context.getStyle() != style) {
            context.setStyle(style);
        }
        contextTip.setText(standTip(stand));
    }

    /** "Prone · click a hex to stand and go there" for a down Mek, its stance alone while it can't stand. */
    private static String standSpan(@Nullable GpuStandUp stand) {
        if (stand == null || stand.planned() || stand.able() && stand.carefulRoll() != null) {
            return "";
        }
        String down = stand.rise() ? "HullDown" : "Prone";
        return text(stand.able() ? "GpuBoard.hud.stand.hint" + down : "GpuBoard.hud.stand.stance" + down);
    }

    /** "2 MP · 7+", "2 MP · no roll", or "2 MP" for a rise without a roll. */
    private static String standCost(GpuStandUp stand) {
        GpuStandUp.Roll roll = stand.chosen();
        return stand.rise() && !roll.rolls() ? text("GpuBoard.hud.stand.costMp", roll.mp())
              : text("GpuBoard.hud.stand.cost", roll.mp(), roll.label());
    }

    /** The stand's roll broken down, its odds and cost, and what a click does; or why the Mek can't stand. */
    private static String standTip(GpuStandUp stand) {
        if (!stand.able()) {
            return text(stand.blockedKey(), stand.why());
        }
        GpuStandUp.Roll roll = stand.chosen();
        List<String> lines = new ArrayList<>();
        lines.add(text("GpuBoard.hud.stand.tipTitle"));
        roll.modifiers().forEach(line -> lines.add(line.replace("\t", "  ")));
        lines.add(roll.rolls() ? text("GpuBoard.hud.stand.tipNeeds", roll.label(), roll.odds())
              : text("GpuBoard.hud.stand.tipFree"));
        lines.add(text("GpuBoard.hud.stand.tipCost", roll.mp()));
        lines.add(text(stand.planned() ? "GpuBoard.hud.stand.tipRemove" : "GpuBoard.hud.stand.tipAdd"));
        return String.join("\n", lines);
    }

    /**
     * A down Mek's stand around the context slot: the head's Normal or Careful choice and its hint, and the note above
     * Confirm. A null stand hides them all. {@code blast} warns that the route ends inside a self-destruct blast; it
     * takes the note unless the stand has a warning of its own.
     */
    private void showStand(@Nullable GpuStandUp stand, String name, @Nullable String blast) {
        boolean choosing = stand != null && stand.able() && stand.carefulRoll() != null;
        if (choosing) {
            standNormal.setText(UiTheme.upper(text("GpuBoard.hud.stand.normal", stand.normal().label(),
                  stand.normal().odds())));
            standCareful.setText(UiTheme.upper(text("GpuBoard.hud.stand.careful", stand.carefulRoll().label(),
                  stand.carefulRoll().odds())));
            standNormal.pressed(!stand.careful());
            standCareful.pressed(stand.careful());
        }
        if ((standChoiceCell.getActor() != null) != choosing) {
            standChoiceCell.setActor(choosing ? standChoice : null).padLeft(choosing ? 10 : 0);
        }
        String note = null;
        Color color = UiTheme.ACCENT;
        String icon = "info";
        if (stand != null) {
            GpuStandUp.Roll roll = stand.chosen();
            String down = stand.rise() ? "Rise" : "Stand";
            if (!stand.able()) {
                note = text(stand.blockedKey(), stand.why());
                color = UiTheme.CORAL;
                icon = "cancel";
            } else if (!stand.planned()) {
                note = roll.rolls() ? text("GpuBoard.hud.stand.note" + down, roll.mp(), roll.label(), roll.odds())
                      : text("GpuBoard.hud.stand.note" + down + "Free", roll.mp());
            } else if (roll.rolls()) {
                note = text(stand.retry() ? "GpuBoard.hud.stand.noteRetry" : "GpuBoard.hud.stand.noteRisk",
                      roll.label(), name);
                color = UiTheme.AMBER;
                icon = "warn";
            }
        }
        if ((blast != null) && ((note == null) || (color == UiTheme.ACCENT))) {
            note = blast;
            color = UiTheme.CORAL;
            icon = "self-destruct";
        }
        note(note, color, icon);
        // Hold position, the main button's while the Mek can't stand, needs no style of its own; Flee or Fly on set one
        if (secondary.getStyle() != secondaryStyle) {
            secondary.setStyle(secondaryStyle);
        }
    }

    /** Whether the plan does anything: a route, a conversion, a load or unload, or a ground action where it stands. */
    private static boolean planning(GpuMovePlan.Snapshot move) {
        GpuTransport transport = move.traits().transport();
        GpuGroundActions ground = move.traits().ground();
        return !move.route().isEmpty() || move.traits().converting() || (transport != null) && transport.planned()
              || (ground != null) && ground.planned();
    }

    /** The Confirm's sub-line for a ground unit's actions: "EVADE", "LIGHT ON", "MINE", joined. */
    private static String groundLine(GpuGroundActions ground) {
        List<String> parts = new ArrayList<>();
        if ((ground.evade() != null) && ground.evade().planned()) {
            parts.add(text("GpuBoard.hud.ground.line.evade"));
        }
        if ((ground.light() != null) && ground.light().planned()) {
            parts.add(text(ground.light().on() ? "GpuBoard.hud.ground.line.lightOn"
                  : "GpuBoard.hud.ground.line.lightOff"));
        }
        if (ground.laying() != null) {
            parts.add(text("GpuBoard.hud.ground.line.mine"));
        }
        return String.join(" \u00B7 ", parts);
    }

    /** Where the shown plan's route ends on a hex the unit may flee the battle from; null without a route there. */
    private @Nullable GpuGroundActions.Flee fleeing() {
        if ((inputs == null) || (variant != Variant.PLAN)) {
            return null;
        }
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        GpuGroundActions ground = move.traits().ground();
        return move.route().isEmpty() || (ground == null) ? null : ground.flee();
    }

    /** Flee's caption: "FLEE NORTH ↑", or "FLEE" off a zone inside the map. */
    private static String fleeCaption(GpuGroundActions.Flee flee) {
        return flee.edge() == null ? text("GpuBoard.hud.ground.flee")
              : text("GpuBoard.hud.ground.fleeEdge", flee.edge().label()) + switch (flee.edge()) {
                  case NORTH -> " \u2191";
                  case EAST -> " \u2192";
                  case SOUTH -> " \u2193";
                  case WEST -> " \u2190";
              };
    }

    /** Lay mine's click: the mine form in the drawer, or closes it. */
    private void openMine() {
        if (drawer.form() == mineForm) {
            drawer.close();
            return;
        }
        GpuMovePlan.Snapshot move = inputs == null ? null : inputs.frame().panels().move();
        GpuGroundActions ground = move == null || variant != Variant.PLAN ? null : move.traits().ground();
        if ((ground == null) || ground.mines().isEmpty()) {
            drawer.close();
            return;
        }
        mineForm.open(ground, name(state.presented(move.entityId())), hexName(move));
        menu.cancel();
        drawer.toggle(More.form(mineForm.title(), mineForm));
    }

    /** The mine form while the shown plan's unit carries mines, else null. */
    private @Nullable More mining() {
        GpuMovePlan.Snapshot move = inputs == null ? null : inputs.frame().panels().move();
        GpuGroundActions ground = move == null || variant != Variant.PLAN ? null : move.traits().ground();
        if ((ground == null) || ground.mines().isEmpty()) {
            return null;
        }
        mineForm.show(ground, name(state.presented(move.entityId())), hexName(move));
        return More.form(mineForm.title(), mineForm);
    }

    /**
     * A board click while the mine form is open: on the hex the plan lays its mine in, it lays the chosen mine as the
     * form's button does. Returns whether it took the click; a click elsewhere plots or selects as ever.
     */
    boolean layMineAt(Coords clicked) {
        if (drawer.form() != mineForm) {
            return false;
        }
        GpuMovePlan.Snapshot move = inputs == null ? null : inputs.frame().panels().move();
        return (move != null) && (variant == Variant.PLAN) && clicked.equals(mineHex(move)) && mineForm.layHere();
    }

    /** Where the shown plan lays a mine: the route's end, else the hex the unit stands in. */
    private @Nullable Coords mineHex(GpuMovePlan.Snapshot move) {
        Coords hex = move.destination();
        if (hex == null) {
            GpuBattleStatus.UnitStatus unit = state.presented(move.entityId());
            hex = (unit == null) ? null : unit.position();
        }
        return hex;
    }

    private String hexName(GpuMovePlan.Snapshot move) {
        Coords hex = mineHex(move);
        return (hex == null) ? "" : hex.getBoardNum();
    }

    /**
     * The note band above the action row: one line in a fixed place, its icon and outline in {@code color}; a quiet
     * one in ACCENT or MUTED. A null text hides it.
     */
    private void note(@Nullable String note, Color color, String icon) {
        if (note != null) {
            standNoteText.setText(note);
            standNoteIcon.setDrawable(ui.skin.getDrawable("icon-" + icon));
            if (color != standNoteColor) {
                boolean quiet = color == UiTheme.ACCENT || color == UiTheme.MUTED;
                standNoteColor = color;
                standNoteText.setColor(color);
                standNoteIcon.setColor(quiet ? UiTheme.MUTED : color);
                standNote.setBackground(ui.skin.newDrawable("button-auto",
                      new Color(color.r, color.g, color.b, quiet ? .22f : .6f)));
            }
        }
        if ((standNoteCell.getActor() != null) != (note != null)) {
            standNoteCell.setActor(note == null ? null : standNote).padBottom(note == null ? 0 : GAP);
        }
    }

    /**
     * Another player's turn (A.7 G17, and the same for firing and physical attacks): the waiting box. During another
     * player's firing turn the own focus unit's draft is shown read-only (H33, E3c), and the foot names it.
     */
    private void showWaiting() {
        GpuBattleStatus.Slot slot = current();
        GpuBattleStatus.UnitStatus unit = state.presented(slot.entityId());
        head(inputs.frame().status().phase().isMovement()
              ? text("GpuBoard.hud.dock.opponentMoving", slot.playerName())
              : playerTurn(slot), slot.side() == GpuBattleStatus.Side.ENEMY);
        span(name(unit), UiTheme.MINT);
        waitingLabel.setText(UiTheme.upper(text("GpuBoard.hud.dock.waitingForOpponent")));
        GpuFireOrders.Snapshot fire = inputs.frame().panels().fire();
        foot(fire.active() && !fire.editable() ? text("GpuBoard.hud.dock.weaponAttacks",
              name(state.presented(fire.actorId())), fire.attacks().size()) : "", "");
    }

    /**
     * Unit commands held (STATUS): the waiting box says why. While a move plays, the head names its player and the
     * span its unit; with the selection cleared in the local turn, the box asks for a unit; under the forces overview
     * or other playback, the head is the turn's, as the waiting box shows it.
     */
    private void showStatus() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuBattleStatus.UnitStatus mover = state.playbackBusy() ? state.presented(state.history.moverId()) : null;
        GpuBattleStatus.Slot slot = current();
        String box;
        if (mover != null) {
            head(mover.side() == GpuBattleStatus.Side.OWN ? text("GpuBoard.hud.dock.youMoving")
                  : text("GpuBoard.hud.dock.opponentMoving", playerName(status, mover.ownerId())),
                  mover.side() == GpuBattleStatus.Side.ENEMY);
            span(name(mover), UiTheme.MINT);
            box = "GpuBoard.hud.dock.resolvingMove";
        } else if (!status.myTurn() && slot != null) {
            head(status.phase().isMovement() ? text("GpuBoard.hud.dock.opponentMoving", slot.playerName())
                  : playerTurn(slot),
                  slot.side() == GpuBattleStatus.Side.ENEMY);
            span(name(state.presented(slot.entityId())), UiTheme.MINT);
            box = state.playbackBusy() ? "GpuBoard.hud.dock.resolving" : "GpuBoard.hud.dock.waitingForOpponent";
        } else {
            head(text(status.myTurn() ? "GpuBoard.hud.phase.yourTurn" : "GpuBoard.hud.dock.resolving"), false);
            span("", UiTheme.MINT);
            box = state.playbackBusy() || !status.myTurn() ? "GpuBoard.hud.dock.resolving"
                  : state.overview ? "GpuBoard.hud.dock.closeOverview" : "GpuBoard.hud.dock.selectUnit";
        }
        waitingLabel.setText(UiTheme.upper(text(box)));
        foot("", "");
    }

    /**
     * Orders for the selected allied bot lance or unit (BOT_ORDERS): the head names it, the option row holds the bot's
     * actions, Move to and Add waypoint pick hexes on the board, and the foot warns when a follower would leave its
     * formation.
     */
    private void showBotOrders() {
        GpuBotDock.Target target = botTarget();
        head(GpuBotDock.head(target, state), false);
        List<GpuBotDock.RoleOption> roles = botRoles();
        if (roles.isEmpty()) {
            span(text("GpuBoard.hud.dock.bot.sent"), UiTheme.MUTED);
        } else {
            span(text("GpuBoard.hud.dock.bot.role"), UiTheme.MUTED);
        }
        for (int i = 0; i < forms.size() && i < roles.size(); i++) {
            GpuBotDock.RoleOption role = roles.get(i);
            forms.get(i).pressed(role.pressed());
            forms.get(i).setDisabled(source == null || !role.enabled());
            tip(forms.get(i), i < formTips.size() ? formTips.get(i) : null, role.locked());
        }
        List<GpuBotDock.Action> row = botRow();
        for (int i = 0; i < choices.size() && i < row.size(); i++) {
            choices.get(i).setText(UiTheme.upper(row.get(i).label()));
            choices.get(i).setDisabled(!row.get(i).enabled());
        }
        String routeLocked = GpuBotDock.routeLocked(target);
        main(text("GpuBoard.hud.dock.bot.moveTo"), source != null && routeLocked.isEmpty());
        secondary(text("GpuBoard.hud.dock.bot.addWaypoint"), source != null && routeLocked.isEmpty());
        tip(main, mainTip, routeLocked);
        tip(secondary, secondaryTip, routeLocked);
        for (GpuDeploySetup.Tile tile : botTravel()) {
            GpuSetupTile shown = travelTiles.get(tile.id());
            if (shown != null) {
                shown.show(tile);
                shown.button().setDisabled(source == null || tile.isLocked());
            }
        }
        foot("", GpuBotDock.note(target));
    }

    /**
     * A game only bots play (GAME): Pause game, or Continue while it is paused, and Request victory. Running, the head
     * says who moves, as the waiting box's head does; paused, that the game is and whose turn waits.
     */
    private void showGame() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GpuBattleStatus.UnitStatus mover = state.playbackBusy() ? state.presented(state.history.moverId()) : null;
        GpuBattleStatus.Slot slot = current();
        boolean paused = pause().paused();
        if (paused) {
            head(text("GpuBoard.hud.dock.game.paused"), false);
            title.setColor(UiTheme.AMBER);
            span(slot == null || slot.playerName().isEmpty() ? ""
                  : text("GpuBoard.hud.dock.game.waits", slot.playerName()), UiTheme.MUTED);
        } else if (mover != null) {
            head(text("GpuBoard.hud.dock.opponentMoving", playerName(status, mover.ownerId())),
                  mover.side() == GpuBattleStatus.Side.ENEMY);
            span(name(mover), UiTheme.MINT);
        } else if (slot != null && !slot.playerName().isEmpty()) {
            head(status.phase().isMovement() ? text("GpuBoard.hud.dock.opponentMoving", slot.playerName())
                  : text("GpuBoard.hud.phase.playerTurn", slot.playerName()),
                  slot.side() == GpuBattleStatus.Side.ENEMY);
            span(name(state.presented(slot.entityId())), UiTheme.MINT);
        } else {
            head(text("GpuBoard.hud.dock.game.botsPlaying"), false);
            span("", UiTheme.MINT);
        }
        main(text(paused ? "GpuBoard.hud.dock.game.continue" : "GpuBoard.hud.dock.game.pause"), source != null);
        GpuPlayers.Victory victory = victory();
        secondary(text(victory.pending() ? "GpuBoard.hud.dock.game.victoryRequested"
              : "GpuBoard.hud.dock.game.requestVictory"), source != null && !victory.pending());
        foot("", "");
        concededNote(List.of());
        if (victory.lapsed() && !victory.holdouts().isEmpty()) {
            footVictory("flag", UiTheme.MUTED,
                  text("GpuBoard.hud.dock.game.lapsed", GameCommandsMenu.names(victory.holdouts())));
        } else if (victory.pending() && paused) {
            footVictory("flag", UiTheme.AMBER, text("GpuBoard.hud.dock.game.playItOut", victoryWhen(victory)));
        } else if (victory.pending()) {
            footVictory(victory.holdouts().isEmpty() ? "flag" : "hourglass",
                  victory.holdouts().isEmpty() ? UiTheme.MINT : UiTheme.MUTED, victoryWhen(victory));
            concededNote(victory.conceded());
        }
    }

    /** The game's pause, as the players panel shows it. */
    private GpuPlayers.Pause pause() {
        return inputs == null ? GpuPlayers.Pause.NONE : inputs.frame().panels().players().pause();
    }

    /** The local player's request for victory, as the players panel captures it. */
    private GpuPlayers.Victory victory() {
        return inputs == null ? GpuPlayers.Victory.NONE : inputs.frame().panels().players().victory();
    }

    /** When the requested victory comes: "Victory when round 4 ends", and who must still concede. */
    private String victoryWhen(GpuPlayers.Victory victory) {
        List<String> holdouts = victory.holdouts();
        return holdouts.isEmpty() ? text("GpuBoard.hud.dock.game.victoryWhen", victory.round())
              : text("GpuBoard.hud.dock.game.victoryIf", victory.round(), GameCommandsMenu.names(holdouts),
              holdouts.size());
    }

    /** The foot's line about the requested victory: its icon in {@code color}, its text brighter than a note's. */
    private void footVictory(String icon, Color color, String text) {
        footIcon(icon, color);
        footText.setText(text);
        footText.getStyle().fontColor = UiTheme.ACCENT;
    }

    /** The foot's note at the right naming who conceded; none hides it. */
    private void concededNote(List<String> names) {
        concededText.setText(names.isEmpty() ? "" : text("GpuBoard.hud.dock.game.conceded",
              GameCommandsMenu.names(names)));
        concededDotCell.size(names.isEmpty() ? 0 : 6).padRight(names.isEmpty() ? 0 : 5);
        concededDotCell.getActor().setVisible(!names.isEmpty());
        concededNote.invalidateHierarchy();
    }

    /** Pause game, or Continue while it is paused. */
    private void togglePause() {
        if (source != null) {
            source.players().togglePause();
        }
    }

    /** The shown target's travel tiles, empty without one. */
    private List<GpuDeploySetup.Tile> botTravel() {
        GpuBotDock.Target target = botTarget();
        return target == null ? List.of() : GpuBotDock.travel(target, state);
    }

    /** The shown target's travel tiles in their rows, empty without one. */
    private List<List<GpuDeploySetup.Tile>> botTravelRows() {
        GpuBotDock.Target target = botTarget();
        return target == null ? List.of() : GpuBotDock.travelRows(target, state);
    }

    /** The shown target's role switch, empty without one. */
    private List<GpuBotDock.RoleOption> botRoles() {
        GpuBotDock.Target target = botTarget();
        return target == null ? List.of() : GpuBotDock.roles(target);
    }

    /** Whether the shown target has Move to and Add waypoint: not an escort lance, which keeps its place. */
    private boolean botRoutes() {
        GpuBotDock.Target target = botTarget();
        return target == null || !target.wholeLance() || GpuBotDock.routeLocked(target).isEmpty();
    }

    /** A travel tile's click: its choices above it. */
    private void chooseTravel(String id, Actor face) {
        GpuBotDock.Target target = botTarget();
        if (target != null && source != null) {
            GpuBotDock.chooseTravel(target, id, face, menu, source.botOrders(), state);
        }
    }

    /** The selected allied bot lance or inspected allied bot unit, or null. */
    private GpuBotDock.Target botTarget() {
        return GpuBotDock.target(state);
    }

    /** The bot's option row for the shown target, empty without one. */
    private List<GpuBotDock.Action> botRow() {
        GpuBotDock.Target target = botTarget();
        return target == null ? List.of() : GpuBotDock.row(target, source == null ? null : source.botOrders());
    }

    /** Runs the bot action with {@code id} as the target has it now, while it is enabled. */
    private void botAction(String id) {
        GpuBotDock.Target target = botTarget();
        GpuBotDock.Action action = target == null || source == null ? null
              : GpuBotDock.action(target, source.botOrders(), id);
        if (action != null && action.enabled()) {
            action.run().run();
        }
    }

    /** The name of the player with {@code playerId} as the turn order lists it, or "Opponent". */
    private static String playerName(GpuBattleStatus.Snapshot status, int playerId) {
        return status.turns().stream().filter(slot -> slot.playerId() == playerId).map(GpuBattleStatus.Slot::playerName)
              .filter(name -> !name.isBlank()).findFirst().orElse(text("GpuBoard.hud.dock.opponent"));
    }

    /**
     * The local weapon declaration (A.8 H3-H7): the orders' count, the twist and its read-out, Clear, Fire weapons or
     * Hold fire, Resolve phase, the confirmation prompt and the units left to declare.
     */
    private void showFire() {
        GpuFireOrders.Snapshot fire = inputs.frame().panels().fire();
        int attacks = fire.attacks().size();
        int targets = fire.targets().size();
        String name = name(state.presented(fire.actorId()));
        head(targets > 0 ? text("GpuBoard.hud.dock.weaponAttacksTargets", name, attacks, targets)
              : text("GpuBoard.hud.dock.weaponAttacks", name, attacks), false);
        span("", UiTheme.MINT);
        twistLeft.setDisabled(!fire.canTwistLeft());
        twistRight.setDisabled(!fire.canTwistRight());
        // The read-out's word is the service's ("Torso", or "Turret" for a turret); its value follows the twist.
        torsoCaption.setText(UiTheme.upper(fire.torsoLabel().isBlank() ? text("GpuBoard.hud.dock.torso")
              : fire.torsoLabel()));
        torsoValue.setText(UiTheme.upper(twistWord(fire.twist())));
        clear.setDisabled(attacks == 0);
        // Fire weapons is Done; Hold fire is the turn without an action, which Resolve also presses (E3c).
        main(text(attacks > 0 ? "GpuBoard.hud.dock.fireWeapons" : "GpuBoard.hud.dock.holdFire"),
              enabled(attacks > 0 ? done() : noAction()));
        resolve.setDisabled(fire.autoDeclareRemaining() > 0);
        int others = othersToDeclare(fire);
        if (open != null) {
            confirmation.text(text(open.twist() ? "GpuBoard.hud.dock.twistTitle" : "GpuBoard.hud.dock.resolveTitle"),
                  open.twist() ? text("GpuBoard.hud.dock.twistConfirm", attacks)
                        : text("GpuBoard.hud.dock.resolveConfirm", others),
                  text(open.twist() ? "GpuBoard.hud.dock.twistAnyway" : "GpuBoard.hud.dock.resolve"),
                  text(open.twist() ? "GpuBoard.hud.dock.keepAttacks" : "Cancel"));
        }
        foot("", text("GpuBoard.hud.dock.fireFoot", others));
    }

    /** The local physical attack (A.9 I3-I6): one button per option, declare or no attack, and the consequence. */
    private void showPhysical() {
        GpuPhysicalOptions.Snapshot physical = inputs.frame().panels().physical();
        GpuBattleStatus.UnitStatus target = state.presented(physical.targetId());
        head(text("GpuBoard.hud.dock.physicalHead", name(state.presented(physical.actorId())),
              target == null ? "\u2014" : name(target)), false);
        span(text(physical.adjacentTargets().size() > 1 ? "GpuBoard.hud.dock.switchTarget"
              : "GpuBoard.hud.dock.adjacent"), UiTheme.MINT);
        List<GpuPhysicalOptions.Option> row = rowOptions();
        for (int i = 0; i < choices.size() && i < row.size(); i++) {
            GpuPhysicalOptions.Option option = row.get(i);
            UiButton button = choices.get(i);
            button.setText(UiTheme.upper(option.label()));
            button.details.getFirst().setText(odds(option));
            button.setDisabled(!option.available());
            button.pressed(chosen.contains(option.id()));
        }
        List<GpuPhysicalOptions.Option> picked = physical.options().stream()
              .filter(option -> chosen.contains(option.id())).toList();
        main(picked.isEmpty() ? text("GpuBoard.hud.dock.chooseAttack")
              : picked.size() > 1 ? text("GpuBoard.hud.dock.declarePunches")
              : text("GpuBoard.hud.dock.declare", attack(picked.getFirst())), !picked.isEmpty());
        secondary(text("GpuBoard.hud.dock.noAttack"), enabled(noAction()));
        foot("", picked.isEmpty() ? "" : consequence(picked.getFirst()));
    }

    /**
     * The physical phase's turn without an adjacent identified enemy (A.9 I7): the unit ends its turn without an
     * attack; More keeps MegaMek's dodge, laying explosives and clearing woods reachable.
     */
    private void showNoPhysical() {
        head(text("GpuBoard.hud.phase.physical"), false);
        span(text("GpuBoard.hud.dock.nonePossible"), UiTheme.MUTED);
        main(text("GpuBoard.hud.dock.continueEndPhase"), enabled(noAction()));
        foot("", text("GpuBoard.hud.dock.noAdjacentFoot"));
    }

    /**
     * Weapon and physical playback and the round review (A.10 J3-J6) over the round's playback history (G11). The
     * server has resolved every attack when the report phase begins; the history knows which of the phase's attacks
     * the board has presented ("{i} / {n} resolved"), the review cursor among the presented steps, the pause, the
     * replay and the speed. While the live playback runs, the main button skips to the results. The foot names the
     * event under the cursor in the log's words (GpuEventLine).
     */
    private void showPlayback() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GamePhase phase = playbackPhase();
        GpuPlaybackHistory history = state.history;
        boolean running = history.running();
        if (phase.isEndReport()) {
            head(text("GpuBoard.hud.dock.roundReview", status.round()), false);
            span(text("GpuBoard.hud.dock.nextInitiative"), UiTheme.MINT);
        } else {
            // The phase's attacks: weapon fire in its report, every other attack kind in the physical one.
            boolean weapons = phase.isFiringReport();
            Predicate<GpuReportLog.CombatEvent> ofPhase = event -> event.round() == status.round()
                  && (event.kind() == ResolvedAttack.Kind.SHOT) == weapons;
            long attacks = inputs.frame().reports().combat().stream().filter(ofPhase).count();
            long resolved = history.playedAttacks().stream().filter(ofPhase).count();
            head(text(weapons ? "GpuBoard.hud.dock.weaponFire" : "GpuBoard.hud.dock.physicalResolved", resolved,
                  attacks), false);
            String word = history.replaying() ? "GpuBoard.hud.dock.replaying"
                  : !running ? "GpuBoard.hud.dock.resolved"
                  : history.paused() ? "GpuBoard.hud.dock.paused" : "GpuBoard.hud.dock.playing";
            span(text(word), running ? UiTheme.AMBER : UiTheme.MINT);
        }
        boolean playing = history.replaying() || running && !history.paused();
        play.setText(UiTheme.upper(text(playing ? "GpuBoard.hud.dock.pause" : "GpuBoard.hud.dock.play")));
        ((Image) play.icons.getFirst()).setDrawable(ui.skin.getDrawable(playing ? "icon-pause" : "icon-play"));
        // The review cursor among the presented steps, 0 without one (the history's lists take no null).
        List<GpuPlaybackHistory.Step> played = history.played();
        GpuPlaybackHistory.Step current = history.current();
        counter.setText(text("GpuBoard.hud.dock.reviewable", current == null ? 0 : played.indexOf(current) + 1,
              played.size()));
        replay.setDisabled(played.isEmpty());
        if (phase.isEndReport()) {
            main(text("GpuBoard.hud.dock.readyNextRound"), enabled(done()));
        } else if (running) {
            main(text("GpuBoard.hud.dock.skipToResults"), true);
        } else {
            main(text(phase.isFiringReport() && !source.strategic() ? "GpuBoard.hud.dock.continuePhysical"
                  : "GpuBoard.hud.dock.continueEndPhase"), enabled(done()));
        }
        follow.pressed(camera.animateCombatPlayback);
        // The event under the cursor, as the log's card names it (J6).
        foot("", GpuEventLine.current(inputs.frame().reports(), history));
    }

    /**
     * Every other phase and turn (plan C.2, A.7 G20): the phase's name and status, its first phase commands, and Done
     * and Skip with MegaMek's labels ("Continue" in a report phase); movement without the planner names its unit.
     */
    private void showGeneric() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        GamePhase phase = status.phase();
        String[] lines = inputs.frame().panels().phase().status().split("\n", -1);
        GpuBattleStatus.UnitStatus actor = status.myTurn() ? state.presented(status.actorId()) : null;
        // The phase header names the phase; the dock names the unit it commands and the phase display's status line.
        // Deployment's unit card stands beside the dock: its status line is enough.
        String headline = actor == null || phase.isDeployment() ? ""
              : phase.isMovement() ? text("GpuBoard.hud.dock.movement", name(actor)) : name(actor);
        String line = lines[0].strip();
        boolean deploying = phase.isDeployment() && status.myTurn();
        BoardScene.Command done = done();
        BoardScene.Command clear = deployClear();
        if (deploying) {
            // Placing is local until Deploy (Done) sends the unit, so the foot names the confirmation once it can.
            boolean turns = actor == null || actor.turns();
            boolean ring = turns && GpuFacingRing.covers(inputs.frame());
            boolean ready = done != null && done.enabled();
            showPlacement(new Placement(actor, true, actor != null && actor.position() != null, "",
                  done == null ? "" : done.label(), ready, clear == null ? "" : clear.label(),
                  clear != null && clear.enabled(), "", ready
                  ? text(ring ? "GpuBoard.hud.deploy.ringReady" : turns ? "GpuBoard.hud.deploy.footReady"
                        : "GpuBoard.hud.deploy.footReadyFixed",
                        UiTheme.upper(done.label()), GpuHintLine.key(inputs.preferences(), KeyCommandBind.DONE))
                  : text(turns && !ring ? "GpuBoard.hud.deploy.footPlace" : "GpuBoard.hud.deploy.footPlaceFixed")));
            return;
        }
        head(headline, false);
        span(line, UiTheme.MINT);
        boolean headed = !headline.isEmpty() || !line.isEmpty() || !forms.isEmpty();
        if ((headCell.getActor() == head) != headed) {
            headCell.setActor(headed ? head : null).padBottom(headed ? 7 : 0);
        }
        List<BoardScene.Command> row = rowCommands();
        for (int i = 0; i < choices.size() && i < row.size(); i++) {
            choices.get(i).setText(UiTheme.upper(row.get(i).label()));
        }
        if (done != null) {
            main(phase.isReport() ? text("GpuBoard.hud.dock.continue") : done.label(), done.enabled());
        }
        BoardScene.Command skip = skip();
        if (clear != null) {
            secondary(clear.label(), clear.enabled());
        } else if (skip != null) {
            secondary(skip.label(), skip.enabled());
        }
        showStartForms(startForms());
        mainLine("");
        foot("", lines.length > 1 ? lines[1].strip() : "");
    }

    // ------------------------------------------------------------------ actions

    /**
     * The dock's main button and the DONE key: what it does depends on the variant. The movement plan without anything
     * planned holds the unit; a playback that still runs skips to its results (J5, J7).
     */
    void main() {
        if (inputs == null) {
            return;
        }
        GpuHudData panels = inputs.frame().panels();
        if (main.isDisabled()) {
            return;
        }
        switch (variant) {
            case FLIGHT -> {
                var flight = panels.move().traits().flight();
                if (flight.actions().run() != null) {
                    source.moves().confirmGroundRun(flight.actions().run());
                } else {
                    run(flyingOff(flight) ? FLY_OFF : flightHolds ? panels.phase().skipId() : panels.phase().doneId());
                }
            }
            case PLAN -> {
                if (panels.move().attacks().planned()) {
                    source.moves().confirmAttack(panels.move().attacks().shown());
                } else {
                    run(planning(panels.move()) ? panels.phase().doneId() : holdId());
                }
            }
            case INITIATIVE, GENERIC -> run(panels.phase().doneId());
            case ENTRY -> {
                if (stranded(panels.move().entityId())) {
                    requestConfirmation(Confirm.REMOVE);
                } else {
                    source.setEntered(panels.move().entityId(), true);
                }
            }
            case NO_PHYSICAL -> run(noAction());
            case PLAYBACK -> {
                if (!playbackPhase().isEndReport() && state.history.running()) {
                    state.history.skip();
                } else {
                    run(panels.phase().doneId());
                }
            }
            case FIRE -> run(panels.fire().attacks().isEmpty() ? noAction() : done());
            case PHYSICAL -> source.physical().declare(List.copyOf(chosen));
            default -> { }
        }
    }

    /** The main button: BOT_ORDERS starts Move to's pick, which the DONE key does not. */
    private void mainButton() {
        if (variant == Variant.RESULTS) {
            // A repeated Done key from the previous report must not dismiss the final results.
            if (!main.isDisabled() && !results.saving()) {
                run(done());
            }
        } else if (variant == Variant.BOT_ORDERS) {
            GpuBotDock.Target target = botTarget();
            if (target != null && source != null && GpuBotDock.routeLocked(target).isEmpty()) {
                GpuBotDock.moveTo(target, source.botOrders(), state);
            }
        } else if (variant == Variant.GAME) {
            togglePause();
        } else {
            main();
        }
    }

    /** The action row's secondary button: reroll, hold position, no attack, deployment's Clear or MegaMek's skip. */
    private void secondary() {
        switch (variant) {
            case INITIATIVE -> run(REROLL);
            case ENTRY -> source.moves().clearOrWithdraw();
            case GENERIC -> run(deployClear() != null ? DEPLOY_CLEAR : inputs.frame().panels().phase().skipId());
            case PLAN -> {
                if (fleeing() != null) {
                    requestConfirmation(Confirm.FLEE);
                }
            }
            case FLIGHT -> {
                GpuMovePlan.Snapshot move = inputs.frame().panels().move();
                if (move.traits().flight().actions().run() != null) {
                    source.moves().leaveGroundRun();
                } else if (flyingOn(move.traits().flight(), move.traits().entering())) {
                    source.moves().flyOn();
                }
            }
            case PHYSICAL -> run(noAction());
            case GAME -> {
                if (source != null) {
                    source.players().requestVictory();
                }
            }
            case BOT_ORDERS -> {
                GpuBotDock.Target target = botTarget();
                if (target != null && source != null && GpuBotDock.routeLocked(target).isEmpty()) {
                    GpuBotDock.addWaypoints(target, source.botOrders(), state);
                }
            }
            default -> { }
        }
    }

    /** Resolve phase (A.8 H6): at once when no other unit declares, else behind the disclosure (E3c's mode). */
    private void resolve() {
        if (othersToDeclare(inputs.frame().panels().fire()) == 0) {
            source.fire().resolvePhase();
        } else {
            requestConfirmation(Confirm.RESOLVE);
        }
    }

    /**
     * Torso twist (TWIST_LEFT -1, TWIST_RIGHT +1) through confirmation while attacks are queued (A.8 H5); at the
     * limit a toast says so.
     */
    void twist(int direction) {
        if (inputs == null || variant != Variant.FIRE) {
            return;
        }
        GpuFireOrders.Snapshot fire = inputs.frame().panels().fire();
        if (direction < 0 ? !fire.canTwistLeft() : !fire.canTwistRight()) {
            source.toasts().post(ToastLevel.INFO, text("GpuBoard.hud.fire.twistLimit"));
        } else if (fire.attacks().isEmpty()) {
            source.fire().twist(direction);
        } else {
            requestConfirmation(direction < 0 ? Confirm.TWIST_LEFT : Confirm.TWIST_RIGHT);
        }
    }

    /** The shared non-modal prompt, hosted in the HUD's popover layer. */
    UiConfirmation confirmation() {
        return confirmation;
    }

    private UiButton confirmAnchor(Confirm action) {
        return switch (action) {
            case HOLD_ALL -> holdAll;
            case TWIST_LEFT -> twistLeft;
            case TWIST_RIGHT -> twistRight;
            case RESOLVE -> resolve;
            case REMOVE -> main;
            case FLEE -> secondary;
        };
    }

    private void requestConfirmation(Confirm action) {
        menu.cancel();
        if (!confirmation.toggle(confirmAnchor(action), () -> confirmed(action))) {
            return;
        }
        open = action;
        confirmFlee = fleeing();
        confirmActor = action == Confirm.HOLD_ALL || action == Confirm.REMOVE || action == Confirm.FLEE
              ? inputs.frame().panels().move().entityId()
              : inputs.frame().panels().fire().actorId();
        confirmTurn = inputs.frame().status().turnIndex();
        confirmRound = inputs.frame().status().round();
        confirmPhase = inputs.frame().status().phase();
        if (action == Confirm.HOLD_ALL || action == Confirm.FLEE) {
            showPlan();
        } else if (action == Confirm.REMOVE) {
            showEntry();
        } else {
            showFire();
        }
    }

    /** Called after the HUD places the dock, including after resize. Opening a card never reflows the dock. */
    void layoutConfirmation(float width, float height) {
        if (open != null && confirmAnchor(open).isDisabled()) {
            cancel();
        }
        confirmation.resize(width, height);
    }

    /** Runs the explicitly confirmed action, closing the card before invoking the existing game command. */
    private void confirmed(Confirm action) {
        switch (action) {
            case TWIST_LEFT -> source.fire().twist(-1);
            case TWIST_RIGHT -> source.fire().twist(1);
            case RESOLVE -> source.fire().resolvePhase();
            case HOLD_ALL -> source.moves().holdAll();
            case REMOVE -> source.moves().removeWalkOn();
            case FLEE -> source.moves().flee();
        }
    }

    /** Cancels without acting; the shared prompt also handles outside clicks and trigger toggling. */
    boolean cancel() {
        return confirmation.cancel();
    }

    /** Clear and the CLEAR_ORDERS key (A.8 H6, Delete): every queued attack, and the armed weapon with them (r2 5). */
    void clearOrders() {
        source.fire().clearAll();
        state.armedWeapon = -1;
    }

    /** Stop ends the hold or the auto-declare mode. */
    private void stop() {
        if (inputs.frame().status().phase().isMovement()) {
            source.moves().stopHolding();
        } else {
            source.fire().stopResolve();
        }
    }

    /** Chooses or releases a physical option: the two punches combine, every other option is chosen alone (I4). */
    private void choose(String id) {
        List<GpuPhysicalOptions.Option> options = inputs.frame().panels().physical().options();
        GpuPhysicalOptions.Option option = options.stream().filter(candidate -> candidate.id().equals(id))
              .findFirst().orElse(null);
        if (option == null || !option.available() || chosen.remove(id)) {
            return;
        }
        boolean together = option.combinable() && options.stream().filter(other -> chosen.contains(other.id()))
              .allMatch(GpuPhysicalOptions.Option::combinable);
        if (!together) {
            chosen.clear();
        }
        chosen.add(id);
    }

    /** Esc's step in the player's deployment turn: takes the placed unit back off the board, as Clear does. */
    boolean clearPlacement() {
        BoardScene.Command clear = deployClear();
        if (!enabled(clear)) {
            return false;
        }
        run(clear);
        return true;
    }

    /** Esc's step in the physical attack: releases the chosen options, undeclared; false when none is chosen. */
    boolean releaseChosen() {
        if (chosen.isEmpty()) {
            return false;
        }
        chosen.clear();
        return true;
    }

    /** Runs the phase command with this id, as the frame last showed it, while it is enabled. */
    private void run(String id) {
        run(command(id));
    }

    private static void run(BoardScene.Command command) {
        if (enabled(command)) {
            command.action().run();
        }
    }

    // ------------------------------------------------------------------ More

    /** The More button: the shown variant's More (A.7 G14) in the panel that slides out of the dock. */
    private void openMore() {
        More content = more();
        if (content == null) {
            drawer.close();
        } else {
            menu.cancel();
            drawer.toggle(content);
        }
    }

    /** The More panel, which the HUD places beside or above the dock. */
    GpuMoreDrawer drawer() {
        return drawer;
    }

    /** The Maneuver button: the flight's maneuver picker in the panel that slides out of the dock. */
    private void openManeuvers() {
        More content = maneuvers();
        if (content == null) {
            drawer.close();
        } else {
            menu.cancel();
            drawer.toggle(content);
        }
    }

    /** The Launch slot: the carrier's Launch form in the panel that slides out of the dock, the ticks as planned. */
    private void openLaunch() {
        if (drawer.form() == launchForm) {
            drawer.close();
            return;
        }
        GpuFlight flight = shownFlight();
        if (flight == null) {
            drawer.close();
            return;
        }
        launchForm.open(flight.actions().launching(), carrierName());
        menu.cancel();
        drawer.toggle(More.form(launchForm.title(), launchForm));
    }

    /** The Launch form while the shown flight could launch or has a launch planned, else null. */
    More launching() {
        GpuFlight flight = shownFlight();
        if (flight == null) {
            return null;
        }
        GpuFlightActions.Launching launching = flight.actions().launching();
        if ((launching.able() == 0) || ((launching.why() != null) && (launching.planned() == 0))) {
            return null;
        }
        launchForm.show(launching, carrierName());
        return More.form(launchForm.title(), launchForm);
    }

    private @Nullable GpuFlight shownFlight() {
        return (inputs == null) || (variant != Variant.FLIGHT) ? null : inputs.frame().panels().move().traits().flight();
    }

    /**
     * A VSTOL's landing slot: cancels an armed landing, as that kind's own button does; otherwise opens or closes
     * the choice of runway or vertical.
     */
    private void openLanding() {
        GpuFlight flight = shownFlight();
        MoveStepType armed = flight == null ? null : flight.actions().landing().armed();
        if (armed != null) {
            land(armed == MoveStepType.VERTICAL_LAND);
            return;
        }
        More content = drawer.form() == landingForm ? null : landings();
        if (content == null) {
            drawer.close();
        } else {
            menu.cancel();
            drawer.toggle(content);
        }
    }

    /** The landing choice while the shown flight's row has the VSTOL's landing slot and nothing is armed, else null. */
    More landings() {
        GpuFlight flight = shownFlight();
        if ((flight == null) || (shown == null) || !shown.flightActions().contains(LANDING)
              || (flight.actions().landing().armed() != null)) {
            return null;
        }
        landingForm.hold();
        return More.form(landingForm.title(), landingForm);
    }

    /** A VSTOL's landing choice in the drawer: Land and V-Land side by side, each with its strip and control roll. */
    private final class LandingForm implements GpuMoreDrawer.Form {
        private final Table body = new Table();
        private final Label foot = ui.label(text("GpuBoard.hud.flight.landing.foot"), "hud-small", 11.5f,
              UiTheme.MUTED);

        /** Moves Land and V-Land out of the actions row into the form, named for the choice. */
        void hold() {
            if (land.getParent() == body && verticalLand.getParent() == body) {
                return;
            }
            body.clearChildren();
            land.setText(UiTheme.upper(text("GpuBoard.hud.flight.act.landRunway")));
            verticalLand.setText(UiTheme.upper(text("GpuBoard.hud.flight.act.landVertical")));
            body.add(land).growX().uniformX().minWidth(0).height(FLIGHT_ACTION + 8);
            body.add(verticalLand).growX().uniformX().minWidth(0).height(FLIGHT_ACTION + 8).padLeft(GAP);
        }

        String title() {
            return text("GpuBoard.hud.flight.landing.title");
        }

        @Override
        public String lead() {
            return text("GpuBoard.hud.flight.landing.lead");
        }

        @Override
        public Actor body() {
            return body;
        }

        @Override
        public Actor foot() {
            return foot;
        }
    }

    private String carrierName() {
        return name(state.presented(inputs.frame().panels().move().entityId()));
    }

    /**
     * The maneuver picker of the shown flight, or null while it can't pick one: it has no maneuvers, one is planned,
     * or MegaMek offers none now.
     */
    More maneuvers() {
        GpuFlight flight = (inputs == null) || (variant != Variant.FLIGHT) ? null
              : inputs.frame().panels().move().traits().flight();
        BoardScene.Command command = command(MANEUVER);
        if ((flight == null) || flight.actions().maneuvers().isEmpty()
              || (flight.actions().planned() != ManeuverType.MAN_NONE) || !enabled(command)) {
            return null;
        }
        return More.maneuvers(flight.actions().maneuvers());
    }

    /**
     * The More popover of the shown variant, or null without one: the remaining movement commands grouped by
     * availability, the weapon declaration's MegaMek extras (H38), the physical options beyond the option row and the
     * physical phase's other commands, or the phase commands beyond the generic row (C.2); a plan, flight or entry leads with
     * Turn left and Turn right. Firing and physical turns
     * also offer the unit's record (unit panel design 2.2).
     */
    More more() {
        if (inputs == null || !hasMore()
              || variant == Variant.PLAN && inputs.frame().panels().move().attacks().planned()) {
            return null;
        }
        List<BoardScene.Command> items = new ArrayList<>();
        More more = switch (variant) {
            // The plan turns with its keys, the arrows by the unit and a drag, and a flight in its row: no Turn here.
            case PLAN, FLIGHT -> {
                items.addAll(others(moveShown()).map(GpuCommandDock::entry).toList());
                GpuFlight flight = shownFlight();
                if (flight != null && flight.space() != null && !flight.vector()) {
                    var ramming = flight.actions().ramming();
                    boolean cancel = ramming.picking() || ramming.armed() != null;
                    if (cancel || (enabled(command(RAM)) && !ramming.searching() && ramming.able() > 0)) {
                        items.add(item(RAM, text(cancel ? "SpaceFlight.cancelRam" : "GpuBoard.hud.flight.act.ram"),
                              cancel ? "" : text("GpuBoard.hud.flight.act.ramInReach", ramming.able()), true,
                              () -> source.moves().ram()));
                    }
                }
                // The commands MegaMek asks about run, once their question in the panel is answered, without its
                // own dialog.
                Map<String, GpuMovePlan.Ask> asks = inputs.frame().panels().move().asks();
                List<BoardScene.Command> enabled = items.stream().filter(BoardScene.Command::enabled)
                      .map(command -> asks.containsKey(command.id()) ? confirmed(command) : command).toList();
                yield new More(text("GpuBoard.hud.dock.moreMovement"), null, enabled,
                      items.stream().filter(command -> !command.enabled()).toList(), List.of(), List.of(), null,
                      GpuMoveSections.group(enabled), asks);
            }
            case FIRE -> {
                int actor = inputs.frame().panels().fire().actorId();
                items.add(unitRecord(actor));
                yield new More(text("GpuBoard.hud.common.more"), name(state.presented(actor)), items,
                      others(FIRE_SHOWN).map(GpuCommandDock::entry).toList());
            }
            case PHYSICAL, NO_PHYSICAL -> {
                GpuPhysicalOptions.Snapshot physical = inputs.frame().panels().physical();
                List<GpuPhysicalOptions.Option> row = variant == Variant.PHYSICAL ? rowOptions() : List.of();
                physical.options().stream().filter(option -> !row.contains(option)).forEach(option ->
                      items.add(item("dock.option." + option.id(), option.label(), odds(option), option.available(),
                            () -> choose(option.id()))));
                items.add(unitRecord(physical.actorId()));
                yield new More(text("GpuBoard.hud.common.more"), name(state.presented(physical.actorId())), items,
                      others(PHYSICAL_SHOWN).map(GpuCommandDock::entry).toList());
            }
            // The turns, and the setup tiles the option row has no room for, as the same tiles.
            case ENTRY -> new More(text("GpuBoard.hud.common.more"),
                  name(state.presented(inputs.frame().panels().move().entityId())), turnItems(), List.of(),
                  setupOverflow());
            case BOT_ORDERS -> {
                GpuBotDock.Target target = botTarget();
                yield new More(text("GpuBoard.hud.dock.bot.more", GpuBotDock.name(target, state)), null,
                      GpuBotDock.more(target, source.botOrders()), List.of());
            }
            default -> {
                List<BoardScene.Command> row = rowCommands();
                items.addAll(turnItems());
                yield new More(text("GpuBoard.hud.common.more"), inputs.frame().status().phase().localizedName(),
                      items, others(deployingActor() < 0 ? Set.of() : DEPLOY_SHOWN)
                      .filter(command -> !row.contains(command)).map(GpuCommandDock::entry).toList(),
                      setupOverflow());
            }
        };
        // Without a command or a setup choice to use now, the dock shows no More button.
        return GpuMoreDrawer.usable(more).isEmpty() && more.setup().isEmpty() ? null : more;
    }

    /** {@code command}, run as answered: MegaMek's own question about it is skipped. */
    private BoardScene.Command confirmed(BoardScene.Command command) {
        MoveCommand move = GpuMoveSections.command(command.id());
        if (move == null || source == null) {
            return command;
        }
        return new BoardScene.Command(command.id(), command.label(), command.detail(), command.enabled(),
              command.commit(), command.boardTool(), command.children(), () -> source.moves().confirmed(move),
              command.shortcut(), command.selected(), command.unitAction());
    }

    /**
     * Whether the shown variant offers More: movement and weapon declaration always; the turn without an adjacent
     * enemy only while one of MegaMek's other physical commands (dodge, explosives, clear woods) can be used.
     */
    private boolean hasMore() {
        return switch (variant) {
            case PLAN, FLIGHT, FIRE -> true;
            case PHYSICAL -> inputs.frame().panels().physical().options().size() > rowOptions().size()
                  || others(PHYSICAL_SHOWN).findAny().isPresent();
            case NO_PHYSICAL -> others(PHYSICAL_SHOWN).anyMatch(BoardScene.Command::enabled);
            case GENERIC -> others(Set.of()).count() > rowCommands().size() || !setupOverflow().isEmpty()
                  || !turnItems().isEmpty();
            case ENTRY -> !turnItems().isEmpty() || !setupOverflow().isEmpty();
            case BOT_ORDERS -> source != null && botTarget() != null && botTarget().caspar();
            default -> false;
        };
    }

    /** Single-step turns outside the ground ring. A flight's are in its row instead. */
    private List<BoardScene.Command> turnItems() {
        if (GpuFacingRing.covers(inputs.frame())) {
            return List.of();
        }
        int deploying = deployingActor();
        if (deploying >= 0) {
            GpuBattleStatus.UnitStatus actor = state.presented(deploying);
            if (actor == null || !actor.turns()) {
                return List.of();
            }
            boolean placed = actor.position() != null;
            return List.of(turnItem(-1, placed, () -> source.turnPlaced(deploying, -1)),
                  turnItem(1, placed, () -> source.turnPlaced(deploying, 1)));
        }
        if (variant == Variant.GENERIC) {
            return List.of();
        }
        // A flight's turns are in its row, priced.
        if (variant == Variant.FLIGHT) {
            return List.of();
        }
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        boolean shown = move.facingMatters();
        boolean usable = variant == Variant.ENTRY ? walkOnEntry().placed() : !move.traits().entering();
        if (!shown) {
            return List.of();
        }
        return List.of(turnItem(-1, usable, () -> source.moves().turn(-1)),
              turnItem(1, usable, () -> source.moves().turn(1)));
    }

    private BoardScene.Command turnItem(int direction, boolean usable, Runnable turn) {
        boolean left = direction < 0;
        return item(left ? "dock.turnLeft" : "dock.turnRight", text(left ? "GpuBoard.hud.dock.turnLeft"
              : "GpuBoard.hud.dock.turnRight"), usable ? GpuHintLine.key(inputs.preferences(), left
              ? KeyCommandBind.TURN_LEFT : KeyCommandBind.TURN_RIGHT) : text("GpuBoard.hud.dock.unavailable"),
              usable, turn);
    }

    private static BoardScene.Command item(String id, String label, String detail, boolean enabled, Runnable action) {
        return new BoardScene.Command(id, label, detail, enabled, false, List.of(), action);
    }

    /** "Unit record": the sheet with the unit's record, as the card's button and UNIT_DISPLAY open it. */
    private BoardScene.Command unitRecord(int unitId) {
        int acting = GpuHudKit.UnitRow.acting(inputs.frame().status(), state.focus());
        return item("dock.unitRecord", text("GpuBoard.hud.common.unitRecord"),
              GpuHintLine.key(inputs.preferences(), KeyCommandBind.UNIT_DISPLAY), unitId != Entity.NONE,
              () -> GpuRecordSheet.showUnit(state, unitId, acting));
    }

    /** A MegaMek command in More: its shortcut as the detail, or "unavailable" (A.7 G14). */
    private static BoardScene.Command entry(BoardScene.Command command) {
        return new BoardScene.Command(command.id(), command.label(), command.enabled() ? command.shortcut()
              : text("GpuBoard.hud.dock.unavailable"), command.enabled(), command.commit(), command.boardTool(),
              command.children(), command.action(), command.shortcut(), command.selected());
    }

    /**
     * The phase commands no control of the dock stands for, in MegaMek's order. Done, skip and clear are the action
     * row's; groups (the old weapon list) are the weapons panel's.
     */
    private Stream<BoardScene.Command> others(Set<String> shown) {
        GpuBoardActions.PhaseInfo phase = inputs.frame().panels().phase();
        List<String> actions = List.of(phase.doneId(), phase.skipId(), phase.clearId());
        return commands().stream().filter(command -> command.children().isEmpty() && !actions.contains(command.id())
              && !shown.contains(command.id()));
    }

    // ------------------------------------------------------------------ helpers

    /**
     * The option row's physical options (A.9 I4, E4): the first four available ones, filled up with unavailable ones,
     * in the service's order (the limbs first). A Mek thus shows its punches and kicks, an unavailable one with its
     * reason, and a unit that cannot punch or kick shows what it can do; More lists the rest.
     */
    private List<GpuPhysicalOptions.Option> rowOptions() {
        List<GpuPhysicalOptions.Option> options = inputs.frame().panels().physical().options();
        List<GpuPhysicalOptions.Option> row = Stream.concat(options.stream().filter(option -> option.available()),
              options.stream().filter(option -> !option.available())).limit(OPTIONS).toList();
        return options.stream().filter(row::contains).toList();
    }

    /**
     * The generic option row: the first five phase commands in MegaMek's order that are available now. Deployment's
     * compact dock keeps two: its next unit is a card of the force, turning a drag, and Remove (which takes the unit
     * out of the game) stays in More. A unit with a starting setup shows its setup tiles instead, its commands in More.
     */
    private List<BoardScene.Command> rowCommands() {
        boolean deployment = inputs.frame().status().phase().isDeployment();
        if (deployment && setupChoice() != null) {
            return List.of();
        }
        return others(Set.of()).filter(BoardScene.Command::enabled)
              .filter(command -> !deployment || !DEPLOY_MORE_ONLY.contains(command.id()))
              .limit(deployment ? DEPLOY_COMMANDS : COMMANDS).toList();
    }

    private List<BoardScene.Command> commands() {
        BoardScene scene = inputs.frame().scene();
        return scene == null ? List.of() : scene.commands();
    }

    /** The phase command with this id, or null. */
    private BoardScene.Command command(String id) {
        return id == null || id.isEmpty() ? null
              : commands().stream().filter(command -> command.id().equals(id)).findFirst().orElse(null);
    }

    private BoardScene.Command done() {
        return command(inputs.frame().panels().phase().doneId());
    }

    private BoardScene.Command skip() {
        return command(inputs.frame().panels().phase().skipId());
    }

    /** Hold position's command: the skip, or Done for a walked-on unit without a route (PhaseInfo.holdId). */
    private String holdId() {
        GpuHudData panels = inputs.frame().panels();
        return panels.phase().holdId(panels.move());
    }

    /** Deployment's Clear (MegaMek's "clear deployment"), the secondary button in the player's own turn, or null. */
    private BoardScene.Command deployClear() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        return status.phase().isDeployment() && status.myTurn() ? command(DEPLOY_CLEAR) : null;
    }

    /** The unit the player deploys now, or -1. */
    private int deployingActor() {
        GpuBattleStatus.Snapshot status = inputs.frame().status();
        return status.phase().isDeployment() && status.myTurn() ? status.actorId() : -1;
    }

    /** The unit whose height the stepper places: the deploying one, or the walk-on unit setting up its entry. */
    private int placingActor() {
        return inputs == null ? -1 : variant == Variant.ENTRY ? inputs.frame().panels().move().entityId()
              : deployingActor();
    }

    /** The height stepper's read-out and tips, a deployment's or a walk-on entry's, while the shape has it. */
    private void showHeight(boolean deploying) {
        GpuBoardSource.HeightChoice choice = shown.heights() ? deployHeight.choice(placingActor()) : null;
        if (choice == null) {
            return;
        }
        height.setText(UiTheme.upper(deployHeight.label(choice)));
        String prefix = deploying ? "GpuBoard.hud.deploy." : "GpuBoard.hud.move.entry.";
        heightDownTip.setText(text(prefix + "heightDown"));
        heightTip.setText(text(prefix + "heightTip"));
        heightUpTip.setText(text(prefix + "heightUp"));
    }

    // ------------------------------------------------------------------ deployment setup

    /**
     * The acting unit's starting setup (Core Rulebook p. 224) while it has choices, or null: the deploying unit's, or
     * the walk-on unit's while it sets up its entry.
     */
    private GpuDeploySetup.Choice setupChoice() {
        GpuDeploySetup.Choice choice = source == null || inputs == null ? null : source.setupChoice();
        int actor = placingActor();
        return choice != null && actor >= 0 && choice.unitId() == actor && !choice.tiles().isEmpty() ? choice : null;
    }

    /** How many setup tiles the option row has room for, beside the height stepper or not. */
    private int setupRoom(boolean heights) {
        if (vectorEntry()) {
            return 0;
        }
        return heights ? SETUP_TILES - 2 : SETUP_TILES;
    }

    /** Adds the option row's setup tiles, at most {@code room}; More lists the rest. */
    private void addSetupTiles(List<String> ids, int room) {
        setupTiles.clear();
        for (int i = 0; i < ids.size() && i < room; i++) {
            String id = ids.get(i);
            GpuSetupTile tile = new GpuSetupTile(ui, "dock-setup-" + id, face -> chooseSetup(id, face));
            setupTiles.put(id, tile);
            row1.add(tile.button()).growX().uniformX().minWidth(0).height(GpuSetupTile.HEIGHT);
        }
    }

    /** The setup tiles beyond the option row's room, which More lists. */
    private List<GpuDeploySetup.Tile> setupOverflow() {
        GpuDeploySetup.Choice choice = variant == Variant.GENERIC || variant == Variant.ENTRY ? setupChoice() : null;
        if (choice == null) {
            return List.of();
        }
        int room = setupRoom(deployHeight.choice(placingActor()) != null);
        return choice.tiles().size() > room ? choice.tiles().subList(room, choice.tiles().size()) : List.of();
    }

    /** The tiles' captions, states and marks; a changed tile is framed in amber with an amber value. */
    private void showSetup(GpuDeploySetup.Choice choice) {
        setupTiles.forEach((id, shown) -> {
            GpuDeploySetup.Tile tile = choice == null ? null : choice.tile(id);
            if (tile != null) {
                shown.show(tile);
            }
        });
    }

    /** A tile's click, in the option row or in More: a switch flips, a list or a count's slider opens above it. */
    private void chooseSetup(String id, Actor face) {
        GpuDeploySetup.Choice choice = setupChoice();
        GpuDeploySetup.Tile tile = choice == null ? null : choice.tile(id);
        if (tile == null || tile.isLocked()) {
            return;
        }
        int unit = choice.unitId();
        String detail = tile.tip().isEmpty() ? null : tile.tip();
        switch (tile.kind()) {
            case TOGGLE -> source.setSetup(unit, id, tile.on() ? tile.off() : 1 - tile.off());
            case PICK -> menu.choices(face, tile.caption(), detail, tile.values(), tile.selected(),
                  index -> source.setSetup(unit, id, index));
            case STEP -> menu.slider(face, tile.caption(), detail, tile.selected(), tile.values().size() - 1,
                  count -> source.setSetup(unit, id, count));
        }
    }


    /** Deploy's sub-line: the hex and, when it means anything, facing the unit is placed at, and the setup changes. */
    private static String deployLine(GpuBattleStatus.UnitStatus actor, GpuDeploySetup.Choice setup) {
        List<String> parts = new ArrayList<>();
        if (actor != null && actor.position() != null) {
            parts.add(actor.position().getBoardNum());
            String facing = actor.turns() ? GpuHudKit.facing(actor.facing()) : "";
            if (!facing.isEmpty()) {
                parts.add(facing);
            }
        }
        if (setup != null && setup.changes() > 0) {
            parts.add(GpuDeploySetup.text("changeCount", setup.changes()));
        }
        return String.join(SEPARATOR, parts);
    }

    /**
     * The phase command that ends the turn without an action: the skip, else Done, which in an attack phase with
     * MegaMek's "nag for no action" off (Skip hidden) holds while nothing is declared.
     */
    private BoardScene.Command noAction() {
        BoardScene.Command skip = skip();
        return skip != null ? skip : done();
    }

    /** MegaMek's Done also holds the unit, because the phase display hides its Skip (GpuBoardActions.skipButton). */
    private boolean skipIsDone() {
        GpuBoardActions.PhaseInfo phase = inputs.frame().panels().phase();
        return !phase.skipId().isEmpty() && phase.skipId().equals(phase.doneId());
    }

    private static boolean enabled(BoardScene.Command command) {
        return command != null && command.enabled();
    }

    /** The context slot's command in the movement plan (GpuMoveContext), or null. */
    private BoardScene.Command contextCommand() {
        return variant == Variant.PLAN ? GpuMoveContext.pick(commands(),
              inputs.frame().panels().move().traits().transport() != null) : null;
    }

    /**
     * The head's mode switch: the planned mode pressed, a mode the unit can't take now (it has moved, or a damaged LAM)
     * disabled.
     */
    private void showForms(GpuMovePlan.Snapshot move, boolean entering) {
        GpuBoardSource.FormChoice starting = startForms();
        if (starting != null) {
            showStartForms(starting);
            return;
        }
        List<GpuMovePlan.Form> planned = move.traits().forms();
        for (int i = 0; i < forms.size() && i < planned.size(); i++) {
            GpuMovePlan.Form form = planned.get(i);
            UiButton button = forms.get(i);
            button.pressed(form.planned());
            boolean disabled = entering || !form.enabled() && !form.planned();
            button.setDisabled(disabled);
            String tip = disabled ? (form.why() != null ? form.why()
                  : text(entering ? "GpuBoard.hud.dock.form.entering" : "GpuBoard.hud.dock.form.moved"))
                  : form.planned() ? null
                  : form.cost() > 0 ? text("GpuBoard.hud.dock.form.convertCost", form.label(), form.cost())
                  : text("GpuBoard.hud.dock.form.convert", form.label());
            tip(button, i < formTips.size() ? formTips.get(i) : null, tip);
        }
    }

    /** Shows {@code text} as the button's tooltip, or none when it is null or empty. */
    private static void tip(UiButton button, UiTip tip, String text) {
        if (tip == null) {
            return;
        }
        if (text != null && !text.isEmpty()) {
            tip.setText(text);
            if (!button.getListeners().contains(tip)) {
                button.addListener(tip);
            }
        } else if (button.removeListener(tip)) {
            tip.hide();
        }
    }

    /**
     * The acting unit's starting mode choice (a LAM's, a QuadVee's): while it deploys, or walks on until its first
     * step; null while it has none.
     */
    private GpuBoardSource.FormChoice startForms() {
        GpuBoardSource.FormChoice choice = source == null ? null : source.formChoice();
        GpuBattleStatus.Snapshot status = inputs == null ? null : inputs.frame().status();
        boolean choosing = status != null && status.myTurn()
              && (status.phase().isDeployment() || status.phase().isMovement());
        return choice != null && choosing && choice.unitId() == status.actorId() && choice.modes().size() > 1
              ? choice : null;
    }

    /**
     * The head's mode switch while the unit chooses the mode it starts in: that mode pressed, each other one a click
     * away, free.
     */
    private void showStartForms(GpuBoardSource.FormChoice choice) {
        boolean entering = inputs.frame().status().phase().isMovement();
        for (int i = 0; i < forms.size(); i++) {
            UiButton button = forms.get(i);
            boolean current = choice != null && i < choice.modes().size() && choice.modes().get(i) == choice.mode();
            button.pressed(current);
            button.setDisabled(choice == null);
            tip(button, i < formTips.size() ? formTips.get(i) : null,
                  !current && choice != null && i < choice.labels().size()
                        ? text(entering ? "GpuBoard.hud.move.entry.form" : "GpuBoard.hud.deploy.form",
                        choice.labels().get(i)) : null);
        }
    }

    /**
     * A mode of the head's switch: MegaMek converts to it, or back to the starting mode; while the unit chooses its
     * starting mode (deploying, or walking on before its first step), it starts in it instead.
     */
    private void convert(int index) {
        if (variant == Variant.BOT_ORDERS) {
            GpuBotDock.Target target = botTarget();
            if (target != null && source != null) {
                GpuBotDock.chooseRole(target, index, source.botOrders(), forms.get(index), menu);
            }
            return;
        }
        GpuBoardSource.FormChoice starting = startForms();
        if (starting != null) {
            if (index < starting.modes().size() && starting.modes().get(index) != starting.mode()) {
                source.setStartingMode(starting.unitId(), starting.modes().get(index));
            }
            return;
        }
        List<GpuMovePlan.Form> planned = inputs == null ? List.of() : inputs.frame().panels().move().traits().forms();
        if (index < planned.size() && !planned.get(index).planned()) {
            source.moves().convert(planned.get(index).command());
        }
    }

    /** The movement commands the dock shows: its own controls' and the context slot's. */
    private Set<String> moveShown() {
        Set<String> shown = new HashSet<>(MOVE_SHOWN);
        BoardScene.Command shownContext = contextCommand();
        // The context slot stands a down Mek up in the plan; MegaMek's Get Up would throw the route away. Its stance
        // command (Go prone) stays in More.
        if (stand() != null) {
            shown.add(GpuMoveContext.GET_UP);
        } else if (shownContext != null) {
            shown.add(shownContext.id());
        }
        if ((variant == Variant.PLAN || variant == Variant.FLIGHT)
              && !inputs.frame().panels().move().traits().forms().isEmpty()) {
            shown.add(MoveCommand.MOVE_MODE_CONVERT.getCmd());
        }
        if ((variant == Variant.PLAN || variant == Variant.FLIGHT) && elevationShown()) {
            shown.add(GO_UP);
            shown.add(GO_DOWN);
        }
        // A walk-on unit setting up its entry chooses its height with the stepper, among those it could deploy at.
        if (variant == Variant.ENTRY) {
            shown.add(GO_UP);
            shown.add(GO_DOWN);
        }
        // A carrier's dock lists its passengers, each with Unload, and the units at the route's end, each with Load.
        if ((variant == Variant.PLAN) && (inputs.frame().panels().move().traits().transport() != null)) {
            shown.add(MoveCommand.MOVE_LOAD.getCmd());
            shown.add(MoveCommand.MOVE_UNLOAD.getCmd());
        }
        // A ground unit's actions row stands for MegaMek's Evade, Searchlight and Lay mine; Flee is Hold's twin.
        if (variant == Variant.PLAN) {
            List<String> ground = this.shown == null ? List.of() : this.shown.groundActions();
            if (ground.contains(GpuGroundRow.EVADE)) {
                shown.add(MoveCommand.MOVE_EVADE.getCmd());
            }
            if (ground.contains(GpuGroundRow.LIGHT)) {
                shown.add(MoveCommand.MOVE_SEARCHLIGHT.getCmd());
            }
            if (ground.contains(GpuGroundRow.MINE)) {
                shown.add(MoveCommand.MOVE_LAY_MINE.getCmd());
            }
            if (fleeing() != null) {
                shown.add(MoveCommand.MOVE_FLEE.getCmd());
            }
        }
        if (variant == Variant.FLIGHT) {
            shown.add(ACCELERATE);
            shown.add(DECELERATE);
            if (shownFlight().space() != null) {
                shown.add(LAND);
                shown.add(VERTICAL_LAND);
                shown.add(HOVER);
                shown.add(RAM);
            }
            if (shownFlight().vector()) {
                shown.add(MoveCommand.MOVE_TURN_LEFT.getCmd());
                shown.add(MoveCommand.MOVE_TURN_RIGHT.getCmd());
                shown.add(MoveCommand.MOVE_THRUST.getCmd());
            }
            List<String> slots = flightSlots();
            shown.addAll(slots);
            if (slots.contains(LANDING)) {
                shown.add(LAND);
                shown.add(VERTICAL_LAND);
            }
        }
        return shown;
    }

    /** The "Steps" mini: the turn-details preference is on and the local turn has steps (plan C.2, P6). */
    private boolean stepsShown() {
        return inputs.preferences().turnDetails() && !inputs.frame().panels().phase().turnDetails().isEmpty();
    }

    /** The own units other than the actor that still declare attacks in this phase (A.8 H6, H7; E3c). */
    private static int othersToDeclare(GpuFireOrders.Snapshot fire) {
        return Math.max(0, fire.pendingUnits() - 1);
    }

    /** The twist read-out's direction (H4): Center, Left or Right, and Rear for a turret turned around. */
    private static String twistWord(int twist) {
        return twist == 0 ? text("GpuBoard.hud.dock.center") : twist == 3 ? text("GpuBoard.hud.dock.rear")
              : text(twist < 0 ? "Left" : "Right");
    }

    /** A unit's name in the dock, the chassis, as the unit card names it. */
    private static String name(GpuBattleStatus.UnitStatus unit) {
        return unit == null ? "" : unit.chassis();
    }

    /** An option's sub-label (A.9 I4): its roll, odds (0-100) and damage, or why it is unavailable. */
    private static String odds(GpuPhysicalOptions.Option option) {
        return option.available() ? text("GpuBoard.hud.physical.odds", GpuHudKit.shown(option.value()),
              Math.round(option.odds()), option.damage()) : option.reason();
    }

    /** The attack's word in "Declare {attack}": the label without its limb, so "Kick L" declares a kick. */
    private static String attack(GpuPhysicalOptions.Option option) {
        String label = option.label();
        return option.limb().isEmpty() || !label.endsWith(option.limb()) ? label
              : label.substring(0, label.length() - option.limb().length()).strip();
    }

    /**
     * The foot of a chosen option (A.9 I6): its hit table and the piloting rolls a miss or hit calls for, as of now.
     * Without a roll MegaMek's shared helper knows (E4), the table alone: never "a miss has no effect".
     */
    private static String consequence(GpuPhysicalOptions.Option option) {
        List<String> parts = new ArrayList<>();
        if (!option.table().isEmpty()) {
            parts.add(option.table());
        }
        parts.addAll(option.consequences());
        return String.join(SEPARATOR, parts);
    }

    /** The walk-on prompt: the edge the unit enters from, when the battle status knows it. */
    private static String walkOnPrompt(GpuBattleStatus.UnitStatus unit) {
        return unit == null || !unit.walksOn() ? text("GpuBoard.hud.dock.walkOnPick")
              : text("GpuBoard.hud.dock.walkOnPickEdge", IStartingPositions.getDisplayName(unit.walkOnZone()));
    }

    /** Walk-on step 2's span: the hex and facing the unit entered at. */
    private static String entryHex(GpuBattleStatus.UnitStatus unit) {
        if (unit == null || unit.position() == null) {
            return "";
        }
        String facing = GpuHudKit.facing(unit.facing());
        return text("GpuBoard.hud.move.entry.entered", unit.position().getBoardNum()
              + (facing.isEmpty() ? "" : SEPARATOR + facing));
    }

    /** The jump gait in the plan: the unit has the command and jump MP, or a booster, to use it. */
    private boolean jumpShown() {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        return command(JUMP) != null && move != null && move.traits().jumps();
    }

    /**
     * The elevation stepper in the plan: a unit that flies, glides or dives (VTOL, WiGE, submarine) and has the
     * commands. A Mek keeps Go up and Go down in the drawer, where they are rare.
     */
    private boolean elevationShown() {
        GpuMovePlan.Snapshot move = inputs.frame().panels().move();
        return move != null && move.traits().elevates() && (command(GO_UP) != null || command(GO_DOWN) != null);
    }

    private void showElevation(GpuMovePlan.Snapshot move) {
        boolean flight = move.traits().flight() != null;
        String kind = move.traits().altitude() ? "altitude" : move.traits().dives() ? "depth" : "elevation";
        elevationCaption.setText(UiTheme.upper(text("GpuBoard.hud.dock." + kind + "Short")));
        elevationTip.setText(text("GpuBoard.hud.dock." + kind + "Tip"));
        // A height-0 aerospace unit or flier is landed, named as deployment's stepper names it.
        GpuDeployHeight.Kind heightKind = GpuDeployHeight.Kind.of(move.traits());
        int level = move.traits().shownLevel();
        elevationValue.setText(GpuDeployHeight.landed(heightKind, level)
              ? UiTheme.upper(GpuDeployHeight.label(heightKind, level)) : String.valueOf(level));
        // A walk-on unit enters at its deployment elevation, so the stepper waits for its entry hex.
        boolean entering = move.traits().entering() && !flight;
        step(goUp, goUpTip, command(GO_UP), entering);
        step(goDown, goDownTip, command(GO_DOWN), entering);
    }

    private static void step(UiButton button, UiTip tip, BoardScene.Command command) {
        step(button, tip, command, false);
    }

    private static void step(UiButton button, UiTip tip, BoardScene.Command command, boolean held) {
        button.setDisabled(held || !enabled(command));
        if (command != null) {
            tip.setText(command.label());
        }
    }

    private void head(String text, boolean foe) {
        title.setText(UiTheme.upper(text));
        title.setColor(foe ? UiTheme.CORAL : UiTheme.TEXT);
    }

    /** Another player's turn as the phase header names it: "Princess turn", or "Opponent turn" without a name. */
    private static String playerTurn(GpuBattleStatus.Slot slot) {
        return slot.playerName().isEmpty() ? text("GpuBoard.hud.phase.opponentTurn")
              : text("GpuBoard.hud.phase.playerTurn", slot.playerName());
    }

    /**
     * The own unit MegaMek's next-unit key selects after the given one, as {@code Game.getNextEntityNum} finds it:
     * the first by id after it, wrapping round, that the local turn accepts; null when no other unit can move now.
     */
    static GpuBattleStatus.UnitStatus nextToMove(GpuBattleStatus.Snapshot status, int entityId) {
        List<GpuBattleStatus.UnitStatus> movable = status.units().stream()
              .filter(unit -> unit.side() == GpuBattleStatus.Side.OWN && unit.canActNow() && unit.id() != entityId)
              .sorted(Comparator.comparingInt(GpuBattleStatus.UnitStatus::id)).toList();
        return movable.stream().filter(unit -> unit.id() > entityId).findFirst()
              .orElse(movable.isEmpty() ? null : movable.getFirst());
    }

    /** Names the next unit to move at the head's right, with the key that selects it; null hides it. */
    private void showNextUp(GpuBattleStatus.UnitStatus next) {
        if (next != null) {
            nextName.setText(name(next));
            String key = GpuHintLine.key(inputs.preferences(), KeyCommandBind.NEXT_UNIT);
            nextKey.setText(UiTheme.upper(key));
            nextKey.setVisible(!key.isEmpty());
        }
        if ((nextUpCell.getActor() != null) != (next != null)) {
            nextUpCell.setActor(next == null ? null : nextUp).padLeft(next == null ? 0 : 10);
        }
    }

    private void span(String text, Color color) {
        span.setText(text);
        span.setColor(color);
    }

    private void main(String text, boolean enabled) {
        main.setText(UiTheme.upper(text));
        main.setDisabled(!enabled);
    }

    private void secondary(String text, boolean enabled) {
        secondary.setText(UiTheme.upper(text));
        secondary.setDisabled(!enabled);
    }

    /** The icon that leads the foot's line; a null name hides it. */
    private void footIcon(String name, Color color) {
        boolean shown = name != null;
        if (shown) {
            footIcon.setDrawable(ui.skin.getDrawable("icon-" + name));
            footIcon.setColor(color);
        }
        if (shown != footIcon.isVisible() || footIconCell.getMinWidth() != (shown ? FOOT_ICON : 0)) {
            footIcon.setVisible(shown);
            footIconCell.size(shown ? FOOT_ICON : 0).padRight(shown ? 6 : 0);
            footLine.invalidateHierarchy();
        }
    }

    private void foot(String bold, String text) {
        footBold.setText(bold);
        footText.setText(text);
        footText.getStyle().fontColor = UiTheme.MUTED;
    }

    /** The main button's sub-line; none closes it, so the caption stays centred. */
    private void mainLine(String text) {
        boolean wasShown = mainLine.getText().length() > 0;
        mainLine.setText(text);
        if (wasShown != !text.isEmpty()) {
            mainLineCell.height(text.isEmpty() ? Value.ZERO : Value.PREF_HEIGHT).padTop(text.isEmpty() ? 0 : 1);
            main.invalidateHierarchy();
        }
    }
}
