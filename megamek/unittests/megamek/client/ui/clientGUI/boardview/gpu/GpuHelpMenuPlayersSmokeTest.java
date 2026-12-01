/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener.ChangeEvent;
import com.badlogic.gdx.utils.Pools;
import com.badlogic.gdx.utils.ScreenUtils;
import megamek.client.Client;
import megamek.client.bot.AIType;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.CommonMenuBar;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.gpu.GpuHudState.Dialog;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiChoice;
import megamek.client.ui.gdx.UiMenuList;
import megamek.client.ui.gdx.UiTestStage;
import megamek.client.ui.util.KeyCommandBind;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.BotStatus;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The Help, Menu and Players dialogs (C.1 G14, C.2, plan A.15 O1-O3) in the component harness, centred as the HUD
 * places them: Help lists the binds' current keys by group with the mouse gestures, in the r1 3.19 dialog look; the
 * Menu shows the client's captured menu bar with shortcuts and check marks, keyboard and groups, runs every item's own
 * action except the C.2 redirects, which open the native surfaces; Players lists the players with the allied bots' orders rows.
 */
@Tag("on-demand")
class GpuHelpMenuPlayersSmokeTest {
    private static final String OFF = " (off)";

    /** A dialog under test with the services it posts to. */
    private static final class Dialogs {
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuLosResult los = mock(GpuLosResult.class);
        final GpuPlayers players = mock(GpuPlayers.class);
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final BoardCamera camera = new BoardCamera();

        Dialogs() {
            when(source.los()).thenReturn(los);
            when(source.players()).thenReturn(players);
            camera.resize(1100, 750);
        }
    }

    @Test
    void helpCategoriesStayCompactAndShowCurrentBindings() {
        GpuHudTestStage.run(hud -> {
            Dialogs dialogs = new Dialogs();
            GpuHelpDialog help = new GpuHelpDialog(hud.kit, dialogs.source, dialogs.state);
            Table root = (Table) help.actor();
            hud.window.addActor(root);
            GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
            dialogs.state.dialog = Dialog.HELP;
            help.update(inputs(hud, frame(List.of(), GpuPlayers.Snapshot.EMPTY), preferences, false));
            centre(hud, root);
            List<String> lines = lines(root);
            assertEquals(List.of("CONTROLS", "Camera", "Selection", "Movement", "Weapons", "Playback", "Panels",
                  "Mouse"), lines.subList(0, 8));
            assertPair(lines, key(preferences, KeyCommandBind.SCROLL_NORTH), "KeyBinds.cmdNames.scrollN");
            assertPair(lines, key(preferences, KeyCommandBind.CAMERA_TILT_UP), "KeyBinds.cmdNames.cameraTiltUp");
            assertPair(lines, key(preferences, KeyCommandBind.CAMERA_FIT_BOARD), "KeyBinds.cmdNames.cameraFitBoard");
            assertFalse(lines.contains(Messages.getString("KeyBinds.cmdNames.moveModeWalk")));
            Rectangle area = GpuHudTestStage.bounds(root);
            assertEquals(620, area.width, .01f);
            assertTrue(area.height < 450, "a compact dialog rather than a window-height sheet");
            for (int[] size : List.of(new int[] {900, 600}, new int[] {1280, 720}, new int[] {1920, 1080})) {
                hud.size(size[0], size[1]);
                for (String category : List.of("Camera", "Selection", "Movement", "Weapons", "Playback", "Panels", "Mouse")) {
                    choose(item(root, category));
                    centre(hud, root);
                    hud.draw();
                    hud.assertLayout(root);
                    assertEquals(List.of(category), highlighted(root));
                    assertTrue(lines(root).stream().noneMatch(line -> line.contains("GPU Battle View")));
                    hud.capture("help-" + category.toLowerCase() + "-" + size[0]).dispose();
                }
            }
            assertTrue(lines(root).contains(Messages.getString("GpuBoard.hud.help.leftClick")));
            choose(item(root, "Movement"));
            assertPair(lines(root), key(preferences, KeyCommandBind.MOVE_MODE_WALK), "KeyBinds.cmdNames.moveModeWalk");
            choose(item(root, "Panels"));

            // A new key shows at once; an unbound command drops out.
            List<GpuBoardSource.Bind> binds = new ArrayList<>(preferences.binds());
            binds.replaceAll(bind -> bind.command() == KeyCommandBind.KEY_BINDS
                  ? new GpuBoardSource.Bind(bind.command(), bind.keyCode(), bind.modifiers(), "F12")
                  : bind.command() == KeyCommandBind.TACTICAL_OVERLAYS
                  ? new GpuBoardSource.Bind(bind.command(), 0, 0, "") : bind);
            GpuBoardSource.UiPreferences changed = GpuHudFixtures.with(preferences, Map.of("binds", binds));
            help.update(inputs(hud, frame(List.of(), GpuPlayers.Snapshot.EMPTY), changed, false));
            lines = lines(root);
            assertPair(lines, "F12", "KeyBinds.cmdNames.toggleKeybinds");
            assertFalse(lines.contains(Messages.getString("KeyBinds.cmdNames.tacticalOverlays")));
        });
    }

