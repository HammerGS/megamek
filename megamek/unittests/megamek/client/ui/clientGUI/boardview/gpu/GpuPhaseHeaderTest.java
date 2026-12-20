/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.ENEMY;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.Side.OWN;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.onSwing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.clientGUI.CommonMenuBar;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.TestBatch;
import megamek.common.enums.GamePhase;
import megamek.common.planetaryConditions.Fog;
import megamek.common.planetaryConditions.Light;
import megamek.common.planetaryConditions.PlanetaryConditions;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;

/**
 * The phase header's turn order (the blocks' width and the scroll that keeps the current turn in view) and what the
 * header, the initiative card and the conditions card say and post for a status; and the three panels in the HUD's own
 * layout at the supported window sizes.
 */
class GpuPhaseHeaderTest {
    /** A row of 900 units, as in a 1600-unit window between its columns. */
    private static final float ROW = 900;
    /** The conditions card on, as the View menu's item switches it. */
    private static final GpuBoardSource.UiPreferences CONDITIONS_SHOWN = GpuHudFixtures.with(
          GpuHudFixtures.preferences(), Map.of("conditionsVisible", true));

    @Test
    void aFewTurnsKeepTheWidestBlocksWithoutScrolling() {
        assertEquals(GpuPhaseHeader.BLOCK_MAX, GpuPhaseHeader.blockWidth(4, ROW));
        assertEquals(0, GpuPhaseHeader.scroll(4, 3, ROW));
    }

    @Test
    void moreTurnsShareTheRowDownToTheNarrowestBlock() {
        float shared = GpuPhaseHeader.blockWidth(60, ROW);
        assertTrue(shared > GpuPhaseHeader.BLOCK_MIN && shared < GpuPhaseHeader.BLOCK_MAX, "60 turns share the row");
        assertEquals(0, GpuPhaseHeader.scroll(60, 59, ROW), "and all fit");
        assertEquals(GpuPhaseHeader.BLOCK_MIN, GpuPhaseHeader.blockWidth(146, ROW));
    }

    @Test
    void aLongOrderScrollsToCentreTheCurrentTurnWithinItsEnds() {
        // 146 turns at 8 units and 3 between them: 1603 units, 703 more than the row.
        float step = GpuPhaseHeader.BLOCK_MIN + 3;
        float total = 146 * step - 3;
        assertEquals(0, GpuPhaseHeader.scroll(146, 0, ROW), "The first turn stays at the start");
        assertEquals(total - ROW, GpuPhaseHeader.scroll(146, 145, ROW), .01f, "the last at the end");
        float shown = 73 * step + GpuPhaseHeader.BLOCK_MIN / 2 - GpuPhaseHeader.scroll(146, 73, ROW);
        assertEquals(ROW / 2, shown, .01f, "and one in between in the middle");
    }

    /**
     * In movement the header names whose turn it is and, under it, each side's units still to move, sensor contacts
     * left out, and whose turn comes next: none after the phase's last turn, and none under double blind.
     */
    @Test
    void theHeaderNamesWhoseTurnItIsAndTalliesEachSidesUnitsStillToMove() {
        GpuHudTestStage.run(hud -> {
            GpuPhaseHeader header = new GpuPhaseHeader(hud.kit);
            hud.window.addActor(header.actor());
            GpuBattleStatus.Snapshot roster = GpuHudFixtures.status();
            List<GpuBattleStatus.Slot> turns = roster.turns();
            header.update(inputs(hud, roster));
            assertEquals(List.of("MOVEMENT", upper("GpuBoard.hud.phase.yourTurn"), "You", "· 5 to move", "Enemy",
                  "· 4 to move", "Next:", "Princess"), UiTestStage.texts(header.actor()));

            header.update(inputs(hud, GpuHudFixtures.with(roster, Map.of("phase", GamePhase.FIRING))));
            assertEquals(List.of(upper("GpuBoard.hud.phase.firing"), upper("GpuBoard.hud.phase.yourTurn")),
                  UiTestStage.texts(header.actor()));
            header.update(inputs(hud, roster));
            assertTrue(UiTestStage.texts(header.actor()).contains("· 5 to move"));

            List<GpuBattleStatus.UnitStatus> moved = List.of(GpuHudFixtures.unit(1, OWN, false, false),
                  GpuHudFixtures.unit(2, OWN, false, false), GpuHudFixtures.unit(7, ENEMY, false, true),
                  GpuHudFixtures.unit(9, ENEMY, false, true, 1, true));
            String theirs = UiTheme.upper(Messages.getString("GpuBoard.hud.phase.playerTurn", "Princess"));
            header.update(inputs(hud, movement(turns, 1, moved, false)));
            assertEquals(List.of("MOVEMENT", theirs, "You", "· all moved", "Enemy", "· 1 to move", "Next:",
                  "You"), UiTestStage.texts(header.actor()));
            header.update(inputs(hud, movement(turns, 1, moved, true)));
            assertEquals(List.of("MOVEMENT", theirs, "You", "· all moved", "Enemy", "· 1 to move"),
                  UiTestStage.texts(header.actor()), "double blind hides the turn order");
            // The phase's last turn, of a player the client has no name for.
            List<GpuBattleStatus.Slot> last = List.of(turns.get(0), new GpuBattleStatus.Slot(
                  GpuHudFixtures.ENEMY_PLAYER, "", turns.get(1).rgb(), ENEMY, Entity.NONE));
            header.update(inputs(hud, movement(last, 1, moved, false)));
            assertEquals(List.of("MOVEMENT", upper("GpuBoard.hud.phase.opponentTurn"), "You", "· all moved",
                  "Enemy", "· 1 to move"), UiTestStage.texts(header.actor()));
        });
    }

