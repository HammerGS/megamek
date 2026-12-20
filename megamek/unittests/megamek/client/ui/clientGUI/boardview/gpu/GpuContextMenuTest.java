/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.CONTACT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.MapMenu;
import megamek.client.ui.clientGUI.MapMenu.UnitActionType;
import megamek.client.ui.clientGUI.tooltip.HexTooltip;
import megamek.client.ui.panels.phaseDisplay.FiringDisplay.FiringCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardLocation;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.Game;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;

/**
 * The context menus. The hex menu's subtitle (M5) reads MegaMek's own terrain line of the hex tooltip; those cases run
 * real hexes through {@code HexTooltip.getTerrainTip} and the source's plain-text conversion, so a change of that
 * line's format fails here. The menus themselves stand in a window-wide slot as the HUD holds them, over mocks of the
 * services their items post to: what each menu lists, which items it refuses and what a choice posts.
 */
class GpuContextMenuTest {
    static final Coords HEX = new Coords(14, 11);
    private static final GpuBattleStatus.Snapshot MOVEMENT = GpuHudFixtures.status();
    private static final int WARHAMMER = 2;
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    private static final int AC20 = 1;
    private static final int LRM = 2;
    private static final int SRM = 3;
    private static final int LASER = 4;
    private static final int REAR_LASER = 5;
    /** The right arm's laser, whose attack follows the SRM's; its row is not needed. */
    private static final int ARM_LASER = 6;
    private static final int STANDARD = 11;
    private static final int ARMOR_PIERCING = 12;
    private static final String OFF = " (off)";

    @Test
    void theSubtitleNamesMegaMeksTerrainAndTheLevel() {
        assertEquals("Light woods (TF: 50) · Road (TF: 150) · Woods/Jungle elevation: 2 · level 0",
              GpuContextMenu.subtitle(terrainLine(0, "woods:1;foliage_elev:2;road:1:9"), HEX, 0));
        assertEquals("Water (depth 2) · level -2",
              GpuContextMenu.subtitle(terrainLine(-2, "water:2"), HEX, -2));
        // The line of a hex without terrain names none: the prototype's "Clear" (a key for the text pass T1).
        assertEquals(Messages.getString("GpuBoard.hud.context.hexLevel",
              Messages.getString("GpuBoard.hud.context.clearTerrain"), 3), GpuContextMenu.subtitle(terrainLine(3, ""),
              HEX, 3));
    }

    @Test
    void anotherHexOrLevelGivesNoSubtitle() {
        String woods = terrainLine(1, "woods:1");
        assertNull(GpuContextMenu.subtitle(woods, new Coords(14, 12), 1), "the tooltip of another hex");
        assertNull(GpuContextMenu.subtitle(terrainLine(10, "rough:1"), HEX, 1), "level 1 is not level 10");
        assertNull(GpuContextMenu.subtitle("", HEX, 1), "no terrain line (the hex tooltip is switched off)");
        assertNull(GpuContextMenu.subtitle(null, HEX, 1));
    }

    /**
     * The hex menu's header and the hover card follow the terrain line with the hex tooltip's lines below it, as
     * MegaMek words them: a bridge's height and CF, which no terrain name carries. A tooltip of another hex shows
     * neither, so lines of one capture never pair with another hex.
     */
    @Test
    void aBridgesHeightAndCfFollowTheTerrainLine() {
        Hex bridge = new Hex(0, "bridge:1:9;bridge_elev:1;bridge_cf:40", "", HEX);
        String details = GpuBoardSource.hexDetails(bridge, null, 0);
        assertEquals(List.of("Bridge", "Height: 1, CF: 40"), details.lines().toList());

        BoardScene scene = mock(BoardScene.class);
        BoardScene.Tile tile = mock(BoardScene.Tile.class);
        when(scene.tile(HEX)).thenReturn(tile);
        String tooltip = terrainLine(0, "bridge:1:9;bridge_elev:1;bridge_cf:40");
        assertEquals(GpuContextMenu.subtitle(tooltip, HEX, 0) + "\n" + details,
              GpuContextMenu.hexLines(frame(scene, tooltip, details), HEX));
        when(scene.tile(new Coords(14, 12))).thenReturn(tile);
        assertNull(GpuContextMenu.hexLines(frame(scene, tooltip, details), new Coords(14, 12)));
    }

    private static BoardSource.Frame frame(BoardScene scene, String tooltip, String details) {
        return new BoardSource.Frame(scene, List.of(), null, List.of(), tooltip, details, null, 0, "", null,
              GpuReportLog.Snapshot.EMPTY, GpuBattleStatus.Snapshot.EMPTY, GpuHudData.EMPTY);
    }

