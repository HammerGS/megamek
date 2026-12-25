/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ALLY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.CONTACT;
import static megamek.client.ui.toolkit.UiTestStage.shown;
import static megamek.client.ui.toolkit.UiTestStage.texts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;

import megamek.client.bot.AIType;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.UnitStatus;
import megamek.client.ui.clientGUI.boardview.gpu.GpuHudState.Dialog;
import megamek.client.ui.clientGUI.unitDisplay.HeatEffects;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextField;
import megamek.common.game.BotStatus;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Vector2;

/**
 * The battle HUD's views of the forces and its centred dialogs as a player uses them: the forces list with its rail,
 * the forces overview, and the Help, Menu and Players dialogs. Each stands alone with the HUD state it reads and
 * mocks of what it posts to, and in a whole HUD for its keys, the Esc chain and the modal rule.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuForcesViewsTest {
    private static final GpuBattleStatus.Snapshot MOCK = GpuHudFixtures.status();
    /** MegaMek's default key of every bind. */
    private static final GpuBoardSource.UiPreferences PREFERENCES = GpuHudFixtures.preferences();
    private static final int WARHAMMER = 2;
    private static final int MARAUDER = 3;
    private static final int PANTHER = 4;
    private static final int LOCUST = 5;
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int ENEMY_LOCUST = 10;
    /** An allied player, on the local player's team. */
    private static final int ALLIED_PLAYER = 7;
    /** The players as the players service lists them: the local player, the enemy and the ally. */
    private static final GpuPlayers.Snapshot PLAYERS = new GpuPlayers.Snapshot(List.of(
          player(GpuHudFixtures.LOCAL_PLAYER, "Player", 1, true), player(GpuHudFixtures.ENEMY_PLAYER, "Princess", 2,
                false), player(ALLIED_PLAYER, "Kurita", 1, false)));
    private static final int[][] SIZES = { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } };

    /** The forces list under test with the HUD state it reads, the units it selected and the menu it opened. */
    private static final class Forces {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuContextMenu menu = mock(GpuContextMenu.class);
        final List<Integer> selected = new ArrayList<>();
        final GpuForcesPanel panel;
        final Table root;

        Forces(GpuHudTestStage hud) {
            // The open list; theForcesRailUnfoldsUnderARestingPointerAndFoldsOnceItLeftUnlessPinned unpins it.
            state.forcesPinned = true;
            panel = new GpuForcesPanel(hud.kit, mock(GpuBoardSource.class), state, menu, selected::add);
            root = (Table) panel.actor();
            hud.window.addActor(root);
        }

        /**
         * One frame as the HUD gives it: the status through the state's focus rule, then the panel in the left column
         * between the phase header and the unit card, as wide as its rail while it is folded.
         */
        void show(GpuHudTestStage hud, GpuBoardSource.Frame frame) {
            state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
            GpuHud.Inputs inputs = inputs(hud, frame, PREFERENCES);
            panel.update(inputs);
            root.setWidth(panel.folded() ? GpuForcesPanel.RAIL_WIDTH : inputs.metrics().forces());
            float height = Math.min(root.getPrefHeight(), slot(hud));
            root.setBounds(inputs.metrics().gap(), hud.height() - 132 - height, root.getWidth(), height);
            hud.draw();
        }

        /** The height between the phase header's bottom and the unit card's top. */
        static float slot(GpuHudTestStage hud) {
            return hud.height() - 132 - 250;
        }

        <T extends Actor> T find(String name) {
            T actor = root.findActor(name);
            assertNotNull(actor, name);
            return actor;
        }

        /** The listed units, top to bottom. */
        List<Integer> units() {
            return named(root, "forces-unit-").stream().map(Integer::valueOf).toList();
        }

        /** Types into the search field, which a click opens first, and shows the frame. */
        void search(GpuHudTestStage hud, GpuBoardSource.Frame frame, String query) {
            if (root.findActor("forces-search-field") == null) {
                hud.click(find("forces-search"));
            }
            this.<TextField>find("forces-search-field").setText(query);
            show(hud, frame);
        }
    }

    /** The overview under test with the HUD state it reads, the units it selected and the source and menu it uses. */
    private static final class Overview {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuContextMenu menu = mock(GpuContextMenu.class);
        final List<Integer> selected = new ArrayList<>();
        final GpuForceOverview overview;
        final Table root;

        Overview(GpuHudTestStage hud) {
            overview = new GpuForceOverview(hud.kit, source, state, menu, selected::add);
            root = (Table) overview.actor();
            hud.window.addActor(root);
            state.overview = true;
        }

        /** One frame as the HUD gives it, the overview in its slot between the top row and the dock. */
        void show(GpuHudTestStage hud, GpuBoardSource.Frame frame) {
            state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
            GpuHud.Inputs inputs = inputs(hud, frame, PREFERENCES);
            overview.update(inputs);
            root.setBounds(inputs.metrics().gap(), 70, hud.width() - 2 * inputs.metrics().gap(), hud.height() - 160);
            hud.draw();
        }

        <T extends Actor> T find(String name) {
            T actor = root.findActor(name);
            assertNotNull(actor, name);
            return actor;
        }

        Table card(int id) {
            return find("force-overview-card-" + id);
        }

        /** The listing as the player reads it: each side ("own", "contacts"), its groups and their cards' unit ids. */
        List<String> listing() {
            return named(find("force-overview-list"), "force-overview-").stream()
                  .map(name -> name.replaceFirst("^(section|card)-", "")).toList();
        }

        /** Types into the search field and shows the frame. */
        void search(GpuHudTestStage hud, GpuBoardSource.Frame frame, String query) {
            this.<TextField>find("force-overview-search").setText(query);
            show(hud, frame);
        }
    }

    // ------------------------------------------------------------------ the forces list

    @Test
    void aSecondConditionLeavesRoomForTheSelfDestructTiming() {
        GpuHudTestStage.run(hud -> {
            Forces forces = new Forces(hud);
            forces.show(hud, frame(MOCK));
            String row = "forces-unit-" + ATLAS;
            float plain = forces.find(row).getHeight();
            int round = MOCK.round() + 1;
            var armed = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SELF_DESTRUCT, true, round, 5, 83,
                  GpuUnitConditions.blast(300), false);
            var shutdown = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SHUTDOWN, round);
            forces.show(hud, frame(units(unit -> unit.id() != ATLAS ? unit
                  : GpuHudFixtures.with(unit, Map.of("conditions", List.of(armed, shutdown))))));
            List<String> labels = texts(forces.find(row));
            assertTrue(labels.contains(UiTheme.upper(Messages.getString("GpuBoard.hud.cond.selfDestruct"))));
            assertFalse(labels.contains(UiTheme.upper(Messages.getString("GpuBoard.hud.cond.shutDown"))));
            assertTrue(labels.contains(Messages.getString("GpuBoard.hud.cond.explodes", round, 83)));
            assertEquals(plain + GpuUnitConditions.Line.HEIGHT, forces.find(row).getHeight(), 1);
        });
    }

    @Test
    void forcesRowsSelectAndOpenTheUnitMenuAndNextPendingRunsThePhasesNextUnitCommand() {
        GpuHudTestStage.run(hud -> {
            Forces forces = new Forces(hud);
            AtomicInteger nextRuns = new AtomicInteger();
            GpuBoardSource.Frame frame = frame(MOCK, next(true, nextRuns));
            forces.show(hud, frame);
            assertEquals(List.of(1, 2, 3, 4, 5), forces.units(), "the own side: the enemy is the contacts'");

            // A click hands the unit to the HUD's selection rule; a right click opens its menu and selects nothing.
            hud.click(forces.find("forces-unit-2"));
            UiTestStage.click(hud.stage, forces.find("forces-unit-3"), Buttons.RIGHT);
            assertEquals(List.of(WARHAMMER), forces.selected);
            verify(forces.menu).open(eq(unit(MARAUDER).position()), eq(MARAUDER), anyFloat(), anyFloat());

            // A status update between press and release changes the rows in place and keeps the press.
            Vector2 press = UiTestStage.move(hud.stage, forces.find("forces-unit-4"));
            hud.stage.touchDown((int) press.x, (int) press.y, 0, Buttons.LEFT);
            forces.show(hud, frame(units(unit -> unit.id() == MARAUDER ? done(unit, "Ran") : unit)));
            assertTrue(texts(forces.find("forces-unit-3")).stream().anyMatch(text -> text.startsWith("Ran")));
            hud.stage.touchUp((int) press.x, (int) press.y, 0, Buttons.LEFT);
            assertEquals(List.of(WARHAMMER, PANTHER), forces.selected);

            // While the unit sheet is open the panel is its strip, whose Next pending runs the phase's own next-unit
            // command while that is enabled.
            forces.state.recordOpen = true;
            forces.show(hud, frame);
            hud.click(forces.find("forces-strip-next"));
            assertEquals(1, nextRuns.get());
            forces.show(hud, frame(MOCK, next(false, nextRuns)));
            hud.click(forces.find("forces-strip-next"));
            assertEquals(1, nextRuns.get(), "a disabled next-unit command is not run");
        });
    }

    @Test
    void theToMoveCountTheSearchAndACollapsedFormationNarrowTheForcesList() {
        GpuHudTestStage.run(hud -> {
            Forces forces = new Forces(hud);
            // Only the Locust is still to move.
            GpuBoardSource.Frame frame = frame(GpuHudFixtures.with(units(unit -> unit.id() == LOCUST
                  ? GpuHudFixtures.with(unit, Map.of("canActNow", true)) : done(unit, "Walked")), Map.of("actorId", LOCUST)));
            forces.show(hud, frame);

            // The header's count lists only the units still to move, and all of them again.
            hud.click(forces.find("forces-pending-toggle"));
            forces.show(hud, frame);
            assertEquals(List.of(LOCUST), forces.units());
            hud.click(forces.find("forces-pending-toggle"));
            forces.show(hud, frame);
            assertEquals(List.of(1, 2, 3, 4, 5), forces.units());

            // The search field opens with the keyboard and matches the weight class too; closing it clears it.
            forces.search(hud, frame, "light");
            TextField field = forces.find("forces-search-field");
            assertSame(field, hud.stage.getKeyboardFocus());
            assertEquals(List.of(PANTHER, LOCUST), forces.units());
            forces.search(hud, frame, "war");
            assertEquals(List.of(WARHAMMER), forces.units());
            hud.click(forces.find("forces-search"));
            forces.show(hud, frame);
            assertNull(field.getStage(), "closing the search removes the field");
            assertEquals(List.of(1, 2, 3, 4, 5), forces.units(), "and its query");

            // A collapsed formation keeps its header and hides its rows.
            hud.click(forces.find("forces-group-Alpha lance"));
            forces.show(hud, frame);
            assertEquals(List.of(PANTHER, LOCUST), forces.units());
        });
    }

    @Test
    void alliesAndAlliedBotsListAfterTheOwnFormationsAndABotsLancesSelectFoldAndOpenItsSheet() {
        GpuHudTestStage.run(hud -> {
            Forces forces = new Forces(hud);
            List<UnitStatus> units = new ArrayList<>(MOCK.units());
            units.add(ally(LOCUST, 11, ALLIED_PLAYER, "Hotel lance"));
            units.add(ally(PANTHER, 12, ALLIED_PLAYER, "India lance"));
            for (int[] bot : new int[][] { { ATLAS, 21, 9 }, { WARHAMMER, 22, 9 }, { PANTHER, 23, 9 },
                  { LOCUST, 31, 10 } }) {
                units.add(ally(bot[0], bot[1], bot[2], ""));
            }
            GpuBots.Order follows = new GpuBots.Order(5, "Route", true, false, 1, false, true);
            GpuBots.Order alone = new GpuBots.Order(6, "No orders", false, false, 0, false, false);
            GpuBots.BotRow caspar = bot(9, "Regulars", AIType.CASPAR, List.of(new GpuBots.Lance(5, "Fire lance",
                  List.of(21, 22), 21, "Route"), new GpuBots.Lance(6, "Scout lance", List.of(23), -1, "No orders")),
                  Map.of(21, follows, 22, follows, 23, alone));
            GpuBots.BotRow princess = bot(10, "Davion Guards", AIType.PRINCESS, List.of(new GpuBots.Lance(7,
                  "Recon lance", List.of(31), -1, "No waypoints")), Map.of(31, alone));
            forces.state.bots(new GpuBots.Snapshot(List.of(caspar, princess), List.of(), Map.of()));
            GpuBoardSource.Frame frame = frame(GpuHudFixtures.with(MOCK, Map.of("units", units)));
            forces.show(hud, frame);

            // An allied player's units are one group whatever their formations; each allied bot heads its lances.
            assertEquals(List.of("Alpha lance", "Bravo lance", "Allies · Kurita"),
                  named(forces.root, "forces-group-"));
            assertEquals(List.of(1, 2, 3, 4, 5, 11, 12, 21, 22, 23, 31), forces.units());
            assertEquals("5", forces.<Label>find("forces-summary").getText().toString(),
                  "the header counts the local player's own units to move");

            // A click on a CASPAR lance selects it for the card; a Princess lance only folds.
            hud.click(forces.find("forces-lance-9-5"));
            hud.click(forces.find("forces-lance-10-7"));
            forces.show(hud, frame);
            assertEquals(5, forces.state.selectedLance().forceId());
            assertEquals(List.of(1, 2, 3, 4, 5, 11, 12, 21, 22, 23), forces.units());
            hud.click(forces.find("forces-lance-10-7"));
            forces.show(hud, frame);

            // The Bot button opens the bot's sheet without folding it; a click elsewhere on the header folds the bot.
            hud.click(forces.find("forces-bot-open-9"));
            forces.show(hud, frame);
            assertEquals(Dialog.BOTS, forces.state.dialog);
            assertEquals(9, forces.state.botSheetId);
            assertTrue(forces.units().contains(21));
            hud.click(forces.find("forces-bot-9"));
            forces.show(hud, frame);
            assertEquals(List.of(1, 2, 3, 4, 5, 11, 12, 31), forces.units());
            hud.click(forces.find("forces-bot-9"));

            // The search matches the group a unit is listed in: allies by their player, a bot's units by the bot's
            // and the lance's names.
            forces.search(hud, frame, "kurita");
            assertEquals(List.of(11, 12), forces.units());
            forces.search(hud, frame, "regulars");
            assertEquals(List.of(21, 22, 23), forces.units());
            forces.search(hud, frame, "scout");
            assertEquals(List.of(23), forces.units());
        });
    }

    @Test
    void theForcesRailUnfoldsUnderARestingPointerAndFoldsOnceItLeftUnlessPinned() {
        GpuHudTestStage.run(hud -> {
            Forces forces = new Forces(hud);
            forces.state.forcesPinned = false;
            GpuBoardSource.Frame frame = frame(MOCK);
            forces.show(hud, frame);
            assertTrue(forces.panel.folded(), "an unpinned panel folds to its rail");

            // The rail's rows select, as the list's do. The pointer then rests on the rail, which unfolds under it
            // after a moment.
            hud.click(forces.find("forces-unit-2"));
            assertEquals(List.of(WARHAMMER), forces.selected);
            Thread.sleep(300);
            forces.show(hud, frame);
            assertFalse(forces.panel.folded(), "the resting pointer unfolds the rail");

            // The pin keeps the list open once the pointer has left; unpinned, it folds a moment after that.
            hud.click(forces.find("forces-pin"));
            hud.move(hud.window);
            Thread.sleep(450);
            forces.show(hud, frame);
            assertFalse(forces.panel.folded(), "the pinned list stays open");
            hud.move(forces.find("forces-pin"));
            hud.click(forces.find("forces-pin"));
            hud.move(hud.window);
            Thread.sleep(450);
            forces.show(hud, frame);
            assertTrue(forces.panel.folded());
        });
    }

    // ------------------------------------------------------------------ the forces overview

    @Test
    void overviewCardsLocateAndSelectTheirUnitOpenItsMenuAndKeepAPressAcrossAStatusUpdate() {
        GpuHudTestStage.run(hud -> {
            Overview overview = new Overview(hud);
            overview.show(hud, frame(MOCK));
            // A card locates its unit and hands it to the HUD's selection rule, which selects or inspects it.
            for (int id : new int[] { ATLAS, TIMBER_WOLF, CONTACT }) {
                hud.click(overview.card(id));
                verify(overview.source).locateUnit(id);
            }
            assertEquals(List.of(ATLAS, TIMBER_WOLF, CONTACT), overview.selected);
            UiTestStage.click(hud.stage, overview.card(KING_CRAB), Buttons.RIGHT);
            verify(overview.menu).open(eq(unit(KING_CRAB).position()), eq(KING_CRAB), anyFloat(), anyFloat());
            verify(overview.source, never()).locateUnit(KING_CRAB);
            assertEquals(3, overview.selected.size(), "the unit menu opens without a selection");

            // A status update during a press keeps the card, whose contents change, so the press still clicks.
            Vector2 press = UiTestStage.move(hud.stage, overview.card(WARHAMMER));
            hud.stage.touchDown((int) press.x, (int) press.y, 0, Buttons.LEFT);
            overview.show(hud, frame(units(unit -> unit.id() == MARAUDER ? GpuHudFixtures.with(unit, Map.of("heat", 7)) : unit)));
            assertTrue(texts(overview.card(MARAUDER)).contains("7"), "the Marauder's heat");
            hud.stage.touchUp((int) press.x, (int) press.y, 0, Buttons.LEFT);
            assertEquals(WARHAMMER, overview.selected.getLast());
        });
    }

    @Test
    void theOverviewGroupsByFormationWeightOrStatusAndItsSidesAndSearchFilterTheCards() {
        GpuHudTestStage.run(hud -> {
            Overview overview = new Overview(hud);
            // The sensor contact comes first, and is still listed last.
            List<UnitStatus> contactFirst = new ArrayList<>(MOCK.units());
            contactFirst.add(0, contactFirst.remove(contactFirst.indexOf(unit(CONTACT))));
            GpuBoardSource.Frame frame = frame(GpuHudFixtures.with(MOCK, Map.of("units", contactFirst)));
            overview.show(hud, frame);
            List<String> own = List.of("own", "Alpha lance", "1", "2", "3", "Bravo lance", "4", "5");
            List<String> contacts = List.of("contacts", "Opposition lance 1", "6", "7", "8", "10", "Unidentified",
                  "9");
            assertEquals(join(own, contacts), overview.listing(), "by formation, in the order the units come");

            hud.click(overview.find("force-overview-grouping-weight"));
            overview.show(hud, frame);
            assertEquals(List.of("own", "Assault", "1", "Heavy", "2", "3", "Light", "4", "5", "contacts", "Assault",
                  "7", "8", "Heavy", "6", "Light", "10", "Unidentified", "9"), overview.listing(),
                  "by weight class, heaviest first");

            // Every status: the Atlas needs orders, the Warhammer has moved, the Marauder runs hot outside its turn,
            // the Panther is damaged, the Locust prone; the Timber Wolf is shut down, the King Crab destroyed, the
            // BattleMaster operational and the enemy Locust lightly damaged.
            hud.click(overview.find("force-overview-grouping-status"));
            overview.show(hud, frame(units(unit -> switch (unit.id()) {
                case WARHAMMER -> GpuHudFixtures.with(unit, Map.of("pending", false, "done", true));
                case MARAUDER -> GpuHudFixtures.with(unit, Map.of("pending", false, "heat", 15, "heatEffects",
                      HeatEffects.getHeatEffects(15, false, false)));
                case PANTHER -> GpuHudFixtures.with(unit, Map.of("pending", false, "damageLevel", Entity.DMG_MODERATE));
                case LOCUST -> GpuHudFixtures.with(unit, Map.of("statusWords", List.of(word("PRONE"))));
                case TIMBER_WOLF -> GpuHudFixtures.with(unit, Map.of("statusWords", List.of(word("SHUTDOWN"))));
                case KING_CRAB -> GpuHudFixtures.with(unit, Map.of("pending", false, "destroyed", true));
                case ENEMY_LOCUST -> GpuHudFixtures.with(unit, Map.of("damageLevel", Entity.DMG_LIGHT));
                default -> unit;
            })));
            assertEquals(List.of("own", "Needs orders", "1", "Running hot", "3", "Damaged", "4", "Prone", "5",
                  "Acted", "2", "contacts", "Damaged", "10", "Shut down", "6", "Operational", "8", "Unidentified", "9",
                  "Destroyed", "7"), overview.listing(), "by status, in the order of the statuses");
            hud.click(overview.find("force-overview-grouping-formation"));

            // The sides: the own and allied units, the enemies, or both.
            hud.click(overview.find("force-overview-show-mine"));
            overview.show(hud, frame);
            assertEquals(own, overview.listing());
            hud.click(overview.find("force-overview-show-contacts"));
            overview.show(hud, frame);
            assertEquals(contacts, overview.listing());
            hud.click(overview.find("force-overview-show-both"));

            // The search matches the name, model, formation and weight class, and a contact by its labels.
            overview.search(hud, frame, "Light");
            assertEquals(List.of("own", "Bravo lance", "4", "5", "contacts", "Opposition lance 1", "10"),
                  overview.listing());
            overview.search(hud, frame, "sensor");
            assertEquals(List.of("contacts", "Unidentified", "9"), overview.listing());
            overview.search(hud, frame, "zzz");
            assertEquals(List.of(), overview.listing());

            // Double blind names no enemy formation, nor does the search find one; allies go by their player, on the
            // own side.
            List<UnitStatus> units = new ArrayList<>(MOCK.units());
            units.add(ally(ATLAS, 11, ALLIED_PLAYER, "Kurita lance"));
            units.add(ally(PANTHER, 12, ALLIED_PLAYER, "Kurita lance"));
            GpuBoardSource.Frame blind = frame(GpuHudFixtures.with(MOCK, Map.of("units", units, "turnOrderHidden", true)));
            overview.search(hud, blind, "");
            assertEquals(join(own, List.of("Allies · Kurita", "11", "12", "contacts", "Unidentified", "6", "7",
                  "8", "9", "10")), overview.listing());
            overview.search(hud, blind, "opposition");
            assertEquals(List.of(), overview.listing());
            hud.click(overview.find("force-overview-show-mine"));
            overview.search(hud, blind, "kurita");
            assertEquals(List.of("own", "Allies · Kurita", "11", "12"), overview.listing());
        });
    }

    @Test
    void aLargeBattleScrollsInTheForcesListAndTheOverviewAtEveryWindowSize() {
        GpuHudTestStage.run(hud -> {
            // 100 v 100: the fixture's own units and identified enemies repeated in lances of four.
            List<UnitStatus> units = new ArrayList<>();
            for (int index = 0; index < 100; index++) {
                units.add(GpuHudFixtures.with(unit(1 + index % 5), Map.of("id", 100 + index, "formation",
                      "Lance " + (index / 4 + 1), "canActNow", index == 0)));
                units.add(GpuHudFixtures.with(unit(TIMBER_WOLF + index % 3), Map.of("id", 300 + index, "formation",
                      "Opposition " + (index / 4 + 1))));
            }
            GpuBoardSource.Frame frame = frame(GpuHudFixtures.with(MOCK, Map.of("actorId", 100, "units", units)));
            Forces forces = new Forces(hud);
            Overview overview = new Overview(hud);
            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                forces.show(hud, frame);
                overview.show(hud, frame);
                String at = " at " + size[0] + " x " + size[1];
                // The forces list's header and filter chips fit its slot, and nothing is wider than a panel.
                hud.assertLayout(forces.root);
                assertTrue(forces.root.getMinHeight() <= Forces.slot(hud), "the forces list needs "
                      + forces.root.getMinHeight() + " of " + Forces.slot(hud) + at);
                assertTrue(forces.<ScrollPane>find("forces-list").isScrollY(), "the forces list scrolls" + at);
                hud.assertLayout(overview.root);
                assertEquals(200, overview.listing().stream().filter(item -> item.matches("\\d+")).count());
                assertTrue(overview.<ScrollPane>find("force-overview-list").getMaxY() > 0,
                      "the overview scrolls" + at);
            }
        });
    }

    @Test
    void theHudsKeysOpenAndCloseTheOverviewAndEscEndsItsSearchAndItsUnitMenuBeforeItClosesIt() {
        GpuHudTestStage.run(harness -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuHud hud = hud(harness, source);
            try {
                GpuBoardSource.Frame frame = frame(MOCK);
                show(hud, frame, null);
                Group root = hud.stage.getRoot();
                Table overview = root.findActor("force-overview");
                List<Actor> covered = Stream.of("unit-card", "hint-line", "forces-panel", "minimap", "contacts-panel")
                      .map(root::<Actor>findActor).toList();
                assertTrue(!shown(overview) && covered.stream().allMatch(UiTestStage::shown));

                // The overview's key opens it over the panels, which hide; the force display's key closes it.
                assertTrue(press(hud, KeyCommandBind.UNIT_OVERVIEW, Keys.U));
                show(hud, frame, null);
                assertTrue(shown(overview) && covered.stream().noneMatch(UiTestStage::shown));
                assertTrue(press(hud, KeyCommandBind.FORCE_DISPLAY, Keys.F));
                show(hud, frame, null);
                assertTrue(!shown(overview) && covered.stream().allMatch(UiTestStage::shown));
                assertTrue(press(hud, KeyCommandBind.FORCE_DISPLAY, Keys.F));
                show(hud, frame, null);

                // While the search field has the keyboard it takes the keys; the first Esc ends its focus, the next
                // closes the overview.
                UiTestStage.click(hud.stage, overview.findActor("force-overview-search"), Buttons.LEFT);
                assertTrue(hud.isTextEditing());
                assertTrue(press(hud, KeyCommandBind.UNIT_OVERVIEW, Keys.U));
                assertTrue(hud.state.overview, "the key went to the search field");
                assertTrue(press(hud, KeyCommandBind.CANCEL, Keys.ESCAPE));
                assertFalse(hud.isTextEditing());
                assertTrue(hud.state.overview);
                assertTrue(press(hud, KeyCommandBind.CANCEL, Keys.ESCAPE));
                assertFalse(hud.state.overview);
                assertTrue(press(hud, KeyCommandBind.UNIT_OVERVIEW, Keys.U));
                show(hud, frame, null);

                // A card's right click opens the HUD's unit menu above the overview; the first Esc closes the menu.
                UiTestStage.click(hud.stage, overview.findActor("force-overview-card-" + KING_CRAB), Buttons.RIGHT);
                Actor popover = root.findActor("context-menu-popover");
                assertTrue(popover.isVisible());
                assertTrue(layer(root, popover) > layer(root, overview), "the menu's layer lies above the overview's");
                assertTrue(press(hud, KeyCommandBind.CANCEL, Keys.ESCAPE));
                assertFalse(popover.isVisible());
                assertTrue(hud.state.overview);

                // A card's click goes through the HUD's selection rule: a unit that cannot act now is inspected, the
                // acting unit ends the inspection, and MegaMek's selection is not touched.
                UiTestStage.click(hud.stage, overview.findActor("force-overview-card-" + WARHAMMER), Buttons.LEFT);
                verify(source).locateUnit(WARHAMMER);
                assertEquals(WARHAMMER, hud.state.inspected);
                UiTestStage.click(hud.stage, overview.findActor("force-overview-card-" + ATLAS), Buttons.LEFT);
                verify(source).locateUnit(ATLAS);
                assertEquals(Entity.NONE, hud.state.inspected);
                verify(source, never()).selectUnit(anyInt());
                UiTestStage.assertTexts(root);
            } finally {
                hud.dispose();
            }
        });
    }

    // ------------------------------------------------------------------ Help, Menu and Players

    @Test
    void helpListsEachCategorysCurrentKeysAndFitsEveryWindowSize() {
        GpuHudTestStage.run(hud -> {
            GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            GpuHelpDialog help = new GpuHelpDialog(hud.kit, mock(GpuBoardSource.class), state);
            Table root = (Table) help.actor();
            hud.window.addActor(root);
            state.dialog = Dialog.HELP;
            // Each bind's key reads as its command, so a key on the page names its bind.
            List<GpuBoardSource.Bind> binds = new ArrayList<>(PREFERENCES.binds().stream().map(bind ->
                  new GpuBoardSource.Bind(bind.command(), bind.keyCode(), bind.modifiers(), bind.command().cmd))
                  .toList());
            help.update(inputs(hud, frame(MOCK), GpuHudFixtures.with(PREFERENCES, Map.of("binds", binds))));
            centre(hud, root);
            assertTrue(texts(root).contains(KeyCommandBind.SCROLL_NORTH.cmd), "the camera's keys first");
            assertFalse(texts(root).contains(KeyCommandBind.MOVE_MODE_WALK.cmd));
            hud.click(button(root, Messages.getString("GpuBoard.hud.help.movement")));
            assertTrue(texts(root).contains(KeyCommandBind.MOVE_MODE_WALK.cmd), "a category shows its own keys");

            // A new key shows at once; an unbound command drops out.
            hud.click(button(root, Messages.getString("GpuBoard.hud.help.panels")));
            String overlays = Messages.getString("KeyBinds.cmdNames." + KeyCommandBind.TACTICAL_OVERLAYS.cmd);
            assertTrue(texts(root).contains(overlays));
            binds.replaceAll(bind -> bind.command() == KeyCommandBind.KEY_BINDS
                  ? new GpuBoardSource.Bind(bind.command(), bind.keyCode(), bind.modifiers(), "F12")
                  : bind.command() == KeyCommandBind.TACTICAL_OVERLAYS
                  ? new GpuBoardSource.Bind(bind.command(), 0, 0, "") : bind);
            help.update(inputs(hud, frame(MOCK), GpuHudFixtures.with(PREFERENCES, Map.of("binds", binds))));
            assertTrue(texts(root).contains("F12"));
            assertFalse(texts(root).contains(overlays));

            for (int[] size : SIZES) {
                hud.size(size[0], size[1]);
                for (String category : List.of("camera", "mouse")) {
                    centre(hud, root);
                    hud.click(button(root, Messages.getString("GpuBoard.hud.help." + category)));
                    centre(hud, root);
                    hud.assertLayout(root);
                }
            }
        });
    }

    @Test
    void theMenuWalksItsPagesByKeyboardAndItsItemsOpenTheHudsViewsOrRunTheMenuBarsActions() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            List<String> ran = new CopyOnWriteArrayList<>();
            List<BoardScene.Command> menuBar = GpuBoardFixture.menuBar(fixture, ran);
            GpuHudTestStage.run(hud -> {
                GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
                GpuMenuPanel menu = new GpuMenuPanel(hud.kit, mock(GpuBoardSource.class), state);
                Table root = (Table) menu.actor();
                hud.window.addActor(root);
                GpuHud.Inputs inputs = inputs(hud, frame(MOCK, PLAYERS, GpuBots.Snapshot.EMPTY, menuBar),
                      PREFERENCES);
                Runnable show = () -> {
                    menu.update(inputs);
                    centre(hud, root);
                };
                // A frame passes after a choice, as in the HUD: an item that closed the menu reopens it at its start.
                Runnable open = () -> {
                    show.run();
                    state.dialog = Dialog.MENU;
                    show.run();
                };
                open.run();
                List<String> first = named(root.findActor("game-menu"), "");
                assertEquals("resume", focus(hud), "the open menu takes the keyboard at Resume");

                // The keyboard: Down walks the buttons; Enter opens a page in place, its first control focused.
                String display = "GpuBoard.hud.menu.display";
                for (int row = 0; row < first.size() && !display.equals(focus(hud)); row++) {
                    hud.stage.keyDown(Keys.DOWN);
                }
                hud.stage.keyDown(Keys.ENTER);
                show.run();
                assertEquals(ClientGUI.VIEW_TURN_DETAILS_OVERLAY, focus(hud), "the page's first control");
                // A switch changes at once and the menu stays open.
                hud.click(root.findActor(ClientGUI.VIEW_TURN_DETAILS_OVERLAY));
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(ClientGUI.VIEW_TURN_DETAILS_OVERLAY), ran);
                assertEquals(Dialog.MENU, state.dialog);
                ran.clear();

                // Back (Esc in the HUD) returns to the first page at the page's button, as the Back button does.
                assertTrue(menu.back());
                show.run();
                assertEquals(first, named(root.findActor("game-menu"), ""));
                assertEquals(display, focus(hud), "the page it left is focused");
                assertFalse(menu.back(), "the first page has no way back; Esc closes the menu");
                hud.click(root.findActor("GpuBoard.hud.menu.game"));
                show.run();
                assertFalse(root.findActor("resume").ascendantsVisible(), "compact width uses one panel");
                assertTrue(((UiButton) root.findActor("GpuBoard.hud.menu.reinforce")).isDisabled());
                assertTrue(((UiButton) root.findActor(ClientGUI.BOARD_SAVE_AS)).getText().toString()
                      .equalsIgnoreCase(Messages.getString("GpuBoard.hud.menu.saveBoard")));
                hud.click(root.findActor(GpuGameMenu.BACK));
                show.run();
                assertEquals(first, named(root.findActor("game-menu"), ""));

                // A closed menu gives the keyboard back, and reopens at its first page.
                hud.click(root.findActor("GpuBoard.hud.menu.maps"));
                state.dialog = Dialog.NONE;
                menu.update(inputs);
                assertNull(hud.stage.getKeyboardFocus());
                open.run();
                assertEquals(first, named(root.findActor("game-menu"), ""));
                assertEquals("resume", focus(hud));

                // Players and Keyboard shortcuts are the HUD's own views, and run no action of the menu bar.
                hud.click(root.findActor("players"));
                assertEquals(Dialog.PLAYERS, state.dialog);
                open.run();
                hud.click(root.findActor("Lobby.menu.help"));
                show.run();
                hud.click(root.findActor("keys"));
                assertEquals(Dialog.HELP, state.dialog);
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(), ran);

                // Any other item closes the menu and runs the menu bar's own action.
                open.run();
                hud.click(root.findActor(ClientGUI.VIEW_CLIENT_SETTINGS));
                assertEquals(Dialog.NONE, state.dialog);
                SwingUtilities.invokeAndWait(() -> { });
                assertEquals(List.of(ClientGUI.VIEW_CLIENT_SETTINGS), ran);
            });
        }
    }

    @Test
    void playersListEveryPlayerAndTheOrdersRowOfABotTheLocalPlayerCommandsOpensItsSheet() {
        GpuHudTestStage.run(hud -> {
            GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
            GpuPlayersPanel panel = new GpuPlayersPanel(hud.kit, state);
            Table root = (Table) panel.actor();
            hud.window.addActor(root);
            // Two bots; only the one the local player commands is in the bots' snapshot.
            GpuPlayers.Snapshot players = new GpuPlayers.Snapshot(List.of(player(0, "GPU review", 1, true),
                  player(3, "Ally bot", 1, false), player(4, "Enemy bot", 2, false)));
            GpuBots.Snapshot bots = new GpuBots.Snapshot(List.of(bot(3, "Ally bot", AIType.PRINCESS, List.of(),
                  Map.of())), List.of(), Map.of());
            state.dialog = Dialog.PLAYERS;
            panel.update(inputs(hud, frame(MOCK, players, bots, List.of()), PREFERENCES));
            centre(hud, root);
            List<String> lines = texts(root);
            String orders = Messages.getString("GpuBoard.hud.players.botOrders");
            assertTrue(lines.containsAll(List.of("GPU review", "Ally bot", "Enemy bot")), lines.toString());
            assertEquals(1, Collections.frequency(lines, orders), "one orders row, the ally's");

            // The players are not commands: the keyboard's first row is the bot's orders, which opens its sheet.
            assertSame(root, hud.stage.getKeyboardFocus());
            hud.stage.keyDown(Keys.DOWN);
            hud.stage.keyDown(Keys.ENTER);
            assertEquals(Dialog.BOTS, state.dialog);
            assertEquals(3, state.botSheetId);
        });
    }

    @Test
    void theHudsCentredDialogsAreModalShowOneAtATimeAndCloseOnEscOrAClickOutside() {
        GpuHudTestStage.run(harness -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuHud hud = hud(harness, source);
            try {
                GpuBoardSource.Frame frame = frame(MOCK);
                show(hud, frame, null);
                Group root = hud.stage.getRoot();
                Actor players = root.findActor("players-panel");
                Actor help = root.findActor("help-dialog");
                Actor menu = root.findActor("menu-panel");
                Actor backdrop = root.findActor("dialog-backdrop");

                // The bot commands' key without a commandable bot opens Players; the key binds' key Help instead.
                assertTrue(press(hud, KeyCommandBind.BOT_COMMANDS, Keys.G));
                show(hud, frame, null);
                assertTrue(shown(players));
                assertTrue(press(hud, KeyCommandBind.KEY_BINDS, Keys.K));
                show(hud, frame, null);
                assertTrue(shown(help) && !shown(players), "one dialog at a time");

                // Modal: the camera's and the panels' keys, typed characters and the board stay behind it.
                assertTrue(hud.isModal());
                assertTrue(press(hud, KeyCommandBind.SCROLL_NORTH, Keys.W), "camera keys stay in the dialog");
                assertTrue(press(hud, KeyCommandBind.UNIT_OVERVIEW, Keys.U));
                assertFalse(hud.state.overview, "the panels' keys stay blocked");
                assertTrue(hud.keyTyped('w'));
                assertTrue(hud.hit(2, 2), "the board outside the dialog is blocked");

                // A game prompt opens over it and takes the keyboard, which the dialog gets back afterwards.
                show(hud, frame, new GpuBoardWindow.DialogRequest(91, GpuBoardWindow.DialogKind.MESSAGE, "Prompt",
                      "Over the dialog.", false, List.of("OK"), 0, -1, List.of(), List.of(), "", false, null, null,
                      null, List.of()));
                assertTrue(shown(help), "the dialog stays beneath the prompt");
                assertSame(root.findActor("modal-dialog"), hud.stage.getKeyboardFocus());
                show(hud, frame, null);
                assertSame(backdrop, hud.stage.getKeyboardFocus());

                // A click in the dialog stays in it; one outside closes it, and so does Esc.
                UiTestStage.click(hud.stage, button(help, Messages.getString("GpuBoard.hud.help.movement")),
                      Buttons.LEFT);
                assertEquals(Dialog.HELP, hud.state.dialog);
                Vector2 outside = hud.stage.stageToScreenCoordinates(new Vector2(2, 2));
                assertTrue(hud.stage.touchDown((int) outside.x, (int) outside.y, 0, Buttons.LEFT));
                hud.stage.touchUp((int) outside.x, (int) outside.y, 0, Buttons.LEFT);
                assertEquals(Dialog.NONE, hud.state.dialog);
                show(hud, frame, null);
                assertFalse(backdrop.isVisible() || hud.isModal());
                assertNull(hud.stage.getKeyboardFocus());
                hud.state.dialog = Dialog.HELP;
                show(hud, frame, null);
                assertTrue(press(hud, KeyCommandBind.CANCEL, Keys.ESCAPE));
                assertEquals(Dialog.NONE, hud.state.dialog);

                // The Menu takes the keyboard for its list; one Esc closes it with that focus.
                hud.state.toggle(Dialog.MENU);
                show(hud, frame, null);
                assertTrue(shown(menu) && hud.isModal());
                assertTrue(hud.stage.getKeyboardFocus().isDescendantOf(menu));
                assertTrue(hud.keyDown(Keys.DOWN, KeyEvent.VK_DOWN, 0), "the Menu takes the arrows");
                assertTrue(press(hud, KeyCommandBind.CANCEL, Keys.ESCAPE));
                assertEquals(Dialog.NONE, hud.state.dialog);
                assertNull(hud.stage.getKeyboardFocus(), "the closed Menu keeps no focus");
                UiTestStage.assertTexts(root);
            } finally {
                hud.dispose();
            }
        });
    }

    // ------------------------------------------------------------------ the whole HUD

    /** A HUD over {@code source} that fills the harness's window. */
    private static GpuHud hud(GpuHudTestStage harness, GpuBoardSource source) {
        when(source.record()).thenReturn(mock(GpuUnitRecord.class));
        GpuHud hud = new GpuHud(source, harness.theme.skin, new TestBatch(harness.host), new BoardCamera(),
              mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
        hud.resize(harness.width(), harness.height(), 1);
        return hud;
    }

    /** One HUD frame, drawn so that clicks find its widgets where the layout put them. */
    private static void show(GpuHud hud, GpuBoardSource.Frame frame, GpuBoardWindow.DialogRequest dialog) {
        hud.update(frame, GpuHud.HudView.EMPTY, dialog, PREFERENCES);
        hud.draw();
    }

    /** A press of the bind's default key, as the board view hands it to the HUD. */
    private static boolean press(GpuHud hud, KeyCommandBind command, int key) {
        return hud.keyDown(key, command.keyDefault, command.modifiersDefault);
    }

    /** The index among the stage root's layers of the layer that holds the actor. */
    private static int layer(Group root, Actor actor) {
        Actor node = actor;
        while (node.getParent() != root) {
            node = node.getParent();
        }
        return root.getChildren().indexOf(node);
    }

    // ------------------------------------------------------------------ reading and placing

    /** The names past {@code prefix} of the shown actors below {@code actor} that have one, in reading order. */
    private static List<String> named(Actor actor, String prefix) {
        List<String> names = new ArrayList<>();
        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                if (child.isVisible()) {
                    if (child.getName() != null && child.getName().startsWith(prefix)) {
                        names.add(child.getName().substring(prefix.length()));
                    }
                    names.addAll(named(child, prefix));
                }
            }
        }
        return names;
    }

    /** The first button with this text below {@code actor}. */
    private static UiButton button(Actor actor, String text) {
        if (actor instanceof UiButton button) {
            return button.getText().toString().equals(text) ? button : null;
        }
        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                UiButton found = button(child, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The name of the control that has the keyboard, or null. */
    private static String focus(GpuHudTestStage hud) {
        Actor focus = hud.stage.getKeyboardFocus();
        return focus == null ? null : focus.getName();
    }

    /** Places a dialog as the HUD does, centred, at most 620 wide and 140 less than the window high, and draws it. */
    private static void centre(GpuHudTestStage hud, Table dialog) {
        float width = Math.min(620, hud.width() - 40);
        for (int pass = 0; pass < 2; pass++) {
            dialog.setWidth(width);
            dialog.validate();
            float height = Math.min(dialog.getPrefHeight(), hud.height() - 140);
            dialog.setBounds((hud.width() - width) / 2, (hud.height() - height) / 2, width, height);
            dialog.validate();
        }
        hud.draw();
    }

    private static <T> List<T> join(List<T> first, List<T> second) {
        List<T> joined = new ArrayList<>(first);
        joined.addAll(second);
        return joined;
    }

    // ------------------------------------------------------------------ fixtures

    /** One frame's inputs at the window's size; the kit gets the unit images the status references. */
    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBoardSource.Frame frame,
          GpuBoardSource.UiPreferences preferences) {
        frame.status().units().stream().map(UnitStatus::icon).filter(Objects::nonNull).forEach(hud.sprites::add);
        return new GpuHud.Inputs(frame, GpuHud.HudView.EMPTY, null, preferences,
              GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
    }

    /** A frame of the status among the three players, whose scene carries the phase's commands. */
    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, BoardScene.Command... commands) {
        return frame(status, PLAYERS, GpuBots.Snapshot.EMPTY, List.of(), commands);
    }

    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, GpuPlayers.Snapshot players,
          GpuBots.Snapshot bots, List<BoardScene.Command> menuBar, BoardScene.Command... commands) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(List.of(commands));
        GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
              RulerModel.Snapshot.NONE, players).withBots(bots);
        return new GpuBoardSource.Frame(scene, List.of(), null, menuBar, "", null, 0, "", null,
              GpuReportLog.Snapshot.EMPTY, status, panels);
    }

    /** The movement display's next-unit button as the scene carries it, counting its runs. */
    private static BoardScene.Command next(boolean enabled, AtomicInteger runs) {
        return new BoardScene.Command("moveNext", "Next Unit", "", enabled, false, List.of(), runs::incrementAndGet);
    }

    /** The fixture's movement turn of the Atlas with its units changed. */
    private static GpuBattleStatus.Snapshot units(UnaryOperator<UnitStatus> change) {
        return GpuHudFixtures.with(MOCK, Map.of("units", MOCK.units().stream().map(change).toList()));
    }

    private static UnitStatus unit(int id) {
        return MOCK.units().stream().filter(unit -> unit.id() == id).findFirst().orElseThrow();
    }

    /** The unit after its move of the phase. */
    private static UnitStatus done(UnitStatus unit, String moved) {
        return GpuHudFixtures.with(unit, Map.of("canActNow", false, "pending", false, "done", true, "moved", moved));
    }

    /** A copy of a mock unit as unit {@code id} of an allied player or bot. */
    private static UnitStatus ally(int unit, int id, int owner, String formation) {
        return GpuHudFixtures.with(unit(unit), Map.of("id", id, "side", ALLY, "ownerId", owner, "formation", formation, "canActNow",
              false));
    }

    /** A board label word ({@code UnitStatusWords.statusWords} key). */
    private static UnitStatusWords.StatusWord word(String key) {
        return new UnitStatusWords.StatusWord(key, key, UnitStatusWords.Severity.WARNING);
    }

    private static GpuPlayers.PlayerRow player(int id, String name, int team, boolean local) {
        return new GpuPlayers.PlayerRow(id, name, team, 0, local, false, false, false, false, false, false, false,
              false);
    }

    /** An allied bot with its lances and its units' orders. */
    private static GpuBots.BotRow bot(int id, String name, AIType type, List<GpuBots.Lance> lances,
          Map<Integer, GpuBots.Order> orders) {
        return new GpuBots.BotRow(id, name, type, 0xFF82E2CE, true, orders.size(), false, null, BotStatus.NONE,
              List.of(), List.of(), Set.of(), false, lances, orders);
    }
}
