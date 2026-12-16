/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextTooltip;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener.ChangeEvent;
import com.badlogic.gdx.utils.Pools;
import com.badlogic.gdx.utils.ScreenUtils;
import megamek.client.bot.AIType;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.client.bot.princess.BehaviorChange.Trait;
import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.bot.princess.CombatPosture;
import megamek.client.bot.princess.Tactic;
import megamek.client.lobby.BotSetupForm.Personality;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.gpu.GpuHudState.Dialog;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiChoice;
import megamek.client.ui.gdx.UiCollapsible;
import megamek.client.ui.gdx.UiFilterChip;
import megamek.client.ui.gdx.UiHexSides;
import megamek.client.ui.gdx.UiPopover;
import megamek.client.ui.gdx.UiSegmented;
import megamek.client.ui.gdx.UiStepper;
import megamek.client.ui.gdx.UiTabs;
import megamek.client.ui.gdx.UiTestStage;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.BotStatus;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.WaypointOrder;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The bot sheet (bot sheet plan, step 5) in the component harness, placed at the window's right as GpuHud places it:
 * its whole-bot scope, the Behavior and Targets pages showing what the bot reported, the commands its controls send,
 * its pick of strategic hexes on the board, and the waiting state before the bot's first report.
 */
@Tag("on-demand")
class GpuBotSheetSmokeTest {
    private static final int BOT = 3;

    private static final class Sheet {
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuBots bots = mock(GpuBots.class);
        final GpuBotOrders orders = mock(GpuBotOrders.class);
        final GpuPlayers players = mock(GpuPlayers.class);
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuBotSheet sheet;
        final Table root;

        Sheet(GpuHudTestStage hud) {
            when(source.bots()).thenReturn(bots);
            when(source.botOrders()).thenReturn(orders);
            when(source.players()).thenReturn(players);
            sheet = new GpuBotSheet(hud.kit, source, state);
            root = (Table) sheet.actor();
            hud.window.addActor(root);
        }

        void show(GpuHudTestStage hud, GpuBots.Snapshot snapshot) {
            show(hud, snapshot, GpuPlayers.Snapshot.EMPTY);
        }

        void show(GpuHudTestStage hud, GpuBots.Snapshot snapshot, GpuPlayers.Snapshot players) {
            sheet.updateState(snapshot);
            sheet.update(inputs(hud, snapshot, players));
            float width = Math.min(DesignTokens.shipped().size().get("dialog.sm"), hud.width() - 32);
            root.setBounds(hud.width() - 16 - width, 16, width, hud.height() - 72);
            root.validate();
        }
    }

    @Test
    void theSheetShowsTheBotsBehaviorAndSendsEachChange() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            GpuBots.Snapshot snapshot = snapshot(row(behavior(), BotStatus.NONE, false));
            sheet.state.toggleBot(BOT);
            sheet.show(hud, snapshot);
            verify(sheet.bots).setSheetOpen(true);

            assertEquals("Princess", text(sheet.root, "bot-sheet-title"));
            assertEquals(Messages.getString("GpuBoard.hud.bots.scope", 4), text(sheet.root, "bot-sheet-scope"));
            UiTabs tabs = sheet.root.findActor("bot-sheet-tabs");
            assertFalse(tabs.option(2).isVisible(), "Behavior and Targets only: no guns, no Artillery tab");
            assertFalse(visible(sheet.root, "bot-sheet-waiting"));
            assertFalse(visible(sheet.root, "bot-sheet-sending"));
            UiFilterChip stay = sheet.root.findActor("bot-tactic-stay_at_range");
            assertTrue(stay.isChecked(), "the reported indices match Stay at Range");
            assertFalse(((UiFilterChip) sheet.root.findActor("bot-tactic-no_prisoners")).isChecked());
            assertNotNull(sheet.root.findActor("bot-hold"), "the bot fights on, so the sheet offers Hold");
            hud.draw();
            hud.assertLayout(sheet.root);
            UiTestStage.assertTexts(sheet.root);
            hud.capture("bot-sheet-behavior").dispose();
            ScrollPane scroll = sheet.root.findActor("bot-sheet-scroll");
            ((UiCollapsible) sheet.root.findActor("bot-customize")).open(true);
            sheet.root.validate();
            scroll.layout();
            scroll.setScrollPercentY(1);
            scroll.updateVisualScroll();
            hud.draw();
            hud.capture("bot-sheet-behavior-lower").dispose();
            scroll.setScrollPercentY(0);
            scroll.updateVisualScroll();

            click(sheet.root.findActor("bot-hold"));
            verify(sheet.orders).hold(BOT, true);
            click(sheet.root.findActor("bot-tactic-alpha_strike"));
            verify(sheet.orders).tactic(BOT, Tactic.ALPHA_STRIKE);
            UiSegmented retreat = sheet.root.findActor("bot-retreat");
            retreat.select(1);
            click(retreat);
            verify(sheet.orders).retreat(BOT, CardinalEdge.NEAREST);

            // A held bot offers Resume; a command on its way shows in the footer.
            BotStatus held = new BotStatus(true, Set.of(), Set.of(new Coords(4, 7)));
            sheet.show(hud, snapshot(row(behavior(), held, true)));
            assertNotNull(sheet.root.findActor("bot-resume"));
            assertTrue(visible(sheet.root, "bot-sheet-sending"));

            tabs.select(1);
            tabs.fire(Pools.obtain(ChangeEvent.class));
            sheet.show(hud, snapshot(row(behavior(), held, false)));
            assertNotNull(sheet.root.findActor("bot-priority-21"));
            assertNotNull(sheet.root.findActor("bot-hex-remove-4-7"));
            assertNotNull(sheet.root.findActor("bot-ignored-22"));
            hud.draw();
            hud.assertLayout(sheet.root);
            UiTestStage.assertTexts(sheet.root);
            hud.capture("bot-sheet-targets").dispose();

            click(sheet.root.findActor("bot-priority-remove-21"));
            verify(sheet.orders).priority(BOT, 21, 0);
            click(sheet.root.findActor("bot-hex-remove-4-7"));
            verify(sheet.orders).hex(BOT, new Coords(4, 7), false);
            click(sheet.root.findActor("bot-ignored-22"));
            verify(sheet.orders).ignore(BOT, Set.of(22), false);
            click(sheet.root.findActor("bot-ignore-clear"));
            verify(sheet.orders).clearIgnored(BOT);