    /**
     * The units of a hex that the unit menus list first and repeated clicks take in turn: every unit the scene draws
     * there, in the scene's order, a grounded DropShip in each hex of its footprint and a unit drawn in parts once.
     */
    @Test
    void aHexsStackHoldsEveryUnitDrawnThereOnce() {
        Coords centre = new Coords(10, 10);
        Coords edge = centre.translated(2);
        BoardScene.Unit dropShip = new BoardScene.Unit(1, -1, "Union", new BoardScene.Waypoint(centre, 0, 0), null,
              false, null, 1, false, null, 0, List.of(centre, edge, centre.translated(5)));
        BoardScene scene = mock(BoardScene.class);
        when(scene.units()).thenReturn(List.of(dropShip, drawn(2, -1, edge), drawn(3, 0, edge), drawn(3, 1, edge),
              drawn(4, -1, new Coords(1, 1))));
        assertEquals(List.of(1, 2, 3), GpuContextMenu.stack(scene, edge));
        assertEquals(List.of(1), GpuContextMenu.stack(scene, centre));
        assertEquals(List.of(), GpuContextMenu.stack(scene, new Coords(5, 5)));
        assertEquals(List.of(), GpuContextMenu.stack(null, edge));
    }

    private static BoardScene.Unit drawn(int id, int part, Coords hex) {
        return new BoardScene.Unit(id, part, "Unit " + id, new BoardScene.Waypoint(hex, 0, 0), null, false, null, 1,
              false);
    }

    /**
     * The first line of the board tooltip for a hex at {@link #HEX} of that level and terrain (Hex's "name:level"
     * format), as the source's plain-text conversion publishes it, followed by a second line.
     */
    static String terrainLine(int level, String terrain) {
        Game game = new Game();
        Board board = new Board(16, 17);
        Hex hex = new Hex(level, terrain, "", HEX);
        board.setHex(HEX, hex);
        game.setBoard(board);
        return GpuBoardActions.plainText(HexTooltip.getTerrainTip(hex, 0, game)) + "\nDistance: 2 hexes";
    }

    // ---------------------------------------------------------------- the menus

    /**
     * An enemy's menu lists MegaMek's map menu once the source captured it for that unit, and each item runs the
     * HUD's own command: Target as a click on the unit does, the armed weapon included.
     */
    @Test
    void aUnitMenuWaitsForItsOwnCaptureAndItsItemsRunTheHudsCommands() {
        GpuHudTestStage.run(hud -> {
            Menu menu = new Menu(hud, hex -> null).update(hud, frame(firing(), fire(true)));
            Coords hex = new Coords(12, 3);
            String name = "King Crab KGC-000";
            List<BoardScene.Command> captured = List.of(
                  group("View", action(UnitActionType.VIEW, KING_CRAB, "View " + name),
                        action(UnitActionType.READOUT, KING_CRAB, "View Readout " + name)),
                  group("Target", action(UnitActionType.TARGET, KING_CRAB, "Target " + name)),
                  group("Orders", action(UnitActionType.MAKE_PRIMARY, KING_CRAB, "Make primary target"),
                        action(UnitActionType.REMOVE_TARGET, KING_CRAB, "Remove target and its attacks")),
                  group("Camera", action(UnitActionType.CENTER_UNIT, KING_CRAB, "Center camera")));
            String wait = Messages.getString("UnitLoadingDialog.pleaseWait") + OFF;
            menu.menu.open(hex, KING_CRAB, 700, 600);
            assertEquals(List.of("KING CRAB KGC-000", "Visual contact · 11 hex", wait), lines(menu.popover));
            menu.capture(hud, hex, BATTLEMASTER, captured, false);
            assertEquals(wait, lines(menu.popover).getLast(), "another unit's capture does not fill this menu");
            menu.capture(hud, hex, KING_CRAB, captured, false);
            assertEquals(List.of("KING CRAB KGC-000", "Visual contact · 11 hex", "View " + name,
                  "View Readout " + name, "---", "Target " + name, "---", "Make primary target",
                  "Remove target and its attacks", "---", "Center camera"), lines(menu.popover));

            menu.state.armedWeapon = AC20;
            hud.click(menu.item("Target " + name));
            verify(menu.fire).focusTarget(TargetKey.unit(KING_CRAB));
            verify(menu.fire).assign(AC20, TargetKey.unit(KING_CRAB));
            assertEquals(-1, menu.state.armedWeapon, "the armed weapon is used once");
            assertFalse(menu.popover.isVisible(), "a choice closes the menu");
            menu.choose(hud, hex, KING_CRAB, "Make primary target");
            verify(menu.fire).setPrimary(TargetKey.unit(KING_CRAB));
            menu.choose(hud, hex, KING_CRAB, "Remove target and its attacks");
            verify(menu.fire).removeTarget(TargetKey.unit(KING_CRAB));
            menu.choose(hud, hex, KING_CRAB, "View " + name);
            assertEquals(KING_CRAB, menu.state.inspected);
            menu.state.inspected = Entity.NONE;
            menu.state.overview = true;
            menu.choose(hud, hex, KING_CRAB, "View Readout " + name);
            assertEquals(List.of(KING_CRAB, true, false), List.of(menu.state.inspected, menu.state.recordOpen,
                  menu.state.overview), "the readout shows the unit's record in place of the overview");
            menu.choose(hud, hex, KING_CRAB, "Center camera");
            verify(menu.source).locateUnit(KING_CRAB);
        });
    }

