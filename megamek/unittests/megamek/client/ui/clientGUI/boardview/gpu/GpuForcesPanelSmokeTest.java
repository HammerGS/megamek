/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ALLY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ENEMY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.OWN;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.field;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.badlogic.gdx.graphics.Pixmap;
import megamek.client.bot.AIType;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.bot.princess.CombatPosture;
import megamek.client.lobby.BotSetupForm.Personality;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.UnitStatus;
import megamek.client.ui.clientGUI.unitDisplay.HeatEffects;
import megamek.client.ui.gdx.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Button;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Rectangle;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextField;
import megamek.client.ui.widgets.Vector2;
import megamek.common.ResolvedAttack;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The forces list (G2) in the component harness: its list beside the hud-v3 shots 01-04, 08-10, 14 and 15, its layout
 * at the three window sizes, its rail, and what its rows, search, collapse and the strip's Next pending do.
 */
@Tag("on-demand")
class GpuForcesPanelSmokeTest {
    private static final GpuBattleStatus.Snapshot MOCK = GpuHudFixtures.status();
    private static final List<String> LANCES = List.of("Alpha", "Bravo", "Charlie", "Delta", "Echo", "Foxtrot", "Golf",
          "Hotel", "India", "Juliet", "Kilo", "Lima", "Mike", "November", "Oscar", "Papa", "Quebec", "Romeo", "Sierra",
          "Tango", "Uniform", "Victor", "Whiskey", "X-ray", "Yankee");
    /** The prototype's panel heights around the forces at 1920 x 1080: the phase header with its ribbon, the card. */
    private static final float HEADER = 100;
    private static final float CARD = 222;
    /** The player id of an allied player, on the local player's team. */
    private static final int ALLIED_PLAYER = 7;
    /** The open row's tag of the unit the local player acts with. */
    private static final String NOW = UiTheme.upper(Messages.getString("GpuBoard.hud.forces.now"));

    /** A panel under test with the HUD state it reads, the units it selected and the menu it opened. */
    private static final class Panel {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final List<Integer> selected = new ArrayList<>();
        final GpuContextMenu menu = mock(GpuContextMenu.class);
        final GpuForcesPanel forces;
        final Table root;

        Panel(GpuHudTestStage hud) {
            // The open list, which these checks read; railFoldsTheListUntilItIsPinned unpins it.
            state.forcesPinned = true;
            forces = new GpuForcesPanel(hud.kit, mock(GpuBoardSource.class), state, menu, selected::add);
            root = (Table) forces.actor();
            hud.window.addActor(root);
        }

        /**
         * One frame of the HUD: the board view feeds the playback history, which presents the report's attacks (none
         * of their events waits), then the status goes through the state's focus rule, then the panel.
         */
        void update(GpuHudTestStage hud, GpuBoardSource.Frame frame) {
            state.history.accept(frame.timeline(), frame.scene(), frame.reports(), unit -> false);
            state.history.advance(0, ignored -> true);
            state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
            frame.status().units().stream().map(UnitStatus::icon).forEach(hud.sprites::add);
            forces.update(new GpuHud.Inputs(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences(),
                  GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
        }

        /** Lays the panel out as its slot does: the given width, its content height up to {@code bottom}, y down. */
        void place(GpuHudTestStage hud, float x, float top, float width, float bottom) {
            root.setWidth(width);
            float height = Math.min(root.getPrefHeight(), bottom - top);
            root.setBounds(x, hud.height() - top - height, width, height);
            root.validate();
        }

        <T extends Actor> T find(String name) {
            return root.findActor(name);
        }

        /** A part of the unit's row, by its field. */
        <T> T part(int id, String name) {
            Actor row = find("forces-unit-" + id);
            assertNotNull(row, "row of unit " + id);
            return field(row, name);
        }

        /** The second line's right part of the unit's row: what keeps it from acting, its move, or its MP. */
        String detail(int id) {
            return this.<Label>part(id, "detail").getText().toString();
        }

        /** The unit's heat label. */
        Label heat(int id) {
            return part(id, "heat");
        }

        /** The row's card highlight: 0 none, 1 the selected focus, 2 an inspected unit. */
        int highlight(int id) {
            return this.<Integer>part(id, "highlight");
        }

        /** Whether the unit's row carries the Now tag of the unit acting. */
        boolean now(int id) {
            return GpuBoardTestUi.texts(find("forces-unit-" + id)).contains(NOW);
        }

        /** The header's count: the units still to act, else the force. */
        String summary() {
            return this.<Label>find("forces-summary").getText().toString();
        }
    }

    @Test
    void aRowTellsTheUnitsConditionsOnALineOfItsOwn() {
        GpuHudTestStage.run(hud -> {
            Panel panel = fresh(hud);
            int atlas = GpuHudFixtures.ATLAS;
            GpuUnitConditions.Condition selfDestruct = new GpuUnitConditions.Condition(
                  GpuUnitConditions.Kind.SELF_DESTRUCT, true, MOCK.round() + 1, 5, 72,
                  GpuUnitConditions.blast(300), false);
            GpuUnitConditions.Condition shutdown = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SHUTDOWN,
                  MOCK.round() + 1);
            panel.update(hud, frame(status(GamePhase.MOVEMENT, false, Entity.NONE, -1, MOCK.units())));
            panel.place(hud, 20, 132, 300, 1080 - 20);
            float plain = panel.<Actor>find("forces-unit-" + atlas).getHeight();
            show(hud, panel, frame(status(GamePhase.MOVEMENT, false, Entity.NONE, -1, own(unit -> unit.id() != atlas
                  ? unit : GpuHudFixtures.with(unit, Map.of("conditions", List.of(selfDestruct, shutdown)))))));
            hud.assertLayout(panel.root);
            hud.capture("forces-conditions").dispose();
            List<String> texts = GpuBoardTestUi.texts(panel.find("forces-unit-" + atlas));
            assertTrue(texts.contains(UiTheme.upper(Messages.getString("GpuBoard.hud.cond.selfDestruct"))), texts::toString);
            assertFalse(texts.contains(UiTheme.upper(Messages.getString("GpuBoard.hud.cond.shutDown"))),
                  "the second condition is an icon, leaving the timing its room");
            assertTrue(texts.contains(Messages.getString("GpuBoard.hud.cond.explodes", MOCK.round() + 1, 72)),
                  texts::toString);
            assertEquals(plain + GpuUnitConditions.Line.HEIGHT,
                  panel.<Actor>find("forces-unit-" + atlas).getHeight(), 1, "the row grows by the line");
        });
    }