    /**
     * The initiative card tags the side that won and the side of the first activation's player, which under team
     * initiative is that player's team; its turn order pages by eight; under double blind it shows neither the order
     * nor who moves first.
     */
    @Test
    void theInitiativeCardTagsTheWinnerAndTheFirstMoverPagesItsOrderAndHidesItUnderDoubleBlind() {
        GpuHudTestStage.run(hud -> {
            GpuInitiativeCard card = new GpuInitiativeCard(hud.kit, null,
                  new GpuHudState(new GpuPlaybackHistory(new UnitPlayback())));
            Group root = (Group) card.actor();
            Container<Actor> slot = new Container<Actor>(root).top().left().fillX();
            slot.setBounds(680, 200, 560, 600);
            hud.window.addActor(slot);
            List<GpuBattleStatus.Slot> turns = GpuHudFixtures.status().turns();
            List<GpuBattleStatus.InitiativeSide> dice = List.of(side("Player", OWN, 3, List.of(2, 1),
                  GpuHudFixtures.LOCAL_PLAYER), side("Princess", ENEMY, 10, List.of(5, 5),
                  GpuHudFixtures.ENEMY_PLAYER));

            card.update(inputs(hud, initiative(turns, dice, false)));
            hud.draw();
            assertEquals(List.of(List.of("YOUR FORCE", "2", "1", "=", "3", "MOVES FIRST"),
                  List.of("PRINCESS", "5", "5", "=", "10", "WINS")), sides(root));
            hud.click(root.findActor("turn-order-next"));
            assertEquals(List.of("9–10", 2), page(root), "the second page holds activations 9 and 10");
            hud.click(root.findActor("turn-order-previous"));
            assertEquals(List.of("1–8", 8), page(root));

            card.update(inputs(hud, initiative(turns, dice, true)));
            assertEquals(List.of(List.of("YOUR FORCE", "2", "1", "=", "3"),
                  List.of("PRINCESS", "5", "5", "=", "10", "WINS")), sides(root));
            assertEquals(0, named(root, "turn-order-slot").size());

            // Three teams as a client captures them, without dice: player 4 of team 3 holds the first activation.
            int red = turns.get(1).rgb();
            List<GpuBattleStatus.Slot> teamTurns = List.of(new GpuBattleStatus.Slot(4, "Kerensky", red, ENEMY,
                  Entity.NONE), turns.get(0), turns.get(1), new GpuBattleStatus.Slot(3, "Ward", red, ENEMY,
                  Entity.NONE));
            card.update(inputs(hud, initiative(teamTurns, List.of(
                  side("Team 1", OWN, 7, List.of(), GpuHudFixtures.LOCAL_PLAYER),
                  side("Team 2", ENEMY, 9, List.of(), GpuHudFixtures.ENEMY_PLAYER),
                  side("Team 3", ENEMY, 5, List.of(), 3, 4)), false)));
            assertEquals(List.of(List.of("YOUR FORCE", "7", "roll 7 · bonus +0"),
                  List.of("TEAM 2", "9", "WINS", "roll 9 · bonus +0"),
                  List.of("TEAM 3", "5", "MOVES FIRST", "roll 5 · bonus +0")), sides(root));
        });
    }