    /**
     * An own stack's menu selects and inspects through the HUD. A row still open when the source withdraws its
     * action runs nothing. A sensor contact's header names no unit. With the selection cleared, viewing a unit is an
     * inspection that leaves the turn locked.
     */
    @Test
    void aStacksMenuSelectsAndInspectsThroughTheHudAndAWithdrawnActionRunsNothing() {
        GpuHudTestStage.run(hud -> {
            Menu menu = new Menu(hud, hex -> null).update(hud, frame(MOVEMENT, GpuFireOrders.Snapshot.EMPTY));
            Coords hex = new Coords(14, 13);
            List<BoardScene.Command> stack = List.of(
                  group("Select", action(UnitActionType.SELECT, ATLAS, "Select Atlas AS7-D", false, null),
                        action(UnitActionType.SELECT, WARHAMMER, "Select Warhammer WHM-6R")),
                  group("View", action(UnitActionType.VIEW, ATLAS, "View Atlas AS7-D"),
                        action(UnitActionType.READOUT, ATLAS, "View Readout Atlas AS7-D"),
                        action(UnitActionType.VIEW, WARHAMMER, "View Warhammer WHM-6R")));
            menu.menu.open(hex, ATLAS, 700, 600);
            menu.capture(hud, hex, ATLAS, stack, false);
            assertEquals(List.of("ATLAS AS7-D", "Your unit", "Select Atlas AS7-D" + OFF, "Select Warhammer WHM-6R",
                  "---", "View Atlas AS7-D", "View Readout Atlas AS7-D", "View Warhammer WHM-6R"),
                  lines(menu.popover), "the captured items alone");
            hud.click(menu.item("Select Warhammer WHM-6R"));
            assertEquals(List.of(WARHAMMER), menu.selected);
            menu.menu.open(hex, ATLAS, 700, 600);
            UiButton withdrawn = menu.item("Select Warhammer WHM-6R");
            menu.capture(hud, hex, ATLAS, List.of(), false);
            hud.click(withdrawn);
            assertEquals(List.of(WARHAMMER), menu.selected, "the source withdrew the row's action");

            menu.capture(hud, hex, ATLAS, stack, false);
            menu.choose(hud, hex, ATLAS, "View Warhammer WHM-6R");
            assertEquals(WARHAMMER, menu.state.inspected);
            menu.choose(hud, hex, ATLAS, "View Readout Atlas AS7-D");
            assertEquals(List.of(true, Entity.NONE), List.of(menu.state.recordOpen, menu.state.inspected),
                  "the acting unit's record is no inspection");

            menu.menu.open(new Coords(9, 3), CONTACT, 700, 600);
            assertEquals(List.of("SENSOR CONTACT", "Unidentified · hex 1004"), lines(menu.popover).subList(0, 2));

            menu.state.recordOpen = false;
            menu.state.clearSelection();
            menu.capture(hud, hex, ATLAS, stack, true);
            menu.choose(hud, hex, ATLAS, "View Readout Atlas AS7-D");
            assertEquals(ATLAS, menu.state.inspected, "without an acting unit the record is an inspection");
            assertTrue(GpuRecordSheet.open(menu.state));
            assertTrue(menu.state.turnLocked(menu.frame.status()), "viewing a unit does not take the turn up again");
            verifyNoInteractions(menu.moves, menu.fire);
        });
    }

