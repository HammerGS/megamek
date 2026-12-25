/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static java.awt.event.InputEvent.ALT_DOWN_MASK;
import static java.awt.event.InputEvent.CTRL_DOWN_MASK;
import static java.awt.event.InputEvent.SHIFT_DOWN_MASK;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ENEMY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.OWN;
import static megamek.client.ui.toolkit.UiTestStage.shown;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.MapMenu;
import megamek.client.ui.clientGUI.boardview.NameplateMode;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.unitDisplay.WeaponDisplayData;
import megamek.client.ui.panels.phaseDisplay.commands.MoveCommand;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiModal;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ChangeListener;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Layout;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextField;
import megamek.client.ui.widgets.Texture;
import megamek.client.ui.widgets.UiFont;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.enums.MoveStepType;
import megamek.common.equipment.MiscMounted;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Color;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * GpuHud's key dispatch, Esc chain, focus rule, presented units and board-click routing in a window without a
 * renderer: the source and its services are mocks, so every command the HUD posts is recorded and nothing reaches
 * Swing.
 */
class GpuHudInputTest {
    private static final int SECOND = 2;
    private static final int THIRD = 3;
    private static final int FOE = 7;
    private static final int BLIP = 8;
    private static final GpuMovePlan.Step STEP = new GpuMovePlan.Step(GpuHudFixtures.HEX, 0, 0, 0, GpuMovePlan.Band.WALK, false);

    /** A key as the board view passes it: the widget code and the AWT code and modifiers. */
    private record Key(int keyCode, int awt, int modifiers) { }

    /** One phase of the local player's view: whose turn it is and whether the HUD plans the movement. */
    private record Scenario(GamePhase phase, boolean myTurn, boolean planner) {
        boolean planning() {
            return myTurn && phase.isMovement() && planner;
        }
    }

    private static final Scenario PLANNING = new Scenario(GamePhase.MOVEMENT, true, true);
    private static final Scenario FIRING = new Scenario(GamePhase.FIRING, true, false);
    private static final Scenario PHYSICAL = new Scenario(GamePhase.PHYSICAL, true, false);
    private static final List<Scenario> SCENARIOS = List.of(new Scenario(GamePhase.INITIATIVE_REPORT, false, false),
          new Scenario(GamePhase.DEPLOYMENT, true, false), PLANNING, new Scenario(GamePhase.MOVEMENT, true, false),
          new Scenario(GamePhase.MOVEMENT, false, true), new Scenario(GamePhase.MOVEMENT_REPORT, false, false),
          FIRING, new Scenario(GamePhase.FIRING, false, false), new Scenario(GamePhase.TARGETING, true, false),
          new Scenario(GamePhase.OFFBOARD, true, false), new Scenario(GamePhase.FIRING_REPORT, false, false),
          PHYSICAL, new Scenario(GamePhase.PHYSICAL_REPORT, false, false),
          new Scenario(GamePhase.END_REPORT, false, false));

    /** Who takes a key press; exactly one does. The window keeps its camera's binds and Swing's GUI scale keys. */
    private enum Handler { HUD, WINDOW, MEGAMEK }

    private static final Set<KeyCommandBind> WINDOW_BINDS = EnumSet.of(KeyCommandBind.SCROLL_NORTH,
          KeyCommandBind.SCROLL_SOUTH, KeyCommandBind.SCROLL_EAST, KeyCommandBind.SCROLL_WEST,
          KeyCommandBind.CAMERA_ROTATE_LEFT, KeyCommandBind.CAMERA_ROTATE_RIGHT, KeyCommandBind.CAMERA_TILT_UP,
          KeyCommandBind.CAMERA_TILT_DOWN, KeyCommandBind.CAMERA_RESET, KeyCommandBind.CAMERA_FIT_BOARD,
          KeyCommandBind.TOGGLE_ISO, KeyCommandBind.ZOOM_IN, KeyCommandBind.ZOOM_OUT,
          KeyCommandBind.ZOOM_OVERVIEW_TOGGLE, KeyCommandBind.INC_GUI_SCALE, KeyCommandBind.DEC_GUI_SCALE);

    private GpuHudTestStage.Window window;
    private final GpuBoardSource source = mock(GpuBoardSource.class);
    private final GpuMovePlan moves = mock(GpuMovePlan.class);
    private final GpuFireOrders fire = mock(GpuFireOrders.class);
    private final GpuPhysicalOptions physical = mock(GpuPhysicalOptions.class);
    private final GpuUnitRecord record = mock(GpuUnitRecord.class);
    private final BoardCamera camera = new BoardCamera();
    /** The window's key routing, which asks the HUD first. */
    private final GpuBoardKeys keys = new GpuBoardKeys(camera);
    private GpuBoardSkin theme;
    private GpuHud hud;

    @BeforeEach
    void createHud() {
        // A window without a renderer: its held keys and pointer are the test's, and it draws nothing.
        window = new GpuHudTestStage.Window();
        when(source.moves()).thenReturn(moves);
        when(source.fire()).thenReturn(fire);
        when(source.physical()).thenReturn(physical);
        when(source.record()).thenReturn(record);
        // The window's key routing reads the captured binds.
        when(source.uiPreferences()).thenReturn(GpuHudFixtures.preferences());
        theme = new GpuBoardSkin();
        hud = new GpuHud(source, theme.skin, new TestBatch(window.host), camera, mock(GpuBoardTuning.class),
              new GpuPlaybackHistory(new UnitPlayback()));
        hud.resize(1920, 1080, 1);
    }

    @AfterEach
    void disposeHud() {
        try {
            if (hud != null) {
                hud.dispose();
            }
            if (theme != null) {
                theme.dispose();
            }
        } finally {
            if (window != null) {
                window.close();
            }
        }
    }