    @Test
    void menuShowsItsPagesInTheLobbyLookWithKeysAndBack() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            List<String> ran = new CopyOnWriteArrayList<>();
            List<BoardScene.Command> menuBar = menuBar(fixture, ran);
            GpuHudTestStage.run(hud -> {
                Dialogs dialogs = new Dialogs();
                GpuMenuPanel menu = new GpuMenuPanel(hud.kit, dialogs.source, dialogs.state);
                Table root = (Table) menu.actor();
                hud.window.addActor(root);
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                GpuHud.Inputs inputs = inputs(hud, frame(menuBar, GpuPlayers.Snapshot.EMPTY), preferences, true);
                Runnable show = () -> {
                    menu.update(inputs);
                    centre(hud, root);
                };
                dialogs.state.dialog = Dialog.MENU;
                show.run();
                List<String> top = lines(root);
                assertEquals(List.of(text("Lobby.menu.resume"), text("Lobby.gameMenu.save"),
                      text("Lobby.gameMenu.quickSave"), players(), text("GpuBoard.hud.menu.game") + " ›",
                      text("GpuBoard.hud.menu.display") + " ›", text("GameCommands.title") + " ›",
                      text("GpuBoard.hud.menu.maps") + " ›", text("Lobby.menu.settings"),
                      text("Lobby.menu.help") + " ›", text("GpuBoard.hud.menu.lobby"),
                      text("GpuBoard.hud.menu.quit")).stream().map(String::toUpperCase).toList(), top.subList(1, top.size()),
                      "Resume; saving; the pages and Players; Settings and Help; the ways out of the game");
                assertEquals("resume", focus(hud), "the open menu takes the keyboard at Resume");
                hud.draw();
                hud.capture("menu-panel").dispose();

                // The keyboard: Down walks the buttons; Enter opens a page in place, its first button focused.
                String display = "GpuBoard.hud.menu.display";
                for (int row = 0; row < 12 && !display.equals(focus(hud)); row++) {
                    hud.stage.keyDown(Input.Keys.DOWN);
                }
                assertEquals(display, focus(hud));
                hud.stage.keyDown(Input.Keys.ENTER);
                show.run();
                List<String> page = lines(root);
                assertEquals(List.of(text("Lobby.back"), text(display)).stream().map(String::toUpperCase).toList(),
                      page.subList(1, 3).stream().map(String::toUpperCase).toList(),
                      "a page heads with Back and its title: " + page);
                assertNotNull(root.findActor(ClientGUI.VIEW_TURN_DETAILS_OVERLAY), "its items: " + page);
                assertTrue(page.stream().anyMatch(line -> line.startsWith("on ") || line.startsWith("off ")),
                      "its check items as switches: " + page);
                assertNull(root.findActor(ClientGUI.VIEW_ZOOM_IN), "the camera's items are the HUD's own");
                assertEquals(ClientGUI.VIEW_TURN_DETAILS_OVERLAY, focus(hud), "the page's first control");
                hud.draw();
                hud.capture("menu-panel-view").dispose();

                // A switch changes at once and the menu stays open.
                UiChoice toggle = GpuMenuCoverageSmokeTest.controls(root).stream()
                      .filter(UiChoice.class::isInstance).map(UiChoice.class::cast).findFirst().orElseThrow();
                toggle.fire(new ChangeEvent());
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(1, ran.size(), "the switch runs its item: " + ran);
                assertEquals(Dialog.MENU, dialogs.state.dialog, "and keeps the menu open");
                ran.clear();

                // Back (Esc in the HUD) returns to the first page at the page's button.
                assertTrue(menu.back());
                show.run();
                assertEquals(top, lines(root));
                assertEquals(display, focus(hud), "the page it left is focused");
                assertFalse(menu.back(), "the first page has no way back; Esc closes the menu");

                // The Back button.
                choose(item(root, text("GpuBoard.hud.menu.game")));
                show.run();
                assertTrue(lines(root).contains(menu("viewGameOptions").toUpperCase()), "the Game page: " + lines(root));
                ((UiButton) root.findActor(GpuGameMenu.BACK)).fire(new ChangeEvent());
                show.run();
                assertEquals(top, lines(root));

                dialogs.state.dialog = Dialog.NONE;
                menu.update(inputs);
                assertNull(hud.stage.getKeyboardFocus(), "a closed menu gives the keyboard back");
                choose(item(root, text("GpuBoard.hud.menu.maps")));
                dialogs.state.dialog = Dialog.MENU;
                show.run();
                assertEquals(top, lines(root), "a reopened menu starts at its first page");
                assertEquals("resume", focus(hud));
                choose(item(root, text("GpuBoard.hud.menu.maps")));
                show.run();
                choose(item(root, "Map 1"));
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of("Map 1"), ran, "an item runs its own action");
                assertEquals(Dialog.NONE, dialogs.state.dialog, "choosing an item closes the menu");
            });
        }
    }

    @Test
    void menuOpensTheHudsOwnSurfacesAndRunsTheOtherItemsSwingActions() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            List<String> ran = new CopyOnWriteArrayList<>();
            List<BoardScene.Command> menuBar = menuBar(fixture, ran);
            GpuHudTestStage.run(hud -> {
                Dialogs dialogs = new Dialogs();
                GpuHudState state = dialogs.state;
                GpuMenuPanel menu = new GpuMenuPanel(hud.kit, dialogs.source, state);
                Table root = (Table) menu.actor();
                hud.window.addActor(root);
                GpuHud.Inputs inputs = inputs(hud, frame(menuBar, GpuPlayers.Snapshot.EMPTY),
                      GpuBoardSource.UiPreferences.capture(), false);
                // A frame passes between choices, as in the HUD: an item that closed the menu reopens it at its start.
                Runnable open = () -> {
                    menu.update(inputs);
                    state.dialog = Dialog.MENU;
                    menu.update(inputs);
                    centre(hud, root);
                };
                open.run();
                choose(item(root, players()));
                assertEquals(Dialog.PLAYERS, state.dialog, "Players opens the Players panel");

                open.run();
                choose(item(root, text("Lobby.menu.help")));
                open.run();
                choose(item(root, text("GpuBoard.hud.menu.keys")));
                assertEquals(Dialog.HELP, state.dialog, "Keyboard shortcuts is the Help dialog");
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(), ran, "neither runs a Swing action");

                open.run();
                choose(item(root, text("GpuBoard.hud.menu.game")));
                open.run();
                choose(item(root, menu("viewGameOptions")));
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(ClientGUI.VIEW_GAME_OPTIONS), ran, "an item runs Swing's action");
                assertEquals(Dialog.NONE, state.dialog);

                open.run();
                choose(item(root, text("Lobby.menu.settings")));
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(ClientGUI.VIEW_GAME_OPTIONS, ClientGUI.VIEW_CLIENT_SETTINGS), ran,
                      "Settings is the client settings");
            });
        }
    }
    @Test
    void playersShowEachPlayerAndOpenTheAlliedBotsOrders() {
        GpuHudTestStage.run(hud -> {
            Dialogs dialogs = new Dialogs();
            GpuPlayersPanel panel = new GpuPlayersPanel(hud.kit, dialogs.state);
            Table root = (Table) panel.actor();
            hud.window.addActor(root);
            List<String> ran = new ArrayList<>();
            GpuPlayers.Snapshot players = new GpuPlayers.Snapshot(List.of(
                  player(0, "GPU review", 1, true, false, false),
                  player(3, "Princess", 1, false, true, true),
                  player(4, "Opponent", 2, false, false, false)));
            // Only the bot the local player commands gets its orders row; an enemy bot would not be in the snapshot.
            GpuBots.Snapshot bots = new GpuBots.Snapshot(List.of(new GpuBots.BotRow(3, "Princess", AIType.PRINCESS,
                  0xFF82E2CE, true, 4, false, null, BotStatus.NONE, List.of(), List.of(), Set.of(), false)),
                  List.of(), Map.of());
            GpuHud.Inputs inputs = inputs(hud, frame(List.of(), players, bots), GpuBoardSource.UiPreferences.capture(),
                  false);
            dialogs.state.dialog = Dialog.PLAYERS;
            panel.update(inputs);
            centre(hud, root);
            String waiting = Messages.getString("GpuBoard.hud.players.waiting").toUpperCase();
            String team1 = Messages.getString("GpuBoard.hud.players.team", 1);
            String orders = Messages.getString("GpuBoard.hud.players.botOrders");
            assertEquals(List.of("PLAYERS", "GPU review", waiting, team1, "---",
                  "Princess", Messages.getString("GpuBoard.hud.players.done").toUpperCase(),
                  team1 + " · " + Messages.getString("GpuBoard.hud.players.bot"), orders,
                  "---", "Opponent", waiting, Messages.getString("GpuBoard.hud.players.team", 2)), lines(root));
            hud.draw();
            hud.capture("players-panel").dispose();

            assertSame(root, hud.stage.getKeyboardFocus());
            hud.stage.keyDown(Input.Keys.DOWN);
            assertEquals(List.of(orders), highlighted(root), "the players are not commands: the orders row is first");
            hud.stage.keyDown(Input.Keys.ENTER);
            assertEquals(Dialog.BOTS, dialogs.state.dialog, "the orders row opens the bot sheet");
            assertEquals(3, dialogs.state.botSheetId, "on that bot");
            assertTrue(ran.isEmpty(), "no chat or Swing command runs");
            panel.update(inputs);

            // The marks the Swing list shows.
            GpuPlayers.PlayerRow referee = new GpuPlayers.PlayerRow(5, "Referee", 0, 0xFFB9A8FF, false, false,
                  false, true, true, true, true, true, true);
            dialogs.state.dialog = Dialog.PLAYERS;
            panel.update(inputs(hud, frame(List.of(), new GpuPlayers.Snapshot(List.of(referee))),
                  GpuBoardSource.UiPreferences.capture(), false));
            centre(hud, root);
            assertEquals(List.of("PLAYERS", "Referee", String.join(" · ", List.of("loneWolf", "observer", "ghost",
                        "gameMaster", "seeAll", "singleBlind", "ignoreDoubleBlind").stream()
                        .map(mark -> Messages.getString("GpuBoard.hud.players." + mark)).toList())), lines(root),
                  "neither done nor waiting for an observer or a ghost");
            hud.draw();
            hud.capture("players-panel-marks").dispose();
        });
    }

    @Test
    void theHudOpensTheDialogsFromTheirKeysCentredAndOneAtATime() {
        GpuHudTestStage.run(harness -> {
            SpriteBatch batch = new SpriteBatch();
            Dialogs dialogs = new Dialogs();
            when(dialogs.source.record()).thenReturn(mock(GpuUnitRecord.class));
            GpuHud hud = new GpuHud(dialogs.source, harness.theme.skin, batch, new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
                hud.resize(Math.round(harness.width() / density), Math.round(harness.height() / density),
                      1 / density);
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(1, GamePhase.MOVEMENT,
                      false, Entity.NONE, 0), GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY,
                      GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY));
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                Actor players = hud.stage.getRoot().findActor("players-panel");
                Actor help = hud.stage.getRoot().findActor("help-dialog");
                Actor menu = hud.stage.getRoot().findActor("menu-panel");

                // BOT_COMMANDS (Ctrl+Shift+G) without exactly one commandable bot opens the players panel, which lists
                // each bot's orders row.
                assertTrue(hud.keyDown(Input.Keys.G, KeyEvent.VK_G,
                      InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK));
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                hud.draw();
                assertTrue(shown(players));
                Rectangle area = GpuHudTestStage.bounds(players);
                assertEquals(620, area.width, .01f);
                assertEquals((harness.width() - 620) / 2f, area.x, .01f, "centred");
                assertEquals((harness.height() - area.height) / 2, area.y, .51f);

                // KEY_BINDS (Ctrl+K) opens Help instead; Esc closes it at once, as it holds no keyboard focus.
                assertTrue(hud.keyDown(Input.Keys.K, KeyEvent.VK_K, InputEvent.CTRL_DOWN_MASK));
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                assertTrue(shown(help) && !shown(players), "one dialog at a time");
                assertTrue(hud.isModal());
                assertTrue(hud.keyDown(Input.Keys.W, KeyEvent.VK_W, 0), "camera keys stay in the modal");
                boolean overview = hud.state.overview;
                assertTrue(hud.keyDown(Input.Keys.U, KeyEvent.VK_U, InputEvent.CTRL_DOWN_MASK));
                assertEquals(overview, hud.state.overview, "background panel shortcuts stay blocked");
                assertTrue(hud.keyTyped('w'));
                assertTrue(hud.stage.getKeyboardFocus().isDescendantOf(help.getParent().getParent()));
                assertTrue(hud.hit(2, 2), "even the board outside the dialog is blocked");
                Actor backdrop = hud.stage.getRoot().findActor("dialog-backdrop");
                assertSame(backdrop, hud.stage.hit(2, 2, true));
                hud.stage.setScrollFocus(backdrop);
                assertTrue(hud.stage.scrolled(0, 1), "the backdrop consumes the wheel");
                ScreenUtils.clear(.42f, .5f, .3f, 1, true);
                hud.draw();
                harness.capture("hud-controls-modal").dispose();
                byte[] dimmedBackground = ScreenUtils.getFrameBufferPixels(2, 2, 1, 1, false);
                var request = new GpuBoardWindow.DialogRequest(91, GpuBoardWindow.DialogKind.MESSAGE,
                      "Nested prompt", "This prompt shares the Controls backdrop.", false, List.of("OK"), 0, -1,
                      List.of(), List.of(), "", false, null, null, null, List.of());
                hud.update(frame, GpuHud.HudView.EMPTY, request, preferences);
                ScreenUtils.clear(.42f, .5f, .3f, 1, true);
                hud.draw();
                assertArrayEquals(dimmedBackground, ScreenUtils.getFrameBufferPixels(2, 2, 1, 1, false),
                      "native prompts and centered dialogs share one dimming pass");
                assertTrue(shown(help), "Controls stays beneath the prompt");
                assertSame(hud.stage.getRoot().findActor("modal-dialog"), hud.stage.getKeyboardFocus());
                harness.capture("hud-nested-modal").dispose();
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                ScreenUtils.clear(.42f, .5f, .3f, 1, true);
                hud.draw();
                assertArrayEquals(dimmedBackground, ScreenUtils.getFrameBufferPixels(2, 2, 1, 1, false));
                assertSame(backdrop, hud.stage.getKeyboardFocus(), "closing the prompt restores the lower modal");
                // Content clicks stay inside; dismissing the backdrop consumes both ends of the click.
                choose(item(help, "Movement"));
                assertEquals(Dialog.HELP, hud.state.dialog);
                Vector2 outside = hud.stage.stageToScreenCoordinates(new Vector2(2, 2));
                assertTrue(hud.stage.touchDown((int) outside.x, (int) outside.y, 0, Input.Buttons.LEFT));
                hud.stage.touchUp((int) outside.x, (int) outside.y, 0, Input.Buttons.LEFT);
                assertEquals(Dialog.NONE, hud.state.dialog);
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                assertFalse(backdrop.isVisible());
                assertFalse(hud.isModal());
                assertTrue(hud.stage.getKeyboardFocus() == null);
                hud.state.dialog = Dialog.HELP;
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                assertTrue(hud.keyDown(Input.Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0));
                assertEquals(Dialog.NONE, hud.state.dialog);

                // The Menu utility opens the Menu, which takes the keyboard for its list: one Esc closes the Menu
                // with that focus (I1a), as for the context menu.
                hud.state.toggle(Dialog.MENU);
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                assertTrue(shown(menu));
                assertTrue(hud.stage.getKeyboardFocus().isDescendantOf(menu));
                assertTrue(hud.keyDown(Input.Keys.DOWN, KeyEvent.VK_DOWN, 0), "the open Menu takes the arrows");
                ScreenUtils.clear(.1f, .13f, .13f, 1, true);
                hud.draw();
                assertTrue(hud.isModal());
                assertTrue(backdrop.isVisible());
                // The capture checks the harness stage's texts; the HUD draws on its own stage.
                UiTestStage.assertTexts(hud.stage.getRoot());
                harness.capture("hud-menu-open").dispose();
                assertTrue(hud.keyDown(Input.Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0));
                assertEquals(Dialog.NONE, hud.state.dialog);
                assertTrue(hud.stage.getKeyboardFocus() == null, "the closed Menu keeps no focus");
                hud.state.dialog = Dialog.MENU;
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                assertTrue(hud.stage.touchDown((int) outside.x, (int) outside.y, 0, Input.Buttons.LEFT));
                hud.stage.touchUp((int) outside.x, (int) outside.y, 0, Input.Buttons.LEFT);
                assertEquals(Dialog.NONE, hud.state.dialog, "Menu shares the same outside-click dismissal");
            } finally {
                hud.dispose();
                batch.dispose();
            }
        });
    }

    private static boolean shown(Actor actor) {
        return actor.isVisible() && actor.getParent().isVisible();
    }

    // ---------------------------------------------------------------- fixtures

    /**
     * EDT: the client's menu bar in a movement turn as GpuBoardActions captures it, with the source's maps group;
     * {@code ran} records the action command of every item the menu bar runs and the map item.
     */
    static List<BoardScene.Command> menuBar(GpuBoardFixture fixture, List<String> ran) throws Exception {
        return GpuTestSupport.onSwing(() -> {
            CommonMenuBar menus = CommonMenuBar.getMenuBarForGame();
            menus.setPhase(GamePhase.MOVEMENT);
            menus.addActionListener(event -> ran.add(event.getActionCommand()));
            Client client = mock(Client.class);
            when(client.getGame()).thenReturn(fixture.game);
            when(client.getLocalPlayer()).thenReturn(fixture.player);
            ClientGUI gui = mock(ClientGUI.class);
            when(gui.getMenuBar()).thenReturn(menus);
            when(gui.getClient()).thenReturn(client);
            BoardClientState view = spy(fixture.view);
            doReturn(gui).when(view).getClientgui();
            List<BoardScene.Command> commands = new ArrayList<>(new GpuBoardActions(view, () -> fixture.panel,
                  () -> false, () -> { }).globalCommands());
            // GpuBoardSource.capture adds the boards as "Maps".
            commands.add(new BoardScene.Command("boards", "Maps", "", true, false,
                  List.of(new BoardScene.Command("Map 0", true, () -> ran.add("Map 0")),
                        new BoardScene.Command("Map 1", true, () -> ran.add("Map 1"))), () -> { }));
            return commands;
        });
    }

    private static GpuBoardSource.Frame frame(List<BoardScene.Command> menuBar, GpuPlayers.Snapshot players) {
        return frame(menuBar, players, GpuBots.Snapshot.EMPTY);
    }

    private static GpuBoardSource.Frame frame(List<BoardScene.Command> menuBar, GpuPlayers.Snapshot players,
          GpuBots.Snapshot bots) {
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, players).withBots(bots);
        return new GpuBoardSource.Frame(board(), List.of(), null, menuBar, "", null, 0, "", null,
              GpuReportLog.Snapshot.EMPTY, GpuBattleStatus.Snapshot.EMPTY, panels);
    }

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBoardSource.Frame frame,
          GpuBoardSource.UiPreferences preferences, boolean tactical) {
        GpuHud.HudView view = new GpuHud.HudView(tactical, false, Map.of(), Map.of(), Map.of(), null, Entity.NONE, 0);
        return new GpuHud.Inputs(frame, view, null, preferences, GpuHud.Metrics.of(hud.width(), hud.height()),
              List.of());
    }

    /** A flat 16 x 17 board, the fixture board's size. */
    private static BoardScene board() {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 17; y++) {
                tiles.add(BoardScenes.newTile(new Coords(x, y), 0, -1, false, 0, null, List.of(),
                      List.of()));
            }
        }
        return new BoardScene(0, 16, 17, tiles, List.of(), List.of(), -1, "MOVEMENT", List.of());
    }

    private static GpuPlayers.PlayerRow player(int id, String name, int team, boolean local, boolean done,
          boolean bot) {
        return new GpuPlayers.PlayerRow(id, name, team, local ? 0xFF82E2CE : 0xFFEC9189, local, done, bot, false,
              false, false, false, false, false);
    }

    /** Places the dialog as GpuHud does (C.1: centred, at most 620 wide and 140 less than the window high). */
    private static void centre(GpuHudTestStage hud, Table dialog) {
        float width = Math.min(620, hud.width() - 40);
        for (int pass = 0; pass < 2; pass++) {
            dialog.setWidth(width);
            dialog.validate();
            float height = Math.min(dialog.getPrefHeight(), hud.height() - 140);
            dialog.setBounds((hud.width() - width) / 2, (hud.height() - height) / 2, width, height);
            dialog.validate();
        }
    }

    // ---------------------------------------------------------------- reading and choosing

    /** Opens the menu and chooses the item with this text, as a click or Enter does; open groups stay open. */
    private static void choose(Table root, Runnable open, String text) {
        open.run();
        choose(item(root, text));
    }

    /** Chooses an item as a click or the menu list's Enter does. */
    private static void choose(UiButton item) {
        ChangeEvent event = Pools.obtain(ChangeEvent.class);
        item.fire(event);
        Pools.free(event);
    }

    /** The dialog's menu item with this text. */
    private static UiButton item(Actor actor, String text) {
        UiButton item = find(actor, text);
        assertNotNull(item, "no item \"" + text + "\" in " + lines(actor));
        return item;
    }

    /** The first menu item or button with this text under {@code actor}, or null. */
    static UiButton find(Actor actor, String text) {
        if (actor instanceof UiButton item && item.getText().toString().equalsIgnoreCase(text)) {
            return item;
        } else if (actor instanceof Group group && !(actor instanceof UiButton)) {
            for (Actor child : group.getChildren()) {
                UiButton found = find(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * The dialog as the player reads it, top to bottom: the title, captions and texts; each menu item as its text with
     * "✓ " when checked, " ›" for a closed group and " ⌄" for an open one, its shortcut in brackets and " (off)" when
     * unavailable; "---" for a separator. The close button has no text.
     */
    private static List<String> lines(Actor actor) {
        List<String> lines = new ArrayList<>();
        collect(actor, lines);
        return lines;
    }

    private static void collect(Actor actor, List<String> lines) {
        if (actor instanceof UiChoice choice) {
            lines.add((choice.isChecked() ? "on " : "off ") + choice.label().getText()
                  + (choice.isDisabled() ? OFF : ""));
        } else if (actor instanceof UiButton item) {
            if (item.getText().isEmpty()) {
                return;
            }
            String detail = item.details.isEmpty() ? "" : " [" + item.details.getFirst().getText() + "]";
            boolean checked = item.icons.stream().anyMatch(icon -> icon.isVisible()
                  && ((Image) icon).getDrawable() == item.getSkin().getDrawable("icon-check"));
            String group = item.icons.stream().map(icon -> ((Image) icon).getDrawable())
                  .anyMatch(drawable -> drawable == item.getSkin().getDrawable("icon-chevron-down")) ? " ⌄"
                  : item.icons.stream().map(icon -> ((Image) icon).getDrawable())
                  .anyMatch(drawable -> drawable == item.getSkin().getDrawable("icon-chevron-right")) ? " ›" : "";
            lines.add((checked ? "✓ " : "") + item.getText() + group + detail + (item.isDisabled() ? OFF : ""));
        } else if (actor instanceof Label label && !label.getText().isEmpty()) {
            lines.add(label.getText().toString());
        } else if (actor instanceof Image && actor.getParent() instanceof UiMenuList) {
            lines.add("---");
        } else if (actor instanceof Table table) {
            for (Cell<?> cell : table.getCells()) {
                if (cell.getActor() != null) {
                    collect(cell.getActor(), lines);
                }
            }
        } else if (actor instanceof Group group) {
            group.getChildren().forEach(child -> collect(child, lines));
        }
    }

    /** The texts of the keyboard-highlighted items. */
    private static List<String> highlighted(Actor actor) {
        List<String> texts = new ArrayList<>();
        if (actor instanceof UiButton item) {
            if (item.isChecked()) {
                texts.add(item.getText().toString());
            }
        } else if (actor instanceof Group group) {
            group.getChildren().forEach(child -> texts.addAll(highlighted(child)));
        }
        return texts;
    }

    /** The action name directly followed by its shortcut. */
    private static void assertPair(List<String> lines, String key, String name) {
        boolean found = false;
        for (int index = 0; index + 1 < lines.size() && !found; index++) {
            found = lines.get(index).equals(Messages.getString(name)) && lines.get(index + 1).equals(key);
        }
        assertTrue(found, "\"" + key + "\" beside \"" + Messages.getString(name) + "\" in " + lines);
    }

    private static String key(GpuBoardSource.UiPreferences preferences, KeyCommandBind bind) {
        return GpuHintLine.key(preferences, bind);
    }

    static String menu(String key) {
        return Messages.getString("CommonMenuBar." + key);
    }

    private static String players() {
        return Messages.getString("GpuBoard.hud.players.title");
    }

    private static String text(String key) {
        return Messages.getString(key);
    }

    /** The name of the control that has the keyboard, or null. */
    private static String focus(GpuHudTestStage hud) {
        Actor focus = hud.stage.getKeyboardFocus();
        return focus == null ? null : focus.getName();
    }
}
