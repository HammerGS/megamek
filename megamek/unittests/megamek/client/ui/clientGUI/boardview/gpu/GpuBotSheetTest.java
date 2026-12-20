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

import megamek.client.bot.AIType;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.client.bot.princess.BehaviorChange.Trait;
import megamek.client.bot.princess.BehaviorSettings;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.bot.princess.CombatPosture;
import megamek.client.bot.princess.Tactic;
import megamek.client.lobby.BotSetupForm.Personality;
import megamek.client.ui.clientGUI.boardview.BoardMarker;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.gpu.GpuHudState.Dialog;
import megamek.client.ui.design.DesignTokens;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiChoice;
import megamek.client.ui.toolkit.UiFilterChip;
import megamek.client.ui.toolkit.UiHexSides;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiSegmented;
import megamek.client.ui.toolkit.UiStepper;
import megamek.client.ui.toolkit.UiTabs;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.game.BotStatus;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.WaypointOrder;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.mockito.ArgumentCaptor;

/**
 * What the HUD gives the player to command a bot. The bot sheet, placed at the window's right as GpuHud places it:
 * the Behavior and Targets pages showing what the bot reported, the commands its controls send, its pick of strategic
 * hexes on the board, the Artillery page's fire missions and the waiting state before the bot's first report. Then,
 * in the whole HUD: the sheet beside the board, an allied CASPAR lance and its units in the lower-left card and the
 * dock, and a waypoint flag's popover.
 */
class GpuBotSheetTest {
    private static final int BOT = 3;
    private static final int CASPAR_BOT = 9;
    private static final int FIRE_LANCE = 5;
    private static final List<Integer> LANCE_UNITS = List.of(21, 22, 23);
    private static final String FIRE_ORDERS = "Route to 1206 \u00b7 2 waypoints \u00b7 Wedge \u00b7 Walk \u00b7 Escort";
    private static final GpuBots.Travel FIRE_TRAVEL = new GpuBots.Travel(FormationShape.WEDGE, 21, 2,
          FormationPace.WALK, ContactRule.TURN_AND_FIRE, GpuBotOrders.Path.COVERED);
    private static final GpuBoardSource.UiPreferences PREFERENCES = GpuHudFixtures.preferences();
    /** The players' snapshot while a pick runs on the board. */
    private static final GpuPlayers.Snapshot PICKING = new GpuPlayers.Snapshot(List.of(), null,
          new GpuPlayers.Pick("Click hexes on the board", ""));

    private static final class Sheet {
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuBots bots = mock(GpuBots.class);
        final GpuBotOrders orders = mock(GpuBotOrders.class);
        final GpuPlayers players = mock(GpuPlayers.class);
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuBotSheet sheet;
        final Table root;

        Sheet(GpuHudTestStage hud) {
            hud.size(1360, 900);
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

        /** Shows the sheet's page {@code index} of the bot the snapshot reports. */
        void page(GpuHudTestStage hud, int index, GpuBots.Snapshot snapshot) {
            UiTabs tabs = root.findActor("bot-sheet-tabs");
            tabs.select(index);
            tabs.fire(new ChangeEvent());
            show(hud, snapshot);
        }
    }