    @Test
    void escapeWithTheOverviewOpenClosesOnlyTheOverviewThenWalksTheChain() {
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(FOE, ENEMY, false, false));
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY), null);
        hud.state.overview = true;
        hud.state.chatOpen = true;
        hud.state.inspected = FOE;

        assertTrue(escape());
        assertFalse(hud.state.overview);
        assertTrue(hud.state.chatOpen);
        assertEquals(FOE, hud.state.inspected);
        verify(moves, never()).clearRoute();

        assertTrue(escape());
        assertFalse(hud.state.chatOpen);
        assertTrue(escape());
        verify(moves, times(1)).clearRoute();
        assertEquals(FOE, hud.state.inspected);
        // The EDT publishes the cleared route.
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        assertTrue(escape());
        assertEquals(Entity.NONE, hud.state.inspected);
        assertFalse(hud.state.turnLocked(moving));
        assertTrue(escape(), "then the selection clears, as the card's close button clears it");
        assertTrue(hud.state.turnLocked(moving));
        assertEquals(Entity.NONE, hud.state.ownCardUnit());
        assertTrue(escape(), "with nothing left to close, Esc opens the Menu instead of reaching the phase display");
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog);
        assertTrue(escape());
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog, "Esc closes the Menu again");
        assertTrue(escape());
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog, "and opens it again: Esc alternates");
        hud.state.dialog = GpuHudState.Dialog.NONE;

        // OFFBOARD runs the targeting display, whose CANCEL clears the declared attacks as well. A new phase restores
        // the selection, so its first Esc clears it again.
        for (GamePhase phase : List.of(GamePhase.FIRING, GamePhase.TARGETING, GamePhase.OFFBOARD,
              GamePhase.PHYSICAL)) {
            update(GpuHudFixtures.status(3, phase, true, GpuHudFixtures.FIRST, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)), GpuHudData.EMPTY, null);
            assertTrue(escape());
            assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog, phase + ": the selection goes first");
            assertTrue(escape(), "CANCEL would clear declared attacks, so " + phase + " never forwards it");
            assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog, phase + ": the last Esc opens the Menu");
            hud.state.dialog = GpuHudState.Dialog.NONE;
        }
        verify(moves, times(1)).clearRoute();
    }

    @Test
    void theGameMenuKeyTogglesTheMenuOverOtherDialogs() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true)));
        assertTrue(press(Keys.F10, KeyEvent.VK_F10, 0), "F10 is the HUD's");
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog);
        assertTrue(press(Keys.F10, KeyEvent.VK_F10, 0));
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog, "F10 closes the Menu again");
        hud.state.dialog = GpuHudState.Dialog.HELP;
        assertTrue(press(Keys.F10, KeyEvent.VK_F10, 0));
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog, "F10 over Help switches to the Menu");
    }

    @Test
    void theSharedSelectMenuRestoresTheSameActorAfterTheCardClearsSelection() {
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true));
        GpuHudData panels = GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuFireOrders.Snapshot.EMPTY,
              GpuPhysicalOptions.Snapshot.EMPTY, record(GpuHudFixtures.FIRST));
        update(moving, panels, null);
        hud.draw();
        clickOn(find("unit-card-close"));
        assertTrue(hud.state.turnLocked(moving));
        assertEquals(Entity.NONE, hud.state.cardUnit());
        update(moving, panels, null);
        clearInvocations(source);

        hud.boardClick(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, Buttons.RIGHT, 0, 100, 100, Float.NaN);
        verify(source).inspect(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, true);
        BoardScene.Command select = new BoardScene.Command("select-current", "Select current unit", "", true,
              false, false, List.of(), () -> {
                  throw new AssertionError("The shared Select must route through the HUD selection controller");
              }, "", null, new MapMenu.UnitAction(MapMenu.UnitActionType.SELECT, GpuHudFixtures.FIRST));
        BoardScene scene = mock(BoardScene.class);
        BoardScene.Context stale = new BoardScene.Context(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, List.of(select));
        hud.update(new GpuBoardSource.Frame(scene, List.of(), stale, List.of(), "", null, 0, "", null,
              GpuReportLog.Snapshot.EMPTY, moving, panels), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        Actor menu = hud.stage.getRoot().findActor("context-menu-popover");
        assertTrue(menu.isVisible());
        assertNull(menuButton(menu, select.label()), "A capture made before selection cleared stays masked");

        BoardScene.Context cleared = new BoardScene.Context(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, List.of(select), true);
        hud.update(new GpuBoardSource.Frame(scene, List.of(), cleared, List.of(), "", null, 0, "", null,
              GpuReportLog.Snapshot.EMPTY, moving, panels), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        UiButton item = menuButton(menu, select.label());
        assertNotNull(item, "The menu captured without an actor can restore the cleared selection");
        assertFalse(item.isDisabled());
        hud.draw();
        clickOn(item);

        assertFalse(hud.state.turnLocked(moving));
        assertEquals(GpuHudFixtures.FIRST, hud.state.cardUnit());
        verify(source).selectUnit(GpuHudFixtures.FIRST);
    }

    private static UiButton menuButton(Actor actor, String label) {
        if (actor instanceof UiButton item) {
            return item.getText().toString().equals(label) ? item : null;
        }
        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                UiButton found = menuButton(child, label);
                if (found != null) { return found; }
            }
        }
        return null;
    }

    @Test
    void theUnitDisplayKeysOpenTheUnitSheetOnTheirTabs() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true)));
        int[] keys = { KeyEvent.VK_F1, KeyEvent.VK_F2, KeyEvent.VK_F3, KeyEvent.VK_F4, KeyEvent.VK_F5, KeyEvent.VK_F6 };
        for (int index = 0; index < keys.length; index++) {
            assertTrue(press(Keys.F1 + index, keys[index], 0), "F" + (index + 1) + " is the HUD's");
            assertEquals(GpuHudState.SheetTab.values()[index], hud.state.sheetTab);
            assertTrue(hud.state.recordOpen);
        }
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true)));
        verify(record).setSheetOpen(true);
        assertTrue(press(Keys.I, KeyEvent.VK_I, CTRL_DOWN_MASK));
        assertFalse(hud.state.recordOpen, "Ctrl+I toggles the sheet");
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true)));
        verify(record).setSheetOpen(false);
        hud.state.overview = true;
        assertTrue(press(Keys.I, KeyEvent.VK_I, CTRL_DOWN_MASK));
        assertTrue(hud.state.recordOpen && !hud.state.overview, "over the overview it closes it and shows the sheet");
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true)));
        assertTrue(press(Keys.I, KeyEvent.VK_I, CTRL_DOWN_MASK));
        assertFalse(hud.state.recordOpen);
        assertEquals(GpuHudState.SheetTab.EXTRAS, hud.state.sheetTab, "the tab stays for the next opening");
    }

    @Test
    void nonPlannerMovementKeepsMegaMeksOwnKeys() {
        // Without a flight dock, the keys and CANCEL reach MegaMek's phase display (plan A.7 G20).
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)),
              GpuHudFixtures.panels(GpuHudFixtures.move(false, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY), null);
        for (Key key : List.of(new Key(Keys.A, KeyEvent.VK_A, CTRL_DOWN_MASK),
              new Key(Keys.D, KeyEvent.VK_D, CTRL_DOWN_MASK),
              new Key(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0),
              new Key(Keys.FORWARD_DEL, KeyEvent.VK_DELETE, 0), new Key(Keys.NUM_1, KeyEvent.VK_1, 0),
              new Key(Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0))) {
            assertFalse(press(key.keyCode(), key.awt(), key.modifiers()), "key " + key + " was consumed");
        }
        // A hex pick or a gear without a path is MegaMek's to drop as well.
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true));
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(false, List.of(), true), GpuPhysicalOptions.Snapshot.EMPTY), null);
        assertFalse(escape(), "Esc was consumed");
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog);
        // With nothing of MegaMek's to drop, Esc goes on: the selection clears, then the Menu opens.
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(false, List.of(), false), GpuPhysicalOptions.Snapshot.EMPTY), null);
        assertTrue(escape());
        assertTrue(hud.state.turnLocked(moving));
        assertTrue(escape());
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog);
        verifyNoInteractions(moves);
    }

    @Test
    void flightTurnKeysUseTheDockCommandEvenBeforeTheFirstStep() {
        var actor = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true);
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor.id(), 1, actor);
        var flight = new GpuFlight(1, 1, 1, 0, 5, 8, 16);
        var move = GpuHudFixtures.with(GpuHudFixtures.move(false, List.of()), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
        update(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), null);

        tap(Keys.A, KeyEvent.VK_A, CTRL_DOWN_MASK);
        tap(Keys.D, KeyEvent.VK_D, CTRL_DOWN_MASK);
        verify(moves).turn(-1);
        verify(moves).turn(1);
    }

    @Test
    void flightBackspaceUsesTheDockUndoButControlBackspaceStillSteps() {
        var actor = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true);
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor.id(), 1, actor);
        var flight = new GpuFlight(1, 1, 1, 0, 5, 8, 12);
        var move = GpuHudFixtures.with(GpuHudFixtures.move(false, List.of(STEP)), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
        update(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), null);
        tap(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0);
        assertFalse(press(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, CTRL_DOWN_MASK));
        verify(moves).undo();
    }

    @Test
    void escapeReleasesAChosenPhysicalAttackBeforeTheSelection() {
        GpuPhysicalOptions.Option kick = new GpuPhysicalOptions.Option("kickLeft", "Kick L", "L", true, "", 4, 92, 20,
              "Kick table", List.of(), false);
        GpuBattleStatus.Snapshot turn = GpuHudFixtures.status(3, GamePhase.PHYSICAL, true, GpuHudFixtures.FIRST, 1,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true), GpuHudFixtures.unit(FOE, ENEMY, false, false));
        GpuHudData panels = GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, new GpuPhysicalOptions.Snapshot(true,
              GpuHudFixtures.FIRST, FOE, List.of(FOE), List.of(kick)));
        update(turn, panels, null);
        UiButton option = hud.stage.getRoot().findActor("dock-option-kickLeft");
        hud.draw();
        clickOn(option);
        update(turn, panels, null);
        assertTrue(option.isChecked());

        assertTrue(escape());
        update(turn, panels, null);
        assertFalse(option.isChecked(), "the kick is released, undeclared");
        assertFalse(hud.state.turnLocked(turn), "the selection stays for the next Esc");
        verify(physical, never()).declare(any());
        assertTrue(escape());
        assertTrue(hud.state.turnLocked(turn));
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog);
    }

    @Test
    void aFocusedGripReordersOnAltUpAndLeavesOtherKeysToTheHotkeys() {
        update(GpuHudFixtures.status(3, GamePhase.FIRING, true, GpuHudFixtures.FIRST, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)), GpuHudData.EMPTY, null);
        Table grip = new Table();
        grip.addListener(new InputListener() {
            @Override
            public boolean keyDown(InputEvent event, int keycode) {
                if (keycode == Keys.UP && event.getStage().host().alt()) {
                    source.fire().move(5, -1);
                    return true;
                }
                return false;
            }
        });
        hud.stage.addActor(grip);
        hud.stage.setKeyboardFocus(grip);
        window.host.held.add(Keys.ALT_LEFT);

        assertTrue(press(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK));
        assertFalse(hud.state.allNameplates, "Alt with a focused grip belongs to the reordering, not to the nameplates");
        assertTrue(press(Keys.UP, KeyEvent.VK_UP, ALT_DOWN_MASK), "never forwarded as CALLED_SHOT_HIGH");
        verify(fire, times(1)).move(5, -1);

        assertTrue(press(Keys.R, KeyEvent.VK_R, CTRL_DOWN_MASK));
        assertTrue(hud.state.logOpen(), "a key the grip does not use still reaches the hotkeys");
        assertTrue(escape());
        assertNull(hud.stage.getKeyboardFocus(), "the first Esc only ends the grip's focus");
        assertTrue(hud.state.logOpen());

        hud.stage.setKeyboardFocus(grip);
        hud.boardPress();
        assertNull(hud.stage.getKeyboardFocus(), "a press on the board ends the grip's focus as well");
    }

    @Test
    void aFocusedTextFieldTakesTheDigitThatWouldOtherwiseSetTheMovementMode() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)),
              GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        TextField field = textField();
        hud.stage.addActor(field);
        hud.stage.setKeyboardFocus(field);

        assertTrue(hud.isTextEditing());
        assertTrue(press(Keys.NUM_1, KeyEvent.VK_1, 0));
        assertTrue(hud.keyTyped('1'));
        assertEquals("1", field.getText());
        verify(moves, never()).setMode(any());
        // A shortcut the field itself ignores is kept from the hotkeys as well.
        window.host.held.add(Keys.CONTROL_LEFT);
        assertTrue(press(Keys.K, KeyEvent.VK_K, CTRL_DOWN_MASK));
        window.host.held.remove(Keys.CONTROL_LEFT);
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog);

        assertTrue(escape());
        assertFalse(hud.isTextEditing());
        assertTrue(press(Keys.NUM_1, KeyEvent.VK_1, 0));
        verify(moves, times(1)).setMode(GpuMovePlan.Mode.WALK);
        assertEquals("1", field.getText());
    }

    @Test
    void theEnterThatOpensTheChatIsNotTypedIntoIt() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0));
        assertTrue(press(Keys.ENTER, KeyEvent.VK_ENTER, 0));
        assertTrue(hud.state.chatOpen);
        // GLFW follows Enter with a typed newline, which reaches the chat's input focused by then (G15).
        List<Character> typed = new ArrayList<>();
        TextField chatInput = textField();
        chatInput.setTextFieldListener((field, character) -> typed.add(character));
        hud.stage.addActor(chatInput);
        hud.stage.setKeyboardFocus(chatInput);

        assertTrue(hud.keyTyped('\n'));
        assertTrue(hud.keyTyped('1'));
        assertEquals(List.of('1'), typed, "only the message's own characters reach the input");
    }

    @Test
    void releasingTheNameplateKeyEndsTheNameplates() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0));
        assertTrue(press(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK));
        assertTrue(hud.state.allNameplates);
        // The release carries the key only, so a Shift or Ctrl still held does not keep the plates.
        assertTrue(hud.keyUp(Keys.ALT_LEFT, KeyEvent.VK_ALT), "the consumed press's release is consumed too");
        assertFalse(hud.state.allNameplates);
    }

    @Test
    void theToggleSettingKeepsTheNameplatesUntilTheNextPress() {
        hud.update(GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0), GpuHudData.EMPTY),
              GpuHud.HudView.EMPTY, null, GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("nameplates", NameplateMode.TOGGLE)));
        assertTrue(press(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK));
        hud.keyUp(Keys.ALT_LEFT, KeyEvent.VK_ALT);
        hud.focusLost();
        assertTrue(hud.state.allNameplates, "neither the release nor a lost focus ends toggled nameplates");
        assertTrue(press(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK));
        assertFalse(hud.state.allNameplates);
    }

    @Test
    void aPendingDialogTakesEveryKeyAndClickAndPostsNoCommand() {
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(FOE, ENEMY, false, false));
        GpuHudData planned = GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY);
        update(moving, planned, null);
        hud.state.overview = true;
        hud.state.inspected = FOE;
        update(moving, planned, message());
        Actor modal = hud.stage.getRoot().findActor("modal-dialog");
        assertSame(modal, hud.stage.getKeyboardFocus(), "the pending dialog holds the keyboard focus");
        List<Integer> modalKeys = new ArrayList<>();
        modal.addListener(new InputListener() {
            @Override
            public boolean keyDown(InputEvent event, int keycode) {
                modalKeys.add(keycode);
                return false;
            }
        });
        clearInvocations(source);

        for (Key key : List.of(new Key(Keys.NUM_1, KeyEvent.VK_1, 0), new Key(Keys.T, KeyEvent.VK_T, 0),
              new Key(Keys.G, KeyEvent.VK_G, 0), new Key(Keys.SPACE, KeyEvent.VK_SPACE, 0),
              new Key(Keys.FORWARD_DEL, KeyEvent.VK_DELETE, 0),
              new Key(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0),
              new Key(Keys.A, KeyEvent.VK_A, SHIFT_DOWN_MASK),
              new Key(Keys.M, KeyEvent.VK_M, CTRL_DOWN_MASK),
              new Key(Keys.R, KeyEvent.VK_R, CTRL_DOWN_MASK),
              new Key(Keys.U, KeyEvent.VK_U, CTRL_DOWN_MASK),
              new Key(Keys.K, KeyEvent.VK_K, CTRL_DOWN_MASK),
              new Key(Keys.ENTER, KeyEvent.VK_ENTER, CTRL_DOWN_MASK),
              new Key(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK),
              new Key(Keys.ENTER, KeyEvent.VK_ENTER, 0), new Key(Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0),
              new Key(Keys.UP, KeyEvent.VK_UP, 0), new Key(Keys.DOWN, KeyEvent.VK_DOWN, 0),
              new Key(Keys.LEFT, KeyEvent.VK_LEFT, 0), new Key(Keys.RIGHT, KeyEvent.VK_RIGHT, 0))) {
            assertTrue(press(key.keyCode(), key.awt(), key.modifiers()), "key " + key + " was not consumed");
        }
        assertTrue(hud.hit(10, 10), "the scrim takes every press");
        hud.boardPress();
        hud.boardClick(GpuHudFixtures.HEX, Entity.NONE, Buttons.LEFT, 0, 10, 10, Float.NaN);
        assertSame(modal, hud.stage.getKeyboardFocus());

        assertTrue(modalKeys.containsAll(List.of(Keys.ENTER, Keys.UP, Keys.DOWN, Keys.LEFT,
              Keys.RIGHT)), "the dialog's own controls receive Enter and the arrows: " + modalKeys);
        assertFalse(modalKeys.contains(Keys.ESCAPE), "Esc presses the dialog's cancel button instead");
        verifyNoInteractions(moves, fire, physical);
        verify(source, never()).selectUnit(anyInt());
        verify(source, never()).locateUnit(anyInt());
        verify(source, never()).click(any(), anyBoolean(), anyInt());
        verify(source, never()).hover(any(), anyInt());
        verify(source, never()).key(anyInt(), anyBoolean(), anyInt());
        verify(source, never()).command(any());
        assertTrue(hud.state.overview, "the Esc chain behind the dialog did not run");
        assertEquals(FOE, hud.state.inspected);
        assertFalse(hud.state.logOpen());
        assertFalse(hud.state.chatOpen);
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog);

        update(moving, planned, null);
        assertNull(hud.stage.getKeyboardFocus(), "an answered dialog keeps no focus");
    }

    @Test
    void aGameDialogStillUsesTheConfiguredCancelKey() {
        var waiting = GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 1);
        var preferences = GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("binds", List.of(
              new GpuBoardSource.Bind(KeyCommandBind.CANCEL, KeyEvent.VK_Q, CTRL_DOWN_MASK, "Ctrl+Q"))));
        hud.update(GpuHudFixtures.frame(waiting, GpuHudData.EMPTY), GpuHud.HudView.EMPTY, message(), preferences);
        clearInvocations(source);
        assertTrue(press(Keys.Q, KeyEvent.VK_Q, CTRL_DOWN_MASK));
        verify(source).answer(message().id(), GpuBoardWindow.DialogAnswer.cancelled(message()));
    }

    @Test
    void anOverlayKeepsItsTextFocusWhenAGameDialogArrivesUnderneath() {
        var waiting = GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 1);
        update(waiting);
        UiModal overlay = new UiModal(new UiKit(theme.skin), () -> { }, false);
        TextField field = textField();
        overlay.add(field);
        hud.stage.addActor(overlay);
        overlay.open(true);
        hud.stage.setKeyboardFocus(field);
        update(waiting, GpuHudData.EMPTY, message());
        assertSame(field, hud.stage.getKeyboardFocus(), "The arriving game prompt must not steal the picker's text focus");
        update(waiting, GpuHudData.EMPTY, message());
        assertSame(field, hud.stage.getKeyboardFocus());
        assertSame(overlay, UiModal.active(hud.stage));
        overlay.open(false);
        overlay.remove();
        update(waiting, GpuHudData.EMPTY, message());
        assertSame(hud.stage.getRoot().findActor("modal-dialog"), hud.stage.getKeyboardFocus());
    }

    @Test
    void theFocusFollowsPhaseStartCommitAndTheBeginningOfTheLocalTurn() {
        // Phase start, the opponent's turn: the first pending own unit by id.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(THIRD, OWN, false, true),
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true), GpuHudFixtures.unit(SECOND, OWN, false, true), GpuHudFixtures.unit(FOE, ENEMY, false, true)));
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());
        verify(source).setFocusUnit(GpuHudFixtures.FIRST);

        // The local turn begins with a dialog pending and the phase display on the third unit: the HUD selects the
        // focus once, as soon as no dialog would drop the command.
        GpuBattleStatus.Snapshot begun = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, THIRD, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, true, true));
        update(begun, GpuHudData.EMPTY, message());
        verify(source, never()).selectUnit(anyInt());
        update(begun);
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, THIRD, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, true, true)));
        verify(source, times(1)).selectUnit(GpuHudFixtures.FIRST);
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, true, true)));
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());

        // A selection during the local turn moves the focus.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, THIRD, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, true, true)));
        assertEquals(THIRD, hud.state.focus());

        // The actor commits: its update arrives before the turn ends, and the focus moves once, to the next pending
        // unit after it, wrapping around to the first.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, Entity.NONE, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, false, false)));
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, THIRD, 2, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, false, true), GpuHudFixtures.unit(THIRD, OWN, false, false)));
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());

        // A turn for one unit only: the focus cannot act, so the HUD adopts the display's actor and selects nothing.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, SECOND, 4, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(THIRD, OWN, false, false)));
        assertEquals(SECOND, hud.state.focus());

        // Its commit leaves the first unit as the only candidate.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, SECOND, 5, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, false, false), GpuHudFixtures.unit(THIRD, OWN, false, false)));
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());

        // The next phase starts at the first pending unit again.
        update(GpuHudFixtures.status(3, GamePhase.FIRING, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, false, true), GpuHudFixtures.unit(THIRD, OWN, false, true)));
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());
        verify(source, times(1)).selectUnit(anyInt());
    }

    @Test
    void theLogOpensForTheReportPhasesAndKeepsALogThePlayerOpened() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0));
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT_REPORT, false, Entity.NONE, 0));
        assertTrue(hud.state.logOpen(), "the report phase opens the log");
        update(GpuHudFixtures.status(3, GamePhase.FIRING, false, Entity.NONE, 0));
        assertFalse(hud.state.logOpen(), "and the next phase closes it again");

        assertTrue(press(Keys.R, KeyEvent.VK_R, CTRL_DOWN_MASK));
        update(GpuHudFixtures.status(3, GamePhase.FIRING_REPORT, false, Entity.NONE, 0));
        update(GpuHudFixtures.status(3, GamePhase.PHYSICAL, false, Entity.NONE, 0));
        assertTrue(hud.state.logOpen(), "a log the player opened stays open after the report phase");

        assertTrue(press(Keys.R, KeyEvent.VK_R, CTRL_DOWN_MASK));
        update(GpuHudFixtures.status(4, GamePhase.INITIATIVE_REPORT, false, Entity.NONE, 0));
        assertFalse(hud.state.logOpen(), "the initiative report does not open it");
    }

    @Test
    void unitsStayPresentedUntilThePlaybackHasShownTheirEvents() {
        GpuBattleStatus.UnitStatus before = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, false);
        GpuBattleStatus.UnitStatus after = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, false, .4);
        GpuUnitRecord.Snapshot record = record(GpuHudFixtures.FIRST);
        GpuUnitRecord.Snapshot damaged = record(GpuHudFixtures.FIRST);
        hud.update(GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.FIRING_REPORT, false, Entity.NONE, 0, before),
              GpuHudFixtures.panels(record)), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        GpuHud.HudView playing = new GpuHud.HudView(false, true, Map.of(), Map.of(), Map.of(), null, Entity.NONE);

        GpuBattleStatus.Snapshot newer = GpuHudFixtures.status(3, GamePhase.FIRING_REPORT, false, Entity.NONE, 0, after);
        hud.update(GpuHudFixtures.frame(newer, GpuHudFixtures.panels(damaged)), playing, null, GpuHudFixtures.preferences());
        assertEquals(List.of(before), hud.state.presentedUnits());
        assertSame(record, hud.state.presentedRecord());
        GpuUnitRecord.Snapshot other = record(SECOND);
        hud.update(GpuHudFixtures.frame(newer, GpuHudFixtures.panels(other)), playing, null, GpuHudFixtures.preferences());
        assertSame(record, hud.state.presentedRecord(), "an automatic next-unit record must wait for playback");
        hud.state.inspected = SECOND;
        hud.update(GpuHudFixtures.frame(newer, GpuHudFixtures.panels(record(SECOND))), playing, null, GpuHudFixtures.preferences());
        assertEquals(SECOND, hud.state.presentedRecord().unitId(), "explicit inspection is still available");

        hud.update(GpuHudFixtures.frame(newer, GpuHudFixtures.panels(damaged)), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        assertEquals(List.of(after), hud.state.presentedUnits());
        assertSame(damaged, hud.state.presentedRecord());
    }

    @Test
    void enemyAndAllyInspectionsKeepTheOwnCardAndClosingThemKeepsTheTurn() {
        for (GpuBattleStatus.Side side : List.of(ENEMY, GpuBattleStatus.Side.ALLY)) {
            GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 0,
                  GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true), GpuHudFixtures.unit(FOE, side, false, false));
            GpuUnitRecord.Snapshot own = record(GpuHudFixtures.FIRST);
            GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuHudFixtures.move(true, List.of()),
                  GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, record(FOE),
                  GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
                  RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY, own);
            update(moving, panels, null);
            hud.select(FOE);
            update(moving, panels, null);
            assertEquals(GpuHudFixtures.FIRST, hud.state.ownCardUnit());
            assertEquals(FOE, hud.state.otherCardUnit());
            assertSame(own, hud.state.presentedRecord(GpuHudFixtures.FIRST));
            assertTrue(shown(hud.stage.getRoot().findActor("unit-card")));
            assertTrue(shown(hud.stage.getRoot().findActor("other-unit-card")));
            hud.draw();
            clickOn(find("other-unit-card-close"));
            update(moving, panels, null);
            assertEquals(Entity.NONE, hud.state.otherCardUnit());
            assertEquals(GpuHudFixtures.FIRST, hud.state.ownCardUnit());
            assertFalse(hud.state.turnLocked(moving));
        }
    }

    @Test
    void bothInspectorRecordsWaitForPlaybackAndOwnInspectionSurvivesAForeignClick() {
        GpuBattleStatus.Snapshot report = GpuHudFixtures.status(3, GamePhase.FIRING_REPORT, false, Entity.NONE, 0,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, false), GpuHudFixtures.unit(SECOND, OWN, false, false), GpuHudFixtures.unit(FOE, ENEMY, false, false));
        GpuUnitRecord.Snapshot own = record(SECOND);
        GpuUnitRecord.Snapshot enemy = record(FOE);
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, own,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY, own);
        update(report, panels, null);
        GpuHud.HudView playing = new GpuHud.HudView(false, true, Map.of(), Map.of(), Map.of(), null, Entity.NONE);
        hud.update(GpuHudFixtures.frame(report, panels), playing, null, GpuHudFixtures.preferences());
        hud.select(SECOND);
        hud.update(GpuHudFixtures.frame(report, panels), playing, null, GpuHudFixtures.preferences());
        hud.select(FOE);
        GpuHudData inspected = new GpuHudData(panels.phase(), panels.move(), panels.fire(), panels.physical(),
              enemy, panels.preview(), panels.chat(), panels.toasts(), panels.los(), panels.players(), own);
        hud.update(GpuHudFixtures.frame(report, inspected), playing, null, GpuHudFixtures.preferences());
        assertEquals(SECOND, hud.state.ownCardUnit());
        assertEquals(FOE, hud.state.otherCardUnit());
        GpuUnitRecord.Snapshot changedOwn = record(SECOND);
        GpuUnitRecord.Snapshot changedEnemy = record(FOE);
        GpuHudData changed = new GpuHudData(panels.phase(), panels.move(), panels.fire(), panels.physical(),
              changedEnemy, panels.preview(), panels.chat(), panels.toasts(), panels.los(), panels.players(), changedOwn);
        hud.update(GpuHudFixtures.frame(report, changed), playing, null, GpuHudFixtures.preferences());
        assertSame(own, hud.state.presentedRecord(SECOND));
        assertSame(enemy, hud.state.presentedRecord(FOE));
        hud.update(GpuHudFixtures.frame(report, changed), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        assertSame(changedOwn, hud.state.presentedRecord(SECOND));
        assertSame(changedEnemy, hud.state.presentedRecord(FOE));
    }

    @Test
    void escSkipsARunningPlaybackOnceNothingIsLeftToClose() {
        BoardScene.Waypoint from = new BoardScene.Waypoint(GpuHudFixtures.HEX, 0, 0);
        BoardScene.Unit mover = new BoardScene.Unit(FOE, -1, "Unit " + FOE, from, null, false, null, 1, false);
        hud.state.history.accept(List.of(new BoardScene.Movement(FOE, 0,
              List.of(from, new BoardScene.Waypoint(new Coords(5, 6), 0, 0)), EntityMovementType.MOVE_WALK, 0, 4,
              mover)), mock(BoardScene.class), GpuReportLog.Snapshot.EMPTY, ignored -> false);
        assertTrue(hud.state.history.running());
        GpuHud.HudView playing = new GpuHud.HudView(false, true, Map.of(), Map.of(), Map.of(), null, Entity.NONE);
        hud.update(GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, false),
              GpuHudFixtures.unit(FOE, ENEMY, false, false)), GpuHudData.EMPTY), playing, null, GpuHudFixtures.preferences());

        assertTrue(press(Keys.SPACE, KeyEvent.VK_SPACE, 0));
        assertEquals(UnitMotion.Speed.NORMAL, hud.state.history.speed(), "Space keeps its own binds");
        hud.state.inspected = FOE;
        assertTrue(escape());
        assertEquals(Entity.NONE, hud.state.inspected);
        assertEquals(UnitMotion.Speed.NORMAL, hud.state.history.speed(), "Esc closes what is open first");
        assertTrue(escape());
        assertEquals(UnitMotion.Speed.INSTANT, hud.state.history.speed(), "then skips to the results");
    }

    @Test
    void boardClicksFollowThePhaseAndTheLocalTurn() {
        GpuBattleStatus.UnitStatus actor = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true);
        GpuBattleStatus.UnitStatus ready = GpuHudFixtures.unit(SECOND, OWN, true, true);
        GpuBattleStatus.UnitStatus foe = GpuHudFixtures.unit(FOE, ENEMY, false, false);
        GpuBattleStatus.UnitStatus blip = GpuHudFixtures.unit(BLIP, ENEMY, false, false, 1, true);
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1,
              actor, ready, foe, GpuHudFixtures.unit(THIRD, OWN, false, false));
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        click(GpuHudFixtures.HEX, Entity.NONE, CTRL_DOWN_MASK);
        verify(moves).planTo(GpuHudFixtures.HEX, 0, true, Float.NaN);
        click(GpuHudFixtures.HEX, SECOND, 0);
        verify(source).selectUnit(SECOND);
        click(GpuHudFixtures.HEX, FOE, 0);
        assertEquals(FOE, hud.state.inspected);
        click(GpuHudFixtures.HEX, THIRD, 0);
        assertEquals(THIRD, hud.state.inspected, "an own unit that cannot act now is inspected, not selected");
        // Selecting the acting unit again would reset its path (MovementDisplay.selectEntity clears it).
        click(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, 0);
        assertEquals(Entity.NONE, hud.state.inspected, "selecting ends the inspection");
        click(GpuHudFixtures.HEX, Entity.NONE, CTRL_DOWN_MASK);
        verify(source, never()).measure(GpuHudFixtures.HEX, CTRL_DOWN_MASK, Float.NaN);
        // At the height the pointer shows, ser's decision of 2026-10-03), the terrain hit's world height.
        hud.boardClick(GpuHudFixtures.HEX, Entity.NONE, Buttons.LEFT, ALT_DOWN_MASK, 100, 100, 3.5f);
        verify(source).measure(GpuHudFixtures.HEX, ALT_DOWN_MASK, 3.5f);
        // Ctrl on an own unit pins a waypoint in its hex instead of selecting it.
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY), null);
        click(GpuHudFixtures.HEX, SECOND, CTRL_DOWN_MASK);
        verify(moves, times(3)).planTo(GpuHudFixtures.HEX, 0, true, Float.NaN);
        verify(source, times(1)).selectUnit(anyInt());

        update(GpuHudFixtures.status(3, GamePhase.FIRING, true, GpuHudFixtures.FIRST, 1, actor, ready, foe, blip), GpuHudData.EMPTY, null);
        click(GpuHudFixtures.HEX, FOE, 0);
        verify(fire).focusTarget(TargetKey.unit(FOE));
        hud.state.armedWeapon = 4;
        click(GpuHudFixtures.HEX, BLIP, 0);
        // The fire orders refuse a sensor contact with their toast (H19), and the armed weapon stays armed.
        verify(fire).focusTarget(TargetKey.unit(BLIP));
        verify(fire, never()).assign(anyInt(), any(TargetKey.class));
        assertEquals(4, hud.state.armedWeapon);
        hud.state.armedWeapon = -1;
        click(GpuHudFixtures.HEX, SECOND, 0);
        click(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, 0);
        verify(fire, times(1)).selectUnit(anyInt());
        verify(fire).selectUnit(SECOND);
        verify(fire, times(2)).focusTarget(any(TargetKey.class));

        GpuPhysicalOptions.Snapshot adjacent = new GpuPhysicalOptions.Snapshot(true, GpuHudFixtures.FIRST, Entity.NONE, List.of(FOE),
              List.of());
        update(GpuHudFixtures.status(3, GamePhase.PHYSICAL, true, GpuHudFixtures.FIRST, 1, actor, foe), GpuHudFixtures.panels(GpuHudFixtures.move(false, List.of()), adjacent),
              null);
        click(GpuHudFixtures.HEX, FOE, 0);
        verify(physical).target(FOE);

        // Deployment and the targeting display's phases keep MegaMek's board tool, on a hex as on an enemy.
        for (GamePhase phase : List.of(GamePhase.DEPLOYMENT, GamePhase.TARGETING, GamePhase.OFFBOARD)) {
            update(GpuHudFixtures.status(3, phase, true, GpuHudFixtures.FIRST, 1, actor, foe), GpuHudData.EMPTY, null);
            clearInvocations(source, fire);
            click(GpuHudFixtures.HEX, Entity.NONE, 0);
            click(GpuHudFixtures.HEX, FOE, 0);
            verify(source, times(2)).hover(GpuHudFixtures.HEX, 0);
            verify(source, times(2)).click(GpuHudFixtures.HEX, false, 0);
            verifyNoInteractions(fire);
        }

        // Outside the local turn an own unit becomes the shown unit, the focus, which a later capture keeps though
        // no turn of the phase is left for it: MegaMek selects nothing then, and the orders stay as they are.
        Supplier<GpuBattleStatus.Snapshot> waiting = () -> GpuHudFixtures.status(3, GamePhase.MOVEMENT, false,
              Entity.NONE, 2, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, false, false));
        GpuHudData planned = GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()),
              GpuPhysicalOptions.Snapshot.EMPTY);
        update(waiting.get(), planned, null);
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());
        clearInvocations(moves, source);
        click(GpuHudFixtures.HEX, SECOND, 0);
        update(waiting.get(), planned, null);
        assertEquals(Entity.NONE, hud.state.inspected);
        assertEquals(SECOND, hud.state.focus());
        verify(source, never()).selectUnit(anyInt());
        hud.boardClick(GpuHudFixtures.HEX, SECOND, Buttons.RIGHT, 0, 30, 40, Float.NaN);
        verifyNoInteractions(moves);
    }

    /**
     * Repeated clicks on a stack take its units in turn in every phase, here
     * outside the local turn: while the shown unit stands in the clicked hex, a click takes the next unit there, so the
     * own units become the focus one after the other and the enemies, a sensor contact among them, are inspected one
     * after the other, whichever unit the pick hit. A lone unit stays taken.
     */
    @Test
    void repeatedClicksOnAStackTakeItsUnitsInTurn() {
        Coords enemies = new Coords(9, 9);
        Coords alone = new Coords(3, 3);
        GpuBattleStatus.Snapshot waiting = GpuHudFixtures.status(3, GamePhase.FIRING, false, Entity.NONE, 2,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true), GpuHudFixtures.unit(SECOND, OWN, false, true), GpuHudFixtures.unit(THIRD, OWN, false, true),
              GpuHudFixtures.unit(FOE, ENEMY, false, false), GpuHudFixtures.unit(BLIP, ENEMY, false, false, 1, true));
        BoardScene scene = scene(Map.of(GpuHudFixtures.HEX, List.of(GpuHudFixtures.FIRST, SECOND), enemies, List.of(FOE, BLIP), alone,
              List.of(THIRD)));
        hud.update(GpuHudFixtures.frame(waiting, GpuHudData.EMPTY, scene), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        assertEquals(GpuHudFixtures.FIRST, hud.state.focus());
        assertEquals(SECOND, hud.clickedUnit(GpuHudFixtures.HEX, GpuHudFixtures.FIRST), "the hover shows the unit the click takes");
        List<Integer> taken = new ArrayList<>();
        for (int count = 0; count < 3; count++) {
            click(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, 0);
            taken.add(hud.state.focus());
        }
        assertEquals(List.of(SECOND, GpuHudFixtures.FIRST, SECOND), taken, "the focus stands in the hex: the next unit first");
        taken.clear();
        for (int count = 0; count < 3; count++) {
            click(enemies, BLIP, 0);
            taken.add(hud.state.inspected);
        }
        assertEquals(List.of(BLIP, FOE, BLIP), taken, "the picked unit first");
        click(alone, THIRD, 0);
        click(alone, THIRD, 0);
        assertEquals(List.of(THIRD, Entity.NONE), List.of(hud.state.focus(), hud.state.inspected));
        verify(source, never()).selectUnit(anyInt());
    }

    /**
     * In the local FIRING turn a stack's turn starts from the focused target, so repeated clicks focus its enemies in
     * turn, the one the card inspects last, and pass over its sensor contact, which a click cannot focus, and the wreck
     * the board draws there, which the status does not list: no click falls through to the hex's target choice.
     */
    @Test
    void repeatedClicksInTheFiringTurnFocusAStacksEnemiesInTurn() {
        int other = 9;
        int wreck = 10;
        Coords enemies = new Coords(9, 9);
        GpuBattleStatus.Snapshot firing = GpuHudFixtures.status(3, GamePhase.FIRING, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(FOE, ENEMY, false, false), GpuHudFixtures.unit(BLIP, ENEMY, false, false, 1, true),
              GpuHudFixtures.unit(other, ENEMY, false, false));
        BoardScene scene = scene(Map.of(GpuHudFixtures.HEX, List.of(GpuHudFixtures.FIRST), enemies, List.of(FOE, BLIP, wreck, other)));
        hud.update(GpuHudFixtures.frame(firing, GpuHudData.EMPTY, scene), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        hud.state.inspected = FOE;
        for (int next : List.of(other, FOE, other)) {
            assertEquals(next, hud.clickedUnit(enemies, BLIP), "the hover shows the unit the click takes");
            click(enemies, BLIP, 0);
            verify(fire).focusTarget(any(TargetKey.class));
            verify(fire).focusTarget(TargetKey.unit(next));
            clearInvocations(fire);
            hud.update(GpuHudFixtures.frame(firing, GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, focused(next), GpuPhysicalOptions.Snapshot.EMPTY,
                  GpuUnitRecord.Snapshot.EMPTY), scene), GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        }
        verify(fire, never()).clickHex(any(), anyInt(), anyInt());
    }

    @Test
    void shiftClickOrientsThePlannedEndpointWithoutSelectingUnitsOrAddingWaypoints() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true), GpuHudFixtures.unit(FOE, ENEMY, false, false)),
              GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY), null);
        for (int target : new int[] { Entity.NONE, SECOND, FOE }) {
            click(GpuHudFixtures.HEX, target, SHIFT_DOWN_MASK);
        }
        verify(moves, times(3)).faceToward(GpuHudFixtures.HEX, 0);
        verify(moves, never()).planTo(any(), anyInt(), anyBoolean(), anyFloat());
        verify(source, never()).selectUnit(anyInt());
        verify(source, never()).measure(any(), anyInt(), anyFloat());
    }

    @Test
    void movementClicksCarryThePickedFloorForRoutesAndWaypoints() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)),
              GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        float floor = 21 * BoardGeometry.level();
        hud.boardClick(GpuHudFixtures.HEX, Entity.NONE, Buttons.LEFT, 0, 100, 100, floor);
        verify(moves).planTo(GpuHudFixtures.HEX, 0, false, floor);
        hud.boardClick(GpuHudFixtures.HEX, Entity.NONE, Buttons.LEFT, CTRL_DOWN_MASK, 100, 100, floor);
        verify(moves).planTo(GpuHudFixtures.HEX, 0, true, floor);
    }

    /**
     * Movement the HUD does not plan (G20), as while the movement display picks a hex (E2d), keeps MegaMek's board
     * tool: a left click is its press and click, never a plan command.
     */
    @Test
    void aMovementClickTheHudDoesNotPlanGoesToMegaMeksBoardTool() {
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)),
              GpuHudFixtures.panels(GpuHudFixtures.move(false, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        click(GpuHudFixtures.HEX, Entity.NONE, 0);
        verify(source).hover(GpuHudFixtures.HEX, 0);
        verify(source).click(GpuHudFixtures.HEX, false, 0);
        verifyNoInteractions(moves);
    }

    /**
     * While a bot order picks hexes (N7c), a left board click is MegaMek's board click, which the order's picker
     * takes, on a unit and in the planner's turn too; the Done key ends the pick with the order instead of the turn,
     * and Esc ends it without the order before any other step, the bot sheet it runs from staying open; the hint line
     * shows the pick.
     */
    @Test
    void aBotOrdersHexPickTakesTheBoardClicksTheDoneKeyAndEsc() {
        GpuPlayers players = mock(GpuPlayers.class);
        when(source.players()).thenReturn(players);
        GpuPlayers.Pick pick = new GpuPlayers.Pick("Click hexes on the board: Strategic Target",
              "1 hex(es) selected: 0507");
        GpuHudData picking = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuHudFixtures.move(true, List.of(STEP)),
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, new GpuPlayers.Snapshot(List.of(), null, pick));
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true));
        update(moving, picking, null);
        click(GpuHudFixtures.HEX, Entity.NONE, 0);
        click(GpuHudFixtures.HEX, SECOND, 0);
        verify(players, times(2)).pickHex(GpuHudFixtures.HEX);
        verify(source, never()).click(any(), anyBoolean(), anyInt());
        verify(source, never()).hover(any(), anyInt());
        verify(source, never()).selectUnit(anyInt());

        assertTrue(press(Keys.ENTER, KeyEvent.VK_ENTER, CTRL_DOWN_MASK), "the Done key");
        verify(players).endPick(true);
        assertTrue(escape());
        verify(players).endPick(false);
        hud.state.dialog = GpuHudState.Dialog.BOTS;
        assertTrue(escape());
        verify(players, times(2)).endPick(false);
        assertEquals(GpuHudState.Dialog.BOTS, hud.state.dialog, "the bot sheet the pick runs from stays open");
        hud.state.dialog = GpuHudState.Dialog.NONE;
        verifyNoInteractions(moves);
    }

    /**
     * A native LOS measurement waiting for its second point (Alt-click starts it)
     * takes a plain left click with its modifier, ahead of the phase's own gestures, and the hint line names it; with
     * none waiting, a plain click plans again.
     */
    @Test
    void aPlainClickEndsAMeasurementWaitingForItsSecondPoint() {
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true));
        for (int pending : new int[] { ALT_DOWN_MASK }) {
            GpuHudData waiting = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuHudFixtures.move(true, List.of()),
                  GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
                  GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
                  new RulerModel.Snapshot(true, pending, null, null, 0, "", "", "", "", true, false, null, List.of()), GpuPlayers.Snapshot.EMPTY);
            update(moving, waiting, null);
            click(GpuHudFixtures.HEX, Entity.NONE, 0);
            verify(source).measure(GpuHudFixtures.HEX, pending, Float.NaN);
            assertEquals(UiKit.text("GpuBoard.hud.hint.completeLos"),
                  GpuHintLine.items(new GpuHud.Inputs(GpuHudFixtures.frame(moving, waiting), GpuHud.HudView.EMPTY, null,
                        GpuHudFixtures.preferences(), GpuHud.Metrics.of(1920, 1080), List.of())).get(1));
        }
        verifyNoInteractions(moves);
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of()), GpuPhysicalOptions.Snapshot.EMPTY), null);
        click(GpuHudFixtures.HEX, Entity.NONE, 0);
        verify(moves).planTo(GpuHudFixtures.HEX, 0, false, Float.NaN);
    }

    /**
     * A pick shows in its chip on the dock, in the hint line's place: its instructions, the picked hexes once there
     * are some, and its Done and Cancel buttons, which end the pick with and without the order; Done waits for a hex.
     * A panel of the middle area (the LOS card) ends above the chip, as above the dock. Without a pick there is no chip.
     */
    @Test
    void aPickShowsItsChipWithDoneAndCancelInTheHintLinesPlace() {
        GpuPlayers players = mock(GpuPlayers.class);
        when(source.players()).thenReturn(players);
        GpuPlayers.Pick pick = new GpuPlayers.Pick("Click hexes on the board: Strategic Target",
              "1 hex(es) selected: 0507");
        GpuHudData picking = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuHudFixtures.move(true, List.of(STEP)),
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, new GpuPlayers.Snapshot(List.of(), null, pick));
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true));
        Actor chip = hud.stage.getRoot().findActor("pick-chip");
        Actor hint = hud.stage.getRoot().findActor("hint-line");

        hud.resize(1280, 720, 1);
        update(moving, picking, null);
        assertTrue(shown(chip), "the pick's chip in a narrow window");
        assertFalse(shown(hint));
        assertEquals(List.of(pick.instructions(), pick.status()), Stream.of("pick-instructions", "pick-status")
              .map(name -> hud.stage.getRoot().<Label>findActor(name).getText().toString()).toList());
        hud.draw();
        clickOn(find("pick-done"));
        verify(players).endPick(true);
        clickOn(find("pick-cancel"));
        verify(players).endPick(false);
        GpuPlayers.Pick started = new GpuPlayers.Pick(pick.instructions(), "");
        update(moving, new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuHudFixtures.move(true, List.of(STEP)),
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, new GpuPlayers.Snapshot(List.of(), null, started)), null);
        assertNull(hud.stage.getRoot().findActor("pick-status"), "no picked hexes, no second line");
        assertTrue(hud.stage.getRoot().<UiButton>findActor("pick-done").isDisabled(), "no hexes, nothing to send");

        hud.resize(1920, 1080, 1);
        update(moving, picking, null);
        assertTrue(shown(chip), "the chip takes the hint line's place in every window");
        assertFalse(shown(hint));
        hud.resize(1280, 720, 1);
        update(moving, GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY), null);
        assertFalse(shown(chip), "no pick, no chip");
    }

    @Test
    void boardGuidesStayAlignedWhenUiScaleShrinksAndReturns() {
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true));
        Actor guides = hud.stage.getRoot().findActor("board-fx");
        for (float uiScale : new float[] { 1, .5f, 1, .5f, 1 }) {
            hud.resize(1920, 1080, uiScale);
            update(moving);
            ((Container<?>) guides.getParent()).validate();
            Vector2 projectedUnit = new Vector2(hud.stage.getWidth() * .7f, hud.stage.getHeight() * .6f);
            Vector2 drawnGuide = guides.localToStageCoordinates(new Vector2(projectedUnit));
            assertEquals(projectedUnit.x, drawnGuide.x, .001f, "guide must stay at the unit's projected x");
            assertEquals(projectedUnit.y, drawnGuide.y, .001f, "guide must stay at the unit's projected y");
        }
    }

    /**
     * With nothing open, every default bind has exactly one handler in every phase: the HUD, which keeps it from the
     * camera and from MegaMek, so no bind of a phase display (TURN_*, UNDO_*, CANCEL, MOVE_*, TWIST_*) runs twice; the
     * window; or MegaMek.
     */
    @Test
    void everyDefaultBindHasExactlyOneHandlerInEveryPhase() {
        Map<Key, Set<KeyCommandBind>> defaults = defaultKeys();
        assertTrue(defaults.size() > 80, "the sweep covers the default binds");
        for (Scenario scenario : SCENARIOS) {
            show(scenario);
            defaults.forEach((key, binds) -> {
                Handler expected = expected(scenario, key, binds, hud.state.logOpen());
                assertEquals(expected, handler(key), scenario + ", " + binds);
                if (binds.contains(KeyCommandBind.CANCEL)) {
                    // With nothing else to close, Esc cleared the selection: the next keys start from it again.
                    hud.state.restoreSelection();
                    show(scenario);
                }
            });
        }
    }

    /**
     * The card's close button clears the selection in the local turn: a hex click does nothing and an enemy is only
     * inspected, and the keys of MegaMek's current unit stay with the HUD while the camera's keys and a menu-bar bind
     * still act. A click on the own unit selects it again, afresh.
     */
    @Test
    void withTheSelectionClearedNoKeyOrClickReachesTheUnitUntilAClickSelectsItAgain() {
        Map<Key, Set<KeyCommandBind>> defaults = defaultKeys();
        for (Scenario scenario : List.of(PLANNING, FIRING, PHYSICAL)) {
            show(scenario);
            hud.draw();
            clickOn(find("unit-card-close"));
            show(scenario);
            assertEquals(List.of(Entity.NONE, Entity.NONE), List.of(hud.state.inspected, hud.state.cardUnit()),
                  scenario + ": the close button clears the selection");
            clearInvocations(source, moves, fire, physical);

            click(GpuHudFixtures.HEX, Entity.NONE, 0);
            click(GpuHudFixtures.HEX, FOE, 0);
            assertEquals(FOE, hud.state.inspected, scenario + ": an enemy is inspected");
            verify(source, never()).click(any(), anyBoolean(), anyInt());
            verify(source, never()).selectUnit(anyInt());
            assertEquals(Handler.WINDOW, handler(new Key(Keys.A, KeyEvent.VK_A, SHIFT_DOWN_MASK)),
                  scenario + ": Shift+A pans even with no unit selected");
            for (KeyCommandBind bind : List.of(KeyCommandBind.DONE, KeyCommandBind.TURN_LEFT,
                  KeyCommandBind.UNDO_LAST_STEP, KeyCommandBind.FIRE, KeyCommandBind.NEXT_TARGET,
                  KeyCommandBind.PHYS_PUNCH, KeyCommandBind.CENTER_ON_SELECTED)) {
                assertEquals(Handler.HUD, handler(key(defaults, bind)), scenario + ": " + bind);
            }
            assertEquals(Handler.MEGAMEK, handler(key(defaults, KeyCommandBind.HEX_COORDS)),
                  scenario + ": a menu-bar bind reaches MegaMek");
            verifyNoInteractions(moves, fire, physical);

            click(GpuHudFixtures.HEX, GpuHudFixtures.FIRST, 0);
            if (scenario == FIRING) {
                verify(fire).selectUnit(GpuHudFixtures.FIRST);
            } else {
                verify(source).selectUnit(GpuHudFixtures.FIRST);
            }
            assertEquals(GpuHudFixtures.FIRST, hud.state.cardUnit(), scenario + ": a click selects the unit again");
        }
    }

    /**
     * The dock's confirmation is no modal: its card takes the keys while it is open, so none is a hotkey or MegaMek's,
     * and Esc closes it without touching the route; a press outside it closes it and goes on to what it hit, the board
     * or another control.
     */
    @Test
    void theDocksConfirmationKeepsTheKeysAndLetsAnOutsidePressThrough() {
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(List.of(new BoardScene.Command(GpuBoardActions.SKIP_ID, "Hold position", "",
              true, false, List.of(), () -> { }), extra("extra", () -> { })));
        GpuHudData panels = new GpuHudData(new GpuBoardActions.PhaseInfo("", false, "", GpuBoardActions.SKIP_ID, "",
              List.of(), List.of()), GpuHudFixtures.move(true, List.of(STEP)), GpuFireOrders.Snapshot.EMPTY,
              GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY, GpuFirePreview.Snapshot.NONE,
              GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY);
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true,
              GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)), panels, scene);
        draw(frame);
        draw(frame);
        Actor trigger = find("dock-hold-all");

        clickOn(trigger);
        assertTrue(shown(find("dock-confirm")));
        assertFalse(hud.isModal(), "the board stays playable beside the card");
        for (Key key : List.of(new Key(Keys.NUM_1, KeyEvent.VK_1, 0), new Key(Keys.F, KeyEvent.VK_F, 0),
              new Key(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0), new Key(Keys.W, KeyEvent.VK_W, 0))) {
            tap(key.keyCode(), key.awt(), key.modifiers());
        }
        verifyNoInteractions(moves);

        // A press on the board closes the card and is the board's; one on another control is that control's.
        Vector2 board = hud.stage.stageToScreenCoordinates(new Vector2(960, 700));
        assertFalse(hud.hit((int) board.x, (int) board.y) || hud.stage.touchDown((int) board.x, (int) board.y, 0,
              Buttons.LEFT), "the press is the board's");
        hud.stage.touchUp((int) board.x, (int) board.y, 0, Buttons.LEFT);
        assertFalse(shown(find("dock-confirm")));
        clickOn(trigger);
        clickOn(find("dock-more"));
        assertFalse(shown(find("dock-confirm")));
        assertTrue(shown(find("dock-more-drawer")), "More opened on the first click");

        clickOn(trigger);
        tap(Keys.TAB, KeyEvent.VK_TAB, SHIFT_DOWN_MASK);
        assertSame(find("dock-confirm-yes"), hud.stage.getKeyboardFocus());
        tap(Keys.ENTER, KeyEvent.VK_ENTER, 0);
        verify(moves).holdAll();
        assertFalse(shown(find("dock-confirm")));
        clickOn(trigger);
        assertTrue(escape());
        assertFalse(shown(find("dock-confirm")));
        verify(moves, never()).clearRoute();
        verify(moves, times(1)).holdAll();
    }

    /** Esc on a page of the Menu goes back to its first page, where the next Esc closes the Menu. */
    @Test
    void escGoesBackFromAMenuPageBeforeItClosesTheMenu() {
        GpuBattleStatus.Snapshot waiting = GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 1,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true));
        update(waiting);
        assertTrue(press(Keys.F10, KeyEvent.VK_F10, 0));
        update(waiting);
        Group menu = find("menu-panel");
        hud.draw();
        clickOn(menu.findActor("Lobby.menu.help"));
        update(waiting);
        assertNotNull(menu.findActor(GpuGameMenu.BACK), "the Help page");
        assertSame(menu.findActor("keys"), hud.stage.getKeyboardFocus());

        assertTrue(escape());
        update(waiting);
        assertEquals(GpuHudState.Dialog.MENU, hud.state.dialog, "Esc on a page goes back");
        assertNull(menu.findActor(GpuGameMenu.BACK), "to the first page");
        assertSame(menu.findActor("Lobby.menu.help"), hud.stage.getKeyboardFocus());
        assertTrue(escape());
        assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog, "and Esc there closes the Menu");
    }

    /**
     * The phase header is text over the board: a press on it is the board's, where a panel takes every press on its
     * area, its padding included.
     */
    @Test
    void pressesPassThroughThePhaseHeaderAndStopAtAPanel() {
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true,
              GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)), GpuHudData.EMPTY);
        draw(frame);
        draw(frame);
        Actor header = find("phase-header");
        Actor card = find("unit-card");
        assertTrue(shown(header) && shown(card));
        Vector2 text = hud.stage.stageToScreenCoordinates(header.localToStageCoordinates(
              new Vector2(header.getWidth() / 2, header.getHeight() / 2)));
        Vector2 padding = hud.stage.stageToScreenCoordinates(card.localToStageCoordinates(
              new Vector2(3, card.getHeight() - 3)));
        assertFalse(hud.hit((int) text.x, (int) text.y), "the header lets the press through");
        assertTrue(hud.hit((int) padding.x, (int) padding.y), "the unit card keeps it");
    }

    @Test
    void anAssignedOrClearedWeaponIsDisarmed() {
        update(GpuHudFixtures.status(3, GamePhase.FIRING, true, GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true), GpuHudFixtures.unit(FOE, ENEMY, false,
              false)), GpuHudData.EMPTY, null);
        hud.state.armedWeapon = 4;
        click(GpuHudFixtures.HEX, FOE, 0);
        verify(fire).assign(4, TargetKey.unit(FOE));
        assertEquals(-1, hud.state.armedWeapon);
        click(GpuHudFixtures.HEX, FOE, 0);
        verify(fire, times(2)).focusTarget(TargetKey.unit(FOE));
        verify(fire, times(1)).assign(anyInt(), any(TargetKey.class));
        // A hex: MegaMek's click chooses the target there, a wooded hex or a building too, and the armed weapon fires
        // at it (the user's report of 2026-10-03: terrain kept "Hold fire").
        hud.state.armedWeapon = 6;
        click(GpuHudFixtures.HEX, Entity.NONE, 0);
        verify(fire).clickHex(GpuHudFixtures.HEX, 0, 6);
        assertEquals(-1, hud.state.armedWeapon);
        verify(source, never()).click(any(), anyBoolean(), anyInt());

        hud.state.armedWeapon = 5;
        assertTrue(press(Keys.FORWARD_DEL, KeyEvent.VK_DELETE, 0));
        verify(fire).clearAll();
        assertEquals(-1, hud.state.armedWeapon);
    }

    /**
     * The initiative card's Continue, Enter and the Done key each send the report's Done. An own unit picked meanwhile
     * stays the focus into the next phase, whose first local turn selects it over the phase display's own choice.
     */
    @Test
    void continueSendsTheReportsDoneAndTheNextTurnSelectsTheUnitPickedMeanwhile() {
        AtomicInteger done = new AtomicInteger();
        GpuBoardSource.Frame report = withDone(GpuHudFixtures.status(3, GamePhase.INITIATIVE_REPORT, false,
              Entity.NONE, 0, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, false, true),
              GpuHudFixtures.unit(SECOND, OWN, false, true)), GpuHudData.EMPTY, done);
        draw(report);
        draw(report);
        clickOn(find("initiative-continue"));
        assertEquals(1, done.get());
        tap(Keys.ENTER, KeyEvent.VK_ENTER, 0);
        assertEquals(2, done.get());
        assertFalse(hud.state.chatOpen, "Enter answers the card instead of opening the chat");
        tap(Keys.ENTER, KeyEvent.VK_ENTER, CTRL_DOWN_MASK);
        assertEquals(3, done.get());

        click(GpuHudFixtures.HEX, SECOND, 0);
        assertEquals(SECOND, hud.state.focus());
        // The movement display begins its turn on its own first unit.
        update(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 0,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true),
              GpuHudFixtures.unit(SECOND, OWN, true, true)));
        verify(source).selectUnit(SECOND);
        assertEquals(SECOND, hud.state.focus());
    }

    /**
     * While the Lay mine form is open, a plain click on the hex the mine goes in, the unit's own without a route, lays
     * the chosen mine as the form's button does; there a click otherwise is the unit's, and elsewhere it still plots.
     */
    @Test
    void aClickOnItsHexLaysTheMineWhileTheMineFormIsOpen() {
        GpuGroundActions mines = new GpuGroundActions(null, null,
              List.of(new GpuGroundActions.Mine(7, MiscMounted.MINE_CONVENTIONAL, 2, 0, false)), null, null);
        GpuMovePlan.Snapshot plan = GpuHudFixtures.with(GpuHudFixtures.move(true, List.of()),
              Map.of("traits", GpuHudFixtures.with(GpuMovePlan.Traits.MEK, Map.of("ground", mines))));
        GpuBattleStatus.UnitStatus actor = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true);
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true,
              GpuHudFixtures.FIRST, 1, actor), GpuHudFixtures.panels(plan, GpuPhysicalOptions.Snapshot.EMPTY));
        draw(frame);
        draw(frame);
        click(actor.position(), GpuHudFixtures.FIRST, 0);
        verifyNoInteractions(moves);

        clickOn(find("dock-ground-mine"));
        draw(frame);
        assertTrue(shown(find("dock-mine-form")));
        click(GpuHudFixtures.HEX, Entity.NONE, 0);
        verify(moves).planTo(GpuHudFixtures.HEX, 0, false, Float.NaN);
        verify(moves, never()).layMine(anyInt(), anyInt());
        click(actor.position(), GpuHudFixtures.FIRST, 0);
        verify(moves).layMine(7, 0);
        verify(source, never()).selectUnit(anyInt());
    }

    /**
     * The acting unit's keys post its orders. While planning, Backspace undoes the last plan command and the Done key
     * sends the phase's Done. In the firing turn Backspace takes the last attack back, and a twist key twists at once
     * with nothing queued but asks first while attacks are, Keep attacks twisting nothing.
     */
    @Test
    void theOrderKeysUndoAndConfirmAndATwistAsksBeforeItClearsQueuedAttacks() {
        AtomicInteger done = new AtomicInteger();
        GpuBattleStatus.UnitStatus actor = GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true);
        GpuBoardSource.Frame planned = withDone(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true,
              GpuHudFixtures.FIRST, 1, actor), GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)),
              GpuPhysicalOptions.Snapshot.EMPTY), done);
        draw(planned);
        draw(planned);
        tap(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0);
        verify(moves).undo();
        tap(Keys.ENTER, KeyEvent.VK_ENTER, CTRL_DOWN_MASK);
        assertEquals(1, done.get(), "the Done key sends the planned route");

        GpuBattleStatus.Snapshot firing = GpuHudFixtures.status(3, GamePhase.FIRING, true, GpuHudFixtures.FIRST, 1,
              actor, GpuHudFixtures.unit(FOE, ENEMY, false, false));
        GpuFireOrders.Snapshot idle = GpuHudFixtures.with(focused(FOE), Map.of("canTwistLeft", true));
        GpuFireOrders.Snapshot queued = GpuHudFixtures.with(idle, Map.of(
              "targets", List.of(new GpuFireOrders.Target(TargetKey.unit(FOE), 'A', "Unit " + FOE, true, 0, true,
                    null)),
              "attacks", List.of(new GpuFireOrders.Attack(4, TargetKey.unit(FOE), "AC/20", "RT", "", "", -1, 8, 41.7,
                    ""))));
        GpuBoardSource.Frame declared = GpuHudFixtures.frame(firing, GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY,
              queued, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY));
        draw(declared);
        draw(declared);
        tap(Keys.BACKSPACE, KeyEvent.VK_BACK_SPACE, 0);
        verify(fire).removeLast();
        tap(Keys.A, KeyEvent.VK_A, CTRL_DOWN_MASK);
        draw(declared);
        assertTrue(shown(find("dock-confirm")), "the twist would clear the queued attack");
        clickOn(find("dock-confirm-no"));
        assertFalse(shown(find("dock-confirm")));
        verify(fire, never()).twist(anyInt());
        update(firing, GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, idle, GpuPhysicalOptions.Snapshot.EMPTY,
              GpuUnitRecord.Snapshot.EMPTY), null);
        tap(Keys.A, KeyEvent.VK_A, CTRL_DOWN_MASK);
        verify(fire).twist(-1);
    }

    /**
     * A left press on the minimap centres the camera on the ground under the pointer and a drag takes it along. The
     * map keeps the press, so the board gets none and the plan stays.
     */
    @Test
    void aPressOrDragOnTheMinimapCentresTheCameraThereAndLeavesThePlan() {
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true,
              GpuHudFixtures.FIRST, 1, GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)),
              GpuHudFixtures.panels(GpuHudFixtures.move(true, List.of(STEP)), GpuPhysicalOptions.Snapshot.EMPTY),
              BoardScenes.scene(hex -> BoardScenes.tile(hex, 0, 0)));
        draw(frame);
        draw(frame);
        Actor map = find("minimap-canvas");
        Vector2 west = hud.stage.stageToScreenCoordinates(map.localToStageCoordinates(
              new Vector2(8, map.getHeight() - 8)));
        Vector2 east = hud.stage.stageToScreenCoordinates(map.localToStageCoordinates(
              new Vector2(map.getWidth() - 8, 8)));
        float startX = camera.focus.x;
        float startY = camera.focus.y;
        assertTrue(hud.hit((int) east.x, (int) east.y) && hud.stage.touchDown((int) east.x, (int) east.y, 0,
              Buttons.LEFT), "the map takes the press");
        float pressedX = camera.focus.x;
        float pressedY = camera.focus.y;
        assertTrue(pressedX > startX && pressedY < startY, "the press centres the board's south-east corner");
        hud.stage.touchDragged((int) west.x, (int) west.y, 0);
        hud.stage.touchUp((int) west.x, (int) west.y, 0, Buttons.LEFT);
        assertTrue(camera.focus.x < pressedX && camera.focus.y > pressedY, "the drag takes the camera north-west");
        verifyNoInteractions(moves);
    }

    /** A frame whose phase display offers Done, which counts its runs in {@code done}. */
    private static GpuBoardSource.Frame withDone(GpuBattleStatus.Snapshot status, GpuHudData panels,
          AtomicInteger done) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(List.of(extra(GpuBoardActions.DONE_ID, done::incrementAndGet)));
        return GpuHudFixtures.frame(status, GpuHudFixtures.with(panels, Map.of("phase",
              new GpuBoardActions.PhaseInfo("", false, GpuBoardActions.DONE_ID, "", "", List.of(), List.of()))),
              scene);
    }

    @Test
    void moreRunsTheLatestCommandAfterAnUpdateAndAfterReopening() {
        List<String> ran = new ArrayList<>();
        updateMore(List.of(extra("extra", () -> ran.add("old"))));
        clickOn(find("dock-more"));
        UiButton button = hud.stage.getRoot().findActor("dock-more-extra");
        updateMore(List.of(extra("extra", () -> ran.add("updated"))));
        assertSame(button, hud.stage.getRoot().findActor("dock-more-extra"), "unchanged captions keep their buttons");
        slideMore();
        clickOn(button);
        assertEquals(List.of("updated"), ran);
        // The closing animation still draws the buttons, but they must no longer execute commands.
        clickOn(button);
        assertEquals(List.of("updated"), ran);

        updateMore(List.of(extra("extra", () -> ran.add("reopened"))));
        clickOn(find("dock-more"));
        slideMore();
        clickOn(find("dock-more-extra"));
        assertEquals(List.of("updated", "reopened"), ran);
    }

    @Test
    void moreDoesNotRunACommandThatBecameUnavailable() {
        AtomicInteger ran = new AtomicInteger();
        updateMore(List.of(extra("extra", ran::incrementAndGet)));
        clickOn(find("dock-more"));
        Actor oldButton = hud.stage.getRoot().findActor("dock-more-extra");
        updateMore(List.of(new BoardScene.Command("extra", "extra", "", false, false, List.of(),
              ran::incrementAndGet)));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more").isDisabled(),
              "without a usable command More stays in place, disabled");
        hud.stage.act(1);
        assertFalse(hud.stage.getRoot().findActor("dock-more-drawer").isVisible(), "without a usable command More closes");
        oldButton.fire(new ChangeListener.ChangeEvent());
        assertEquals(0, ran.get(), "a detached button cannot run its old action");
    }

    @Test
    void moreKeepsKeyboardNavigationAndTheLatestActionAcrossRebuilds() {
        List<String> ran = new ArrayList<>();
        BoardScene.Command first = extra("first", () -> ran.add("first"));
        BoardScene.Command last = extra("last", () -> ran.add("old"));
        updateMore(List.of(first, last));
        clickOn(find("dock-more"));
        assertSame(hud.stage.getRoot().findActor("dock-more-commands"), hud.stage.getKeyboardFocus());
        assertTrue(press(Keys.DOWN, KeyEvent.VK_DOWN, 0));
        assertTrue(press(Keys.UP, KeyEvent.VK_UP, 0));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-last").isChecked(), "Up wraps to the last item");
        assertTrue(press(Keys.HOME, KeyEvent.VK_HOME, 0));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-first").isChecked());
        assertTrue(press(Keys.END, KeyEvent.VK_END, 0));
        updateMore(List.of(last, first, extra("new", () -> ran.add("new"))));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-last").isChecked(),
              "reordering the grid preserves the highlighted command");
        assertTrue(press(Keys.DOWN, KeyEvent.VK_DOWN, 0));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-first").isChecked());
        updateMore(List.of(extra("last", () -> ran.add("latest"))));
        assertTrue(press(Keys.DOWN, KeyEvent.VK_DOWN, 0));
        assertTrue(press(Keys.ENTER, KeyEvent.VK_ENTER, 0));
        assertEquals(List.of("latest"), ran, "removed buttons are not kept in the keyboard order");
        assertFalse(hud.state.chatOpen, "Enter chooses the command instead of opening chat");
        assertNull(hud.stage.getKeyboardFocus());
    }

    @Test
    void moreClosesOnOneEscapeAndReleasesFocusWhenHidden() {
        List<BoardScene.Command> commands = List.of(extra("extra", () -> { }));
        updateMore(commands);
        clickOn(find("dock-more"));
        assertTrue(escape());
        assertNull(hud.stage.getKeyboardFocus());
        hud.stage.act(1);
        assertFalse(hud.stage.getRoot().findActor("dock-more-drawer").isVisible());
        verify(moves, never()).clearRoute();

        clickOn(find("dock-more"));
        assertNotNull(hud.stage.getKeyboardFocus());
        clickOn(find("dock-more"));
        assertNull(hud.stage.getKeyboardFocus());
        clickOn(find("dock-more"));
        assertNotNull(hud.stage.getKeyboardFocus());
        hud.boardPress();
        assertNull(hud.stage.getKeyboardFocus());
        hud.stage.act(1);
        assertFalse(hud.stage.getRoot().findActor("dock-more-drawer").isVisible(), "a board press closes it");
        clickOn(find("dock-more"));
        assertNotNull(hud.stage.getKeyboardFocus());
        hud.state.overview = true;
        updateMore(commands);
        assertNull(hud.stage.getKeyboardFocus(), "a drawer covered by the overview cannot keep the keyboard");
        assertTrue(escape());
        assertFalse(hud.state.overview, "the hidden drawer must not consume the overview's Esc");
    }

    @Test
    void moreScrollsWhenOneSectionIsTallerThanTheSpaceAboveTheDock() {
        for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
            hud.resize(size[0], size[1], 1);
            for (int count : new int[] { 8, 12, 40 }) {
                List<BoardScene.Command> commands = IntStream.range(0, count)
                      .mapToObj(index -> extra("extra" + index, () -> { })).toList();
                updateMore(commands);
                clickOn(find("dock-more"));
                updateMore(commands);
                hud.stage.act(1);
                validateLayout(hud.stage.getRoot());
                Actor drawer = hud.stage.getRoot().findActor("dock-more-drawer");
                Actor slot = drawer.getParent();
                ScrollPane scroll = hud.stage.getRoot().findActor("dock-more-scroll");
                String context = size[0] + "x" + size[1] + ", " + count + " commands";
                float gap = GpuHud.Metrics.of(size[0], size[1]).gap();
                assertTrue(slot.getY() >= gap - .5f, context);
                assertTrue(slot.getTop() <= size[1] - gap + .5f, context);
                if (count < 40) {
                    assertEquals(0, scroll.getMaxY(), .5f, "all commands fit without scrolling: " + context);
                } else {
                    assertTrue(scroll.getMaxY() > 0, "a panel taller than the window remains scrollable: " + context);
                    assertEquals(size[1] - gap, slot.getTop(), .5f, "use all free height before scrolling");
                    assertTrue(press(Keys.END, KeyEvent.VK_END, 0));
                    assertTrue(scroll.getScrollY() > 0, "keyboard navigation reveals the last command");
                }
                clickOn(find("dock-more"));
                hud.stage.act(1);
            }
        }
    }

    @Test
    void moreSplitsLongMenusBetweenSectionsAndKeepsKeyboardOrder() {
        hud.resize(1280, 600, 1);
        List<BoardScene.Command> commands = List.of("moveCharge", "moveDFA", "moveStrafe", "moveBomb", "moveReckless",
              "MoveRoll", "MoveAccNext", "MoveDecNext", "moveClimbMode", "moveSwim", "moveShutDown", "MoveDump",
              "moveEject", "moveSelfDestruct").stream().map(id -> extra(id, () -> { })).toList();
        updateMore(commands);
        clickOn(find("dock-more"));
        updateMore(commands);
        hud.stage.act(1);
        validateLayout(hud.stage.getRoot());
        Actor menu = hud.stage.getRoot().findActor("dock-more-drawer");
        assertEquals(464, menu.getWidth(), .5f);
        assertEquals(0, hud.stage.getRoot().<ScrollPane>findActor("dock-more-scroll").getMaxY(), .5f);
        Actor first = hud.stage.getRoot().findActor("dock-more-moveCharge");
        Actor last = hud.stage.getRoot().findActor("dock-more-moveSelfDestruct");
        for (String id : List.of("MoveAccNext", "MoveDecNext")) {
            UiButton row = hud.stage.getRoot().findActor("dock-more-" + id);
            assertTrue(row.getLabel().getText().toString().endsWith("NEXT TURN"));
            assertTrue(row.getLabel().getPrefWidth() <= row.getLabel().getWidth());
        }
        assertTrue(GpuHudTestStage.bounds(first).x < GpuHudTestStage.bounds(last).x);
        assertSame(last.getParent(), hud.stage.getRoot().findActor("dock-more-moveEject").getParent());
        assertTrue(press(Keys.UP, KeyEvent.VK_UP, 0));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-moveSelfDestruct").isChecked());
        hud.resize(1920, 1080, 1);
        updateMore(commands);
        assertEquals(232, menu.getWidth(), .5f);
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more-moveSelfDestruct").isChecked());
    }

    @Test
    void attackStripKeepsItsHitAreaAndOnlyTheDockConfirms() {
        hud.resize(900, 600, 1);
        int actor = GpuHudFixtures.FIRST;
        var foe = GpuHudFixtures.with(GpuHudFixtures.unit(FOE, ENEMY, false, false), Map.of(
              "label", "HBK-4G", "gunnery", 4, "piloting", 5, "weightClass", "Medium"));
        var charge = new GpuMoveAttack(actor, FOE, foe.position(), 0, "Hunchback", MoveStepType.CHARGE,
              "6+", 72, 22, 5, "", 0);
        var dfa = new GpuMoveAttack(actor, FOE, foe.position(), 0, "Hunchback", MoveStepType.DFA,
              "8+", 42, 17, 11, "9+", 28);
        var offers = List.of(charge, dfa);
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor, 1,
              GpuHudFixtures.with(GpuHudFixtures.unit(actor, OWN, true, true), Map.of(
                    "chassis", "Wolverine", "walk", 5, "run", "8", "jump", 5, "heatCapacity", "12")), foe);
        var view = new GpuHud.HudView(false, false, Map.of(), Map.of(FOE, new Vector2(450, 355)),
              Map.of(), null, FOE);
        AtomicInteger done = new AtomicInteger();
        Consumer<GpuMoveAttack.Options> draw = options -> {
            var move = GpuHudFixtures.with(GpuHudFixtures.move(true, options.planned() ? List.of(STEP) : List.of()),
                  Map.of("attacks", options, "typeLabel", options.shown() == charge ? "Walk" : "Jump",
                        "heat", options.shown() == charge ? 1 : 5, "cost", 5, "budget", 5, "canPin", false));
            hud.update(withDone(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), done),
                  view, null, GpuHudFixtures.preferences());
            hud.draw();
        };
        draw.accept(new GpuMoveAttack.Options(offers, null, false));
        Actor tag = find("nameplate-" + FOE);
        assertTrue(UiTestStage.texts(tag).containsAll(List.of("CHARGE 72%", "DFA 42%")));
        assertFalse(UiTestStage.texts(tag).contains(dfa.damage()));
        Actor button = find("attack-" + FOE + "-DFA");
        Rectangle before = UiTestStage.bounds(button);
        Vector2 point = UiTestStage.move(hud.stage, button);
        assertTrue(hud.hit((int) point.x, (int) point.y));
        hud.stage.act(1 / 60f);
        verify(moves).showAttack(dfa, false);
        draw.accept(new GpuMoveAttack.Options(offers, dfa, false));
        assertTrue(UiTestStage.texts(tag).contains(dfa.damage()));
        assertEquals(before.x, UiTestStage.bounds(button).x, 1);
        assertEquals(before.y, UiTestStage.bounds(button).y, 1);
        assertTrue(this.<UiButton>find("dock-main").isDisabled());
        clickOn(button);
        verify(moves).showAttack(dfa, true);
        verify(moves, never()).confirmAttack(any());
        draw.accept(new GpuMoveAttack.Options(offers, dfa, true));
        assertTrue(UiTestStage.texts(hud.stage.getRoot()).stream().anyMatch(s -> s.contains("Piloting 9+ (28%)")));
        UiButton confirm = find("dock-main");
        assertNull(find("dock-more"));
        assertNull(find("dock-hold-all"));
        assertEquals("CONFIRM DFA · HUNCHBACK", confirm.getText().toString());
        clickOn(confirm);
        verify(moves).confirmAttack(dfa);
        assertEquals(0, done.get());
        assertTrue(escape());
        verify(moves).clearRoute();
        hud.resize(1280, 720, 1);
        draw.accept(new GpuMoveAttack.Options(offers, charge, false));
        assertTrue(UiTestStage.texts(tag).contains(charge.damage()));
        assertFalse(UiTestStage.texts(tag).contains(dfa.damage()));
        draw.accept(GpuMoveAttack.Options.NONE);
        assertNull(find("attack-" + FOE + "-CHARGE"));
    }

    @Test
    void aircraftShowCurrentAltitudeAndOnlyTheHoveredTargetExplainsABlockedRam() {
        int actor = GpuHudFixtures.FIRST;
        var shilone = GpuHudFixtures.with(GpuHudFixtures.unit(actor, OWN, true, true),
              Map.of("label", "Shilone SL-17", "altitude", 4, "weightClass", "Medium", "gunnery", 4, "piloting", 4));
        var stuka = GpuHudFixtures.with(GpuHudFixtures.unit(FOE, ENEMY, false, true),
              Map.of("label", "Stuka STU-K5", "altitude", 5, "weightClass", "Heavy", "gunnery", 4, "piloting", 5,
                    "walk", 5, "run", "8"));
        var ally = GpuHudFixtures.with(GpuHudFixtures.unit(12, OWN, false, false),
              Map.of("label", "Cheetah F-11", "altitude", 6, "weightClass", "Light", "gunnery", 4, "piloting", 4));
        var contact = GpuHudFixtures.unit(13, ENEMY, false, false, 1, true);
        var pending = new GpuFlightActions.Ram(FOE, "Stuka", stuka.position(), stuka.boardId(),
              TargetRoll.IMPOSSIBLE, 0, 0, Messages.getString("GpuBoard.hud.flight.ramPending"));
        var actions = GpuFlightActions.NONE.withRams(new GpuFlightActions.Ramming(false, List.of(pending), null));
        var flight = new GpuFlight(0, 3, 2, 6, 6, 9, 18, 16, 30, GpuFlight.Turn.NONE, GpuFlight.Turn.NONE,
              List.of(), null, List.of(), 400, 0, actions);
        var move = GpuHudFixtures.with(GpuHudFixtures.move(false, List.of(STEP)), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor, 1, shilone, stuka, ally, contact);
        var frame = withDone(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY),
              new AtomicInteger());
        var prefs = GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("nameplates", NameplateMode.ALWAYS));
        for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 } }) {
            hud.resize(size[0], size[1], 1);
            float x = size[0] / 2f;
            var heads = Map.of(actor, new Vector2(x - 146, 315), FOE, new Vector2(x, 390),
                  12, new Vector2(x + 119, 315), 13, new Vector2(x - 230, 390));
            var aircraft = new Rectangle(x - 15, 352, 30, 36);
            for (int hovered : new int[] { 13, FOE, 13 }) {
                var view = new GpuHud.HudView(false, false, Map.of(FOE, aircraft), heads, Map.of(), null, hovered);
                hud.update(frame, view, null, prefs);
                hud.draw();
                var own = UiTestStage.texts(find("nameplate-" + actor));
                assertTrue(own.contains("ALT 5 · VEL 3"));
                assertFalse(own.stream().anyMatch(s -> s.contains("ALT 4")));
                assertTrue(UiTestStage.texts(find("nameplate-12")).contains("ALT 6"));
                var target = UiTestStage.texts(find("nameplate-" + FOE));
                assertTrue(target.stream().anyMatch(s -> s.contains("ALT 5")));
                assertFalse(target.stream().anyMatch(s -> s.contains("VEL")));
                if (hovered == FOE) {
                    var box = UiTestStage.bounds(find("nameplate-" + FOE));
                    assertTrue(hud.panelBounds().stream().noneMatch(box::overlaps));
                    assertFalse(box.overlaps(aircraft));
                }
                assertEquals(hovered == FOE, target.stream().anyMatch(s -> s.contains("Ram unavailable")));
                assertEquals(hovered == FOE, target.stream().anyMatch(s -> s.contains("hasn't finished moving")));
                assertEquals(hovered == FOE, target.stream().anyMatch(s -> s.contains("18 hexes remaining")));
                assertFalse(UiTestStage.texts(find("nameplate-13")).stream()
                      .anyMatch(s -> s.contains("ALT") || s.contains("Ram")));
                assertNull(find("attack-" + FOE + "-RAM"));
            }
        }
    }

    @Test
    void ramOnAnEnemyNameplatePreviewsDamageAndLeavesConfirmationToTheDock() {
        hud.resize(900, 600, 1);
        int actor = GpuHudFixtures.FIRST;
        var foe = GpuHudFixtures.with(GpuHudFixtures.unit(FOE, ENEMY, false, false),
              Map.of("label", "Stuka STU-K5", "altitude", 5, "weightClass", "Heavy", "gunnery", 4, "piloting", 5));
        var ram = new GpuFlightActions.Ram(FOE, "Stuka", foe.position(), foe.boardId(), 7, 32, 48, null);
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor, 1,
              GpuHudFixtures.unit(actor, OWN, true, true), foe);
        var view = new GpuHud.HudView(false, false, Map.of(), Map.of(FOE, new Vector2(450, 355)), Map.of(), null, FOE);
        AtomicInteger done = new AtomicInteger();
        Consumer<GpuFlightActions> draw = actions -> {
            var flight = new GpuFlight(1, 1, 1, 0, 5, 8, 16).withActions(actions);
            var move = GpuHudFixtures.with(GpuHudFixtures.move(false, List.of()), Map.of("traits",
                  new GpuMovePlan.Traits(false, false, true, 5, false, flight)));
            hud.update(withDone(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), done),
                  view, null, GpuHudFixtures.preferences());
            hud.draw();
        };
        draw.accept(GpuFlightActions.NONE.withRams(new GpuFlightActions.Ramming(false, List.of(ram), null)));
        Actor tag = find("nameplate-" + FOE);
        assertTrue(UiTestStage.texts(tag).contains("RAM 4.9%"));
        assertFalse(find("ram-rolls").isVisible());
        Actor button = find("attack-" + FOE + "-RAM");
        Rectangle before = UiTestStage.bounds(button);
        UiTestStage.move(hud.stage, button);
        hud.stage.act(1 / 60f);
        verify(moves).showAttack(ram.attack(actor), false);
        draw.accept(GpuFlightActions.NONE.withRams(
              new GpuFlightActions.Ramming(false, List.of(ram), null, ram, false)));
        assertTrue(UiTestStage.texts(tag).contains("Deals 32 damage · takes 48 back"));
        Actor rolls = find("ram-rolls");
        assertTrue(rolls.isVisible());
        assertTrue(UiTestStage.texts(rolls).contains("Pilot resolve 11+ (8.3%)\nTo hit 7+ (58.3%)"));
        assertTrue(hud.panelBounds().stream().noneMatch(UiTestStage.bounds(rolls)::overlaps));
        assertFalse(UiTestStage.bounds(rolls).overlaps(UiTestStage.bounds(tag)));
        assertEquals("RAM PREVIEW · 4.9%", this.<UiButton>find("dock-main").getText().toString());
        assertEquals(before.x, UiTestStage.bounds(button).x, 1);
        assertEquals(before.y, UiTestStage.bounds(button).y, 1);
        assertTrue(this.<UiButton>find("dock-main").isDisabled());
        clickOn(button);
        verify(moves).showAttack(ram.attack(actor), true);
        assertEquals(0, done.get());
        draw.accept(GpuFlightActions.NONE.withRams(new GpuFlightActions.Ramming(true, List.of(ram), null)));
        assertNull(find("attack-" + FOE + "-RAM"));
        assertFalse(rolls.isVisible());
    }

    @Test
    void hoveringTheLaunchPlateShowsEveryCraftAndItsOdds() {
        int actor = GpuHudFixtures.FIRST;
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, actor, 1,
              GpuHudFixtures.unit(actor, OWN, true, true));
        var craft = IntStream.rangeClosed(10, 15)
              .mapToObj(id -> new GpuFlightActions.Craft(id, "Sparrowhawk SPR-H5", 5, true)).toList();
        var bay = new GpuFlightActions.Bay(0, 1, false, 2, 4, craft);
        var launch = new GpuFlightActions.Launching(List.of(bay), List.of(), 2, 3, false, null);
        var actions = GpuHudFixtures.with(GpuFlightActions.NONE, Map.of("launching", launch, "carrier", true));
        var flight = new GpuFlight(2, 2, 0, 0, 3, 5, 0, 16, 32, GpuFlight.Turn.NONE, GpuFlight.Turn.NONE,
              List.of(), null, List.of(), 400, 0, actions);
        var roll = GpuMovePlan.launchPlate(GpuHudFixtures.HEX, 0, launch);
        assertNotNull(roll);
        var move = GpuHudFixtures.with(GpuHudFixtures.move(false, List.of(STEP)), Map.of("traits",
              new GpuMovePlan.Traits(false, false, true, 3, false, flight), "rolls", List.of(roll)));
        var frame = withDone(status, GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), new AtomicInteger());
        for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 } }) {
            hud.resize(size[0], size[1], 1);
            var at = new Vector2(size[0] / 2f, size[1] * .57f);
            hud.routeRolls(List.of(new GpuBoardTags.Tag(at, roll.text(), false, 0, 0, UiTheme.AMBER, null, roll)));
            var pointer = hud.stage.stageToScreenCoordinates(new Vector2(at));
            window.host.pointerX = Math.round(pointer.x);
            window.host.pointerY = Math.round(pointer.y);
            hud.update(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
            hud.draw();
            Actor card = find("route-rolls-card");
            assertTrue(card.isVisible());
            var text = UiTestStage.texts(card);
            assertTrue(text.contains("Sparrowhawk SPR-H5 #10") && text.contains("Sparrowhawk SPR-H5 #15"));
            assertEquals(6, text.stream().filter(s -> s.contains("6+") && s.contains("72%")).count());
            Rectangle bounds = UiTestStage.bounds(card);
            assertTrue(bounds.x >= 0 && bounds.x + bounds.width <= size[0]);
            assertTrue(bounds.y >= 0 && bounds.y + bounds.height <= size[1]);
        }
    }

    @Test
    void movementMenuOpensTheQuestionUnderItsCommand() {
        List<BoardScene.Command> commands = List.of("moveCharge", "moveDFA", "moveReckless", "moveClimbMode",
              "moveShutDown", "moveEject", "moveSelfDestruct").stream().map(id -> extra(id, () -> { })).toList();
        updateMore(commands);
        clickOn(find("dock-more"));
        updateMore(commands);
        slideMore();
        Actor drawer = find("dock-more-drawer");
        assertEquals(232, drawer.getWidth(), .5f);
        assertEquals(300, drawer.getHeight(), .5f);
        assertTrue(UiTestStage.texts(drawer).containsAll(
              List.of("ATTACKS", "MOVEMENT", "TERRAIN", "UNIT", "LEAVE THE BATTLE")));
        clickOn(find("dock-more-moveEject"));
        updateMore(commands);
        Actor question = find("dock-more-ask");
        UiButton destruct = find("dock-more-moveSelfDestruct");
        assertTrue(question.getTop() <= find("dock-more-moveEject").getY());
        assertTrue(question.getY() >= destruct.getTop());
        assertEquals(UiTheme.CORAL, destruct.getStyle().fontColor);
        clickOn(find("dock-more-ask-cancel"));
        updateMore(commands);
        assertNull(find("dock-more-ask"));
        verify(moves, never()).confirmed(MoveCommand.MOVE_EJECT);
        hud.resize(1280, 540, 1);
        updateMore(commands);
        clickOn(find("dock-more-moveSelfDestruct"));
        updateMore(commands);
        assertEquals(532, drawer.getWidth(), .5f);
        Rectangle menu = GpuHudTestStage.bounds(drawer);
        Rectangle answer = GpuHudTestStage.bounds(find("dock-more-ask-yes"));
        assertTrue(menu.contains(answer.x, answer.y));
        assertTrue(menu.contains(answer.x + answer.width, answer.y + answer.height));
        clickOn(find("dock-more-ask-yes"));
        verify(moves).confirmed(MoveCommand.MOVE_SELF_DESTRUCT);
    }

    @Test
    void moreAboveTheDockIsRightAlignedUnderMoreAndOnlyAsTallAsItsRows() {
        hud.resize(900, 600, 1);
        List<BoardScene.Command> commands = IntStream.range(0, 2)
              .mapToObj(index -> extra("extra" + index, () -> { })).toList();
        updateMore(commands);
        clickOn(find("dock-more"));
        updateMore(commands);
        hud.stage.act(1);
        validateLayout(hud.stage.getRoot());
        Rectangle drawer = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("dock-more-drawer").getParent());
        Rectangle dock = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("command-dock"));
        assertTrue(drawer.y >= dock.y + dock.height, "a narrow window leaves no room beside the dock");
        assertEquals(dock.x + dock.width, drawer.x + drawer.width, .5f, "it opens under More, at the dock's right");
        assertTrue(drawer.height < dock.height, "two commands need less than the dock's height");
        clickOn(find("dock-more"));
        hud.stage.act(1);
    }

    @Test
    void moreStaysClearOfTheMinimapWhenContactsAreHidden() {
        hud.resize(1280, 720, 1);
        GpuBoardSource.UiPreferences prefs = GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("contactsEnabled", false));
        for (int count : new int[] { 4, 12, 40 }) {
            List<BoardScene.Command> commands = IntStream.range(0, count)
                  .mapToObj(index -> extra("extra" + index, () -> { })).toList();
            updateMore(commands, prefs);
            clickOn(find("dock-more"));
            updateMore(commands, prefs);
            hud.stage.act(1);
            validateLayout(hud.stage.getRoot());
            Rectangle drawer = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("dock-more-drawer"));
            Actor minimap = hud.stage.getRoot().findActor("minimap");
            assertTrue(minimap.ascendantsVisible());
            assertFalse(drawer.overlaps(GpuHudTestStage.bounds(minimap)), count + " commands overlap the minimap");
            if (count == 4) {
                Rectangle dock = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("command-dock"));
                assertTrue(drawer.y >= dock.y + dock.height, "movement always opens above the dock");
            }
            clickOn(find("dock-more"));
            hud.stage.act(1);
        }
    }

    @Test
    void moreDismissesForDialogsAndCanTakeKeyboardFocusAgain() {
        when(source.players()).thenReturn(mock(GpuPlayers.class));
        AtomicInteger ran = new AtomicInteger();
        List<BoardScene.Command> commands = List.of(extra("extra", ran::incrementAndGet));
        for (GpuHudState.Dialog dialog : List.of(GpuHudState.Dialog.HELP, GpuHudState.Dialog.MENU,
              GpuHudState.Dialog.PLAYERS)) {
            updateMore(commands);
            clickOn(find("dock-more"));
            assertTrue(press(Keys.DOWN, KeyEvent.VK_DOWN, 0));
            hud.state.dialog = dialog;
            updateMore(commands);
            hud.stage.act(1);
            assertFalse(hud.stage.getRoot().findActor("dock-more-drawer").isVisible(), dialog.toString());
            assertTrue(escape());
            updateMore(commands);
            assertEquals(GpuHudState.Dialog.NONE, hud.state.dialog);
            clickOn(find("dock-more"));
            assertSame(hud.stage.getRoot().findActor("dock-more-commands"), hud.stage.getKeyboardFocus());
            assertTrue(press(Keys.DOWN, KeyEvent.VK_DOWN, 0));
            assertTrue(press(Keys.ENTER, KeyEvent.VK_ENTER, 0));
        }
        assertEquals(3, ran.get());
    }

    @Test
    void moreKeepsTheHighlightedCommandVisibleWhenTheWindowShrinks() {
        List<BoardScene.Command> commands = IntStream.range(0, 40)
              .mapToObj(index -> extra("extra" + index, () -> { })).toList();
        updateMore(commands);
        clickOn(find("dock-more"));
        updateMore(commands);
        hud.stage.act(1);
        validateLayout(hud.stage.getRoot());
        assertTrue(press(Keys.END, KeyEvent.VK_END, 0));
        for (int[] size : new int[][] { { 1280, 900 }, { 1280, 720 }, { 900, 600 } }) {
            hud.resize(size[0], size[1], 1);
            updateMore(commands);
            ScrollPane scroll = hud.stage.getRoot().findActor("dock-more-scroll");
            // A draw updates the widget's position from the visual scroll amount; layout does the same without drawing.
            scroll.updateVisualScroll();
            scroll.layout();
            UiMenuList grid = hud.stage.getRoot().findActor("dock-more-commands");
            Actor selected = hud.stage.getRoot().findActor("dock-more-extra39");
            assertSame(selected, grid.highlighted());
            Rectangle viewport = GpuHudTestStage.bounds(scroll);
            Rectangle selectedBounds = GpuHudTestStage.bounds(selected);
            assertTrue(selectedBounds.y >= viewport.y - .5f
                  && selectedBounds.y + selectedBounds.height <= viewport.y + viewport.height + .5f,
                  size[0] + "x" + size[1] + ": " + selectedBounds + " outside " + viewport);
        }
        ScrollPane scroll = hud.stage.getRoot().findActor("dock-more-scroll");
        scroll.setScrollY(0);
        updateMore(commands);
        assertEquals(0, scroll.getScrollY(), .5f, "ordinary updates must not undo manual scrolling");
    }

    @Test
    void moreIsOnlyOfferedWithACommandToUse() {
        // The movement plan reserves its More so the row never moves; it is disabled until something can be used.
        updateMore(List.of());
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more").isDisabled());
        updateMore(List.of(new BoardScene.Command("extra", "extra", "", false, false, List.of(), () -> { })));
        assertTrue(hud.stage.getRoot().<UiButton>findActor("dock-more").isDisabled(),
              "unavailable commands offer no More");
        clickOn(find("dock-more"));
        assertFalse(hud.stage.getRoot().findActor("dock-more-drawer").isVisible(), "a disabled More opens nothing");
        updateMore(List.of(extra("extra", () -> { })));
        assertFalse(hud.stage.getRoot().<UiButton>findActor("dock-more").isDisabled());
    }

    private static BoardScene.Command extra(String id, Runnable action) {
        return new BoardScene.Command(id, id, "", true, false, List.of(), action);
    }

    /** A movement frame with the supplied overflow commands, settled as after the HUD's layout and draw. */
    private void updateMore(List<BoardScene.Command> commands) {
        updateMore(commands, GpuHudFixtures.preferences());
    }

    private void updateMore(List<BoardScene.Command> commands, GpuBoardSource.UiPreferences prefs) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(commands);
        GpuMovePlan.Snapshot move = GpuHudFixtures.move(true, List.of(STEP))
              .withAsks(GpuMovePlan.asks(mock(Entity.class)));
        GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(3, GamePhase.MOVEMENT, true, GpuHudFixtures.FIRST, 0,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, true, true)), GpuHudFixtures.panels(move, GpuPhysicalOptions.Snapshot.EMPTY), scene);
        for (int pass = 0; pass < 3; pass++) {
            hud.update(frame, GpuHud.HudView.EMPTY, null, prefs);
            validateLayout(hud.stage.getRoot());
        }
    }

    /** Runs the More panel's slide to its end: only then do its buttons lie where a click reaches them. */
    private void slideMore() {
        hud.stage.act(1);
        validateLayout(hud.stage.getRoot());
    }

    private static void validateLayout(Actor actor) {
        if (actor instanceof Layout layout) {
            layout.validate();
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(GpuHudInputTest::validateLayout);
        }
    }

    private boolean escape() {
        return press(Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0);
    }

    private boolean press(int key, int awt, int modifiers) {
        return hud.keyDown(key, awt, modifiers);
    }

    /** A key pressed and released, as a control that acts on the release needs it. */
    private void tap(int key, int awt, int modifiers) {
        assertTrue(press(key, awt, modifiers));
        hud.keyUp(key, awt);
    }

    /** Every default key of MegaMek's binds that a desktop key reaches, with the binds it invokes. */
    private static Map<Key, Set<KeyCommandBind>> defaultKeys() {
        Map<Key, Set<KeyCommandBind>> keys = new LinkedHashMap<>();
        for (KeyCommandBind bind : KeyCommandBind.values()) {
            // Num Lock decides whether the keypad's navigation keys exist.
            IntStream.rangeClosed(1, Keys.MAX_KEYCODE).filter(key -> GpuBoardKeys.awtKey(key) == bind.keyDefault)
                  .findFirst().ifPresent(keyCode -> keys.computeIfAbsent(new Key(keyCode, bind.keyDefault,
                        bind.modifiersDefault), key -> EnumSet.noneOf(KeyCommandBind.class)).add(bind));
        }
        return keys;
    }

    /** The default key of {@code bind}. */
    private static Key key(Map<Key, Set<KeyCommandBind>> defaults, KeyCommandBind bind) {
        return defaults.entrySet().stream().filter(entry -> entry.getValue().contains(bind)).findFirst().orElseThrow()
              .getKey();
    }

    /** The HUD's hotkeys come first, then the window's binds, then MegaMek's own keys. */
    private static Handler expected(Scenario scenario, Key key, Set<KeyCommandBind> binds, boolean logOpen) {
        // Shift+WASD speeds the camera up instead of stepping, turning or twisting the unit.
        boolean boost = key.modifiers() == SHIFT_DOWN_MASK
              && Set.of(KeyEvent.VK_W, KeyEvent.VK_A, KeyEvent.VK_S, KeyEvent.VK_D).contains(key.awt());
        if (!boost && binds.stream().anyMatch(bind -> hudBind(scenario, bind, logOpen))) {
            return Handler.HUD;
        }
        return boost || binds.stream().anyMatch(WINDOW_BINDS::contains) ? Handler.WINDOW : Handler.MEGAMEK;
    }

    /**
     * The hotkey table with nothing open and nothing to cancel, the actor framed in the local turn. The targeting
     * display's phases keep MegaMek's keys, and the physical attack keys stay MegaMek's.
     */
    private static boolean hudBind(Scenario scenario, KeyCommandBind bind, boolean logOpen) {
        GamePhase phase = scenario.phase();
        boolean firing = scenario.myTurn() && phase.isFiring();
        return switch (bind) {
            // Esc clears the selection, or opens the Menu; F10 always toggles it.
            case CANCEL, GAME_MENU, SHOW_NAMEPLATES, ROUND_REPORT, KEY_BINDS, BOT_COMMANDS, LOS_SETTING,
                 UNIT_OVERVIEW, FORCE_DISPLAY, UNIT_DISPLAY, UD_GENERAL, UD_PILOT, UD_ARMOR, UD_WEAPONS, UD_SYSTEMS,
                 UD_EXTRAS, TOGGLE_CHAT, TOGGLE_CHAT_CMD, DONE, TACTICAL_OVERLAYS -> true;
            case MOVE_MODE_WALK, MOVE_MODE_RUN, MOVE_MODE_JUMP -> scenario.planning();
            // The own deployment turns its placed unit as the board's arrows do.
            case TURN_LEFT, TURN_RIGHT -> scenario.planning() || scenario.myTurn() && phase.isDeployment();
            case TWIST_LEFT, TWIST_RIGHT -> firing;
            case UNDO_LAST_STEP, CLEAR_ORDERS -> scenario.planning() || firing;
            case PLAYBACK_TOGGLE, PLAYBACK_PREV, PLAYBACK_NEXT -> phase.isReport();
            case CENTER_ON_SELECTED -> !phase.isReport() && scenario.myTurn();
            case REPORT_KEY_NEXT, REPORT_KEY_PREV, REPORT_KEY_SELECT_NEXT, REPORT_KEY_SELECT_PREVIOUS,
                 REPORT_FILTER_KEY_SELECT_NEXT, REPORT_KEY_FILTER -> logOpen;
            default -> false;
        };
    }

    /**
     * Closes what is open, then presses and releases {@code key} through the window's key routing and returns its
     * handler; fails when more than one took it.
     */
    private Handler handler(Key key) {
        GpuHudState state = hud.state;
        state.overview = state.chatOpen = state.recordOpen = state.allNameplates = false;
        state.dialog = GpuHudState.Dialog.NONE;
        state.inspected = Entity.NONE;
        hud.stage.setKeyboardFocus(null);
        hud.boardPress();
        clearInvocations(source);
        keys.down(key.keyCode(), key.modifiers(), source, null, hud, false, false);
        boolean held = !keys.held.isEmpty();
        // The HUD answers for the release of a press it consumed.
        boolean consumed = hud.keyUp(key.keyCode(), key.awt());
        keys.up(key.keyCode(), source, hud);
        if (camera.tactical()) {
            camera.setTactical(false, null);
        }
        boolean forwarded = mockingDetails(source).getInvocations().stream()
              .anyMatch(call -> call.getMethod().getName().equals("key"));
        assertFalse(consumed && held || (consumed || held) && forwarded, key + " has more than one handler");
        return consumed ? Handler.HUD : forwarded ? Handler.MEGAMEK : Handler.WINDOW;
    }

    /** A frame of the scenario's phase and turn: the first unit is the local player's, an enemy stands beside it. */
    private void show(Scenario scenario) {
        GpuPhysicalOptions.Snapshot adjacent = !scenario.phase().isPhysical() ? GpuPhysicalOptions.Snapshot.EMPTY
              : new GpuPhysicalOptions.Snapshot(true, GpuHudFixtures.FIRST, Entity.NONE, List.of(FOE), List.of());
        update(GpuHudFixtures.status(3, scenario.phase(), scenario.myTurn(),
              scenario.myTurn() ? GpuHudFixtures.FIRST : Entity.NONE, 1,
              GpuHudFixtures.unit(GpuHudFixtures.FIRST, OWN, scenario.myTurn(), true),
              GpuHudFixtures.unit(FOE, ENEMY, false, false)),
              GpuHudFixtures.panels(GpuHudFixtures.move(scenario.planner(), List.of()), adjacent), null);
    }

    /** One frame of the window: the HUD takes the snapshots and lays itself out as it does to draw. */
    private void draw(GpuBoardSource.Frame frame) {
        hud.update(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        hud.draw();
    }

    /** A left click with the pointer on the middle of {@code actor}. */
    private void clickOn(Actor actor) {
        UiTestStage.click(hud.stage, actor, Buttons.LEFT);
    }

    private <T extends Actor> T find(String name) {
        return hud.stage.getRoot().findActor(name);
    }

    private void click(Coords coords, int unitId, int modifiers) {
        hud.boardClick(coords, unitId, Buttons.LEFT, modifiers, 100, 100, Float.NaN);
    }

    private void update(GpuBattleStatus.Snapshot status) {
        update(status, GpuHudData.EMPTY, null);
    }

    private void update(GpuBattleStatus.Snapshot status, GpuHudData panels, GpuBoardWindow.DialogRequest dialog) {
        hud.update(GpuHudFixtures.frame(status, panels), GpuHud.HudView.EMPTY, dialog, GpuHudFixtures.preferences());
    }

    /** The local actor's orders, focused on the unit {@code id}. */
    private static GpuFireOrders.Snapshot focused(int id) {
        return new GpuFireOrders.Snapshot(true, true, GpuHudFixtures.FIRST, new GpuFireOrders.Focus(TargetKey.unit(id), "Unit " + id,
              null), -1, List.of(), List.of(), List.of(), 0, false, false, "", null, null, null, List.of(), null,
              Map.of(), 0, 0, null);
    }

    /** A scene of board 0 that draws the units listed under each hex there, in the listed order. */
    private static BoardScene scene(Map<Coords, List<Integer>> hexes) {
        List<BoardScene.Unit> units = new ArrayList<>();
        hexes.forEach((hex, ids) -> ids.forEach(id -> units.add(new BoardScene.Unit(id, -1, "Unit " + id,
              new BoardScene.Waypoint(hex, 0, 0), null, false, null, 1, false))));
        BoardScene scene = mock(BoardScene.class);
        when(scene.units()).thenReturn(units);
        return scene;
    }

    private static GpuUnitRecord.Snapshot record(int unitId) {
        return new GpuUnitRecord.Snapshot(unitId, true, false, "", "", List.of(), List.of(), List.of(), List.of(),
              List.of(), List.of(), 0, new WeaponDisplayData.HeatBuildup(0, 0, ""), List.of(), List.of(), List.of(),
              List.of(), List.of(), List.of(), List.of(), List.of(), "", "", List.of(), List.of(), "", List.of());
    }

    private static GpuBoardWindow.DialogRequest message() {
        return new GpuBoardWindow.DialogRequest(1, GpuBoardWindow.DialogKind.MESSAGE, "Title", "Message", false,
              List.of("OK", "Cancel"), 0, 1, List.of(), List.of(), "", false, "", null, null, List.of());
    }

    /** A real field with fixed digit advances, usable without a graphics context. */
    private static TextField textField() {
        var font = new UiFont(10, 10, 0, 7, 1) {
            @Override public List<Texture> textures() { return List.of(); }

            @Override
            protected Glyph load(int point) {
                return new Glyph(point, 7, 0, 6, null);
            }
        };
        return new TextField("", new TextField.TextFieldStyle(font, Color.WHITE, null, null, null));
    }
}