            // Pick on board keeps the sheet open: its pick area follows the board's pick, with Done and Cancel.
            GpuBots.Snapshot targets = snapshot(row(behavior(), held, false));
            click(sheet.root.findActor("bot-hex-pick"));
            verify(sheet.orders).pickHexes(BOT, Messages.getString("GpuBoard.hud.bots.hexes.order", "Princess"));
            assertEquals(Dialog.BOTS, sheet.state.dialog, "the sheet stays open while the board picks");
            GpuPlayers.Pick pick = new GpuPlayers.Pick("Click hexes on the board", "");
            sheet.show(hud, targets, new GpuPlayers.Snapshot(List.of(), null, pick));
            assertTrue(visible(sheet.root, "bot-hex-picking"));
            assertNull(sheet.root.findActor("bot-hex-pick"), "the pick area shows the running pick");
            assertEquals(Messages.getString("GpuBoard.hud.bots.hexes.picking"), text(sheet.root, "bot-hex-pick-status"));
            pick = new GpuPlayers.Pick("Click hexes on the board", "1 hex(es) selected: 1709");
            sheet.show(hud, targets, new GpuPlayers.Snapshot(List.of(), null, pick));
            assertEquals("1 hex(es) selected: 1709", text(sheet.root, "bot-hex-pick-status"));
            hud.draw();
            hud.assertLayout(sheet.root);
            UiTestStage.assertTexts(sheet.root);
            hud.capture("bot-sheet-picking").dispose();
            click(sheet.root.findActor("bot-hex-pick-done"));
            verify(sheet.players).endPick(true);
            click(sheet.root.findActor("bot-hex-pick-cancel"));
            verify(sheet.players).endPick(false);
            sheet.show(hud, targets);
            assertEquals(Dialog.BOTS, sheet.state.dialog);
            assertEquals(1, tabs.getSelectedIndex(), "on the page it showed");
            assertNotNull(sheet.root.findActor("bot-hex-pick"), "the pick ended: Pick on board is back");
            assertNull(sheet.root.findActor("bot-hex-picking"));
            // The bot gone, the sheet closes and stops capturing.
            sheet.show(hud, GpuBots.Snapshot.EMPTY);
            assertEquals(Dialog.NONE, sheet.state.dialog);
            sheet.show(hud, GpuBots.Snapshot.EMPTY);
            verify(sheet.bots).setSheetOpen(false);
        });
    }

    @Test
    void beforeTheBotsFirstReportTheControlsWait() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            sheet.state.toggleBot(BOT);
            sheet.show(hud, snapshot(row(null, BotStatus.NONE, false)));
            assertTrue(visible(sheet.root, "bot-sheet-waiting"));
            assertTrue(((UiButton) sheet.root.findActor("bot-hold")).isDisabled());
            assertTrue(((UiFilterChip) sheet.root.findActor("bot-tactic-alpha_strike")).isDisabled());
            click(sheet.root.findActor("bot-hold"));
            verify(sheet.orders, never()).hold(anyInt(), anyBoolean());
            hud.draw();
            hud.assertLayout(sheet.root);
            hud.capture("bot-sheet-waiting").dispose();
        });
    }

    @Test
    void theArtilleryTabSetsUpAFireMissionOnTheBoardAndFiresIt() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            sheet.state.toggleBot(BOT);
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            UiTabs tabs = sheet.root.findActor("bot-sheet-tabs");
            assertTrue(tabs.option(2).isVisible(), "guns: the Artillery tab shows");
            tabs.select(2);
            tabs.fire(Pools.obtain(ChangeEvent.class));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            assertTrue(((UiFilterChip) sheet.root.findActor("bot-artillery-auto")).isChecked());
            assertTrue(((UiButton) sheet.root.findActor("bot-mission-fire")).isDisabled(), "no hexes yet");
            assertTrue(((UiButton) sheet.root.findActor("bot-counter-fire")).isDisabled(),
                  "no enemy battery has been seen");
            assertEquals(Messages.getString("GpuBoard.hud.bots.artillery.counter.unseen"),
                  text(sheet.root, "bot-counter-hint"));
            hud.draw();
            hud.assertLayout(sheet.root);
            UiTestStage.assertTexts(sheet.root);
            hud.capture("bot-sheet-artillery").dispose();

            click(sheet.root.findActor("bot-artillery-halt"));
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.HALT, SpecialAmmo.STANDARD, List.of());

            // A volley aims at as many hexes as its guns: each click moves the mission at once, Fire sends it.
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<Coords>> aimed = ArgumentCaptor.forClass(Consumer.class);
            click(sheet.root.findActor("bot-mission-pick"));
            verify(sheet.orders).aimFire(anyString(), aimed.capture(), any());
            GpuPlayers.Pick pick = new GpuPlayers.Pick("Click hexes on the board", "");
            GpuPlayers.Snapshot picking = new GpuPlayers.Snapshot(List.of(), null, pick);
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)), picking);
            assertTrue(visible(sheet.root, "bot-mission-aim-done"), "the aim's Done and Cancel take Pick on board's place");
            assertNull(sheet.root.findActor("bot-mission-pick"));
            assertNull(sheet.root.findActor("bot-hex-picking"));
            aimed.getValue().accept(new Coords(5, 5));
            aimed.getValue().accept(new Coords(6, 8));
            aimed.getValue().accept(new Coords(7, 9));
            List<Coords> hexes = List.of(new Coords(6, 8), new Coords(7, 9));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)), picking);
            assertNull(sheet.root.findActor("bot-mission-remove-5-5"), "past the volley's guns the oldest hex goes");
            assertNotNull(sheet.root.findActor("bot-mission-remove-6-8"));
            assertNotNull(sheet.root.findActor("bot-mission-remove-7-9"));
            assertEquals(hexes, sheet.state.plannedFire.hexes(), "the board marks the mission before it fires");
            assertTrue(sheet.state.plannedFire.planned());
            assertEquals(List.of(1, 2), sheet.state.plannedFire.numbers());
            hud.draw();
            hud.assertLayout(sheet.root);
            hud.capture("bot-sheet-artillery-aim").dispose();
            click(sheet.root.findActor("bot-mission-fire"));
            verify(sheet.players).endPick(true);
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.VOLLEY, SpecialAmmo.STANDARD, hexes);
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            assertNotNull(sheet.root.findActor("bot-mission-pick"), "Fire ends the aim");

            BotStatus.Artillery firing = BotStatus.Artillery.NONE.withOrder(ArtilleryOrder.VOLLEY,
                  SpecialAmmo.STANDARD, hexes);
            sheet.show(hud, snapshot(gunner(firing)));
            assertTrue(visible(sheet.root, "bot-mission-firing"), "the running mission shows as firing");
            assertNull(sheet.root.findActor("bot-mission-fire"));
            assertNull(sheet.state.plannedFire, "a fired mission is marked as the bot's own");
            click(sheet.root.findActor("bot-mission-remove-6-8"));
            sheet.show(hud, snapshot(gunner(firing)));
            assertNotNull(sheet.root.findActor("bot-mission-fire"), "a changed mission can fire again");
            assertEquals(List.of(new Coords(7, 9)), sheet.state.plannedFire.hexes());
            tabs.select(0);
            tabs.fire(Pools.obtain(ChangeEvent.class));
            sheet.show(hud, snapshot(gunner(firing)));
            assertNull(sheet.state.plannedFire, "only the Artillery page marks it");
            tabs.select(2);
            tabs.fire(Pools.obtain(ChangeEvent.class));
            sheet.show(hud, snapshot(gunner(firing)));
            assertNotNull(sheet.state.plannedFire);

            // Shoot-and-scoot: the switch, then a hex the guns pull back to.
            UiChoice scoot = sheet.root.findActor("bot-scoot");
            scoot.setChecked(true);
            click(scoot);
            verify(sheet.orders).shootAndScoot(BOT, true);
            click(sheet.root.findActor("bot-scoot-pick"));
            verify(sheet.orders).pickScootHex(eq(BOT), anyString());
            sheet.show(hud, snapshot(gunner(firing.withScoot(true).withScootHex(new Coords(2, 3)))));
            assertTrue(scoot.isChecked());
            assertNull(sheet.root.findActor("bot-mission-remove-6-8"), "a scoot report keeps the mission's changes");
            hud.draw();
            hud.assertLayout(sheet.root);
            UiTestStage.assertTexts(sheet.root);
            hud.capture("bot-sheet-artillery-scoot").dispose();
            click(sheet.root.findActor("bot-scoot-remove"));
            verify(sheet.orders).clearScootHex(BOT);
        });
    }

    @Test
    void fireMissionHereOpensTheArtilleryTabWithTheHexAdded() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            Coords hex = new Coords(9, 4);
            sheet.state.fireMissionAt(BOT, hex);
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            UiTabs tabs = sheet.root.findActor("bot-sheet-tabs");
            assertEquals(2, tabs.getSelectedIndex());
            assertNull(sheet.state.fireHex, "the hex is taken once");
            assertNotNull(sheet.root.findActor("bot-mission-remove-9-4"));
            assertFalse(((UiButton) sheet.root.findActor("bot-mission-fire")).isDisabled());
            click(sheet.root.findActor("bot-mission-fire"));
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.VOLLEY, SpecialAmmo.STANDARD, List.of(hex));
        });
    }

    @Test
    void aOneGunVolleysAimMovesItsHexAndCancelPutsItBack() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            sheet.state.fireMissionAt(BOT, new Coords(9, 4));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE, 1)));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE, 1)));
            UiButton pick = sheet.root.findActor("bot-mission-pick");
            assertFalse(pick.isDisabled(), "a full volley can still aim");
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<Coords>> aimed = ArgumentCaptor.forClass(Consumer.class);
            ArgumentCaptor<Runnable> cancelled = ArgumentCaptor.forClass(Runnable.class);
            click(pick);
            verify(sheet.orders).aimFire(anyString(), aimed.capture(), cancelled.capture());
            GpuPlayers.Snapshot picking = new GpuPlayers.Snapshot(List.of(),
                  null, new GpuPlayers.Pick("Click hexes on the board", ""));
            aimed.getValue().accept(new Coords(3, 5));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE, 1)), picking);
            assertNull(sheet.root.findActor("bot-mission-remove-9-4"), "the clicked hex takes its place");
            assertNotNull(sheet.root.findActor("bot-mission-remove-3-5"));
            aimed.getValue().accept(new Coords(4, 6));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE, 1)), picking);
            assertEquals(List.of(new Coords(4, 6)), sheet.state.plannedFire.hexes(), "and moves with each click");
            click(sheet.root.findActor("bot-mission-aim-cancel"));
            verify(sheet.players).endPick(false);
            cancelled.getValue().run();
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE, 1)));
            assertNotNull(sheet.root.findActor("bot-mission-remove-9-4"), "Cancel puts the mission's hex back");
            assertNull(sheet.root.findActor("bot-mission-remove-4-6"));
        });
    }

    @Test
    void aBarragePicksItsHexesAndAddsThemOnDone() {
        GpuHudTestStage.run(hud -> {
            hud.size(1360, 900);
            Sheet sheet = new Sheet(hud);
            sheet.state.fireMissionAt(BOT, new Coords(9, 4));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            click(sheet.root.findActor("bot-mission-barrage"));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<List<Coords>>> picked = ArgumentCaptor.forClass(Consumer.class);
            click(sheet.root.findActor("bot-mission-pick"));
            verify(sheet.orders).pickFireHexes(anyString(), picked.capture());
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)), new GpuPlayers.Snapshot(List.of(), null,
                  new GpuPlayers.Pick("Click hexes on the board", "")));
            assertTrue(visible(sheet.root, "bot-hex-picking"), "the mission's pick area follows the board's pick");
            picked.getValue().accept(List.of(new Coords(6, 8), new Coords(7, 9), new Coords(8, 10)));
            sheet.show(hud, snapshot(gunner(BotStatus.Artillery.NONE)));
            assertEquals(List.of(new Coords(9, 4), new Coords(6, 8), new Coords(7, 9), new Coords(8, 10)),
                  sheet.state.plannedFire.hexes(), "a barrage takes any number of hexes");
            assertEquals(ArtilleryOrder.BARRAGE, sheet.state.plannedFire.order());
        });
    }

    /**
     * In the whole HUD the key opens the sheet for the single bot at the window's right, under the utility bar and
     * inside the window and clear of the dock, without a modal backdrop: the board stays playable while it is open.
     */
    @Test
    void theHudOpensTheSheetFromItsKeyBesideTheBoard() {
        GpuHudTestStage.run(harness -> {
            SpriteBatch batch = new SpriteBatch();
            GpuBoardSource source = mock(GpuBoardSource.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.players()).thenReturn(mock(GpuPlayers.class));
            when(source.los()).thenReturn(mock(GpuLosResult.class));
            when(source.bots()).thenReturn(mock(GpuBots.class));
            when(source.botOrders()).thenReturn(mock(GpuBotOrders.class));
            GpuHud hud = new GpuHud(source, harness.theme.skin, batch, new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(1, GamePhase.MOVEMENT,
                      false, Entity.NONE, 0), GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY,
                      GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY)
                      .withBots(snapshot(row(behavior(), BotStatus.NONE, false))));
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                for (int[] size : List.of(new int[] { 1360, 900 }, new int[] { 1920, 1080 })) {
                    harness.size(size[0], size[1]);
                    float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
                    hud.resize(Math.round(harness.width() / density), Math.round(harness.height() / density),
                          1 / density);
                    hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                    if (hud.state.dialog != Dialog.BOTS) {
                        assertTrue(hud.keyDown(Input.Keys.G, KeyEvent.VK_G,
                              InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK));
                        hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                    }
                    assertEquals(Dialog.BOTS, hud.state.dialog, "a single bot: the key opens its sheet");
                    hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                    ScreenUtils.clear(.42f, .5f, .3f, 1, true);
                    hud.draw();
                    Actor sheet = hud.stage.getRoot().findActor("bot-sheet");
                    assertTrue(sheet.isVisible() && sheet.getParent().isVisible());
                    assertFalse(hud.isModal(), "the sheet leaves the board playable");
                    Rectangle area = GpuHudTestStage.bounds(sheet);
                    Rectangle bar = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("utility-plate"));
                    assertTrue(area.y + area.height <= bar.y + .5f, "under the utility bar");
                    assertTrue(area.x >= 0 && area.y >= 0 && area.x + area.width <= harness.width() + .5f,
                          "inside the window: " + area);
                    Rectangle dock = GpuHudTestStage.bounds(hud.stage.getRoot().findActor("command-dock"));
                    assertTrue(dock.x + dock.width <= area.x, "the dock stays clear of the sheet: " + dock);
                    assertTrue(((UiButton) hud.stage.getRoot().findActor("utility-bots")).isChecked());
                    UiTestStage.assertTexts(sheet);
                    harness.capture("hud-bot-sheet-" + size[0]).dispose();
                }

                // Vulkan takes its ground orders here, before the component update and draw.
                var guns = GpuHudFixtures.frame(frame.status(), frame.panels()
                      .withBots(snapshot(gunner(BotStatus.Artillery.NONE))));
                var aim = new Coords(6, 8);
                hud.state.fireMissionAt(BOT, aim);
                hud.updateState(guns, false, null);
                assertEquals(List.of(aim), hud.state.plannedFire.hexes());
                hud.update(guns, GpuHud.HudView.EMPTY, null, preferences);
                UiTabs tabs = hud.stage.getRoot().findActor("bot-sheet-tabs");
                tabs.select(0);
                tabs.fire(Pools.obtain(ChangeEvent.class));
                hud.updateState(guns, false, null);
                assertNull(hud.state.plannedFire, "a tab change clears the reticle before layout");
                tabs.select(2);
                tabs.fire(Pools.obtain(ChangeEvent.class));
                hud.updateState(guns, false, null);
                assertNotNull(hud.state.plannedFire);
                hud.state.toggleBot(BOT);
                hud.updateState(guns, false, null);
                assertNull(hud.state.plannedFire, "a closed sheet cannot retain a mission");
                hud.state.toggleBot(BOT);
                hud.updateState(guns, false, null);
                assertNotNull(hud.state.plannedFire);
                hud.updateState(GpuHudFixtures.frame(frame.status(), frame.panels().withBots(GpuBots.Snapshot.EMPTY)),
                      false, null);
                assertNull(hud.state.plannedFire, "lost access takes effect in the same board frame");
                assertEquals(Dialog.NONE, hud.state.dialog);
            } finally {
                hud.dispose();
                batch.dispose();
            }
        });
    }

    // ---------------------------------------------------------------- the lower-left card

    private static final int CASPAR_BOT = 9;
    private static final int FIRE_LANCE = 5;
    private static final String FIRE_ORDERS = "Route to 1206 \u00b7 2 waypoints \u00b7 Wedge \u00b7 Walk \u00b7 Escort";
    private static final GpuBots.Travel FIRE_TRAVEL = new GpuBots.Travel(FormationShape.WEDGE, 21, 2,
          FormationPace.WALK, ContactRule.TURN_AND_FIRE, GpuBotOrders.Path.COVERED);

    /**
     * Step 2 of the bot orders: a selected allied CASPAR lance fills the lower-left card (LANCE scope, its units with
     * armor, heat and state, the Orders band); a click on a unit row inspects that unit alone, whose card then names
     * its bot and lance, wears the UNIT scope and shows its own Orders band; the ✕ and Esc end the lance selection.
     */
    @Test
    void theLowerLeftCardShowsAnAlliedLanceThenOneOfItsUnits() {
        GpuHudTestStage.run(harness -> {
            SpriteBatch batch = new SpriteBatch();
            GpuBoardSource source = mock(GpuBoardSource.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.players()).thenReturn(mock(GpuPlayers.class));
            when(source.los()).thenReturn(mock(GpuLosResult.class));
            when(source.bots()).thenReturn(mock(GpuBots.class));
            when(source.botOrders()).thenReturn(mock(GpuBotOrders.class));
            GpuHud hud = new GpuHud(source, harness.theme.skin, batch, new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(alliedStatus(),
                      GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY).withBots(alliedBots()));
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                for (int[] size : List.of(new int[] { 1360, 900 }, new int[] { 1920, 1080 })) {
                    harness.size(size[0], size[1]);
                    float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
                    hud.resize(Math.round(harness.width() / density), Math.round(harness.height() / density),
                          1 / density);
                    hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                    hud.state.selectLance(CASPAR_BOT, FIRE_LANCE);
                    draw(hud, frame, preferences);
                    Table card = hud.stage.getRoot().findActor("unit-card");
                    assertTrue(card.isVisible() && card.getParent().isVisible(), "the lance takes the left card");
                    assertEquals("FIRE LANCE", text(card, "lance-card-name"));
                    assertEquals("Kurita Regulars \u00b7 allied bot \u00b7 3 units", text(card, "lance-card-subtitle"));
                    assertNotNull(card.findActor("lance-card-scope"));
                    assertEquals(FIRE_ORDERS, text(card, "lance-card-orders-line"));
                    for (int id : List.of(21, 22, 23)) {
                        assertNotNull(card.findActor("lance-card-unit-" + id), "a row per unit: " + id);
                    }
                    assertTrue(GpuHudTestStage.bounds(card).width > 0);
                    UiTestStage.assertTexts(card);
                    harness.capture("hud-lance-card-" + size[0]).dispose();

                    // A unit row inspects that unit: the lance selection ends and the unit card names its scope.
                    press(hud, card.findActor("lance-card-unit-22"));
                    draw(hud, frame, preferences);
                    assertNull(hud.state.selectedLance(), "inspecting a unit ends the lance selection");
                    assertEquals(22, hud.state.inspected);
                    assertEquals(22, hud.state.ownCardUnit(), "an allied bot unit stays on the left card");
                    assertNull(card.findActor("lance-card-name"));
                    assertNotNull(card.findActor("unit-card-scope"));
                    assertEquals("Kurita Regulars \u00b7 Fire lance \u00b7 Lt. M. Okafor 4/5",
                          text(card, "unit-card-subtitle"));
                    assertEquals("ORDERS \u00b7 FOLLOWS FIRE LANCE", text(card, "unit-card-orders-caption"));
                    assertEquals(FIRE_ORDERS, text(card, "unit-card-orders-line"));
                    Actor other = hud.stage.getRoot().findActor("other-unit-card");
                    assertTrue(other == null || !other.isVisible(), "the right card stays free");
                    harness.capture("hud-allied-unit-card-" + size[0]).dispose();

                    // The lance card's ✕ ends the selection; the own card comes back.
                    hud.state.inspected = Entity.NONE;
                    hud.state.selectLance(CASPAR_BOT, FIRE_LANCE);
                    draw(hud, frame, preferences);
                    click(card.findActor("lance-card-close"));
                    draw(hud, frame, preferences);
                    assertNull(hud.state.selectedLance());
                    assertNull(card.findActor("lance-card-name"));
                    assertNull(card.findActor("unit-card-scope"), "an own unit's card has no bot scope");
                }
            } finally {
                hud.dispose();
                batch.dispose();
            }
        });
    }

    /**
     * Step 3 of the bot orders: the dock gives orders to the selected allied CASPAR lance, all its units at once, then to
     * one of its units alone; the head names who takes the orders, the foot warns a follower about its formation, and
     * More holds the exit edges, formations and priority.
     */
    @Test
    void theDockOrdersTheSelectedLanceThenOneOfItsUnits() {
        GpuHudTestStage.run(harness -> {
            SpriteBatch batch = new SpriteBatch();
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuBotOrders orders = mock(GpuBotOrders.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.players()).thenReturn(mock(GpuPlayers.class));
            when(source.los()).thenReturn(mock(GpuLosResult.class));
            when(source.bots()).thenReturn(mock(GpuBots.class));
            when(source.botOrders()).thenReturn(orders);
            GpuHud hud = new GpuHud(source, harness.theme.skin, batch, new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(alliedStatus(),
                      GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY).withBots(alliedBots()));
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                harness.size(1360, 900);
                float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
                hud.resize(Math.round(harness.width() / density), Math.round(harness.height() / density),
                      1 / density);
                hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
                hud.state.selectLance(CASPAR_BOT, FIRE_LANCE);
                draw(hud, frame, preferences);
                Table dock = hud.stage.getRoot().findActor("command-dock");
                assertEquals("ORDERS FOR FIRE LANCE", text(dock, "dock-title"));
                assertEquals("Sent at once", text(dock, "dock-span"));
                assertEquals("", text(dock, "dock-foot"));
                assertNotNull(dock.findActor("dock-bot-hold"));
                assertNotNull(dock.findActor("dock-bot-retreat"));
                assertNull(dock.findActor("dock-bot-rejoin"), "a lance has no lance to rejoin");
                UiTestStage.assertTexts(dock);
                harness.capture("hud-dock-bot-lance").dispose();

                List<Integer> lance = List.of(21, 22, 23);
                click(dock.findActor("dock-bot-hold"));
                verify(orders).holdUnits(CASPAR_BOT, lance);
                click(dock.findActor("dock-main"));
                verify(orders).moveTo(eq(CASPAR_BOT), eq(lance), anyString());
                click(dock.findActor("dock-secondary"));
                verify(orders).addWaypoints(eq(CASPAR_BOT), eq(lance), anyString());

                // The travel row: the formation with its leader, its spacing, pace and what it does under fire, and
                // the path.
                for (String id : List.of("formation", "spacing", "pace", "underFire", "path")) {
                    assertNotNull(dock.findActor("dock-bot-travel-" + id), id);
                }
                click(dock.findActor("dock-bot-travel-pace"));
                draw(hud, frame, preferences);
                click(item(hud, "Run"));
                verify(orders).travel(CASPAR_BOT, lance, FIRE_TRAVEL.withPace(FormationPace.RUN));
                click(dock.findActor("dock-bot-travel-formation"));
                draw(hud, frame, preferences);
                click(item(hud, "Line"));
                verify(orders).travel(CASPAR_BOT, lance, FIRE_TRAVEL.withShape(FormationShape.LINE));
                click(dock.findActor("dock-bot-travel-path"));
                draw(hud, frame, preferences);
                click(item(hud, "Fastest"));
                verify(orders).path(CASPAR_BOT, lance, GpuBotOrders.Path.FASTEST);
                draw(hud, frame, preferences);

                // More: the exit edges and the route's priority.
                click(dock.findActor("dock-more"));
                draw(hud, frame, preferences);
                Actor drawer = hud.stage.getRoot().findActor("dock-more-drawer");
                assertTrue(drawer.isVisible());
                assertNotNull(hud.stage.getRoot().findActor("dock-more-dock.bot.exit.NORTH"));
                assertNotNull(hud.stage.getRoot().findActor("dock-more-dock.bot.priority.IMPERATIVE"));
                // A caption the drawer cuts shows whole in its tooltip; one it doesn't cut has none.
                UiButton imperative = hud.stage.getRoot().findActor("dock-more-dock.bot.priority.IMPERATIVE");
                assertTrue(imperative.getLabel().getWidth() < imperative.getLabel().getPrefWidth(), "cut caption");
                assertEquals(imperative.getLabel().getText().toString(), hover(imperative));
                assertEquals("", hover(hud.stage.getRoot().findActor("dock-more-dock.bot.exit.NORTH")));
                assertNull(hud.stage.getRoot().findActor("dock-more-dock.bot.formation.WEDGE"));
                draw(hud, frame, preferences);

                // One of its units alone: a follower, which may not rejoin a formation it is still in.
                hud.state.inspected = 22;
                draw(hud, frame, preferences);
                assertEquals(UiTheme.upper("Orders for " + chassis(22)), text(dock, "dock-title"));
                assertEquals("Move to takes it out of Fire lance's formation", text(dock, "dock-foot"));
                UiButton rejoin = dock.findActor("dock-bot-rejoin");
                assertNotNull(rejoin);
                assertTrue(rejoin.isDisabled(), "a follower is in its lance's formation already");
                click(dock.findActor("dock-bot-retreat"));
                verify(orders).retreatUnits(CASPAR_BOT, List.of(22));
                UiTestStage.assertTexts(dock);
                harness.capture("hud-dock-bot-unit").dispose();

                // Without a bot selection the dock goes back to the local turn.
                hud.state.inspected = Entity.NONE;
                draw(hud, frame, preferences);
                assertNull(dock.findActor("dock-bot-hold"));
            } finally {
                hud.dispose();
                batch.dispose();
            }
        });
    }

    /**
     * Step 4 of the bot orders: a click on an allied CASPAR lance's waypoint flag opens its popover, which passes or
     * holds there until turns pass, the lance forms up or a phase line, with a facing, sends each change at once, and
     * removes it; the route's last waypoint stays or leaves the board instead.
     */
    @Test
    void aWaypointFlagOpensItsPopoverWhichSendsEachChange() {
        GpuHudTestStage.run(harness -> {
            SpriteBatch batch = new SpriteBatch();
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuBotOrders orders = mock(GpuBotOrders.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.players()).thenReturn(mock(GpuPlayers.class));
            when(source.los()).thenReturn(mock(GpuLosResult.class));
            when(source.bots()).thenReturn(mock(GpuBots.class));
            when(source.botOrders()).thenReturn(orders);
            GpuHud hud = new GpuHud(source, harness.theme.skin, batch, new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                List<Integer> lance = List.of(21, 22, 23);
                Coords first = new Coords(12, 12);
                Coords last = new Coords(14, 13);
                WaypointOrder end = WaypointOrder.PASS_THROUGH.withExitBoard(true);
                GpuBots.Snapshot bots = alliedBots(List.of(
                      new GpuBots.Waypoint(CASPAR_BOT, lance, 21, "Fire lance", 0, "1", first, 0,
                            WaypointOrder.PASS_THROUGH, false),
                      new GpuBots.Waypoint(CASPAR_BOT, lance, 21, "Fire lance", 1, "2", last, 0, end, true)),
                      List.of("ALFA"));
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(alliedStatus(),
                      GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY).withBots(bots));
                GpuBoardSource.UiPreferences preferences = GpuBoardSource.UiPreferences.capture();
                assertTrue(preferences.overlays().botOrders(), "the Bot orders overlay shows the flags");
                harness.size(1360, 900);
                float density = Gdx.graphics.getBackBufferWidth() / (float) Gdx.graphics.getWidth();
                hud.resize(Math.round(harness.width() / density), Math.round(harness.height() / density),
                      1 / density);
                draw(hud, frame, preferences);

                hud.boardClick(first, Entity.NONE, Input.Buttons.LEFT, 0, 520, 300, Float.NaN);
                draw(hud, frame, preferences);
                UiPopover popover = hud.stage.getRoot().findActor("waypoint-popover");
                assertTrue(popover.isVisible());
                assertTrue(labels(popover).contains("Waypoint 1 · 1313"), labels(popover).toString());
                UiSegmented mode = popover.findActor("waypoint-mode");
                assertEquals(0, mode.getSelectedIndex(), "it passes");
                assertFalse(visible(popover, "waypoint-until"));
                assertFalse(visible(popover, "waypoint-facing"));
                UiTestStage.assertTexts(popover);
                harness.capture("hud-waypoint-pass").dispose();

                // Hold: until two turns pass, then a third, facing south-east; the lance forms up instead.
                mode.select(1);
                click(mode);
                draw(hud, frame, preferences);
                UiButton until = popover.findActor("waypoint-until");
                assertEquals("Turns pass", until.getText().toString());
                UiStepper turns = popover.findActor("waypoint-turns");
                assertEquals(GpuWaypointPopover.DEFAULT_HOLD_TURNS, turns.value());
                float width = popover.getWidth();
                float untilWidth = until.getWidth();
                click(turns.up());
                click(turns.up());
                click(turns.down());
                UiHexSides facing = popover.findActor("waypoint-facing");
                draw(hud, frame, preferences);
                assertEquals(untilWidth, until.getWidth(), "the stepper never squeezes the Until list");
                assertEquals(mode.getWidth(), until.getParent().getWidth(), "the segments fill the row");
                press(hud, facing, 2);
                draw(hud, frame, preferences);
                Label facingName = popover.findActor("waypoint-facing-name");
                assertEquals(Messages.getString("BotCommandPanel.Orders.facing.2"), facingName.getText().toString());
                press(hud, facing, UiHexSides.CENTRE);
                draw(hud, frame, preferences);
                assertEquals(Messages.getString("BotCommandPanel.Orders.facing.autoShort"),
                      facingName.getText().toString(), "the hex's centre leaves the facing to the bot");
                assertEquals(0, facing.selected());
                press(hud, facing, 2);
                draw(hud, frame, preferences);
                assertEquals(width, popover.getWidth(), "no change resizes the popover");
                UiTestStage.assertTexts(popover);
                harness.capture("hud-waypoint-hold").dispose();

                click(until);
                draw(hud, frame, preferences);
                UiPopover untilMenu = hud.stage.getRoot().findActor("waypoint-until-menu");
                assertTrue(untilMenu.isVisible());
                assertNotNull(GpuHelpMenuPlayersSmokeTest.find(untilMenu, "PL ALFA"));
                harness.capture("hud-waypoint-until").dispose();
                click(GpuHelpMenuPlayersSmokeTest.find(untilMenu, "The lance forms up"));
                draw(hud, frame, preferences);
                assertFalse(untilMenu.isVisible());
                assertEquals("The lance forms up", until.getText().toString());
                assertEquals(GpuWaypointPopover.DEFAULT_ASSEMBLE_TURNS, turns.value());

                @SuppressWarnings("unchecked")
                ArgumentCaptor<UnaryOperator<WaypointOrder>> edits = ArgumentCaptor.forClass(UnaryOperator.class);
                verify(orders, times(8)).editWaypoint(eq(lance), eq(21), eq(0), eq(first), edits.capture());
                WaypointOrder sent = WaypointOrder.PASS_THROUGH;
                for (UnaryOperator<WaypointOrder> edit : edits.getAllValues()) {
                    sent = edit.apply(sent);
                }
                assertEquals(WaypointOrder.HoldMode.ASSEMBLE, sent.getHoldMode());
                assertEquals(GpuWaypointPopover.DEFAULT_ASSEMBLE_TURNS, sent.getHoldTurns());
                assertEquals(2, sent.getFacing());

                click(popover.findActor("waypoint-remove"));
                draw(hud, frame, preferences);
                assertFalse(popover.isVisible());
                verify(orders).removeWaypoint(CASPAR_BOT, lance, 21, 0, first);

                // A drag from a flag moves its waypoint; a drag back onto its own hex moves nothing.
                GpuBots.Waypoint grabbed = hud.waypointFlag(first);
                assertNotNull(grabbed);
                assertNull(hud.waypointFlag(new Coords(3, 3)));
                // The drag carries the flag the board shows for that waypoint, and no other.
                String flagLabel = grabbed.label() + " " + grabbed.name();
                assertTrue(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, first, 0, 0, flagLabel)));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, new Coords(3, 3), 0, 0,
                      flagLabel)));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, first, 0, 0,
                      grabbed.label() + "x " + grabbed.name())));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.PLAYER_NOTE, first, 0, 0, flagLabel)));
                hud.moveWaypoint(grabbed, new Coords(10, 10));
                hud.moveWaypoint(grabbed, first);
                verify(orders).moveWaypoint(CASPAR_BOT, lance, 21, 0, first, new Coords(10, 10));
                verify(orders, times(1)).moveWaypoint(anyInt(), any(), anyInt(), anyInt(), any(), any());

                // The last waypoint leaves the board, or stays.
                hud.boardClick(last, Entity.NONE, Input.Buttons.LEFT, 0, 520, 300, Float.NaN);
                draw(hud, frame, preferences);
                assertTrue(popover.isVisible());
                UiSegmented ending = popover.findActor("waypoint-end");
                assertEquals(1, ending.getSelectedIndex());
                assertNull(popover.findActor("waypoint-mode"));
                assertFalse(visible(popover, "waypoint-facing"), "a unit leaving the board takes no facing");
                ending.select(0);
                click(ending);
                draw(hud, frame, preferences);
                assertTrue(visible(popover, "waypoint-facing"));
                verify(orders, times(9)).editWaypoint(eq(lance), eq(21), anyInt(), any(), edits.capture());
                assertFalse(edits.getValue().apply(end).isExitBoard());
                UiTestStage.assertTexts(popover);
                harness.capture("hud-waypoint-last").dispose();
                assertTrue(hud.keyDown(Input.Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0));
                draw(hud, frame, preferences);
                assertFalse(popover.isVisible(), "Esc closes it");
            } finally {
                hud.dispose();
                batch.dispose();
            }
        });
    }

    /** Presses the middle of {@code facing}'s side {@code side} (0 is north, then clockwise), or its centre. */
    private static void press(GpuHud hud, UiHexSides facing, int side) {
        List<Vector2> points = new ArrayList<>();
        for (float y = 0; y < facing.getHeight(); y += 2) {
            for (float x = 0; x < facing.getWidth(); x += 2) {
                if (facing.partAt(x, y) == side) {
                    points.add(new Vector2(x, y));
                }
            }
        }
        assertFalse(points.isEmpty(), "No side " + side);
        Vector2 point = hud.stage.stageToScreenCoordinates(facing.localToStageCoordinates(
              points.get(points.size() / 2)));
        hud.stage.touchDown((int) point.x, (int) point.y, 0, Input.Buttons.LEFT);
        hud.stage.touchUp((int) point.x, (int) point.y, 0, Input.Buttons.LEFT);
    }

    /** The texts of every label under {@code actor}. */
    private static List<String> labels(Actor actor) {
        List<String> texts = new ArrayList<>();
        if (actor instanceof Label label) {
            texts.add(label.getText().toString());
        } else if (actor instanceof com.badlogic.gdx.scenes.scene2d.Group group) {
            for (Actor child : group.getChildren()) {
                texts.addAll(labels(child));
            }
        }
        return texts;
    }

    private static String chassis(int unitId) {
        return alliedStatus().units().stream().filter(unit -> unit.id() == unitId).findFirst().orElseThrow()
              .chassis();
    }

    private static void draw(GpuHud hud, GpuBoardSource.Frame frame, GpuBoardSource.UiPreferences preferences) {
        hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
        hud.update(frame, GpuHud.HudView.EMPTY, null, preferences);
        ScreenUtils.clear(.42f, .5f, .3f, 1, true);
        hud.draw();
    }

    private static void press(GpuHud hud, Actor actor) {
        assertNotNull(actor);
        Vector2 point = hud.stage.stageToScreenCoordinates(
              actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2)));
        hud.stage.touchDown((int) point.x, (int) point.y, 0, Input.Buttons.LEFT);
        hud.stage.touchUp((int) point.x, (int) point.y, 0, Input.Buttons.LEFT);
    }

    /** The own roster's five units, and three units of the allied CASPAR bot: one hot and worn, one that moved. */
    private static GpuBattleStatus.Snapshot alliedStatus() {
        GpuBattleStatus.Snapshot fixture = GpuHudFixtures.status();
        List<GpuBattleStatus.UnitStatus> units = new ArrayList<>(fixture.units().stream()
              .filter(unit -> unit.side() == GpuBattleStatus.Side.OWN).toList());
        units.add(ally(fixture.units().get(0), 21, 0, .91, true, false));
        units.add(ally(fixture.units().get(1), 22, 11, .45, true, false));
        units.add(ally(fixture.units().get(3), 23, 3, .96, false, true));
        return new GpuBattleStatus.Snapshot(fixture.round(), fixture.phase(), fixture.myTurn(),
              fixture.localPlayerId(), fixture.actorId(), fixture.turns(), fixture.turnIndex(), units, List.of(),
              false);
    }

    private static GpuBattleStatus.UnitStatus ally(GpuBattleStatus.UnitStatus unit, int id, int heat, double armor,
          boolean pending, boolean done) {
        return new GpuBattleStatus.UnitStatus(id, GpuBattleStatus.Side.ALLY, false, unit.name(), unit.chassis(),
              unit.model(), unit.tons(), unit.weightClass(), "Fire lance", unit.pilot(), unit.gunnery(),
              unit.piloting(), armor, unit.structure(), heat, unit.heatRgb(), unit.heatCapacity(), unit.walk(),
              unit.run(), unit.jump(), done ? "Walked" : "", done ? 4 : 0, done ? 4 : 0, unit.facing(), unit.tmm(),
              false, pending, done, false, unit.damageLevel(), unit.destroyedLocations(), "",
              new Coords(unit.position().getX() - 4, unit.position().getY() + 2), 0, unit.icon(), List.of(),
              unit.weightClassIndex(), 0, CASPAR_BOT, List.of());
    }

    /** The allied CASPAR bot "Kurita Regulars" with its Fire lance of 21 (the leader), 22 and 23 on a route. */
    private static GpuBots.Snapshot alliedBots() {
        return alliedBots(List.of(), List.of());
    }

    /** {@link #alliedBots()} with the Fire lance's {@code waypoints} and the side's {@code phaseLines}. */
    private static GpuBots.Snapshot alliedBots(List<GpuBots.Waypoint> waypoints, List<String> phaseLines) {
        GpuBots.Lance fire = new GpuBots.Lance(FIRE_LANCE, "Fire lance", List.of(21, 22, 23), 21, FIRE_ORDERS,
              FIRE_TRAVEL);
        Map<Integer, GpuBots.Order> orders = Map.of(
              21, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, false, true, 1, false, true, GpuBotOrders.Path.COVERED),
              22, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, true, false, 1, false, true, GpuBotOrders.Path.COVERED),
              23, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, true, false, 1, false, true, GpuBotOrders.Path.COVERED));
        GpuBots.BotRow bot = new GpuBots.BotRow(CASPAR_BOT, "Kurita Regulars", AIType.CASPAR, 0xFF82E2CE, true, 3,
              false, behavior(), BotStatus.NONE, List.of(), List.of(), Set.of(), false, List.of(fire), orders, waypoints,
              phaseLines);
        return new GpuBots.Snapshot(List.of(bot), List.of(), Map.of());
    }

    // ---------------------------------------------------------------- fixtures

    private static GpuBots.Behavior behavior() {
        Map<Trait, Integer> traits = new EnumMap<>(Trait.class);
        traits.put(Trait.BRAVERY, 8);
        traits.put(Trait.AGGRESSION, 3);
        traits.put(Trait.SELF_PRESERVATION, 7);
        traits.put(Trait.FALL_SHAME, 5);
        traits.put(Trait.MUTUAL_SUPPORT, 5);
        return new GpuBots.Behavior(null, CombatPosture.AUTO, traits, CardinalEdge.NONE, Map.of(21, 1, 23, 3),
              Set.of(22));
    }

    private static GpuBots.BotRow row(GpuBots.Behavior behavior, BotStatus status, boolean sending) {
        List<GpuBots.Enemy> enemies = List.of(new GpuBots.Enemy(21, "Atlas AS7-D", 7, false),
              new GpuBots.Enemy(22, "Locust LCT-1V", 7, false), new GpuBots.Enemy(23, "Marauder MAD-3R", 8, false),
              new GpuBots.Enemy(24, "Turret", 8, true));
        List<GpuBots.EnemyPlayer> players = List.of(new GpuBots.EnemyPlayer(7, "Opponent", 0xFFEC9189, false),
              new GpuBots.EnemyPlayer(8, "Raider", 0xFFE3B46A, true));
        return new GpuBots.BotRow(BOT, "Princess", AIType.PRINCESS, 0xFF82E2CE, true, 4, false, behavior, status,
              enemies, players, sending ? Set.of(GpuBots.Control.HOLD) : Set.of(), false);
    }

    /** Princess with two Long Toms, standard and smoke rounds, on the board, under {@code artillery} orders. */
    private static GpuBots.BotRow gunner(BotStatus.Artillery artillery) {
        return gunner(artillery, 2);
    }

    /** A bot with {@code volley} guns. */
    private static GpuBots.BotRow gunner(BotStatus.Artillery artillery, int volley) {
        GpuBots.BotRow row = row(behavior(), BotStatus.NONE.withArtillery(artillery), false);
        GpuBots.Guns guns = new GpuBots.Guns(Collections.nCopies(volley, "Long Tom"),
              Map.of(SpecialAmmo.STANDARD, 10, SpecialAmmo.SMOKE, 4), Set.of(SpecialAmmo.STANDARD), volley, true,
              false);
        return new GpuBots.BotRow(row.id(), row.name(), row.type(), row.rgb(), row.allied(), row.units(), row.tag(),
              row.behavior(), row.status(), row.enemies(), row.enemyPlayers(), row.sending(), row.noReply(),
              row.lances(), row.orders(), row.waypoints(), row.phaseLines(), guns);
    }

    private static GpuBots.Snapshot snapshot(GpuBots.BotRow row) {
        Map<Personality, BehaviorSettings> presets = new EnumMap<>(Personality.class);
        for (Personality personality : List.of(Personality.BALANCED, Personality.CAUTIOUS, Personality.SNIPER,
              Personality.BERSERKER)) {
            presets.put(personality, new BehaviorSettings());
        }
        return new GpuBots.Snapshot(List.of(row), List.copyOf(presets.keySet()), presets);
    }

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBots.Snapshot bots) {
        return inputs(hud, bots, GpuPlayers.Snapshot.EMPTY);
    }

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBots.Snapshot bots, GpuPlayers.Snapshot players) {
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, players).withBots(bots);
        GpuBoardSource.Frame frame = new GpuBoardSource.Frame(board(), List.of(), null, List.of(), "",
              null, 0, "", null, GpuReportLog.Snapshot.EMPTY, GpuBattleStatus.Snapshot.EMPTY, panels);
        GpuHud.HudView view = new GpuHud.HudView(false, false, Map.of(), Map.of(), Map.of(), null, Entity.NONE);
        return new GpuHud.Inputs(frame, view, null, GpuBoardSource.UiPreferences.capture(),
              GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
    }

    private static String text(Table root, String name) {
        Label label = root.findActor(name);
        return label.getText().toString();
    }

    /** The text the actor's tooltip shows as the pointer enters it, or "" without one; then the pointer leaves. */
    private static String hover(Actor actor) {
        com.badlogic.gdx.scenes.scene2d.InputEvent event = new com.badlogic.gdx.scenes.scene2d.InputEvent();
        event.setType(com.badlogic.gdx.scenes.scene2d.InputEvent.Type.enter);
        event.setStage(actor.getStage());
        event.setPointer(-1);
        actor.fire(event);
        String shown = "";
        for (var listener : actor.getListeners()) {
            if (listener instanceof TextTooltip tip) {
                shown = tip.getActor().getText().toString();
                tip.hide();
            }
        }
        return shown;
    }

    private static boolean visible(Table root, String name) {
        Actor actor = root.findActor(name);
        return actor != null && actor.isVisible();
    }

    /** The open popover's item reading {@code text}. */
    private static UiButton item(GpuHud hud, String text) {
        UiButton item = GpuHelpMenuPlayersSmokeTest.find(hud.stage.getRoot().findActor("context-menu-popover"), text);
        assertNotNull(item, "No item \"" + text + "\"");
        return item;
    }

    private static void click(Actor actor) {
        assertNotNull(actor);
        ChangeEvent event = Pools.obtain(ChangeEvent.class);
        actor.fire(event);
        Pools.free(event);
    }


    /** A flat 16 x 17 board. */
    private static BoardScene board() {
        List<BoardScene.Tile> tiles = new ArrayList<>();
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 17; y++) {
                tiles.add(BoardScenes.newTile(new Coords(x, y), 0, -1, false, 0, null, List.of(), List.of()));
            }
        }
        return new BoardScene(0, 16, 17, tiles, List.of(), List.of(), -1, "MOVEMENT", List.of());
    }
}