    @Test
    void theSheetWaitsForTheBotsFirstReportThenSendsEachChange() {
        GpuHudTestStage.run(hud -> {
            Sheet sheet = new Sheet(hud);
            sheet.state.toggleBot(BOT);
            sheet.show(hud, snapshot(row(null, BotStatus.NONE, false)));
            verify(sheet.bots).setSheetOpen(true);
            assertTrue(visible(sheet.root, "bot-sheet-waiting"));
            assertTrue(((UiButton) sheet.root.findActor("bot-hold")).isDisabled());
            change(sheet.root.findActor("bot-hold"));
            verify(sheet.orders, never()).hold(anyInt(), anyBoolean());

            sheet.show(hud, snapshot(row(behavior(), BotStatus.NONE, false)));
            assertFalse(visible(sheet.root, "bot-sheet-waiting"));
            UiTabs tabs = sheet.root.findActor("bot-sheet-tabs");
            assertFalse(tabs.option(2).isVisible(), "Behavior and Targets only: no guns, no Artillery tab");
            assertTrue(((UiFilterChip) sheet.root.findActor("bot-tactic-stay_at_range")).isChecked(),
                  "the reported indices match Stay at Range");
            hud.draw();
            hud.assertLayout(sheet.root);
            change(sheet.root.findActor("bot-hold"));
            verify(sheet.orders).hold(BOT, true);
            change(sheet.root.findActor("bot-tactic-alpha_strike"));
            verify(sheet.orders).tactic(BOT, Tactic.ALPHA_STRIKE);
            UiSegmented retreat = sheet.root.findActor("bot-retreat");
            retreat.select(1);
            change(retreat);
            verify(sheet.orders).retreat(BOT, CardinalEdge.NEAREST);

            // A held bot offers Resume; a command on its way shows in the footer.
            BotStatus held = new BotStatus(true, Set.of(), Set.of(new Coords(4, 7)));
            sheet.show(hud, snapshot(row(behavior(), held, true)));
            assertNotNull(sheet.root.findActor("bot-resume"));
            assertTrue(visible(sheet.root, "bot-sheet-sending"));

            GpuBots.Snapshot targets = snapshot(row(behavior(), held, false));
            sheet.page(hud, 1, targets);
            hud.draw();
            hud.assertLayout(sheet.root);
            change(sheet.root.findActor("bot-priority-remove-21"));
            verify(sheet.orders).priority(BOT, 21, 0);
            change(sheet.root.findActor("bot-hex-remove-4-7"));
            verify(sheet.orders).hex(BOT, new Coords(4, 7), false);
            change(sheet.root.findActor("bot-ignored-22"));
            verify(sheet.orders).ignore(BOT, Set.of(22), false);
            change(sheet.root.findActor("bot-ignore-clear"));
            verify(sheet.orders).clearIgnored(BOT);

            // Pick on board keeps the sheet open: its pick area follows the board's pick, with Done and Cancel.
            change(sheet.root.findActor("bot-hex-pick"));
            verify(sheet.orders).pickHexes(eq(BOT), anyString());
            assertEquals(Dialog.BOTS, sheet.state.dialog, "the sheet stays open while the board picks");
            GpuPlayers.Pick pick = new GpuPlayers.Pick("Click hexes on the board", "1 hex(es) selected: 1709");
            sheet.show(hud, targets, new GpuPlayers.Snapshot(List.of(), null, pick));
            assertNull(sheet.root.findActor("bot-hex-pick"), "the pick area shows the running pick");
            assertEquals("1 hex(es) selected: 1709", text(sheet.root, "bot-hex-pick-status"));
            hud.draw();
            hud.assertLayout(sheet.root);
            change(sheet.root.findActor("bot-hex-pick-done"));
            verify(sheet.players).endPick(true);
            change(sheet.root.findActor("bot-hex-pick-cancel"));
            verify(sheet.players).endPick(false);
            sheet.show(hud, targets);
            assertEquals(Dialog.BOTS, sheet.state.dialog);
            assertEquals(1, tabs.getSelectedIndex(), "on the page it showed");
            assertNotNull(sheet.root.findActor("bot-hex-pick"), "the pick ended: Pick on board is back");

            // The bot gone, the sheet closes and stops capturing.
            sheet.show(hud, GpuBots.Snapshot.EMPTY);
            assertEquals(Dialog.NONE, sheet.state.dialog);
            sheet.show(hud, GpuBots.Snapshot.EMPTY);
            verify(sheet.bots).setSheetOpen(false);
        });
    }