    /**
     * The hex menu lists MegaMek's map menu in sections, a group's commands in one of their own, with shortcuts and
     * check marks and never the tooltips, and the removal of a bot waypoint in the hex. Its items plan, centre and
     * measure at the hex, at the height the pointer hit. It stays in the window, and closes on a press outside and
     * when the turn moves on.
     */
    @Test
    void theHexMenuListsTheMapMenuInSectionsAndItsItemsActAtTheHex() {
        GpuHudTestStage.run(hud -> {
            GpuBots.Waypoint flag = new GpuBots.Waypoint(5, List.of(21, 22), 21, "Recon", 2, "3", HEX, 0, null,
                  false);
            Menu menu = new Menu(hud, hex -> HEX.equals(hex) ? flag : null)
                  .update(hud, frame(MOVEMENT, GpuFireOrders.Snapshot.EMPTY));
            String mission = Messages.getString("GpuBoard.hud.context.fireMission");
            String remove = Messages.getString("BotCommandPanel.Waypoint.remove");
            List<BoardScene.Command> map = List.of(
                  command("Clear minefield", "A tooltip that the menu does not show", true, new ArrayList<>()),
                  group("Special hex", new BoardScene.Command("objective", "Mark as objective", "", true, false, false,
                        List.of(), () -> { }, "Ctrl+O", null), new BoardScene.Command("elevation", "Show elevation",
                        "", true, false, false, List.of(), () -> { }, "", true)),
                  group("Movement", action(UnitActionType.PLAN_MOVE, Entity.NONE, "Plan move here", true, HEX),
                        action(UnitActionType.PIN_MOVE, Entity.NONE, "Plan and pin as waypoint", true, HEX),
                        action(UnitActionType.CENTER_HEX, Entity.NONE, "Center camera here", true, HEX),
                        action(UnitActionType.LINE_OF_SIGHT, ATLAS, "Line of sight from Atlas", true, HEX)),
                  group("Bots", new BoardScene.Command("FIRE_MISSION:31", mission, "", true, false, false, List.of(),
                        () -> { throw new AssertionError("A unit action runs through the HUD"); }, "", null,
                        new MapMenu.UnitAction(UnitActionType.FIRE_MISSION, Entity.NONE, BoardLocation.of(HEX, 0),
                              31))));
            menu.menu.open(HEX, Entity.NONE, 700, 600, 2.5f);
            menu.capture(hud, HEX, Entity.NONE, map, false);
            assertEquals(List.of("HEX 1512",
                  "Light woods (TF: 50) · Road (TF: 150) · Woods/Jungle elevation: 2 · level 0",
                  "Clear minefield", "---", "Mark as objective [Ctrl+O]", "✓ Show elevation", "---",
                  "Plan move here", "Plan and pin as waypoint", "Center camera here", "Line of sight from Atlas",
                  "---", mission, "---", remove), lines(menu.popover));
            hud.click(menu.item("Line of sight from Atlas"));
            verify(menu.los).lineOfSight(ATLAS, HEX, 2.5f);
            menu.choose(hud, HEX, Entity.NONE, "Plan move here");
            verify(menu.moves).planTo(HEX, 0, false);
            menu.choose(hud, HEX, Entity.NONE, "Plan and pin as waypoint");
            verify(menu.moves).planTo(HEX, 0, true);
            menu.choose(hud, HEX, Entity.NONE, "Center camera here");
            verify(menu.source).centerOnHex(HEX);
            menu.choose(hud, HEX, Entity.NONE, remove);
            verify(menu.botOrders).removeWaypoint(5, List.of(21, 22), 21, 2, HEX);
            menu.choose(hud, HEX, Entity.NONE, mission);
            assertEquals(List.of(GpuHudState.Dialog.BOTS, 31, new GpuHudState.FireHex(31, HEX)),
                  List.of(menu.state.dialog, menu.state.botSheetId, menu.state.fireHex),
                  "the bot sheet opens with the hex in its fire mission");

            for (float[] corner : new float[][] { { hud.width() - 3, 3 }, { -20, hud.height() + 20 } }) {
                menu.menu.open(HEX, Entity.NONE, corner[0], corner[1]);
                assertTrue(UiTestStage.contains(hud.window, menu.popover), "the menu stays in the window");
            }
            Coords other = new Coords(3, 3);
            menu.menu.open(other, Entity.NONE, 700, 600);
            menu.capture(hud, other, Entity.NONE, map, false);
            assertEquals(mission, lines(menu.popover).getLast(), "a hex without a waypoint offers no removal");
            hud.click(find(menu.popover, "HEX 0404"));
            assertTrue(menu.popover.isVisible(), "a press inside keeps the menu");
            clearInvocations(menu.source);
            press(hud, 300, 300);
            assertFalse(menu.popover.isVisible(), "a press outside closes it");
            menu.update(hud, menu.frame);
            verify(menu.source).inspect(null);
            menu.menu.open(HEX, Entity.NONE, 700, 600);
            menu.update(hud, frame(firing(), fire(true)));
            assertFalse(menu.popover.isVisible(), "another phase closes the old turn's menu");
        });
    }