    @Test
    void listBesideTheMock() {
        GpuHudTestStage.run(hud -> {
            Panel panel = fresh(hud);
            // Shot 01: the initiative phase, no unit acts; the header has no ribbon yet (bottom 104).
            panel.update(hud, frame(status(GamePhase.INITIATIVE, false, Entity.NONE, -1,
                  own(unit -> copy(unit, unit.id(), unit.formation(), false, false, false, "", 0)))));
            panel.place(hud, 20, 116, 300, 1080 - 20);
            assertEquals(mp(unit(MOCK, 1)), panel.detail(1));
            assertEquals("4", panel.heat(2).getText().toString());
            assertEquals("5", panel.summary(), "Nothing is pending: the header counts the force");
            shoot(hud, panel, "forces-01-initiative", "01-initiative.jpg", 20, 116);

            // Shot 02: the local movement turn with the Atlas acting.
            BoardScene.Command moveNext = next(true, () -> { });
            panel = fresh(hud);
            panel.update(hud, frame(MOCK, moveNext));
            panel.place(hud, 20, 132, 300, 1080 - 20 - CARD - 12);
            assertTrue(panel.now(1), "The Atlas acts now");
            assertFalse(panel.now(2));
            assertEquals(1, panel.highlight(1), "The acting row is selected");
            assertEquals("5", panel.summary(), "Five units to move");
            shoot(hud, panel, "forces-02-movement", "02-movement-fire-preview.jpg", 20, 132);

            // Shot 03: the Panther acts.
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.MOVEMENT, true, 4, 0,
                  own(unit -> copy(unit, unit.id(), unit.formation(), unit.id() == 4, true, false, "", 0))), moveNext));
            panel.place(hud, 20, 132, 300, 1080 - 20 - CARD - 12);
            assertTrue(panel.now(4), "The Panther acts now");
            assertFalse(panel.now(1));
            shoot(hud, panel, "forces-03-waypoint", "03-waypoint-route.jpg", 20, 132);