    @Test
    void theArtilleryTabSetsUpAFireMissionOnTheBoardAndFiresIt() {
        GpuHudTestStage.run(hud -> {
            Sheet sheet = new Sheet(hud);
            GpuBots.Snapshot guns = snapshot(gunner(BotStatus.Artillery.NONE, 2));
            sheet.state.toggleBot(BOT);
            sheet.show(hud, guns);
            UiTabs tabs = sheet.root.findActor("bot-sheet-tabs");
            assertTrue(tabs.option(2).isVisible(), "guns: the Artillery tab shows");
            sheet.page(hud, 2, guns);
            assertTrue(((UiButton) sheet.root.findActor("bot-mission-fire")).isDisabled(), "no hexes yet");
            assertTrue(((UiButton) sheet.root.findActor("bot-counter-fire")).isDisabled(),
                  "no enemy battery has been seen");
            hud.draw();
            hud.assertLayout(sheet.root);
            change(sheet.root.findActor("bot-artillery-halt"));
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.HALT, SpecialAmmo.STANDARD, List.of());

            // A volley aims at as many hexes as its guns: each click moves the mission at once, Fire sends it.
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<Coords>> aimed = ArgumentCaptor.forClass(Consumer.class);
            change(sheet.root.findActor("bot-mission-pick"));
            verify(sheet.orders).aimFire(anyString(), aimed.capture(), any());
            sheet.show(hud, guns, PICKING);
            assertTrue(visible(sheet.root, "bot-mission-aim-done"),
                  "the aim's Done and Cancel take Pick on board's place");
            assertNull(sheet.root.findActor("bot-mission-pick"));
            aimed.getValue().accept(new Coords(5, 5));
            aimed.getValue().accept(new Coords(6, 8));
            aimed.getValue().accept(new Coords(7, 9));
            List<Coords> hexes = List.of(new Coords(6, 8), new Coords(7, 9));
            sheet.show(hud, guns, PICKING);
            assertNull(sheet.root.findActor("bot-mission-remove-5-5"), "past the volley's guns the oldest hex goes");
            assertEquals(hexes, sheet.state.plannedFire.hexes(), "the board marks the mission before it fires");
            assertEquals(List.of(1, 2), sheet.state.plannedFire.numbers());
            change(sheet.root.findActor("bot-mission-fire"));
            verify(sheet.players).endPick(true);
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.VOLLEY, SpecialAmmo.STANDARD, hexes);
            sheet.show(hud, guns);
            assertNotNull(sheet.root.findActor("bot-mission-pick"), "Fire ends the aim");

            BotStatus.Artillery firing = BotStatus.Artillery.NONE.withOrder(ArtilleryOrder.VOLLEY,
                  SpecialAmmo.STANDARD, hexes);
            guns = snapshot(gunner(firing, 2));
            sheet.show(hud, guns);
            assertTrue(visible(sheet.root, "bot-mission-firing"), "the running mission shows as firing");
            assertNull(sheet.root.findActor("bot-mission-fire"));
            assertNull(sheet.state.plannedFire, "a fired mission is marked as the bot's own");
            change(sheet.root.findActor("bot-mission-remove-6-8"));
            sheet.show(hud, guns);
            assertNotNull(sheet.root.findActor("bot-mission-fire"), "a changed mission can fire again");
            assertEquals(List.of(new Coords(7, 9)), sheet.state.plannedFire.hexes());
            sheet.page(hud, 0, guns);
            assertNull(sheet.state.plannedFire, "only the Artillery page marks it");
            sheet.page(hud, 2, guns);
            assertNotNull(sheet.state.plannedFire);

            // Shoot-and-scoot: the switch, then a hex the guns pull back to.
            UiChoice scoot = sheet.root.findActor("bot-scoot");
            scoot.setChecked(true);
            change(scoot);
            verify(sheet.orders).shootAndScoot(BOT, true);
            change(sheet.root.findActor("bot-scoot-pick"));
            verify(sheet.orders).pickScootHex(eq(BOT), anyString());
            sheet.show(hud, snapshot(gunner(firing.withScoot(true).withScootHex(new Coords(2, 3)), 2)));
            assertTrue(scoot.isChecked());
            assertNull(sheet.root.findActor("bot-mission-remove-6-8"), "a scoot report keeps the mission's changes");
            hud.draw();
            hud.assertLayout(sheet.root);
            change(sheet.root.findActor("bot-scoot-remove"));
            verify(sheet.orders).clearScootHex(BOT);
        });
    }

    @Test
    void aFireMissionFromTheBoardAimsItsOneGunAndABarrageTakesAnyNumberOfHexes() {
        GpuHudTestStage.run(hud -> {
            Sheet sheet = new Sheet(hud);
            GpuBots.Snapshot gun = snapshot(gunner(BotStatus.Artillery.NONE, 1));
            Coords hex = new Coords(9, 4);
            sheet.state.fireMissionAt(BOT, hex);
            sheet.show(hud, gun);
            sheet.show(hud, gun);
            assertEquals(2, sheet.root.<UiTabs>findActor("bot-sheet-tabs").getSelectedIndex(),
                  "Fire mission here opens the Artillery page");
            assertNull(sheet.state.fireHex, "the hex is taken once");
            assertNotNull(sheet.root.findActor("bot-mission-remove-9-4"));

            // The full volley still aims: a click moves its hex, and Cancel puts it back.
            UiButton pick = sheet.root.findActor("bot-mission-pick");
            assertFalse(pick.isDisabled(), "a full volley can still aim");
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<Coords>> aimed = ArgumentCaptor.forClass(Consumer.class);
            ArgumentCaptor<Runnable> cancelled = ArgumentCaptor.forClass(Runnable.class);
            change(pick);
            verify(sheet.orders).aimFire(anyString(), aimed.capture(), cancelled.capture());
            aimed.getValue().accept(new Coords(3, 5));
            aimed.getValue().accept(new Coords(4, 6));
            sheet.show(hud, gun, PICKING);
            assertEquals(List.of(new Coords(4, 6)), sheet.state.plannedFire.hexes(), "the hex moves with each click");
            change(sheet.root.findActor("bot-mission-aim-cancel"));
            verify(sheet.players).endPick(false);
            cancelled.getValue().run();
            sheet.show(hud, gun);
            assertNotNull(sheet.root.findActor("bot-mission-remove-9-4"), "Cancel puts the mission's hex back");
            assertNull(sheet.root.findActor("bot-mission-remove-4-6"));
            assertFalse(((UiButton) sheet.root.findActor("bot-mission-fire")).isDisabled());
            change(sheet.root.findActor("bot-mission-fire"));
            verify(sheet.orders).artillery(BOT, ArtilleryOrder.VOLLEY, SpecialAmmo.STANDARD, List.of(hex));

            change(sheet.root.findActor("bot-mission-barrage"));
            sheet.show(hud, gun);
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Consumer<List<Coords>>> picked = ArgumentCaptor.forClass(Consumer.class);
            change(sheet.root.findActor("bot-mission-pick"));
            verify(sheet.orders).pickFireHexes(anyString(), picked.capture());
            sheet.show(hud, gun, PICKING);
            assertTrue(visible(sheet.root, "bot-hex-picking"), "the mission's pick area follows the board's pick");
            picked.getValue().accept(List.of(new Coords(6, 8), new Coords(7, 9), new Coords(8, 10)));
            sheet.show(hud, gun);
            assertEquals(List.of(hex, new Coords(6, 8), new Coords(7, 9), new Coords(8, 10)),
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
            GpuHud hud = hud(harness, mock(GpuBotOrders.class));
            try {
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(1, GamePhase.MOVEMENT,
                      false, Entity.NONE, 0), GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY)
                      .withBots(snapshot(row(behavior(), BotStatus.NONE, false))));
                Group root = hud.stage.getRoot();
                for (int[] size : List.of(new int[] { 1360, 900 }, new int[] { 1920, 1080 })) {
                    harness.size(size[0], size[1]);
                    hud.resize(harness.width(), harness.height(), 1);
                    hud.update(frame, GpuHud.HudView.EMPTY, null, PREFERENCES);
                    if (hud.state.dialog != Dialog.BOTS) {
                        assertTrue(hud.keyDown(Keys.G, KeyEvent.VK_G,
                              InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK));
                    }
                    draw(hud, frame);
                    Actor sheet = root.findActor("bot-sheet");
                    assertTrue(sheet.isVisible() && sheet.getParent().isVisible(), "a single bot: the key opens it");
                    assertFalse(hud.isModal(), "the sheet leaves the board playable");
                    Rectangle area = GpuHudTestStage.bounds(sheet);
                    Rectangle bar = GpuHudTestStage.bounds(root.findActor("utility-plate"));
                    assertTrue(area.y + area.height <= bar.y + .5f, "under the utility bar");
                    assertTrue(area.x >= 0 && area.y >= 0 && area.x + area.width <= harness.width() + .5f,
                          "inside the window: " + area);
                    Rectangle dock = GpuHudTestStage.bounds(root.findActor("command-dock"));
                    assertTrue(dock.x + dock.width <= area.x, "the dock stays clear of the sheet: " + dock);
                    assertTrue(((UiButton) root.findActor("utility-bots")).isChecked());
                }

                // The board's reticle follows the sheet in the same frame, before the components update and draw.
                var guns = GpuHudFixtures.frame(frame.status(), frame.panels()
                      .withBots(snapshot(gunner(BotStatus.Artillery.NONE, 2))));
                var aim = new Coords(6, 8);
                hud.state.fireMissionAt(BOT, aim);
                hud.updateState(guns, false, null);
                assertEquals(List.of(aim), hud.state.plannedFire.hexes());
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
            }
        });
    }

    /**
     * A selected allied CASPAR lance fills the lower-left card (its units, the Orders band) and the dock, which
     * orders all its units at once; a click on a unit row inspects that unit alone, whose card then wears the bot's
     * scope with its own Orders band and whose orders the dock then gives; the card's close button ends the lance
     * selection.
     */
    @Test
    void aSelectedAlliedLanceThenOneOfItsUnitsTakesTheLeftCardAndTheDocksOrders() {
        GpuHudTestStage.run(harness -> {
            GpuBotOrders orders = mock(GpuBotOrders.class);
            GpuHud hud = hud(harness, orders);
            try {
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(alliedStatus(),
                      GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY).withBots(alliedBots(List.of(), List.of())));
                Group root = hud.stage.getRoot();
                hud.update(frame, GpuHud.HudView.EMPTY, null, PREFERENCES);
                hud.state.selectLance(CASPAR_BOT, FIRE_LANCE);
                draw(hud, frame);
                Table card = root.findActor("unit-card");
                assertTrue(card.isVisible() && card.getParent().isVisible(), "the lance takes the left card");
                assertEquals(FIRE_ORDERS, text(card, "lance-card-orders-line"));
                Table dock = root.findActor("command-dock");
                assertNull(dock.findActor("dock-bot-rejoin"), "a lance has no lance to rejoin");
                change(dock.findActor("dock-bot-hold"));
                verify(orders).holdUnits(CASPAR_BOT, LANCE_UNITS);
                change(dock.findActor("dock-main"));
                verify(orders).moveTo(eq(CASPAR_BOT), eq(LANCE_UNITS), anyString());
                change(dock.findActor("dock-secondary"));
                verify(orders).addWaypoints(eq(CASPAR_BOT), eq(LANCE_UNITS), anyString());

                // The travel row's lists, and More with the exit edges and the route's priority
                change(dock.findActor("dock-bot-travel-pace"));
                draw(hud, frame);
                change(find(root.findActor("context-menu-popover"), "Run"));
                verify(orders).travel(CASPAR_BOT, LANCE_UNITS, FIRE_TRAVEL.withPace(FormationPace.RUN));
                change(dock.findActor("dock-bot-travel-path"));
                draw(hud, frame);
                change(find(root.findActor("context-menu-popover"), "Fastest"));
                verify(orders).path(CASPAR_BOT, LANCE_UNITS, GpuBotOrders.Path.FASTEST);
                draw(hud, frame);
                change(dock.findActor("dock-more"));
                draw(hud, frame);
                assertTrue(root.findActor("dock-more-drawer").isVisible());
                assertNotNull(root.findActor("dock-more-dock.bot.exit.NORTH"));
                assertNotNull(root.findActor("dock-more-dock.bot.priority.IMPERATIVE"));

                // A unit row inspects that unit, a follower: the lance selection ends and the orders are its own
                UiTestStage.click(hud.stage, card.findActor("lance-card-unit-22"), Buttons.LEFT);
                draw(hud, frame);
                assertNull(hud.state.selectedLance(), "inspecting a unit ends the lance selection");
                assertEquals(22, hud.state.inspected);
                assertNull(card.findActor("lance-card-name"));
                assertNotNull(card.findActor("unit-card-scope"), "an allied bot unit stays on the left card");
                assertEquals("ORDERS \u00b7 FOLLOWS FIRE LANCE", text(card, "unit-card-orders-caption"));
                Actor other = root.findActor("other-unit-card");
                assertTrue(other == null || !other.isVisible(), "the right card stays free");
                assertEquals("Move to takes it out of Fire lance's formation", text(dock, "dock-foot"));
                assertTrue(dock.<UiButton>findActor("dock-bot-rejoin").isDisabled(),
                      "a follower is in its lance's formation already");
                change(dock.findActor("dock-bot-retreat"));
                verify(orders).retreatUnits(CASPAR_BOT, List.of(22));

                // The lance card's close button ends the selection: the own card and the local turn's dock are back
                hud.state.inspected = Entity.NONE;
                hud.state.selectLance(CASPAR_BOT, FIRE_LANCE);
                draw(hud, frame);
                change(card.findActor("lance-card-close"));
                draw(hud, frame);
                assertNull(hud.state.selectedLance());
                assertNull(card.findActor("lance-card-name"));
                assertNull(card.findActor("unit-card-scope"), "an own unit's card has no bot scope");
                assertNull(dock.findActor("dock-bot-hold"));
            } finally {
                hud.dispose();
            }
        });
    }

    /**
     * A click on an allied CASPAR lance's waypoint flag opens its popover, which passes or holds there until turns
     * pass, the lance forms up or a phase line, with a facing, sends each change at once, and removes it; the route's
     * last waypoint stays or leaves the board instead. A drag moves a flag's waypoint.
     */
    @Test
    void aWaypointFlagOpensItsPopoverWhichSendsEachChange() {
        GpuHudTestStage.run(harness -> {
            GpuBotOrders orders = mock(GpuBotOrders.class);
            GpuHud hud = hud(harness, orders);
            try {
                Coords first = new Coords(12, 12);
                Coords last = new Coords(14, 13);
                WaypointOrder end = WaypointOrder.PASS_THROUGH.withExitBoard(true);
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(alliedStatus(),
                      GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY).withBots(alliedBots(List.of(
                            new GpuBots.Waypoint(CASPAR_BOT, LANCE_UNITS, 21, "Fire lance", 0, "1", first, 0,
                                  WaypointOrder.PASS_THROUGH, false),
                            new GpuBots.Waypoint(CASPAR_BOT, LANCE_UNITS, 21, "Fire lance", 1, "2", last, 0, end,
                                  true)), List.of("ALFA"))));
                Group root = hud.stage.getRoot();
                draw(hud, frame);

                hud.boardClick(first, Entity.NONE, Buttons.LEFT, 0, 520, 300, Float.NaN);
                draw(hud, frame);
                UiPopover popover = root.findActor("waypoint-popover");
                assertTrue(popover.isVisible());
                UiSegmented mode = popover.findActor("waypoint-mode");
                assertEquals(0, mode.getSelectedIndex(), "it passes");
                assertFalse(visible(popover, "waypoint-until"));
                assertFalse(visible(popover, "waypoint-facing"));

                // Hold: until two turns pass, then a third, facing south-east; the lance forms up instead.
                mode.select(1);
                change(mode);
                draw(hud, frame);
                UiButton until = popover.findActor("waypoint-until");
                UiStepper turns = popover.findActor("waypoint-turns");
                float width = popover.getWidth();
                change(turns.up());
                change(turns.up());
                change(turns.down());
                UiHexSides facing = popover.findActor("waypoint-facing");
                draw(hud, frame);
                press(hud, facing, 2);
                draw(hud, frame);
                assertEquals(1 << 2, facing.selected(), "the pressed side is the facing");
                press(hud, facing, UiHexSides.CENTRE);
                draw(hud, frame);
                assertEquals(0, facing.selected(), "the hex's centre leaves the facing to the bot");
                press(hud, facing, 2);
                draw(hud, frame);
                assertEquals(width, popover.getWidth(), "no change resizes the popover");

                change(until);
                draw(hud, frame);
                UiPopover untilMenu = root.findActor("waypoint-until-menu");
                assertTrue(untilMenu.isVisible());
                assertNotNull(find(untilMenu, "PL ALFA"), "the side's phase lines are offered");
                change(find(untilMenu, "The lance forms up"));
                draw(hud, frame);
                assertFalse(untilMenu.isVisible());
                assertEquals(GpuWaypointPopover.DEFAULT_ASSEMBLE_TURNS, turns.value());

                @SuppressWarnings("unchecked")
                ArgumentCaptor<UnaryOperator<WaypointOrder>> edits = ArgumentCaptor.forClass(UnaryOperator.class);
                verify(orders, times(8)).editWaypoint(eq(LANCE_UNITS), eq(21), eq(0), eq(first), edits.capture());
                WaypointOrder sent = WaypointOrder.PASS_THROUGH;
                for (UnaryOperator<WaypointOrder> edit : edits.getAllValues()) {
                    sent = edit.apply(sent);
                }
                assertEquals(WaypointOrder.HoldMode.ASSEMBLE, sent.getHoldMode());
                assertEquals(GpuWaypointPopover.DEFAULT_ASSEMBLE_TURNS, sent.getHoldTurns());
                assertEquals(2, sent.getFacing());

                change(popover.findActor("waypoint-remove"));
                draw(hud, frame);
                assertFalse(popover.isVisible());
                verify(orders).removeWaypoint(CASPAR_BOT, LANCE_UNITS, 21, 0, first);

                // A drag carries the flag the board shows for that waypoint, and no other; one back onto its own hex
                // moves nothing.
                GpuBots.Waypoint grabbed = hud.waypointFlag(first);
                assertNull(hud.waypointFlag(new Coords(3, 3)));
                String flagLabel = grabbed.label() + " " + grabbed.name();
                assertTrue(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, first, 0, 0, flagLabel)));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, new Coords(3, 3), 0, 0,
                      flagLabel)));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.OBJECTIVE, first, 0, 0,
                      grabbed.label() + "x " + grabbed.name())));
                assertFalse(grabbed.flaggedBy(new BoardMarker(BoardMarker.Kind.PLAYER_NOTE, first, 0, 0, flagLabel)));
                hud.moveWaypoint(grabbed, new Coords(10, 10));
                hud.moveWaypoint(grabbed, first);
                verify(orders).moveWaypoint(CASPAR_BOT, LANCE_UNITS, 21, 0, first, new Coords(10, 10));
                verify(orders, times(1)).moveWaypoint(anyInt(), any(), anyInt(), anyInt(), any(), any());

                // The last waypoint leaves the board, or stays.
                hud.boardClick(last, Entity.NONE, Buttons.LEFT, 0, 520, 300, Float.NaN);
                draw(hud, frame);
                assertTrue(popover.isVisible());
                UiSegmented ending = popover.findActor("waypoint-end");
                assertEquals(1, ending.getSelectedIndex());
                assertNull(popover.findActor("waypoint-mode"));
                assertFalse(visible(popover, "waypoint-facing"), "a unit leaving the board takes no facing");
                ending.select(0);
                change(ending);
                draw(hud, frame);
                assertTrue(visible(popover, "waypoint-facing"));
                verify(orders, times(9)).editWaypoint(eq(LANCE_UNITS), eq(21), anyInt(), any(), edits.capture());
                assertFalse(edits.getValue().apply(end).isExitBoard());
                assertTrue(hud.keyDown(Keys.ESCAPE, KeyEvent.VK_ESCAPE, 0));
                draw(hud, frame);
                assertFalse(popover.isVisible(), "Esc closes it");
            } finally {
                hud.dispose();
            }
        });
    }

    // ---------------------------------------------------------------- fixtures

    /** The whole HUD in a 1360 x 900 window, over a source whose bot orders are {@code orders}. */
    private static GpuHud hud(GpuHudTestStage harness, GpuBotOrders orders) {
        GpuBoardSource source = mock(GpuBoardSource.class);
        when(source.record()).thenReturn(mock(GpuUnitRecord.class));
        when(source.players()).thenReturn(mock(GpuPlayers.class));
        when(source.los()).thenReturn(mock(GpuLosResult.class));
        when(source.bots()).thenReturn(mock(GpuBots.class));
        when(source.botOrders()).thenReturn(orders);
        harness.size(1360, 900);
        GpuHud hud = new GpuHud(source, harness.theme.skin, new TestBatch(harness.host), new BoardCamera(),
              mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
        hud.resize(harness.width(), harness.height(), 1);
        return hud;
    }

    /** A frame of the HUD, settled: what the first update changes shows in the second. */
    private static void draw(GpuHud hud, GpuBoardSource.Frame frame) {
        hud.update(frame, GpuHud.HudView.EMPTY, null, PREFERENCES);
        hud.update(frame, GpuHud.HudView.EMPTY, null, PREFERENCES);
        hud.draw();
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
        hud.stage.touchDown((int) point.x, (int) point.y, 0, Buttons.LEFT);
        hud.stage.touchUp((int) point.x, (int) point.y, 0, Buttons.LEFT);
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

    /**
     * The allied CASPAR bot "Kurita Regulars" with its Fire lance of 21 (the leader), 22 and 23 on a route with
     * {@code waypoints}, and the side's {@code phaseLines}.
     */
    private static GpuBots.Snapshot alliedBots(List<GpuBots.Waypoint> waypoints, List<String> phaseLines) {
        GpuBots.Lance fire = new GpuBots.Lance(FIRE_LANCE, "Fire lance", LANCE_UNITS, 21, FIRE_ORDERS, FIRE_TRAVEL);
        Map<Integer, GpuBots.Order> orders = Map.of(
              21, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, false, true, 1, false, true, GpuBotOrders.Path.COVERED),
              22, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, true, false, 1, false, true, GpuBotOrders.Path.COVERED),
              23, new GpuBots.Order(FIRE_LANCE, FIRE_ORDERS, true, false, 1, false, true, GpuBotOrders.Path.COVERED));
        GpuBots.BotRow bot = new GpuBots.BotRow(CASPAR_BOT, "Kurita Regulars", AIType.CASPAR, 0xFF82E2CE, true, 3,
              false, behavior(), BotStatus.NONE, List.of(), List.of(), Set.of(), false, List.of(fire), orders,
              waypoints, phaseLines);
        return new GpuBots.Snapshot(List.of(bot), List.of(), Map.of());
    }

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

    /** Princess, with the behavior she reported (null before her first report) and whether a command is on its way. */
    private static GpuBots.BotRow row(GpuBots.Behavior behavior, BotStatus status, boolean sending) {
        List<GpuBots.Enemy> enemies = List.of(new GpuBots.Enemy(21, "Atlas AS7-D", 7, false),
              new GpuBots.Enemy(22, "Locust LCT-1V", 7, false), new GpuBots.Enemy(23, "Marauder MAD-3R", 8, false),
              new GpuBots.Enemy(24, "Turret", 8, true));
        List<GpuBots.EnemyPlayer> players = List.of(new GpuBots.EnemyPlayer(7, "Opponent", 0xFFEC9189, false),
              new GpuBots.EnemyPlayer(8, "Raider", 0xFFE3B46A, true));
        return new GpuBots.BotRow(BOT, "Princess", AIType.PRINCESS, 0xFF82E2CE, true, 4, false, behavior, status,
              enemies, players, sending ? Set.of(GpuBots.Control.HOLD) : Set.of(), false);
    }

    /** Princess with {@code volley} Long Toms on the board, standard and smoke rounds, under {@code artillery}. */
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

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBots.Snapshot bots, GpuPlayers.Snapshot players) {
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, players).withBots(bots);
        return new GpuHud.Inputs(GpuHudFixtures.frame(GpuBattleStatus.Snapshot.EMPTY, panels), GpuHud.HudView.EMPTY,
              null, PREFERENCES, GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
    }

    private static String text(Group root, String name) {
        Label label = root.findActor(name);
        return label.getText().toString();
    }

    private static boolean visible(Group root, String name) {
        Actor actor = root.findActor(name);
        return actor != null && actor.isVisible();
    }

    /** The first button reading {@code text} under {@code actor}, or null. */
    private static UiButton find(Actor actor, String text) {
        if (actor instanceof UiButton item) {
            return item.getText().toString().equalsIgnoreCase(text) ? item : null;
        }
        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                UiButton found = find(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The control's change, as a click or a pick on it fires: the sheet's pages scroll, so most are out of view. */
    private static void change(Actor actor) {
        assertNotNull(actor);
        actor.fire(new ChangeEvent());
    }
}