    /**
     * The weapon row menu (H36) assigns, retargets or only focuses, refuses a target the weapon has no shot at, and
     * offers MegaMek's modes, called and aimed shot and ammunition; the queued attack menu (H37) moves an attack only
     * among those on its target. Orders that cannot be edited offer none of it.
     */
    @Test
    void theWeaponAndAttackMenusOfferWhatTheOrdersAllowAndPostToTheFireOrders() {
        GpuHudTestStage.run(hud -> {
            Menu menu = new Menu(hud, hex -> null).update(hud, frame(firing(), fire(true)));
            // The AC/20 attacks A; the focused King Crab is no target yet.
            menu.menu.weapon(AC20, true, () -> { }, 1400, 600);
            assertEquals(List.of("AC/20", "RT · 20 dmg · 7 heat", "Assign to A · Timber Wolf [assigned]",
                  "Assign to B · BattleMaster", "Assign to King Crab", "Remove this attack", "---",
                  "Hide solution and arc", "Called shot", "[RT] AC/20  (8) [loaded]",
                  "[RT] AC/20 Armor-Piercing  (4)"), lines(menu.popover));
            menu.weapon(hud, AC20, "Assign to B · BattleMaster");
            verify(menu.fire).retarget(AC20, TargetKey.unit(BATTLEMASTER));
            menu.weapon(hud, AC20, "Assign to A · Timber Wolf");
            verify(menu.fire).focusTarget(TargetKey.unit(TIMBER_WOLF));
            menu.weapon(hud, AC20, "Hide solution and arc");
            assertEquals(List.of(AC20), menu.toggled, "the weapons panel's own toggle shows or hides the solution");
            menu.weapon(hud, AC20, "[RT] AC/20  (8)");
            menu.weapon(hud, AC20, "[RT] AC/20 Armor-Piercing  (4)");
            verify(menu.fire).setAmmo(AC20, bin(ARMOR_PIERCING, "[RT] AC/20 Armor-Piercing  (4)"));
            verify(menu.fire, never()).setAmmo(AC20, bin(STANDARD, "[RT] AC/20  (8)"));
            menu.weapon(hud, AC20, "Called shot");
            verify(menu.fire).calledShot(AC20);
            menu.weapon(hud, AC20, "Remove this attack");
            verify(menu.fire).remove(AC20);

            // An unassigned weapon with modes that may aim at its row's unit, the King Crab.
            menu.menu.weapon(LASER, false, () -> { }, 1400, 600);
            assertEquals(List.of("MEDIUM LASER", "LA · 5 dmg · 3 heat", "Assign to A · Timber Wolf",
                  "Assign to B · BattleMaster", "Assign to King Crab", "---", "Show solution and arc",
                  "Next mode [Pulse]", "Previous mode", "Called shot", "Aimed shot… [Head]"), lines(menu.popover));
            menu.weapon(hud, LASER, "Assign to King Crab");
            verify(menu.fire).assign(LASER, TargetKey.unit(KING_CRAB));
            menu.weapon(hud, LASER, "Next mode");
            verify(menu.fire).cycleMode(LASER, true);
            menu.weapon(hud, LASER, "Aimed shot…");
            assertEquals(new GpuFireOrders.AimTarget(ATLAS, LASER, TargetKey.unit(KING_CRAB)), menu.state.aiming);
            // The rear laser has no shot at its column's target; the SRM may not aim.
            menu.menu.weapon(REAR_LASER, false, () -> { }, 1400, 600);
            assertEquals(List.of("Assign to A · Timber Wolf", "Assign to B · BattleMaster",
                  "Assign to King Crab" + OFF), lines(menu.popover).subList(2, 5));
            menu.menu.weapon(SRM, false, () -> { }, 1400, 600);
            assertTrue(lines(menu.popover).stream().noneMatch(line -> line.startsWith("Aimed shot")));

            menu.menu.attack(SRM, 1400, 600);
            assertEquals(List.of("SRM 6", Messages.getString("GpuBoard.hud.context.declaredAttack"),
                  "Fire earlier [Alt+↑]", "Fire later [Alt+↓]", "Remove attack"), lines(menu.popover));
            hud.click(menu.item("Fire earlier"));
            verify(menu.fire).move(SRM, -1);
            menu.menu.attack(AC20, 1400, 600);
            assertEquals(List.of("Fire earlier [Alt+↑]" + OFF, "Fire later [Alt+↓]"),
                  lines(menu.popover).subList(2, 4), "the first attack on its target cannot fire earlier");
            menu.menu.attack(LRM, 1400, 600);
            assertEquals(List.of("Fire earlier [Alt+↑]" + OFF, "Fire later [Alt+↓]" + OFF),
                  lines(menu.popover).subList(2, 4), "the only attack on B moves nowhere");
            hud.click(menu.item("Remove attack"));
            verify(menu.fire).remove(LRM);

            menu.update(hud, frame(firing(), fire(false)));
            menu.menu.weapon(AC20, true, () -> { }, 1400, 600);
            assertEquals(List.of("AC/20", "RT · 20 dmg · 7 heat", "Hide solution and arc"), lines(menu.popover));
            menu.menu.attack(SRM, 1400, 600);
            assertEquals(List.of("Fire earlier [Alt+↑]" + OFF, "Fire later [Alt+↓]" + OFF, "Remove attack" + OFF),
                  lines(menu.popover).subList(2, 5));
        });
    }