            // Shot 04: the opponent's turn after the Atlas walked; the Warhammer is up next.
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.MOVEMENT, false, Entity.NONE, 1, own(unit -> unit.id() == 1
                  ? copy(unit, 1, unit.formation(), false, false, true, "Walked", 2)
                  : copy(unit, unit.id(), unit.formation(), false, true, false, "", 0))), next(false, () -> { })));
            panel.place(hud, 20, 132, 300, 1080 - 20 - CARD - 12);
            assertTrue(panel.detail(1).startsWith("Walked"), panel.detail(1));
            assertFalse(panel.now(2), "Outside the local turn no unit acts now");
            assertEquals("4", panel.summary());
            shoot(hud, panel, "forces-04-opponent", "04-opponent-turn.jpg", 20, 132);

            // Shot 08: the weapon playback; the rows show the round's moves.
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.FIRING_REPORT, false, Entity.NONE, -1,
                  own(GpuForcesPanelSmokeTest::played)), GpuFireOrders.Snapshot.EMPTY,
                  reports(GamePhase.FIRING_REPORT, attacks(1, 4, 2)), List.of()));
            panel.place(hud, 20, 116, 300, 1080 - 20);
            assertTrue(panel.detail(1).startsWith("Walked"), panel.detail(1));
            assertEquals(mp(unit(MOCK, 2)), panel.detail(2), "The Warhammer held its position");
            assertTrue(panel.detail(3).startsWith("Ran"), panel.detail(3));
            shoot(hud, panel, "forces-08-playback", "08-weapon-playback.jpg", 20, 116);

            // Shot 09: the local physical turn; the Atlas and the Panther have physical turns left.
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.PHYSICAL, true, 1, 0, own(unit -> {
                UnitStatus round = played(unit);
                return copy(round, unit.id(), unit.formation(), unit.id() == 1, unit.id() == 1 || unit.id() == 4,
                      false, round.moved(), round.mpUsed());
            })), next(true, () -> { })));
            panel.place(hud, 20, 116, 300, 1080 - 20);
            assertTrue(panel.now(1));
            assertFalse(panel.now(4));
            assertEquals("2", panel.summary(), "Two units to act");
            shoot(hud, panel, "forces-09-physical", "09-physical-attacks.jpg", 20, 116);

            // Shot 10: the round report adds the heat; a Mek whose heat has effects is hotter than amber.
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.END_REPORT, false, Entity.NONE, -1, own(unit -> heat(
                  played(unit), switch (unit.id()) {
                      case 1, 4 -> 4;
                      case 2 -> 6;
                      case 3 -> 15;
                      default -> 0;
                  }))), GpuFireOrders.Snapshot.EMPTY, reports(GamePhase.END_REPORT, Stream.of(attacks(1, 5, 2),
                  attacks(2, 2, 1), attacks(3, 5, 1), attacks(4, 2, 2)).flatMap(List::stream).toList()), List.of()));
            panel.place(hud, 20, 116, 300, 1080 - 20);
            assertEquals("4", panel.heat(1).getText().toString());
            assertEquals("15", panel.heat(3).getText().toString());
            assertNotEquals(UiTheme.AMBER, panel.heat(3).getColor(), "Heat 15 has effects");
            assertEquals(UiTheme.AMBER, panel.heat(1).getColor(), "Heat 4 has no effects");
            assertTrue(panel.detail(5).startsWith("Walked"), panel.detail(5));
            shoot(hud, panel, "forces-10-report", "10-round-report.jpg", 20, 116);

            // Shot 14: 100 v 100; the list scrolls below the tenth lance, and the force has its filter chips.
            panel = fresh(hud);
            panel.update(hud, frame(large(), moveNext));
            panel.place(hud, 20, 132, 300, 1080 - 20 - CARD - 12);
            assertEquals("100", panel.summary());
            assertNotNull(panel.find("forces-chips"), "More than a company gets the filter chips");
            assertTrue(panel.<ScrollPane>find("forces-list").isScrollY(), "The list scrolls");
            shoot(hud, panel, "forces-14-large", "14-large-battle-100v100.jpg", 20, 132);

            // Shot 15 at 1280 x 720: the firing phase with drafts; the list scrolls after three rows.
            hud.size(1280, 720);
            panel = fresh(hud);
            panel.update(hud, frame(status(GamePhase.FIRING, true, 1, 0, own(unit -> switch (unit.id()) {
                case 1 -> copy(unit, 1, unit.formation(), true, true, false, "Walked", 2);
                case 3 -> copy(unit, 3, unit.formation(), false, true, false, "Ran", 5);
                default -> copy(unit, unit.id(), unit.formation(), false, true, false, "", 0);
            })), fire(1, 5), GpuReportLog.Snapshot.EMPTY, List.of(next(true, () -> { }))));
            GpuHud.Metrics compact = GpuHud.Metrics.of(1280, 720);
            panel.place(hud, compact.gap(), 108, compact.forces(), 478 - 12);
            assertTrue(panel.now(1));
            assertTrue(panel.detail(1).startsWith("Walked"), panel.detail(1));
            assertTrue(panel.detail(3).startsWith("Ran"), panel.detail(3));
            shoot(hud, panel, "forces-15-compact", "15-compact-1280x720.jpg", 16, 108);
        });
    }

    @Test
    void layoutStaysInItsSlotAtTheThreeWindowSizes() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
                hud.size(size[0], size[1]);
                GpuHud.Metrics metrics = GpuHud.Metrics.of(size[0], size[1]);
                float card = metrics.lowHeight() ? 226 : CARD;
                // The slot between the phase header and the unit card, y down; the panel is placed inside it.
                float top = metrics.gap() + HEADER + 12;
                float bottom = size[1] - metrics.gap() - card - 12;
                // y up, as the stage: the utility row at the right.
                Rectangle utilities = new Rectangle(size[0] - metrics.gap() - 420, size[1] - 18 - 56, 420, 56);
                panel.update(hud, frame(large(), next(true, () -> { })));
                panel.place(hud, metrics.gap(), top, metrics.forces(), bottom);
                hud.draw();
                hud.capture("forces-layout-list-" + size[0] + "x" + size[1]).dispose();
                hud.assertLayout(panel.root, utilities);
                // The header and the filter chips fit the slot, so nothing is drawn over the header or the card.
                assertTrue(panel.root.getMinHeight() <= bottom - top, "The panel needs "
                      + panel.root.getMinHeight() + " of the " + (bottom - top) + " units at " + size[0]);
                assertTrue(panel.<ScrollPane>find("forces-list").isScrollY(), "100 units scroll at " + size[0]);
            }
        });
    }

    @Test
    void railFoldsTheListUntilItIsPinned() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            panel.state.forcesPinned = false;
            GpuBoardSource.Frame frame = frame(MOCK, next(true, () -> { }));
            rail(hud, panel, frame);

            // Folded: the rail draws the same rows narrow, under the count of the units still to act.
            assertTrue(panel.forces.folded(), "An unpinned panel folds");
            assertTrue(GpuBoardTestUi.shown(panel.find("forces-rail-head")));
            assertEquals(List.of(1, 2, 3, 4, 5), listed(panel, "forces-unit-"));
            assertTrue(GpuBoardTestUi.texts(panel.find("forces-rail-head")).contains("5"));

            // Its rows select, as the list's do.
            click(hud, panel.find("forces-unit-2"), Buttons.LEFT);
            assertEquals(List.of(2), panel.selected);

            // The pointer resting on the rail unfolds it, so a row stays under the pointer; it folds once it left. The stage
            // fires enter and exit as it acts, so each move takes a frame before the delay starts.
            Vector2 over = centre(hud, panel.find("forces-unit-3"));
            hud.stage.mouseMoved((int) over.x, (int) over.y);
            rail(hud, panel, frame);
            assertTrue(panel.forces.folded(), "A passing pointer leaves the rail folded");
            sleep(300);
            rail(hud, panel, frame);
            assertFalse(panel.forces.folded(), "The resting pointer unfolds the rail");
            hud.stage.mouseMoved(hud.width() - 10, hud.height() / 2);
            rail(hud, panel, frame);
            assertFalse(panel.forces.folded(), "The list stays open a moment after the pointer left");
            sleep(450);
            rail(hud, panel, frame);
            assertTrue(panel.forces.folded(), "The list folds after the pointer left");

            // The pin on the unfolded list keeps it open, and unpins it again.
            hud.stage.mouseMoved((int) over.x, (int) over.y);
            rail(hud, panel, frame);
            sleep(300);
            rail(hud, panel, frame);
            assertFalse(panel.forces.folded());
            click(hud, panel.find("forces-pin"), Buttons.LEFT);
            assertTrue(panel.state.forcesPinned);
            hud.stage.mouseMoved(hud.width() - 10, hud.height() / 2);
            show(hud, panel, frame);
            sleep(450);
            show(hud, panel, frame);
            assertFalse(panel.forces.folded(), "The pinned list stays open");
            click(hud, panel.find("forces-pin"), Buttons.LEFT);
            assertFalse(panel.state.forcesPinned);
        });
    }

    /** One frame at the left column's place as the rail, {@link GpuForcesPanel#RAIL_WIDTH} wide. */
    private static void rail(GpuHudTestStage hud, Panel panel, GpuBoardSource.Frame frame) {
        panel.update(hud, frame);
        panel.place(hud, 20, 132, panel.forces.folded() ? GpuForcesPanel.RAIL_WIDTH : 300, 1080 - 20);
        hud.draw();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void rowsAndNextPendingUseTheHudsCommands() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            AtomicInteger nextRuns = new AtomicInteger();
            GpuBoardSource.Frame frame = frame(MOCK, next(true, nextRuns::incrementAndGet));
            show(hud, panel, frame);

            // A left click hands the unit to the HUD's selection rule; a right click opens its menu (C7, C13).
            click(hud, panel.find("forces-unit-2"), Buttons.LEFT);
            assertEquals(List.of(2), panel.selected);
            click(hud, panel.find("forces-unit-3"), Buttons.RIGHT);
            assertEquals(List.of(2), panel.selected, "A right click selects nothing");
            verify(panel.menu).open(eq(unit(MOCK, 3).position()), eq(3), anyFloat(), anyFloat());

            // A status update between press and release changes the rows in place and keeps the press.
            Vector2 press = centre(hud, panel.find("forces-unit-4"));
            hud.stage.touchDown((int) press.x, (int) press.y, 0, Buttons.LEFT);
            show(hud, panel, frame(status(GamePhase.MOVEMENT, true, 1, 0, own(unit -> unit.id() == 3
                  ? copy(unit, 3, unit.formation(), false, false, true, "Ran", 5) : unit)), next(true, () -> { })));
            assertTrue(panel.detail(3).startsWith("Ran"), panel.detail(3));
            hud.stage.touchUp((int) press.x, (int) press.y, 0, Buttons.LEFT);
            assertEquals(List.of(2, 4), panel.selected);
            show(hud, panel, frame);
            // The list holds the own side: the enemy is the contacts' and the target card's.
            assertNull(panel.find("forces-unit-6"));

            // While the unit sheet is open the panel is its strip, whose Next pending runs the phase's own next-unit
            // command, and only while it and a pending unit exist.
            panel.state.recordOpen = true;
            show(hud, panel, frame);
            click(hud, panel.find("forces-strip-next"), Buttons.LEFT);
            assertEquals(1, nextRuns.get());
            show(hud, panel, frame(MOCK, next(false, nextRuns::incrementAndGet)));
            assertTrue(panel.<Button>find("forces-strip-next").isDisabled());
            click(hud, panel.find("forces-strip-next"), Buttons.LEFT);
            assertEquals(1, nextRuns.get(), "A disabled next-unit command is not run");
            // Before movement and firing it is the prephase display's next-unit command.
            AtomicInteger prephaseRuns = new AtomicInteger();
            show(hud, panel, frame(status(GamePhase.PREMOVEMENT, true, 1, 0, MOCK.units()),
                  next("prephaseNext", true, prephaseRuns::incrementAndGet)));
            click(hud, panel.find("forces-strip-next"), Buttons.LEFT);
            assertEquals(1, prephaseRuns.get());
            panel.state.recordOpen = false;

            // Allies are friendly and listed last, one group per allied player whatever their formations (C2).
            List<UnitStatus> units = new ArrayList<>(MOCK.units());
            units.add(side(copy(unit(MOCK, 5), 11, "Hotel lance", false, true, false, "", 0), ALLY, ALLIED_PLAYER));
            units.add(side(copy(unit(MOCK, 4), 12, "India lance", false, true, false, "", 0), ALLY, ALLIED_PLAYER));
            GpuBoardSource.Frame allies = frame(status(GamePhase.MOVEMENT, true, 1, 0, units), players());
            show(hud, panel, allies);
            assertEquals(List.of("Alpha lance", "Bravo lance", "Allies \u00B7 Kurita"), groups(panel));
            assertEquals(List.of(1, 2, 3, 4, 5, 11, 12), listed(panel, "forces-unit-"));
            assertEquals("5", panel.summary(), "The header counts the local player's own units to move");
            hud.capture("forces-allies").dispose();

            // The search matches the group a unit is listed in: allies by their player (C3).
            search(hud, panel, allies, "kurita");
            assertEquals(List.of(11, 12), listed(panel, "forces-unit-"));
        });
    }

    @Test
    void alliedBotsListTheirLancesUnderTheirHeader() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            List<UnitStatus> units = new ArrayList<>(MOCK.units());
            units.add(side(copy(unit(MOCK, 1), 21, "", false, false, false, "", 0), ALLY, 9));
            units.add(side(copy(unit(MOCK, 2), 22, "", false, false, false, "", 0), ALLY, 9));
            units.add(side(copy(unit(MOCK, 4), 23, "", false, false, false, "", 0), ALLY, 9));
            units.add(side(copy(unit(MOCK, 5), 31, "", false, false, false, "", 0), ALLY, 10));
            String route = "Route to 1206 \u00B7 2 waypoints";
            GpuBots.BotRow caspar = new GpuBots.BotRow(9, "Kurita Regulars", AIType.CASPAR, 0xFF82E2CE, true, 3, false,
                  new GpuBots.Behavior(Personality.CAUTIOUS, CombatPosture.DEFEND, Map.of(), CardinalEdge.NONE,
                        Map.of(), Set.of()), null, List.of(), List.of(), Set.of(), false,
                  List.of(new GpuBots.Lance(5, "Fire lance", List.of(21, 22), 21, route),
                        new GpuBots.Lance(6, "Scout lance", List.of(23), -1, "No orders")),
                  Map.of(21, new GpuBots.Order(5, route, false, true, 1, false, true), 22, new GpuBots.Order(5, route, true, false, 1, false, true),
                        23, new GpuBots.Order(6, "No orders", false, false, 0, false, false)));
            GpuBots.BotRow princess = new GpuBots.BotRow(10, "Davion Guards", AIType.PRINCESS, 0xFF82E2CE, true, 1,
                  false, null, null, List.of(), List.of(), Set.of(), false,
                  List.of(new GpuBots.Lance(7, "Recon lance", List.of(31), -1, "No waypoints")),
                  Map.of(31, new GpuBots.Order(7, "No waypoints", false, false, 0, false, false)));
            panel.state.bots(new GpuBots.Snapshot(List.of(caspar, princess), List.of(), Map.of()));
            GpuBoardSource.Frame frame = frame(status(GamePhase.MOVEMENT, true, 1, 0, units), players());
            show(hud, panel, frame);

            // Each allied bot heads its lances after the own formations, its lances in the bot's order.
            assertEquals(List.of("Alpha lance", "Bravo lance"), groups(panel));
            assertEquals(List.of(1, 2, 3, 4, 5, 21, 22, 23, 31), listed(panel, "forces-unit-"));
            List<String> header = GpuBoardTestUi.texts(panel.find("forces-bot-9"));
            assertTrue(header.contains("Kurita Regulars"), header.toString());
            // Its personality and posture, not its AI: Auto, the default, would say nothing more.
            assertTrue(header.contains(Personality.CAUTIOUS.label() + " \u00B7 " + CombatPosture.DEFEND),
                  header.toString());
            assertTrue(header.stream().noneMatch(text -> text.contains("CASPAR")), header.toString());
            assertTrue(GpuBoardTestUi.texts(panel.find("forces-unit-21")).contains(
                  UiTheme.upper(Messages.getString("GpuBoard.hud.forces.leader"))), "The lance leader says so");
            assertFalse(GpuBoardTestUi.texts(panel.find("forces-unit-22")).contains(
                  UiTheme.upper(Messages.getString("GpuBoard.hud.forces.leader"))));
            assertTrue(GpuBoardTestUi.texts(panel.find("forces-lance-9-5")).contains(route),
                  "A CASPAR lance shows its orders");
            hud.capture("forces-allied-bots").dispose();

            // A click on a CASPAR lance selects it for the card; a Princess lance only folds.
            click(hud, panel.find("forces-lance-9-5"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(5, panel.state.selectedLance().forceId());
            assertTrue(GpuForcesPanelSmokeTest.<Boolean>headerField(panel, "forces-lance-9-5", "selected"));
            click(hud, panel.find("forces-lance-10-7"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(5, panel.state.selectedLance().forceId(), "Princess lances are not selected");
            assertFalse(listed(panel, "forces-unit-").contains(31), "but fold");
            click(hud, panel.find("forces-lance-10-7"), Buttons.LEFT);
            show(hud, panel, frame);

            // The Bot button opens the bot's sheet without folding it; a click elsewhere on the header folds the bot.
            click(hud, panel.find("forces-bot-open-9"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(GpuHudState.Dialog.BOTS, panel.state.dialog);
            assertEquals(9, panel.state.botSheetId);
            assertEquals(List.of(1, 2, 3, 4, 5, 21, 22, 23, 31), listed(panel, "forces-unit-"));
            click(hud, panel.find("forces-bot-9"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(List.of(1, 2, 3, 4, 5, 31), listed(panel, "forces-unit-"));
            assertNull(panel.find("forces-lance-9-5"), "A folded bot hides its lances");
            click(hud, panel.find("forces-bot-9"), Buttons.LEFT);
            show(hud, panel, frame);

            // The search matches a bot's units by the bot's and the lance's names.
            search(hud, panel, frame, "scout");
            assertEquals(List.of(23), listed(panel, "forces-unit-"));
            search(hud, panel, frame, "kurita");
            assertEquals(List.of(21, 22, 23), listed(panel, "forces-unit-"));
        });
    }

    /** A field of the header named {@code name}. */
    private static <T> T headerField(Panel panel, String name, String part) {
        Actor header = panel.find(name);
        assertNotNull(header, name);
        return field(header, part);
    }

    @Test
    void searchAndCollapseChangeWhatIsListed() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            // The Atlas has moved, the Warhammer is prone, the Marauder runs hot and the Panther is hull down, with the
            // board label's severities (UnitStatusWords.statusWords).
            GpuBoardSource.Frame frame = frame(status(GamePhase.MOVEMENT, true, 2, 0, own(unit -> switch (unit.id()) {
                case 1 -> copy(unit, 1, unit.formation(), false, false, true, "Walked", 2);
                case 2 -> word(copy(unit, 2, unit.formation(), true, true, false, "", 0), "PRONE",
                      UnitStatusWords.Severity.CAUTION);
                case 3 -> heat(copy(unit, 3, unit.formation(), false, true, false, "", 0), 15);
                case 4 -> word(copy(unit, 4, unit.formation(), false, true, false, "", 0), "HULLDOWN",
                      UnitStatusWords.Severity.PRECAUTION);
                default -> copy(unit, unit.id(), unit.formation(), false, true, false, "", 0);
            })));
            show(hud, panel, frame);

            // The search field opens with the focus and matches the weight class too (C3).
            click(hud, panel.find("forces-search"), Buttons.LEFT);
            TextField field = panel.find("forces-search-field");
            assertNotNull(field.getStage());
            assertSame(field, hud.stage.getKeyboardFocus());
            field.setText("light");
            show(hud, panel, frame);
            assertEquals(List.of(4, 5), listed(panel, "forces-unit-"));
            hud.capture("forces-search").dispose();
            field.setText("war");
            show(hud, panel, frame);
            assertEquals(List.of(2), listed(panel, "forces-unit-"));
            click(hud, panel.find("forces-search"), Buttons.LEFT);
            show(hud, panel, frame);
            assertNull(field.getStage(), "Closing the search removes the field");
            assertEquals(List.of(1, 2, 3, 4, 5), listed(panel, "forces-unit-"), "and its query");

            // A collapsed formation keeps its header and hides its rows.
            click(hud, panel.find("forces-group-Alpha lance"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(List.of(4, 5), listed(panel, "forces-unit-"));
            click(hud, panel.find("forces-group-Alpha lance"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(List.of(1, 2, 3, 4, 5), listed(panel, "forces-unit-"));

            // Rows show heat with effects hotter than amber, and the move once the unit acted.
            show(hud, panel, frame);
            assertNotEquals(UiTheme.AMBER, panel.heat(3).getColor(), "Heat 15 has effects");
            assertEquals(UiTheme.AMBER, panel.heat(2).getColor(), "Heat 4 has none");
            assertTrue(panel.detail(1).startsWith("Walked"), panel.detail(1));
            assertEquals(.62f, panel.<Actor>find("forces-unit-1").getColor().a, 1e-4, "An acted row fades");
        });
    }

    @Test
    void moveStatusSaysWhoMovedWhoCannotAndFiltersToMove() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            // Alpha moved (the Warhammer held its hex); the Panther is shut down, without a turn; the Locust moves.
            GpuBoardSource.Frame frame = frame(status(GamePhase.MOVEMENT, true, 5, 0, own(unit -> switch (unit.id()) {
                case 1 -> copy(unit, 1, unit.formation(), false, false, true, "Walked", 2);
                case 2 -> copy(unit, 2, unit.formation(), false, false, true, "", 0);
                case 3 -> copy(unit, 3, unit.formation(), false, false, true, "Ran", 5);
                case 4 -> word(copy(unit, 4, unit.formation(), false, false, false, "", 0), "SHUTDOWN",
                      UnitStatusWords.Severity.WARNING);
                default -> copy(unit, unit.id(), unit.formation(), true, true, false, "", 0);
            })));
            show(hud, panel, frame);
            hud.capture("forces-move-status").dispose();

            assertTrue(GpuBoardTestUi.texts(panel.find("forces-group-Alpha lance")).contains(
                  Messages.getString("GpuBoard.hud.forces.allMove")), "A lance that all moved says so");
            assertFalse(GpuBoardTestUi.texts(panel.find("forces-group-Bravo lance")).contains(
                  Messages.getString("GpuBoard.hud.forces.allMove")), "A shut-down unit did not move");
            assertEquals(Messages.getString("GpuBoard.hud.forces.held"), panel.detail(2));
            // Once its modifier counts, a held unit shows it as a moved one does.
            show(hud, panel, frame(status(GamePhase.MOVEMENT, true, 5, 0, frame.status().units().stream()
                  .map(unit -> unit.id() == 2 ? tmmShown(unit) : unit).toList())));
            assertEquals(Messages.getString("GpuBoard.hud.forces.held") + " \u00B7 +0", panel.detail(2));
            show(hud, panel, frame);
            assertTrue(GpuBoardTestUi.texts(panel.find("forces-unit-4")).contains(
                  UiTheme.upper(Messages.getString("GpuBoard.hud.forces.cantMove"))));
            assertEquals(.62f, panel.<Actor>find("forces-unit-4").getColor().a, 1e-4, "A unit that cannot move fades");

            // The header's count lists only the units still to move, in their fixed order, and back.
            click(hud, panel.find("forces-pending-toggle"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(List.of(5), listed(panel, "forces-unit-"));
            click(hud, panel.find("forces-pending-toggle"), Buttons.LEFT);
            show(hud, panel, frame);
            assertEquals(List.of(1, 2, 3, 4, 5), listed(panel, "forces-unit-"));
        });
    }

    /** The movement points line of a unit that has not moved. */
    private static String mp(UnitStatus unit) {
        return Messages.getString("GpuBoard.hud.forces.mp", unit.walk(), unit.run(), unit.jump());
    }
    /** A new panel in the emptied window: each shot starts from a fresh HUD state, as at a phase start. */
    private static Panel fresh(GpuHudTestStage hud) {
        hud.window.clearChildren();
        return new Panel(hud);
    }

    /** Draws the panel, captures {name}.png and writes it beside the mock's same area. */
    private static void shoot(GpuHudTestStage hud, Panel panel, String name, String mock, int x, int y) {
        hud.draw();
        // In the window, and no row, tile or label wider than the panel.
        hud.assertLayout(panel.root);
        Pixmap image = hud.capture(name);
        try {
            hud.compare(name, image, panel.root, mock, x, y);
        } finally {
            image.dispose();
        }
    }

    /** One frame at the left column's place, drawn so that clicks find laid-out actors. */
    private static void show(GpuHudTestStage hud, Panel panel, GpuBoardSource.Frame frame) {
        panel.update(hud, frame);
        panel.place(hud, 20, 132, 300, 1080 - 20);
        hud.draw();
    }

    /** Types {@code query} into the search field, which a click opens first if needed, and shows {@code frame}. */
    private static void search(GpuHudTestStage hud, Panel panel, GpuBoardSource.Frame frame, String query) {
        if (panel.find("forces-search-field") == null) {
            click(hud, panel.find("forces-search"), Buttons.LEFT);
        }
        panel.<TextField>find("forces-search-field").setText(query);
        show(hud, panel, frame);
    }

    /** A press and release at the actor's centre through the stage, as the board view hands HUD input on. */
    private static void click(GpuHudTestStage hud, Actor actor, int button) {
        Vector2 point = centre(hud, actor);
        hud.stage.touchDown((int) point.x, (int) point.y, 0, button);
        hud.stage.touchUp((int) point.x, (int) point.y, 0, button);
    }

    /** The actor's centre in screen coordinates. */
    private static Vector2 centre(GpuHudTestStage hud, Actor actor) {
        assertNotNull(actor);
        return hud.stage.stageToScreenCoordinates(
              actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2)));
    }

    /** The unit ids of the shown rows or tiles, in their order on the screen. */
    private static List<Integer> listed(Panel panel, String prefix) {
        List<Integer> ids = new ArrayList<>();
        collect(panel.root, prefix, ids);
        return ids;
    }

    private static void collect(Actor actor, String prefix, List<Integer> ids) {
        if (actor.getName() != null && actor.getName().startsWith(prefix)) {
            ids.add(Integer.parseInt(actor.getName().substring(prefix.length())));
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(child -> collect(child, prefix, ids));
        }
    }

    /** The group headers' names, in their order on the screen. */
    private static List<String> groups(Panel panel) {
        List<String> names = new ArrayList<>();
        collectGroups(panel.root, names);
        return names;
    }

    private static void collectGroups(Actor actor, List<String> names) {
        if (actor.getName() != null && actor.getName().startsWith("forces-group-")) {
            names.add(actor.getName().substring("forces-group-".length()));
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(child -> collectGroups(child, names));
        }
    }

    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, BoardScene.Command... commands) {
        return frame(status, GpuFireOrders.Snapshot.EMPTY, GpuReportLog.Snapshot.EMPTY, List.of(commands));
    }

    /** A frame whose scene carries the phase commands and whose panels carry the fire orders. */
    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, GpuFireOrders.Snapshot fire,
          GpuReportLog.Snapshot reports, List<BoardScene.Command> commands) {
        return frame(status, reports, commands, GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, fire,
              GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY));
    }

    /** A frame whose panels carry the game's players and nothing else. */
    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, GpuPlayers.Snapshot players) {
        return frame(status, GpuReportLog.Snapshot.EMPTY, List.of(), new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY,
              GpuMovePlan.Snapshot.EMPTY, GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY,
              GpuUnitRecord.Snapshot.EMPTY, GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY,
              GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE, players));
    }

    private static GpuBoardSource.Frame frame(GpuBattleStatus.Snapshot status, GpuReportLog.Snapshot reports,
          List<BoardScene.Command> commands, GpuHudData panels) {
        BoardScene scene = mock(BoardScene.class);
        when(scene.commands()).thenReturn(commands);
        return new GpuBoardSource.Frame(scene, List.of(), null, List.of(), "", null, 0, "", null, reports,
              status, panels);
    }

    /** The movement display's next-unit button as the scene carries it. */
    private static BoardScene.Command next(boolean enabled, Runnable action) {
        return next("moveNext", enabled, action);
    }

    /** A phase display's next-unit button, by the command id its button gives the scene. */
    private static BoardScene.Command next(String id, boolean enabled, Runnable action) {
        return new BoardScene.Command(id, "Next Unit", "", enabled, false, List.of(), action);
    }

    /** The fire orders of an actor with {@code attacks} queued attacks. */
    private static GpuFireOrders.Snapshot fire(int actor, int attacks) {
        List<GpuFireOrders.Attack> queued = IntStream.range(0, attacks).mapToObj(index -> new GpuFireOrders.Attack(
              index, TargetKey.unit(6), "Medium Laser", "RA", "Energy", "", 0, 7, .58, "")).toList();
        return new GpuFireOrders.Snapshot(true, true, actor, new GpuFireOrders.Focus(TargetKey.unit(6), "", null), -1,
              List.of(), List.of(), queued, 0, false, false, "", null, null, null, List.of(), null, Map.of(), 5, 0,
              null);
    }

    private static GpuReportLog.CombatEvent attack(int attacker, boolean hit) {
        return new GpuReportLog.CombatEvent(UUID.randomUUID(), 3, GamePhase.FIRING, ResolvedAttack.Kind.SHOT, attacker,
              6, "Medium Laser", "RA", hit, hit ? 5 : 0, List.of(), null, 0);
    }

    private static GpuBattleStatus.Snapshot status(GamePhase phase, boolean myTurn, int actor, int turnIndex,
          List<UnitStatus> units) {
        return new GpuBattleStatus.Snapshot(MOCK.round(), phase, myTurn, MOCK.localPlayerId(), actor, MOCK.turns(),
              turnIndex, units, List.of(), false);
    }

    /** The mock's units with the own ones changed. */
    private static List<UnitStatus> own(UnaryOperator<UnitStatus> change) {
        return MOCK.units().stream().map(unit -> unit.side() == OWN ? change.apply(unit) : unit).toList();
    }

    private static UnitStatus unit(GpuBattleStatus.Snapshot status, int id) {
        return status.units().stream().filter(unit -> unit.id() == id).findFirst().orElseThrow();
    }

    /**
     * 100 v 100 as in shot 14: the mock's five own units repeated in 25 lances of four, the Atlas of Alpha lance
     * acting; the five enemies repeated in lances of their own.
     */
    private static GpuBattleStatus.Snapshot large() {
        List<UnitStatus> own = MOCK.units().stream().filter(unit -> unit.side() == OWN).toList();
        List<UnitStatus> enemy = MOCK.units().stream().filter(unit -> unit.side() == ENEMY).toList();
        List<UnitStatus> units = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            units.add(copy(own.get(index % own.size()), 100 + index, LANCES.get(index / 4) + " lance", index == 0,
                  true, false, "", 0));
        }
        for (int index = 0; index < 100; index++) {
            UnitStatus unit = enemy.get(index % enemy.size());
            units.add(copy(unit, 300 + index, unit.formation().isEmpty() ? "" : "Opposition " + (index / 4 + 1),
                  false, false, false, "", 0));
        }
        return status(GamePhase.MOVEMENT, true, 100, 0, units);
    }

    /** A copy of a unit with another id, formation, turn state and move. */
    private static UnitStatus copy(UnitStatus unit, int id, String formation, boolean canActNow, boolean pending,
          boolean done, String moved, int mpUsed) {
        return copy(unit, id, unit.side(), unit.ownerId(), formation, unit.tons(), unit.weightClass(),
              unit.weightClassIndex(), canActNow, pending, done, moved, mpUsed, unit.heat(), unit.heatEffects(),
              unit.statusWords());
    }

    /** A copy of a unit on another side, owned by player {@code owner}. */
    private static UnitStatus side(UnitStatus unit, GpuBattleStatus.Side side, int owner) {
        return copy(unit, unit.id(), side, owner, unit.formation(), unit.tons(), unit.weightClass(),
              unit.weightClassIndex(), unit.canActNow(), unit.pending(), unit.done(), unit.moved(), unit.mpUsed(),
              unit.heat(), unit.heatEffects(), unit.statusWords());
    }

    /**
     * A copy of a Mek at another heat with its heat effects as the status publishes them: the heat table's text, and
     * nothing below 5, where MegaMek's table has its first effect.
     */
    private static UnitStatus heat(UnitStatus unit, int heat) {
        return copy(unit, unit.id(), unit.side(), unit.ownerId(), unit.formation(), unit.tons(), unit.weightClass(),
              unit.weightClassIndex(), unit.canActNow(), unit.pending(), unit.done(), unit.moved(), unit.mpUsed(), heat,
              heat < 5 ? "" : HeatEffects.getHeatEffects(heat, false, false), unit.statusWords());
    }

    /** A copy of a unit whose board label shows one word ({@code UnitStatusWords.statusWords} key and severity). */
    private static UnitStatus word(UnitStatus unit, String key, UnitStatusWords.Severity severity) {
        return copy(unit, unit.id(), unit.side(), unit.ownerId(), unit.formation(), unit.tons(), unit.weightClass(),
              unit.weightClassIndex(), unit.canActNow(), unit.pending(), unit.done(), unit.moved(), unit.mpUsed(),
              unit.heat(), unit.heatEffects(), List.of(new UnitStatusWords.StatusWord(key, key, severity)));
    }

    /** A copy of a unit that holds still, its target movement modifier (+0) counting now. */
    private static UnitStatus tmmShown(UnitStatus unit) {
        return new UnitStatus(unit.id(), unit.side(), unit.sensorContact(), unit.name(), unit.chassis(), unit.model(),
              unit.tons(), unit.weightClass(), unit.formation(), unit.pilot(), unit.gunnery(), unit.piloting(),
              unit.armor(), unit.structure(), unit.heat(), unit.heatRgb(), unit.heatCapacity(), unit.walk(), unit.run(),
              unit.jump(), unit.moved(), unit.mpUsed(), unit.hexesMoved(), unit.facing(), 0, unit.canActNow(),
              unit.pending(), unit.done(), unit.destroyed(), unit.damageLevel(), unit.destroyedLocations(),
              unit.heatEffects(), unit.position(), unit.boardId(), unit.icon(), unit.statusWords(),
              unit.weightClassIndex(), unit.declaredAttacks(), unit.ownerId(), unit.statusTiles(), unit.label(),
              unit.marks(), -1, 0, true);
    }

    /** The one copy the helpers above make: the unit with every field these tests vary replaced. */
    private static UnitStatus copy(UnitStatus unit, int id, GpuBattleStatus.Side side, int owner, String formation,
          double tons, String weightClass, int weightClassIndex, boolean canActNow, boolean pending, boolean done,
          String moved, int mpUsed, int heat, String heatEffects, List<UnitStatusWords.StatusWord> words) {
        return new UnitStatus(id, side, unit.sensorContact(), unit.name(), unit.chassis(), unit.model(), tons,
              weightClass, formation, unit.pilot(), unit.gunnery(), unit.piloting(), unit.armor(), unit.structure(),
              heat, unit.heatRgb(), unit.heatCapacity(), unit.walk(), unit.run(), unit.jump(), moved, mpUsed,
              unit.hexesMoved(), unit.facing(), unit.tmm(), canActNow, pending, done, unit.destroyed(),
              unit.damageLevel(), unit.destroyedLocations(), heatEffects, unit.position(), unit.boardId(), unit.icon(),
              words, weightClassIndex, unit.declaredAttacks(), owner, unit.statusTiles());
    }

    /** The round of shots 08-10: the Warhammer held its position, the others walked or ran, nobody acted yet. */
    private static UnitStatus played(UnitStatus unit) {
        return switch (unit.id()) {
            case 1 -> copy(unit, 1, unit.formation(), false, false, false, "Walked", 2);
            case 3 -> copy(unit, 3, unit.formation(), false, false, false, "Ran", 5);
            case 4 -> copy(unit, 4, unit.formation(), false, false, false, "Walked", 3);
            case 5 -> copy(unit, 5, unit.formation(), false, false, false, "Walked", 8);
            default -> copy(unit, unit.id(), unit.formation(), false, false, false, "", 0);
        };
    }

    /** {@code count} weapon attacks of the unit this round, the first {@code hits} of them hits. */
    private static List<GpuReportLog.CombatEvent> attacks(int attacker, int count, int hits) {
        return IntStream.range(0, count).mapToObj(index -> attack(attacker, index < hits)).toList();
    }

    private static GpuReportLog.Snapshot reports(GamePhase phase, List<GpuReportLog.CombatEvent> combat) {
        return new GpuReportLog.Snapshot(3, phase, List.of(), Map.of(), combat, List.of(), List.of(), List.of());
    }

    /** The game's players as the players service lists them: the local player, the enemy and an ally. */
    private static GpuPlayers.Snapshot players() {
        return new GpuPlayers.Snapshot(List.of(player(GpuHudFixtures.LOCAL_PLAYER, "Player", 1, true),
              player(GpuHudFixtures.ENEMY_PLAYER, "Princess", 2, false), player(ALLIED_PLAYER, "Kurita", 1, false)));
    }

    private static GpuPlayers.PlayerRow player(int id, String name, int team, boolean local) {
        return new GpuPlayers.PlayerRow(id, name, team, 0, local, false, false, false, false, false, false, false,
              false);
    }
}
