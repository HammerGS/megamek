/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static megamek.client.ui.toolkit.UiTestStage.texts;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntConsumer;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.util.KeyCommandBind;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import megamek.common.Report;
import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.rolls.PilotingRollData;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;

/**
 * The combat log in the right column as a player uses it: its tabs, filters, search and earlier rounds, MegaMek's
 * report keys, the artillery in flight and Copy, and its cards' review, Locate and Replay through the playback
 * history. The report entries are scripted display values, as the report log would capture them.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuLogPanelTest {
    private static final GpuBattleStatus.Snapshot MOCK = GpuHudFixtures.status();
    private static final int WARHAMMER = 2;
    private static final int MARAUDER = 3;
    private static final int PANTHER = 4;
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final Map<Integer, String> NAMES = Map.of(ATLAS, "Atlas", WARHAMMER, "Warhammer", MARAUDER,
          "Marauder", PANTHER, "Panther", TIMBER_WOLF, "Timber Wolf", KING_CRAB, "King Crab");
    private static final String ATLAS_SHOT = "Atlas → Timber Wolf";
    private static final String TIMBER_WOLF_SHOT = "Timber Wolf → Atlas";
    private static final String KING_CRAB_ROLL = "King Crab · piloting roll";
    private static final String ATLAS_ROLL = "Atlas · piloting roll";
    private static final String MARAUDER_HEAT = "Marauder · heat";
    private static final String TIMBER_WOLF_HEAT = "Timber Wolf · heat";

    /** The log under test with the HUD state, the playback history it reads and the source and menu it calls. */
    private static final class Panel {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuBoardSource source = mock(GpuBoardSource.class);
        final GpuContextMenu menu = mock(GpuContextMenu.class);
        final GpuLogPanel log;
        final Table root;
        GpuBoardSource.UiPreferences preferences = GpuHudFixtures.preferences();

        Panel(GpuHudTestStage hud, boolean strategic) {
            hud.window.clearChildren();
            when(source.strategic()).thenReturn(strategic);
            log = new GpuLogPanel(hud.kit, source, state, menu);
            root = (Table) log.actor();
            hud.window.addActor(root);
        }

        /**
         * One frame as the HUD gives it: the status through the state, then the log in the right column, below the
         * minimap and above the chat button, at most as tall as its content.
         */
        void show(GpuHudTestStage hud, GpuReportLog.Snapshot reports) {
            GpuBattleStatus.Snapshot status = new GpuBattleStatus.Snapshot(reports.round(), reports.phase(), false,
                  MOCK.localPlayerId(), Entity.NONE, MOCK.turns(), -1, MOCK.units(), List.of(), false);
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            GpuHud.Metrics metrics = GpuHud.Metrics.of(hud.width(), hud.height());
            GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
                  GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
                  GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY,
                  RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY);
            log.update(new GpuHud.Inputs(new GpuBoardSource.Frame(null, List.of(), null, List.of(), "", null, 0, "",
                  null, reports, status, panels), GpuHud.HudView.EMPTY, null, preferences, metrics, List.of()));
            float top = 90 + (metrics.lowHeight() ? 180 : 210) + 12;
            for (int pass = 0; pass < 2; pass++) {
                root.setWidth(metrics.log());
                root.validate();
                float height = Math.min(root.getPrefHeight(), hud.height() - 70 - top);
                root.setBounds(hud.width() - metrics.gap() - metrics.log(), hud.height() - top - height,
                      metrics.log(), height);
                root.validate();
            }
            hud.draw();
        }

        /** One of MegaMek's report keys, which the HUD hands the open log, and the next frame. */
        void key(GpuHudTestStage hud, GpuReportLog.Snapshot reports, KeyCommandBind bind) {
            assertTrue(log.key(Set.of(bind)), bind + " is the log's");
            show(hud, reports);
        }

        <T extends Actor> T find(String name) {
            T actor = root.findActor(name);
            assertNotNull(actor, name);
            return actor;
        }

        /** The cards of the list, in order. */
        List<UiButton> cards() {
            List<UiButton> cards = new ArrayList<>();
            for (Actor child : ((Table) this.<ScrollPane>find("log-list").getActor()).getChildren()) {
                if (child instanceof UiButton card) {
                    cards.add(card);
                }
            }
            return cards;
        }

        /** Every card's who line, which follows its numbered disc if it has one. */
        List<String> whos() {
            return cards().stream().map(UiTestStage::texts)
                  .map(card -> card.get(card.getFirst().matches("\\d+") ? 1 : 0)).toList();
        }

        /** Every text of the list: section headers, cards and the empty state. */
        List<String> list() {
            return texts(this.<ScrollPane>find("log-list").getActor());
        }

        /** The totals' numbers: hits, misses and heat alerts. */
        List<String> totals() {
            return texts(find("log-totals")).stream().filter(text -> text.matches("\\d+")).toList();
        }

        /** Whether the card at {@code index} is marked as a keyword's find: its who line in amber. */
        boolean found(int index) {
            Label who = (Label) ((Table) cards().get(index).getChildren().get(1)).getChildren().getFirst();
            return who.getStyle().fontColor.equals(UiTheme.AMBER);
        }
    }

    @Test
    void highGChecksPlayOnceDuringMovementAndEachEndPhaseControlRollGetsItsOwnCard() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            var log = new GpuReportLog();
            var fighter = GpuReportLogTest.unit(ATLAS, "Shilone SL-17");
            var pilot = new PilotingRollData(ATLAS, 2, "High-G maneuver");
            pilot.addModifier(4, "Pilot hits");
            pilot.addModifier(1, "Excess thrust");
            var lines = new ArrayList<>(GpuReportLogTest.check(-1, new Report(9320).with(fighter)
                  .add("Thrust exceeds current SI in a single hex"), new Report(9325).add(7).add("4 + 3").add(5)
                  .choose(false)));
            lines.addAll(GpuReportLogTest.check(-2, new Report(9330).with(fighter),
                  new Report(9335).add(pilot, true).add(6).choose(false)));
            log.movementChecks(lines, 1);
            var live = log.capture(List.of(), 1, GamePhase.MOVEMENT);
            var history = panel.state.history;
            play(history, List.of(), live);
            hud.size(900, 600);
            panel.show(hud, live);
            assertEquals(2, history.takeShown().size());
            assertEquals(List.of("Shilone SL-17", "Shilone SL-17"), panel.whos());
            assertTrue(panel.list().containsAll(List.of("HIGH-G MANEUVERS", "STRUCTURAL DAMAGE · −1 SI",
                  "Needed 7+ · rolled 5", "PILOT INJURY · 1 HIT", "Needed 7+ · rolled 6")), panel.list()::toString);
            assertTrue(panel.list().stream().anyMatch(line -> line.contains("Pilot hits")), panel.list()::toString);
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(ATLAS);
            var phase = new ArrayList<>(List.of(new Report(2000)));
            lines.stream().map(Report::new).forEach(phase::add);
            var movement = log.capture(List.of(phase), 1, GamePhase.MOVEMENT_REPORT);
            history.accept(List.of(), scene(), movement, unit -> false);
            history.advance(0, ignored -> true);
            assertEquals(live.psr(), movement.psr());
            assertTrue(history.takeShown().isEmpty());
            var target = new PilotingRollData(ATLAS, 4, "Base piloting skill");
            phase.addAll(List.of(new Report(5001), new Report(9310).with(fighter).add(2).add("Thrust; damage"),
                  new Report(2285).add(target.getDesc()), new Report(2290).noNL().add(1).add("Thrust"),
                  new Report(9315).add(target).add(8).choose(true), new Report(2290).noNL().add(2).add("damage"),
                  new Report(9315).add(target).add(3).choose(false)));
            var end = log.capture(List.of(phase), 1, GamePhase.END_REPORT);
            history.accept(List.of(), scene(), end, unit -> false);
            history.advance(0, ignored -> true);
            panel.show(hud, end);
            assertEquals(List.of(GamePhase.END, GamePhase.END),
                  history.takeShown().stream().map(GpuPlaybackHistory.Step::phase).toList());
            assertEquals(4, panel.cards().size());
            assertTrue(panel.list().containsAll(List.of("CONTROL ROLLS", "CONTROL ROLL PASSED", "OUT OF CONTROL",
                  "Needed 4+ · rolled 8", "Needed 4+ · rolled 3")), panel.list()::toString);
        });
    }

    @Test
    void launchChecksShowDamageAndLocateTheFighterOrTheCarrierWithoutDuplicatingThePhaseReport() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            var log = new GpuReportLog();
            var carrier = GpuReportLogTest.unit(ATLAS, "Okinawa");
            var fighter = GpuReportLogTest.unit(WARHAMMER, "Cheetah F-11");
            var lines = new ArrayList<Report>();
            lines.addAll(GpuReportLogTest.check(-1, new Report(9600).with(fighter).add("safe launch rate exceeded"),
                  new Report(9611).add(6).add("5 + 1").add(4).choose(false),
                  new Report(9609).with(fighter).add(20).add(2)));
            lines.addAll(GpuReportLogTest.check(-2, new Report(9612).with(carrier).add("bay 3, door 1"),
                  new Report(9613).add(3).add(7).choose(true)));
            log.movementChecks(lines, 1);
            var live = log.capture(List.of(), 1, GamePhase.MOVEMENT);
            play(panel.state.history, List.of(), live);
            panel.show(hud, live);
            assertEquals(List.of("Cheetah F-11", "Okinawa"), panel.whos());
            hud.size(900, 600);
            panel.show(hud, live);
            assertTrue(panel.list().containsAll(List.of("LAUNCH CHECKS", "LAUNCH · 20 DAMAGE", "Needed 6+ · rolled 4",
                  "BAY DOOR INTACT", "Needed 3+ · rolled 7")), panel.list()::toString);
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(ATLAS);
            hud.click(panel.find("log-filter-2"));
            panel.show(hud, live);
            assertEquals(List.of("Cheetah F-11"), panel.whos());
            hud.click(panel.cards().getFirst());
            panel.show(hud, live);
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(WARHAMMER);
            var phase = new ArrayList<>(List.of(new Report(2000), new Report(9380).add("Okinawa").add(1).add("bay 3")));
            lines.stream().map(Report::new).forEach(phase::add);
            var end = log.capture(List.of(phase), 1, GamePhase.MOVEMENT_REPORT);
            assertEquals(live.psr(), end.psr());
            assertEquals(2, end.entries().stream().filter(entry -> entry.kind() == GpuReportLog.Kind.LAUNCH).count());
        });
    }

    @Test
    void landingRollsAppearInSummaryOnceAndKeepTheirResultsWhenThePhaseReportArrives() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            var log = new GpuReportLog();
            var sparrowhawk = GpuReportLogTest.unit(ATLAS, "Sparrowhawk SPR-H5");
            var boeing = GpuReportLogTest.unit(WARHAMMER, "Boeing Jump Bomber");
            List<Report> failed = GpuReportLogTest.check(-1, new Report(9605).with(sparrowhawk).add("Clear terrain"),
                  new Report(9606).add(6).add("4 + 2").add(3).choose(false),
                  new Report(9609).indent().with(sparrowhawk).add(30).add(3));
            List<Report> passed = GpuReportLogTest.check(-2, new Report(9605).with(boeing).add("Clear terrain"),
                  new Report(9606).add(5).add("4 + 1").add(5).choose(true));
            List<Report> round = new ArrayList<>();
            log.capture(List.of(), 1, GamePhase.MOVEMENT);
            log.movementChecks(failed, 1);
            log.movementChecks(passed, 1);
            var live = log.capture(List.of(), 1, GamePhase.MOVEMENT);
            play(panel.state.history, List.of(), live);
            hud.size(900, 600);
            panel.show(hud, live);
            assertNull(panel.root.findActor("log-totals"), "Empty counters would crowd out the landing rolls");
            assertEquals(2, panel.state.history.takeShown().size());
            assertEquals(2, panel.cards().size());
            assertTrue(panel.list().containsAll(List.of("LANDING FAILED · 30 DAMAGE", "Needed 6+ · rolled 3",
                  "LANDED", "Needed 5+ · rolled 5")), panel.list()::toString);
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(WARHAMMER);
            ScrollPane list = panel.find("log-list");
            list.setScrollY(0);
            list.updateVisualScroll();
            hud.draw();
            UiTestStage.click(hud.stage, panel.cards().getFirst(), Buttons.LEFT);
            panel.show(hud, live);
            assertEquals(ATLAS, panel.state.history.current().unitId());
            assertEquals(1, panel.state.history.takeShown().size(), "Opening the first card reviews its check");
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(ATLAS);
            hud.click(panel.find("log-filter-2"));
            panel.show(hud, live);
            assertEquals(List.of("Sparrowhawk SPR-H5 · piloting roll"), panel.whos());

            round.add(new Report(2000));
            round.addAll(failed);
            round.add(new Report(6065).addDesc(sparrowhawk).add(10).add("NOS"));
            round.addAll(passed);
            var end = log.capture(List.of(round), 1, GamePhase.MOVEMENT_REPORT);
            assertEquals(live.psr(), end.psr());
            assertEquals(2, end.entries().size());
            assertTrue(end.entries().getFirst().text().contains("NOS"));
            panel.state.history.accept(List.of(), scene(), end, unit -> false);
            panel.state.history.advance(0, ignored -> true);
            assertTrue(panel.state.history.takeShown().isEmpty(), "The phase report does not replay either landing");
        });
    }

    @Test
    void tabsFiltersSearchAndTheRoundSelectDecideWhichCardsAreListed() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            Round round = scripted();
            GpuReportLog.Snapshot log = round.log(GamePhase.END_REPORT);
            play(panel.state.history, round.events, log);
            panel.show(hud, log);
            assertEquals(List.of(ATLAS_SHOT, TIMBER_WOLF_SHOT, KING_CRAB_ROLL, ATLAS_ROLL, MARAUDER_HEAT,
                  TIMBER_WOLF_HEAT), panel.whos(), "Summary: the groups, without the moves and other lines");
            assertEquals(List.of("2", "0", "1"), panel.totals());

            hud.click(panel.find("log-filter-1"));
            panel.show(hud, log);
            assertEquals(List.of(ATLAS_SHOT, TIMBER_WOLF_SHOT, ATLAS_ROLL, MARAUDER_HEAT), panel.whos(),
                  "My force: an own unit attacks, is attacked or rolls");
            assertEquals(List.of("1", "0", "1"), panel.totals(), "My force counts the own attacks");
            hud.click(panel.find("log-filter-2"));
            panel.show(hud, log);
            assertEquals(List.of(TIMBER_WOLF_SHOT, ATLAS_ROLL, MARAUDER_HEAT), panel.whos(),
                  "Critical: a destroyed location, a failed roll, a heat alert");
            hud.click(panel.find("log-filter-0"));

            // The search covers the card and MegaMek's own words.
            hud.click(panel.find("log-search"));
            panel.show(hud, log);
            panel.<TextField>find("log-search-field").setText("laser");
            panel.show(hud, log);
            assertEquals(List.of(ATLAS_SHOT, TIMBER_WOLF_SHOT), panel.whos());
            panel.<TextField>find("log-search-field").setText("zzz");
            panel.show(hud, log);
            assertEquals(List.of(Messages.getString("GpuBoard.hud.log.noMatch")), panel.list());
            hud.click(panel.find("log-search"));

            hud.click(panel.find("log-tab-full"));
            panel.show(hud, log);
            assertEquals(List.of("Initiative Phase", "Atlas AS7-D · movement", ATLAS_SHOT, TIMBER_WOLF_SHOT,
                  KING_CRAB_ROLL, ATLAS_ROLL, MARAUDER_HEAT, TIMBER_WOLF_HEAT), panel.whos(),
                  "Full log: every entry in report order and the moves after the movement phase");
            hud.click(panel.find("log-tab-summary"));

            // Earlier rounds: the header's select lists them, and round 3 shows its report without totals.
            List<GpuReportLog.Entry> both = new ArrayList<>(new Round(3).heat(MARAUDER, 15, true)
                  .heat(WARHAMMER, 14, true).entries);
            both.addAll(log.entries());
            GpuReportLog.Snapshot two = new GpuReportLog.Snapshot(4, GamePhase.END_REPORT, both, Map.of(),
                  log.combat(), log.psr(), log.moves(), List.of());
            panel.show(hud, two);
            hud.click(panel.find("log-round"));
            @SuppressWarnings("unchecked")
            ArgumentCaptor<List<String>> rounds = ArgumentCaptor.forClass(List.class);
            ArgumentCaptor<IntConsumer> choose = ArgumentCaptor.forClass(IntConsumer.class);
            verify(panel.menu).list(any(), rounds.capture(), eq(0), choose.capture());
            assertEquals(List.of("Round 4", "Round 3"), rounds.getValue());
            choose.getValue().accept(1);
            panel.show(hud, two);
            assertEquals(List.of("ROUND 03 · BATTLE REPORT", "Round 3"), texts(panel.find("log-header")));
            assertEquals(List.of("Marauder · heat", "Warhammer · heat"), panel.whos());
            assertNull(panel.root.findActor("log-totals"), "the report log keeps no events of earlier rounds");

            // A game before its first initiative has no round yet: the log is the first round's.
            panel = new Panel(hud, false);
            panel.show(hud, new Round(0).log(GamePhase.MOVEMENT));
            assertEquals(List.of("ROUND 01 · COMBAT LOG"), texts(panel.find("log-header")));
        });
    }

    @Test
    void theReportKeysFindAndFilterByKeywordArtilleryInFlightIsListedAndCopyTakesTheShownCards() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            Round round = scripted();
            round.inFlight.add(new RoundsInAir.Row(1, "Team 2", "OpFor", "Thumper Artillery Vehicle", "1 turn(s)",
                  "0607", "Standard", true));
            GpuReportLog.Snapshot log = round.log(GamePhase.END_REPORT);
            play(panel.state.history, round.events, log);
            panel.preferences = GpuHudFixtures.with(GpuHudFixtures.preferences(),
                  Map.of("reportKeywords", "Piloting\nlaser", "reportFilterKeywords", "Piloting\nheat"));
            panel.show(hud, log);

            // An artillery round in the air has its card after the round's; My force leaves an enemy's round out.
            assertEquals("Thumper Artillery Vehicle", panel.whos().getLast());
            hud.click(panel.find("log-filter-1"));
            panel.show(hud, log);
            assertFalse(panel.whos().contains("Thumper Artillery Vehicle"));
            hud.click(panel.find("log-filter-0"));

            // The keyword filter's key keeps the cards with the first filter keyword, its select key those with the
            // next, and the filter's key again shows every card.
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_FILTER);
            assertEquals(List.of(KING_CRAB_ROLL, ATLAS_ROLL), panel.whos());
            panel.key(hud, log, KeyCommandBind.REPORT_FILTER_KEY_SELECT_NEXT);
            assertEquals(List.of(MARAUDER_HEAT, TIMBER_WOLF_HEAT), panel.whos());
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_FILTER);
            assertEquals(7, panel.cards().size());

            // The keyword keys open the search row with the keywords, select the next keyword and step through the
            // cards that have it, forwards and back.
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_SELECT_NEXT);
            assertEquals("laser", texts(panel.find("log-keyword")).getFirst());
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_NEXT);
            assertTrue(panel.found(0) && !panel.found(1), "the first card with a laser");
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_NEXT);
            assertTrue(!panel.found(0) && panel.found(1), "then the next");
            panel.key(hud, log, KeyCommandBind.REPORT_KEY_PREV);
            assertTrue(panel.found(0) && !panel.found(1), "and back");
            assertFalse(panel.log.key(Set.of(KeyCommandBind.TOGGLE_CHAT)), "other keys are not the log's");

            // Copy puts MegaMek's report text of the shown cards on the clipboard.
            hud.click(panel.find("log-copy"));
            String copied = hud.host.clipboard;
            assertTrue(copied.startsWith("Medium Laser at Timber Wolf; needs 7, rolls 9 : hits.\n\n"), copied);
            assertTrue(copied.contains("Marauder gains 19 heat"), copied);
            assertTrue(copied.endsWith("Thumper Artillery Vehicle · 0607 · Standard · 1 turn(s)"
                  + " · OpFor\n\n"), copied);
        });
    }

    @Test
    void cardsReviewLocateAndReplayThroughTheHistoryAndWaitForThePlayback() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            Round round = scripted();
            GpuReportLog.Snapshot log = round.log(GamePhase.END_REPORT);
            GpuPlaybackHistory history = panel.state.history;
            play(history, round.events, log);
            panel.show(hud, log);

            // A card's click reviews its step. Its Locate centres the unit, and inspects it only if it is an enemy;
            // its Replay inspects the actor and replays that one event.
            hud.click(panel.cards().get(1));
            panel.show(hud, log);
            GpuPlaybackHistory.Step reviewed = history.played().get(1);
            assertEquals(reviewed, history.current());
            assertTrue(panel.cards().get(1).isChecked());
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(ATLAS);
            assertEquals(Entity.NONE, panel.state.inspected, "an own unit is only centred");
            hud.click(panel.find("log-play"));
            assertFalse(history.replaying(), "a card replays only its event, not the sequence");
            assertEquals(reviewed, history.current(), "the replayed card stays open");
            assertEquals(TIMBER_WOLF, panel.state.inspected, "the actor, not the target");

            // Another card's click stops a running replay; the current card's click collapses it.
            history.togglePaused();
            assertTrue(history.replaying());
            hud.click(panel.cards().getFirst());
            panel.show(hud, log);
            assertFalse(history.replaying());
            assertEquals(history.played().getFirst(), history.current());
            hud.click(panel.find("log-locate"));
            verify(panel.source).locateUnit(TIMBER_WOLF);
            assertEquals(TIMBER_WOLF, panel.state.inspected, "an enemy is also inspected");
            hud.click(panel.cards().getFirst());
            panel.show(hud, log);
            assertNull(history.current());
            assertFalse(panel.cards().getFirst().isChecked());
            verify(panel.source, never()).selectUnit(anyInt());

            // Attacks the playback is presenting: the one that landed is listed, the next one not yet, and the
            // totals count the presented ones only. Two units, so the playback does not fire them as one volley.
            panel = new Panel(hud, false);
            play(panel.state.history, round.events, log);
            List<BoardScene.Animation> next = List.of(
                  round.shot(PANTHER, KING_CRAB, "Medium Laser", 0, 8, 5, "Medium Laser at King Crab", false),
                  round.shot(WARHAMMER, KING_CRAB, "Medium Laser", 5, 8, 9, "Medium Laser at King Crab", false));
            GpuReportLog.Snapshot playing = round.log(GamePhase.FIRING_REPORT);
            panel.state.history.accept(next, scene(), playing, unit -> false);
            panel.state.history.advance(new UnitAttack((BoardScene.Combat) next.getFirst()).contactSeconds
                  / UnitMotion.Speed.NORMAL.rate, ignored -> true);
            panel.show(hud, playing);
            assertEquals(List.of(ATLAS_SHOT, TIMBER_WOLF_SHOT, "Panther → King Crab"), panel.whos().subList(0, 3));
            assertFalse(panel.whos().contains("Warhammer → King Crab"), "it waits for the Panther's shot");
            assertEquals(List.of("2", "1", "1"), panel.totals());
        });
    }

    @Test
    void aLongLogScrollsInItsColumnAtEveryWindowSize() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, false);
            Round round = new Round(3);
            for (int shot = 0; shot < 30; shot++) {
                round.shot(ATLAS, KING_CRAB, "Medium Laser", shot % 2 * 5, 8, 9,
                      "Medium Laser at King Crab; needs 8, rolls 9 : hits, King Crab takes 5 damage to Center Torso.",
                      false);
            }
            GpuReportLog.Snapshot log = round.log(GamePhase.END_REPORT);
            play(panel.state.history, round.events, log);
            // The tallest log: a reviewed card with its report and actions, under the open search row.
            panel.state.history.reviewTo(panel.state.history.played().get(1));
            panel.show(hud, log);
            hud.click(panel.find("log-search"));
            for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
                hud.size(size[0], size[1]);
                panel.show(hud, log);
                hud.assertLayout(panel.root);
                assertTrue(panel.<ScrollPane>find("log-list").isScrollY(), "the list scrolls at " + size[0]);
            }
        });
    }

    /** Strategic BattleForce sends its report as narrative sections, which need no tabs, filters or totals. */
    @Test
    void aStrategicReportListsItsSectionsNewestFirstWithoutTheCombatControls() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud, true);
            panel.show(hud, new Round(1).line("Movement Phase", "Scout withdraws at its home map edge.")
                  .line("End Phase", "Red routs and loses Scout.").log(GamePhase.END));
            assertEquals(List.of("END PHASE", "Red routs and loses Scout.", "MOVEMENT PHASE",
                  "Scout withdraws at its home map edge."), panel.list());
            for (String control : List.of("log-tabs", "log-filters", "log-totals")) {
                assertNull(panel.root.findActor(control), control);
            }
        });
    }

    // ------------------------------------------------------------------ the scripted rounds

    /** A round's report as it is scripted: its entries, and the shots the client animated for them. */
    private static final class Round {
        final int number;
        final List<GpuReportLog.Entry> entries = new ArrayList<>();
        final List<GpuReportLog.CombatEvent> combat = new ArrayList<>();
        final List<BoardScene.Animation> events = new ArrayList<>();
        final List<GpuReportLog.PsrItem> psr = new ArrayList<>();
        final List<GpuReportLog.MoveEvent> moves = new ArrayList<>();
        final List<RoundsInAir.Row> inFlight = new ArrayList<>();

        Round(int number) {
            this.number = number;
        }

        GpuReportLog.Snapshot log(GamePhase phase) {
            return new GpuReportLog.Snapshot(number, phase, entries, Map.of(), combat, psr, moves, inFlight);
        }

        /**
         * One shot: its event as the playback gets it, its combat event and its linked report entry, which
         * {@code critical} marks as destroying a location.
         */
        BoardScene.Combat shot(int attacker, int target, String weapon, int damage, int needed, int rolled, String text,
              boolean critical) {
            BoardScene.Combat shot = UnitPlaybackFixture.attack(UnitPlaybackFixture.unit(attacker, attacker),
                  UnitPlaybackFixture.unit(target, target), ResolvedAttack.Kind.SHOT, damage > 0);
            events.add(shot);
            combat.add(new GpuReportLog.CombatEvent(shot.result().id(), number, GamePhase.FIRING,
                  ResolvedAttack.Kind.SHOT, attacker, target, weapon, "RA", damage > 0, damage,
                  damage > 0 ? List.of(new ResolvedAttack.Impact("CT", false, damage)) : List.of(), null, 0));
            entries.add(new GpuReportLog.Entry(number, "Ranged Attack Phase", GamePhase.FIRING, "", text,
                  List.of(unit(attacker), unit(target)), "", List.of(), GpuReportLog.Kind.WEAPON, attacker, target,
                  shot.result().id(), List.of(), critical, false, needed, rolled, null, null, null, null, null,
                  critical, false));
            return shot;
        }

        /** A piloting roll, critical when it fails. */
        Round roll(int unit, int needed, int rolled, String reasons) {
            GpuReportLog.PsrItem item = new GpuReportLog.PsrItem((long) number << 32 | 50 + psr.size(), number,
                  GamePhase.FIRING, unit, needed, rolled, rolled >= needed, reasons);
            psr.add(item);
            entries.add(new GpuReportLog.Entry(number, "Ranged Attack Phase", GamePhase.FIRING, "",
                  NAMES.get(unit) + " must make a piloting skill roll (" + reasons + ").", List.of(unit(unit)), "",
                  List.of(), GpuReportLog.Kind.PSR, Entity.NONE, Entity.NONE, null, List.of(item.id()),
                  rolled < needed, false, null, null, null, null, null, null, null, false, false));
            return this;
        }

        /** A line of no kind the summary groups, under the heading of its report section. */
        Round line(String heading, String text) {
            entries.add(new GpuReportLog.Entry(number, "Initiative Phase", GamePhase.INITIATIVE, heading, text,
                  List.of(), "", List.of(), GpuReportLog.Kind.INITIATIVE, Entity.NONE, Entity.NONE, null, List.of(),
                  false, false, null, null, null, null, null, null, null, false, false));
            return this;
        }

        /** A unit's heat line; an alert is a failed heat check. */
        Round heat(int unit, int heat, boolean alert) {
            entries.add(new GpuReportLog.Entry(number, "Heat Phase", GamePhase.END, "", NAMES.get(unit) + " gains "
                  + (heat + 4) + " heat, sinks 4 heat and is now at " + heat + " heat.", List.of(unit(unit)), "",
                  List.of(), GpuReportLog.Kind.HEAT, Entity.NONE, Entity.NONE, null, List.of(), alert, alert,
                  alert ? 8 : null, alert ? 5 : null, null, null, heat, heat + 4, 4, false, false));
            return this;
        }
    }

    /**
     * Round 4: an initiative line, the Atlas's move, an own and an enemy attack, the enemy's destroying a location,
     * an enemy's passed and an own failed piloting roll, an own heat alert and an enemy's warm heat line.
     */
    private static Round scripted() {
        Round round = new Round(4).line("", "Team 1 rolls a 9.");
        round.shot(ATLAS, TIMBER_WOLF, "Medium Laser", 5, 7, 9, "Medium Laser at Timber Wolf; needs 7, rolls 9 : hits.",
              false);
        round.shot(TIMBER_WOLF, ATLAS, "ER Large Laser", 10, 6, 8,
              "ER Large Laser at Atlas; needs 6, rolls 8 : hits. LEFT ARM DESTROYED.", true);
        round.roll(KING_CRAB, 5, 9, "took 20+ damage").roll(ATLAS, 6, 4, "leg destroyed");
        round.heat(MARAUDER, 15, true).heat(TIMBER_WOLF, 4, false);
        round.moves.add(new GpuReportLog.MoveEvent(1, 4, ATLAS, "Walked", 2, 2, new Coords(13, 13),
              new Coords(13, 11), 0));
        return round;
    }

    private static GpuReportLog.Unit unit(int id) {
        return new GpuReportLog.Unit(id, NAMES.get(id));
    }

    /** Plays {@code events} through the history at once, after a first frame at the round's start. */
    private static void play(GpuPlaybackHistory history, List<BoardScene.Animation> events,
          GpuReportLog.Snapshot log) {
        history.accept(List.of(), scene(), new GpuReportLog.Snapshot(log.round(), log.phase(), List.of(), Map.of(),
              List.of(), List.of(), List.of(), List.of()), unit -> false);
        history.advance(0, ignored -> true);
        history.accept(events, scene(), log, unit -> false);
        history.skip();
        history.advance(0, ignored -> true);
    }

    /** The board the events play on: one hex, as the playback only needs the scene's board. */
    private static BoardScene scene() {
        return UnitPlaybackFixture.scene(NAMES.keySet().stream().sorted().map(id -> UnitPlaybackFixture.unit(id, id))
              .toArray(BoardScene.Unit[]::new));
    }
}