    /**
     * A dock tile's commands: a group opens its commands beside its item, as a desktop menu does, the menus before it
     * staying open; another group replaces the chain below it, Esc closes the deepest, and a press outside or a choice
     * closes them all. The keys skip what cannot run. A select face's list reports the chosen index.
     */
    @Test
    void aGroupOpensItsCommandsBesideItAndTheKeysSkipWhatCannotRun() {
        GpuHudTestStage.run(hud -> {
            Menu menu = new Menu(hud, hex -> null).update(hud, frame(MOVEMENT, GpuFireOrders.Snapshot.EMPTY));
            List<String> ran = new ArrayList<>();
            UiButton face = UiTestStage.place(hud.window, hud.kit.ui.button("hud", "more", null, null), 600, 300);
            List<BoardScene.Command> commands = List.of(group("Load", command("Load cargo", "", true, ran),
                        group("Deeper", command("Deepest", "", true, ran))),
                  command("Clear route", "Esc", false, ran),
                  group("Unload", command("Unload cargo", "", true, ran)),
                  command("Get up", "Ctrl+U", true, ran));
            menu.menu.commands(face, "Formation", commands);
            assertEquals(List.of("FORMATION", "Load ›", "Clear route [Esc]" + OFF, "Unload ›", "Get up [Ctrl+U]"),
                  lines(menu.popover));
            assertSame(UiMenuList.class, hud.stage.getKeyboardFocus().getClass(), "an open menu takes the keys");
            hud.stage.keyDown(Keys.DOWN);
            hud.stage.keyDown(Keys.DOWN);
            assertTrue(menu.item("Unload").isChecked(), "Down passes the disabled item");
            hud.stage.keyDown(Keys.DOWN);
            hud.stage.keyDown(Keys.DOWN);
            assertTrue(menu.item("Load").isChecked(), "and wraps");
            hud.stage.keyDown(Keys.END);
            hud.stage.keyDown(Keys.ENTER);
            assertEquals(List.of("Get up"), ran);
            assertFalse(menu.popover.isVisible());
            assertNull(hud.stage.getKeyboardFocus(), "a closed menu leaves the keyboard");

            menu.menu.commands(face, "Formation", commands);
            hud.click(menu.item("Load"));
            UiPopover first = menu.root.findActor("context-submenu-1");
            hud.click(find(first, "Deeper"));
            UiPopover second = menu.root.findActor("context-submenu-2");
            assertTrue(menu.popover.isVisible() && first.isVisible() && second.isVisible());
            assertEquals(List.of(List.of("Load cargo", "Deeper ›"), List.of("Deepest")),
                  List.of(lines(first), lines(second)));
            assertTrue(menu.item("Load").isChecked(), "the item whose submenu shows stays lit");
            hud.click(menu.item("Unload"));
            assertFalse(second.isVisible(), "another group closes the chain below it");
            assertEquals(List.of("Unload cargo"), lines(first));
            assertTrue(menu.menu.back(), "Esc closes the deepest submenu");
            assertTrue(menu.popover.isVisible() && !first.isVisible());
            hud.click(menu.item("Load"));
            hud.click(find(first, "Deeper"));
            press(hud, 20, 20);
            assertFalse(menu.popover.isVisible() || first.isVisible() || second.isVisible(),
                  "a press outside closes them all");
            menu.menu.commands(face, "Formation", commands);
            hud.click(menu.item("Load"));
            hud.click(find(first, "Deeper"));
            hud.click(find(second, "Deepest"));
            assertEquals(List.of("Get up", "Deepest"), ran);
            assertFalse(menu.popover.isVisible() || first.isVisible() || second.isVisible(), "and so does a choice");

            List<Integer> chosen = new ArrayList<>();
            menu.menu.list(face, List.of("By formation", "By readiness", "By weight class"), 1, chosen::add);
            assertEquals(List.of("By formation", "✓ By readiness", "By weight class"), lines(menu.popover));
            hud.click(menu.item("By weight class"));
            assertEquals(List.of(2), chosen);
        });
    }

    /** The menu in a window-wide slot, as the HUD holds it, with mocks of the services its items post to. */
    private static final class Menu {
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuFireOrders fire = mock(GpuFireOrders.class);
        final GpuMovePlan moves = mock(GpuMovePlan.class);
        final GpuLosResult los = mock(GpuLosResult.class);
        final GpuBotOrders botOrders = mock(GpuBotOrders.class);
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final List<Integer> selected = new ArrayList<>();
        /** The weapons whose solution toggle a weapon menu ran. */
        final List<Integer> toggled = new ArrayList<>();
        final GpuContextMenu menu;
        final Table root;
        final UiPopover popover;
        BoardSource.Frame frame;

        Menu(GpuHudTestStage hud, Function<Coords, GpuBots.Waypoint> waypoints) {
            when(source.fire()).thenReturn(fire);
            when(source.moves()).thenReturn(moves);
            when(source.los()).thenReturn(los);
            when(source.botOrders()).thenReturn(botOrders);
            menu = new GpuContextMenu(hud.kit, source, state, selected::add, waypoints);
            root = (Table) menu.actor();
            root.setBounds(0, 0, hud.width(), hud.height());
            hud.window.addActor(root);
            popover = root.findActor("context-menu-popover");
        }