    /**
     * In the HUD's own layout at 900 x 600, 1280 x 720 and 1920 x 1080, each of the three panels that shows lies in
     * the window, overlaps no other panel and lets no child run out of it sideways. The initiative card shows in the
     * initiative report only, the header and the conditions waiting for the board meanwhile, and from 1280 x 720 it
     * fits without scrolling.
     */
    @Test
    void thePhasePanelsStayInTheWindowAndClearOfTheOtherPanelsAtEverySize() {
        List<String> conditions = List.of("Temperature:  60°C", "Gravity:  0.5g", "Light:  Full Moon Night",
              "Fog:  Heavy Fog");
        GpuHudData panels = new GpuHudData(new GpuBoardActions.PhaseInfo("", false, "", "", "", List.of(), conditions,
              List.of("Full Moon Night", "Heavy Fog", "60°C", "0.5g")), GpuMovePlan.Snapshot.EMPTY,
              GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
              GpuFirePreview.Snapshot.NONE, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE,
              GpuPlayers.Snapshot.EMPTY);
        GpuBattleStatus.Snapshot moving = GpuHudFixtures.status();
        GpuBattleStatus.Snapshot initiative = initiative(moving.turns(), List.of(
              side("Player", OWN, 3, List.of(), GpuHudFixtures.LOCAL_PLAYER),
              side("Princess", ENEMY, 10, List.of(), GpuHudFixtures.ENEMY_PLAYER)), false);
        GpuHudTestStage.run(harness -> {
            GpuHud hud = new GpuHud(mock(GpuBoardSource.class), harness.theme.skin, new TestBatch(harness.host),
                  new BoardCamera(), mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
                    harness.size(size[0], size[1]);
                    hud.resize(size[0], size[1], 1);
                    for (GpuBattleStatus.Snapshot status : List.of(initiative, moving)) {
                        String where = " in " + status.phase() + " at " + size[0] + " x " + size[1];
                        GpuBoardSource.Frame frame = GpuHudFixtures.frame(status, panels);
                        // Twice: the initiative card flows its sides by the width of the previous layout.
                        hud.update(frame, GpuHud.HudView.EMPTY, null, CONDITIONS_SHOWN);
                        hud.update(frame, GpuHud.HudView.EMPTY, null, CONDITIONS_SHOWN);
                        hud.draw();
                        List<Rectangle> others = hud.panelBounds();
                        for (String name : List.of("phase-header", "conditions-card", "initiative-card")) {
                            Actor panel = hud.stage.getRoot().findActor(name);
                            assertEquals((status == initiative) == name.equals("initiative-card"),
                                  UiTestStage.shown(panel), name + where);
                            if (UiTestStage.shown(panel)) {
                                Rectangle area = GpuHudTestStage.bounds(panel);
                                harness.assertLayout(panel, others.stream().filter(other -> !other.equals(area))
                                      .toArray(Rectangle[]::new));
                            }
                        }
                        ScrollPane body = hud.stage.getRoot().findActor("initiative-body");
                        assertTrue(status == moving || size[0] == 900 || !body.isScrollY(),
                              "the initiative card scrolls" + where);
                    }
                }
            } finally {
                hud.dispose();
            }
        });
    }

    /**
     * A game's unusual planetary conditions as the source captures them: the strip names them alone and a click on it
     * opens the card with the overlay's lines, without the indicators the HUD fonts have no glyph for (the flame of the
     * extreme heat, the fog's full blocks). The card's close button runs the View menu's item.
     */
    @Test
    void theConditionsCardShowsTheCapturedConditionsAndItsCloseButtonRunsTheViewMenuItem() throws Exception {
        GUIPreferences preferences = GUIPreferences.getInstance();
        Map<String, Boolean> shown = Map.of(GUIPreferences.SHOW_PLANETARY_CONDITIONS_OVERLAY, true,
              GUIPreferences.PLANETARY_CONDITIONS_SHOW_DEFAULTS, false,
              GUIPreferences.PLANETARY_CONDITIONS_SHOW_LABELS, true,
              GUIPreferences.PLANETARY_CONDITIONS_SHOW_VALUES, true,
              GUIPreferences.PLANETARY_CONDITIONS_SHOW_INDICATORS, true);
        Map<String, Boolean> before = new HashMap<>();
        shown.keySet().forEach(name -> before.put(name, preferences.getBoolean(name)));
        // Mocks are created on the test thread; the inline mock maker may fail to attach on the EDT.
        ClientGUI gui = mock(ClientGUI.class);
        CommonMenuBar[] menus = new CommonMenuBar[1];
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            GpuBoardSource.Frame frame = onSwing(() -> {
                shown.forEach(preferences::setValue);
                PlanetaryConditions conditions = fixture.game.getPlanetaryConditions();
                conditions.setTemperature(60);
                conditions.setGravity(.5f);
                conditions.setLight(Light.FULL_MOON);
                conditions.setFog(Fog.FOG_HEAVY);
                menus[0] = CommonMenuBar.getMenuBarForGame();
                menus[0].setPhase(GamePhase.MOVEMENT);
                when(gui.getMenuBar()).thenReturn(menus[0]);
                BoardClientState view = spy(fixture.view);
                doReturn(gui).when(view).getClientgui();
                List<BoardScene.Command> commands = new GpuBoardActions(view, () -> fixture.panel, () -> false,
                      () -> { }).globalCommands();
                fixture.source.refresh();
                GpuBoardSource.Frame captured = fixture.source.takeFrame();
                return new GpuBoardSource.Frame(captured.scene(), captured.timeline(), captured.context(), commands,
                      captured.tooltip(), captured.centerRequest(), captured.boardGeneration(), captured.actorName(),
                      captured.scenarioAtmosphere(), captured.reports(), captured.status(), captured.panels());
            });
            GpuHudTestStage.run(hud -> {
                GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
                GpuConditionsCard card = new GpuConditionsCard(hud.kit, null, state);
                Group root = (Group) card.actor();
                Container<Actor> slot = new Container<Actor>(root).top().left().fillX();
                slot.setBounds(332, 700, 420, 360);
                hud.window.addActor(slot);
                card.update(inputs(hud, frame));
                hud.draw();
                assertEquals("Full Moon Night · Heavy Fog · 60°C · 0.5g",
                      root.<Label>findActor("conditions-summary").getText().toString());
                hud.click(root.findActor("conditions-strip"));
                assertTrue(state.conditionsExpanded, "the strip opens the card");
                card.update(inputs(hud, frame));
                hud.draw();
                assertEquals(List.of("CONDITIONS", "Temperature:  60°C", "Gravity:  0.5g   \u2B71",
                      "Light:  Full Moon Night  \u26AB", "Fog:  Heavy Fog"), UiTestStage.texts(root));
                hud.click(root.findActor("conditions-close"));
            });
            // The click posted the View menu's item to the EDT; this returns after it ran.
            onSwing(() -> null);
            assertFalse(preferences.getShowPlanetaryConditionsOverlay(),
                  "the close button switches the overlay off through the View menu");
        } finally {
            onSwing(() -> {
                if (menus[0] != null) {
                    menus[0].die();
                }
                before.forEach(preferences::setValue);
                return null;
            });
        }
    }

    /** A message's text in capitals, as the header shows it. */
    private static String upper(String key) {
        return UiTheme.upper(Messages.getString(key));
    }

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBattleStatus.Snapshot status) {
        return inputs(hud, GpuHudFixtures.frame(status, GpuHudData.EMPTY));
    }

    private static GpuHud.Inputs inputs(GpuHudTestStage hud, GpuBoardSource.Frame frame) {
        return new GpuHud.Inputs(frame, GpuHud.HudView.EMPTY, null, CONDITIONS_SHOWN,
              GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
    }

    /** Round 3's movement with these turns and units, the turn at {@code turnIndex} being another player's. */
    private static GpuBattleStatus.Snapshot movement(List<GpuBattleStatus.Slot> turns, int turnIndex,
          List<GpuBattleStatus.UnitStatus> units, boolean doubleBlind) {
        return new GpuBattleStatus.Snapshot(3, GamePhase.MOVEMENT, false, GpuHudFixtures.LOCAL_PLAYER, Entity.NONE,
              turns, turnIndex, units, List.of(), doubleBlind);
    }

    /** Round 3's initiative report with these turns and sides. */
    private static GpuBattleStatus.Snapshot initiative(List<GpuBattleStatus.Slot> turns,
          List<GpuBattleStatus.InitiativeSide> sides, boolean doubleBlind) {
        return new GpuBattleStatus.Snapshot(3, GamePhase.INITIATIVE_REPORT, false, GpuHudFixtures.LOCAL_PLAYER,
              Entity.NONE, turns, 0, GpuHudFixtures.status().units(), sides, doubleBlind);
    }

    /** A side that rolled {@code total} without a bonus, with the dice it kept (none as a client captures it). */
    private static GpuBattleStatus.InitiativeSide side(String name, GpuBattleStatus.Side side, int total,
          List<Integer> dice, Integer... players) {
        return new GpuBattleStatus.InitiativeSide(name, 0, side, total, total, 0, dice, List.of(), List.of(players));
    }

    /** The label texts of each side box of the initiative card, in order. */
    private static List<List<String>> sides(Actor card) {
        return named(card, "initiative-side").stream().map(UiTestStage::texts).toList();
    }

    /** The initiative card's page range and the number of activations it shows. */
    private static List<Object> page(Group card) {
        return List.of(card.<Label>findActor("turn-order-range").getText().toString(),
              named(card, "turn-order-slot").size());
    }

    /** The actors of that name at or below {@code actor}, depth first. */
    private static List<Actor> named(Actor actor, String name) {
        List<Actor> found = new ArrayList<>();
        if (name.equals(actor.getName())) {
            found.add(actor);
        }
        if (actor instanceof Group group) {
            group.getChildren().forEach(child -> found.addAll(named(child, name)));
        }
        return found;
    }
}