        /** One frame: the status through the HUD state's focus rule, then the menu. */
        Menu update(GpuHudTestStage hud, BoardSource.Frame frame) {
            this.frame = frame;
            state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
            menu.update(new GpuHud.Inputs(state.presented(frame), GpuHud.HudView.EMPTY, null,
                  GpuHudFixtures.preferences(), GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
            return this;
        }

        /** The next frame brings the map menu the source captured for that hex, unit and selection state. */
        void capture(GpuHudTestStage hud, Coords hex, int unitId, List<BoardScene.Command> commands,
              boolean selectionCleared) {
            update(hud, new BoardSource.Frame(frame.scene(), List.of(),
                  new BoardScene.Context(hex, unitId, commands, selectionCleared), List.of(), frame.tooltip(), null, 0,
                  "", null, GpuReportLog.Snapshot.EMPTY, frame.status(), frame.panels()));
        }

        /** Opens the unit's menu, or the hex's for no unit, and clicks its item with this text. */
        void choose(GpuHudTestStage hud, Coords hex, int unitId, String text) {
            menu.open(hex, unitId, 700, 600);
            hud.click(item(text));
        }

        /** Opens the weapon row's menu, its solution shown, and clicks its item with this text. */
        void weapon(GpuHudTestStage hud, int eqNum, String text) {
            menu.weapon(eqNum, true, () -> toggled.add(eqNum), 1400, 600);
            hud.click(item(text));
        }

        /** The open menu's item with this text. */
        UiButton item(String text) {
            UiButton item = find(popover, text);
            assertNotNull(item, "no item \"" + text + "\" in " + lines(popover));
            return item;
        }
    }

    /** A unit action of MegaMek's map menu, which the menu runs through the HUD and never by its own action. */
    private static BoardScene.Command action(UnitActionType type, int id, String label) {
        return action(type, id, label, true, null);
    }

    private static BoardScene.Command action(UnitActionType type, int id, String label, boolean enabled,
          Coords target) {
        return new BoardScene.Command(type + ":" + id, label, "", enabled, false, false, List.of(),
              () -> { throw new AssertionError("A unit action runs through the HUD"); }, "", null,
              new MapMenu.UnitAction(type, id, target == null ? null : BoardLocation.of(target, 0)));
    }

    /** A group of MegaMek's commands. */
    private static BoardScene.Command group(String label, BoardScene.Command... children) {
        return new BoardScene.Command(label, label, "", true, false, false, List.of(children), () -> { }, "", null);
    }

    private static BoardScene.Command command(String label, String detail, boolean enabled, List<String> ran) {
        return new BoardScene.Command(label, label, detail, enabled, false, List.of(), () -> ran.add(label));
    }

    /** The roster's round 3 with the Atlas declaring its attacks. */
    private static GpuBattleStatus.Snapshot firing() {
        return new GpuBattleStatus.Snapshot(MOVEMENT.round(), GamePhase.FIRING, true, MOVEMENT.localPlayerId(), ATLAS,
              MOVEMENT.turns(), 0, MOVEMENT.units(), List.of(), false);
    }

    /**
     * The Atlas's orders: attacks on A (Timber Wolf, primary) and B (BattleMaster), the King Crab focused. The laser
     * may aim at the King Crab and aims at its head; the rear laser's column shows the King Crab, which it cannot
     * hit.
     */
    private static GpuFireOrders.Snapshot fire(boolean editable) {
        List<GpuFireOrders.WeaponRow> weapons = List.of(
              row(AC20, "AC/20", "RT", "20", 7, "", List.of(bin(STANDARD, "[RT] AC/20  (8)"),
                    bin(ARMOR_PIERCING, "[RT] AC/20 Armor-Piercing  (4)")), 0, TIMBER_WOLF, "", false),
              row(LRM, "LRM 20", "LT", "1×20", 6, "", List.of(bin(13, "[LT] LRM 20  (11)")), 0, BATTLEMASTER, "",
                    false),
              row(SRM, "SRM 6", "LT", "2×6", 4, "", List.of(bin(14, "[LT] SRM 6  (9)")), 0, TIMBER_WOLF, "", false),
              row(LASER, "Medium Laser", "LA", "5", 3, "Pulse", List.of(), -1, KING_CRAB, "", true),
              row(REAR_LASER, "Medium Laser", "CT(R)", "5", 3, "", List.of(), -1, KING_CRAB, "rear arc only", false));
        List<GpuFireOrders.Target> targets = List.of(new GpuFireOrders.Target(TargetKey.unit(BATTLEMASTER), 'B',
              "BattleMaster", false, 1, false, null), new GpuFireOrders.Target(TargetKey.unit(TIMBER_WOLF), 'A',
              "Timber Wolf", true, 0, true, null));
        List<GpuFireOrders.Attack> attacks = List.of(attack(AC20, TIMBER_WOLF, "AC/20"),
              attack(SRM, TIMBER_WOLF, "SRM 6"), attack(ARM_LASER, TIMBER_WOLF, "Medium Laser"),
              attack(LRM, BATTLEMASTER, "LRM 20"));
        return new GpuFireOrders.Snapshot(true, editable, ATLAS,
              new GpuFireOrders.Focus(TargetKey.unit(KING_CRAB), "King Crab", null), AC20, weapons, targets, attacks, 0,
              true, true, "Center", null, null, null, List.of(), null, Map.of(), 4, 0, null);
    }

    /** One of the Atlas's own bins, by its number and Unit Display entry. */
    private static GpuUnitRecord.AmmoChoice bin(int eqNum, String label) {
        return new GpuUnitRecord.AmmoChoice(ATLAS, eqNum, label);
    }

    private static GpuFireOrders.WeaponRow row(int eqNum, String name, String location, String damage, int heat,
          String mode, List<GpuUnitRecord.AmmoChoice> ammo, int loaded, int target, String reason, boolean aimable) {
        return new GpuFireOrders.WeaponRow(eqNum, name, location, "", damage, heat, mode, ammo, loaded,
              loaded < 0 ? List.of() : List.of(loaded), loaded < 0 ? -1 : 8, TargetKey.unit(target), 7, .58, reason,
              true, false,
              aimable, aimable ? "Head" : "");
    }

    private static GpuFireOrders.Attack attack(int eqNum, int target, String weapon) {
        return new GpuFireOrders.Attack(eqNum, TargetKey.unit(target), weapon, "RT", "", "", 0, 7, .58, "");
    }

    /**
     * A frame of board 0, its hexes at level 0, whose tooltip is the light-woods road hex 1512's and whose phase
     * offers the called shot.
     */
    private static BoardSource.Frame frame(GpuBattleStatus.Snapshot status, GpuFireOrders.Snapshot fire) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.tile(any())).thenAnswer(call -> BoardScenes.newTile(call.getArgument(0), 0, -1, false, 0,
              BoardScene.Surface.GRASS, List.of(), List.of()));
        when(scene.commands()).thenReturn(List.of(new BoardScene.Command(FiringCommand.FIRE_CALLED.getCmd(),
              "Called shot", "", true, false, List.of(), () -> { })));
        return new BoardSource.Frame(scene, List.of(), null, List.of(),
              terrainLine(0, "woods:1;foliage_elev:2;road:1:9"), null, 0, "", null, GpuReportLog.Snapshot.EMPTY,
              status, GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, fire, GpuPhysicalOptions.Snapshot.EMPTY,
              GpuUnitRecord.Snapshot.EMPTY));
    }

    /**
     * The open menu as the player reads it, top to bottom: the header's title and subtitle, each item as its text
     * with "✓ " when checked, " ›" when it opens a group, its detail in brackets and " (off)" when disabled, and "---"
     * for a separator.
     */
    private static List<String> lines(UiPopover popover) {
        List<String> lines = new ArrayList<>();
        collect(popover, lines);
        return lines;
    }

    private static void collect(Actor actor, List<String> lines) {
        if (actor instanceof UiButton item) {
            String detail = item.details.isEmpty() ? "" : " [" + item.details.getFirst().getText() + "]";
            boolean checked = item.icons.stream().anyMatch(icon -> icon.isVisible()
                  && ((Image) icon).getDrawable() == item.getSkin().getDrawable("icon-check"));
            boolean group = item.icons.stream().anyMatch(icon
                  -> ((Image) icon).getDrawable() == item.getSkin().getDrawable("icon-chevron-right"));
            lines.add((checked ? "✓ " : "") + item.getText() + (group ? " ›" : "") + detail
                  + (item.isDisabled() ? OFF : ""));
        } else if (actor instanceof Label label && !label.getText().isEmpty()) {
            lines.add(label.getText().toString());
        } else if (actor instanceof Image && actor.getParent() instanceof UiMenuList) {
            lines.add("---");
        } else if (actor instanceof Table table) {
            // Table cells in layout order: an open popover re-adds a header it hid at the end of its children.
            for (Cell<?> cell : table.getCells()) {
                if (cell.getActor() != null) {
                    collect(cell.getActor(), lines);
                }
            }
        } else if (actor instanceof Group group) {
            group.getChildren().forEach(child -> collect(child, lines));
        }
    }

    /** The menu item or label with this text, or null. */
    private static <T extends Actor> T find(Actor actor, String text) {
        if (actor instanceof UiButton item && item.getText().toString().equals(text)
              || actor instanceof Label label && label.getText().toString().equals(text)) {
            @SuppressWarnings("unchecked")
            T found = (T) actor;
            return found;
        } else if (actor instanceof Group group && !(actor instanceof UiButton)) {
            for (Actor child : group.getChildren()) {
                T found = find(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** A left press and release at stage point (x, y). */
    private static void press(GpuHudTestStage hud, float x, float y) {
        Vector2 screen = hud.stage.stageToScreenCoordinates(new Vector2(x, y));
        hud.stage.touchDown((int) screen.x, (int) screen.y, 0, Buttons.LEFT);
        hud.stage.touchUp((int) screen.x, (int) screen.y, 0, Buttons.LEFT);
    }
}
