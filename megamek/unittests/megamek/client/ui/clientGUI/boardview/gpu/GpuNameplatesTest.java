/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static java.awt.event.InputEvent.ALT_DOWN_MASK;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.CONTACT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import megamek.client.bot.AIType;
import megamek.client.bot.princess.CardinalEdge;
import megamek.client.ui.clientGUI.boardview.NameplateMode;
import megamek.client.ui.clientGUI.boardview.UnitStatusWords;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.UnitStatus;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.common.enums.GamePhase;
import megamek.common.game.BotStatus;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import megamek.common.units.EntityMovementType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * The nameplates and pips over the board, at the head points the tests give them: which marker every unit gets for
 * the focus, the hover, an inspection, the attack targets, the nameplate key and setting, the Tactical View and a
 * large battle; what a tag says; which of two overlapping tags lies on top; the Bot orders and Move status overlays;
 * the nameplate key through the HUD's own key handling; and no head for an anchor behind the camera.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuNameplatesTest {
    private static final List<String> PIP = List.of("pip");
    private static final List<String> CONTACT_TAG = List.of("Sensor contact", "");
    private static final int WARHAMMER = 2;
    private static final int MARAUDER = 3;
    private static final int PANTHER = 4;
    private static final int LOCUST = 5;
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    private static final int ENEMY_LOCUST = 10;
    private static final UnitStatusWords.StatusWord PRONE = new UnitStatusWords.StatusWord("PRONE", "PRONE",
          UnitStatusWords.Severity.CAUTION);
    /** The panels of a turn without orders. */
    private static final GpuHudData NONE = panels(GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY);

    /** The component under test and the HUD state it reads, filling the harness's window. */
    private static final class Plates {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuNameplates nameplates;
        final Table root;
        GpuBoardSource.UiPreferences preferences = GpuHudFixtures.preferences();

        Plates(GpuHudTestStage hud) {
            nameplates = new GpuNameplates(hud.kit, mock(GpuBoardSource.class), state);
            root = (Table) nameplates.actor();
            hud.window.addActor(root);
            root.setBounds(0, 0, hud.width(), hud.height());
        }

        /** One HUD frame: the status through the state's focus rule, then the plates at the given heads. */
        void update(GpuHudTestStage hud, GpuBattleStatus.Snapshot status, GpuHudData panels,
              Map<Integer, Vector2> heads, boolean tactical, int hovered) {
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            nameplates.update(new GpuHud.Inputs(GpuHudFixtures.frame(status, panels),
                  new GpuHud.HudView(tactical, false, Map.of(), heads, Map.of(), null, hovered), null,
                  preferences, GpuHud.Metrics.of(hud.width(), hud.height()), List.of()));
        }

        Table tag(int id) {
            return root.findActor("nameplate-" + id);
        }

        Actor pip(int id) {
            return root.findActor("pip-" + id);
        }

        Actor marks(int id) {
            return root.findActor("marks-" + id);
        }

        List<String> marker(int id) {
            return GpuNameplatesTest.marker(root, id);
        }

        Map<Integer, List<String>> markers(List<UnitStatus> units) {
            return GpuNameplatesTest.markers(root, units);
        }

        /**
         * A unit's marks sit bottom-centred on its head with its marker centred above them; without marks the marker
         * stands on the head.
         */
        void assertOnHeads(Map<Integer, Vector2> heads) {
            heads.forEach((id, head) -> {
                Actor marker = tag(id) != null ? tag(id) : pip(id);
                if (marker == null) {
                    return;
                }
                Rectangle box = GpuHudTestStage.bounds(marker);
                Rectangle foot = marks(id) == null ? box : GpuHudTestStage.bounds(marks(id));
                assertEquals(head.x, box.x + box.width / 2, 1, "The marker centred over unit " + id);
                assertEquals(head.x, foot.x + foot.width / 2, 1, "The marks centred on unit " + id);
                assertEquals(head.y, foot.y, .5f, "The plate stands on the head of unit " + id);
                assertTrue(foot == box || box.y >= foot.y + foot.height, "The marker clear of the marks of " + id);
            });
        }
    }

    @Test
    void aStableHoverAndCardDoNotReorderTheirLayerEveryFrame() {
        class Marker extends Actor {
            int moves;

            @Override
            public boolean setZIndex(int index) {
                if (!super.setZIndex(index)) { return false; }
                moves++;
                return true;
            }
        }
        var layer = new Group();
        var card = new Marker();
        var hovered = new Marker();
        var ordinary = new Marker();
        var chip = new Actor();
        var labels = List.of(card, hovered, ordinary);
        labels.forEach(layer::addActor);
        layer.addActor(chip);
        GpuHudKit.stack(labels, hovered, card);
        assertEquals(List.of(ordinary, chip, hovered, card), layer.getChildren());
        int moves = hovered.moves + card.moves + ordinary.moves;
        GpuHudKit.stack(labels, hovered, card);
        assertEquals(moves, hovered.moves + card.moves + ordinary.moves);
        GpuHudKit.stack(labels, card, card);
        assertEquals(List.of(hovered, ordinary, chip, card), layer.getChildren());
        GpuHudKit.stack(labels, chip, null);
        assertEquals(List.of(card, hovered, ordinary, chip), layer.getChildren());
    }

    @Test
    void theFocusKeyHoverTargetsAndViewChooseEachUnitsMarker() {
        GpuHudTestStage.run(hud -> {
            List<UnitStatus> roster = roster();
            GpuBattleStatus.Snapshot moving = status(GamePhase.MOVEMENT, roster);
            Map<Integer, Vector2> heads = grid(roster);
            Plates plates = new Plates(hud);

            // The nameplate key held: every unit's tag, over its marks; a contact and a destroyed unit have none.
            plates.state.allNameplates = true;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertEquals(allTags(), plates.markers(roster));
            plates.assertOnHeads(heads);
            assertNotNull(plates.marks(ATLAS));
            assertNull(plates.marks(CONTACT));
            assertNull(plates.marks(ENEMY_LOCUST));
            hud.draw();

            // Released: pips, but for the focus unit and the sensor contact.
            plates.state.allNameplates = false;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            Map<Integer, List<String>> expected = pips(roster);
            expected.put(ATLAS, List.of("Atlas", ""));
            expected.put(CONTACT, CONTACT_TAG);
            assertEquals(expected, plates.markers(roster));
            plates.assertOnHeads(heads);

            // The Always setting shows every tag without the key.
            plates.preferences = GpuHudFixtures.with(GpuHudFixtures.preferences(),
                  Map.of("nameplates", NameplateMode.ALWAYS));
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertEquals(allTags(), plates.markers(roster));
            plates.preferences = GpuHudFixtures.preferences();

            // The hovered unit has its tag while the pointer is on it; an inspected one keeps it.
            plates.state.inspected = BATTLEMASTER;
            plates.update(hud, moving, NONE, heads, false, WARHAMMER);
            assertEquals(List.of("Warhammer", ""), plates.marker(WARHAMMER));
            assertEquals(List.of("BattleMaster", ""), plates.marker(BATTLEMASTER));
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertEquals(PIP, plates.marker(WARHAMMER));
            assertEquals(List.of("BattleMaster", ""), plates.marker(BATTLEMASTER));
            plates.state.inspected = Entity.NONE;

            // Declaring attacks: the targets' cards replace their plates, even under the hover.
            GpuBattleStatus.Snapshot firing = status(GamePhase.FIRING, roster);
            plates.update(hud, firing, panels(fire(null), GpuPhysicalOptions.Snapshot.EMPTY), heads, false,
                  TIMBER_WOLF);
            assertNull(plates.marker(TIMBER_WOLF), "The Timber Wolf's target card replaces its plate");
            assertNull(plates.marker(BATTLEMASTER));
            assertEquals(PIP, plates.marker(KING_CRAB));

            // The physical attack's target shows its tag.
            plates.update(hud, status(GamePhase.PHYSICAL, roster), panels(GpuFireOrders.Snapshot.EMPTY,
                  new GpuPhysicalOptions.Snapshot(true, ATLAS, TIMBER_WOLF, List.of(TIMBER_WOLF), List.of())), heads,
                  false, Entity.NONE);
            assertEquals(List.of("Timber Wolf", ""), plates.marker(TIMBER_WOLF));
            assertEquals(PIP, plates.marker(BATTLEMASTER));

            // A unit without a head (behind the camera, or not drawn) has no plate.
            Map<Integer, Vector2> fewer = new HashMap<>(heads);
            fewer.remove(MARAUDER);
            plates.update(hud, moving, NONE, fewer, false, Entity.NONE);
            assertNull(plates.marker(MARAUDER));
            assertEquals(PIP, plates.marker(PANTHER));

            // The Tactical View's bases carry the pips and the marks: its plates are the tags alone.
            plates.update(hud, moving, NONE, heads, true, Entity.NONE);
            assertEquals(Map.of(ATLAS, List.of("Atlas", ""), CONTACT, CONTACT_TAG), plates.markers(roster));
            assertNull(plates.marks(ATLAS));
            plates.assertOnHeads(heads);

            // A large battle: an unhovered sensor contact shows only "?".
            List<UnitStatus> crowd = new ArrayList<>(roster);
            for (int id = roster.size() + 1; crowd.size() <= 40; id++) {
                crowd.add(GpuHudFixtures.with(roster.get(LOCUST - 1), Map.of("id", id)));
            }
            plates.update(hud, status(GamePhase.MOVEMENT, crowd), NONE, heads, false, Entity.NONE);
            assertEquals(List.of("?", ""), plates.marker(CONTACT));
            plates.update(hud, status(GamePhase.MOVEMENT, crowd), NONE, heads, false, CONTACT);
            assertEquals(CONTACT_TAG, plates.marker(CONTACT));
        });
    }

    @Test
    void aTagNamesItsUnitWithItsSkillsStatusAndTheHoveredEnemysDistanceOrBestRoll() {
        GpuHudTestStage.run(hud -> {
            List<UnitStatus> roster = roster();
            GpuBattleStatus.Snapshot moving = status(GamePhase.MOVEMENT, roster);
            Map<Integer, Vector2> heads = grid(roster);
            Plates plates = new Plates(hud);

            // Outside a declaration a hovered enemy gives its distance from the focus unit.
            plates.update(hud, moving, NONE, heads, false, TIMBER_WOLF);
            assertEquals(List.of("Timber Wolf", "9 hex"), plates.marker(TIMBER_WOLF));
            assertEquals("A 3/4", line(plates.tag(ATLAS), 1), "The weight class letter, gunnery and piloting");

            // Declaring attacks, it shows the actor's best roll after its status words; an automatic success reads
            // 2+, no roll gives MegaMek's reason, and a roll on another unit is not this unit's.
            GpuBattleStatus.Snapshot firing = status(GamePhase.FIRING, roster);
            plates.update(hud, firing, panels(fire(new GpuFireOrders.Badge(KING_CRAB, 7, 58.3, "")),
                  GpuPhysicalOptions.Snapshot.EMPTY), heads, false, KING_CRAB);
            assertEquals(List.of("King Crab", "PRONE · best 7+ · 58%"), plates.marker(KING_CRAB));
            plates.update(hud, firing, panels(fire(new GpuFireOrders.Badge(KING_CRAB, TargetRoll.AUTOMATIC_SUCCESS,
                  100, "")), GpuPhysicalOptions.Snapshot.EMPTY), heads, false, KING_CRAB);
            assertEquals(List.of("King Crab", "PRONE · best 2+ · 100%"), plates.marker(KING_CRAB));
            plates.update(hud, firing, panels(fire(new GpuFireOrders.Badge(KING_CRAB, TargetRoll.IMPOSSIBLE, 0,
                  "no shot")), GpuPhysicalOptions.Snapshot.EMPTY), heads, false, KING_CRAB);
            assertEquals(List.of("King Crab", "PRONE · no shot"), plates.marker(KING_CRAB));
            plates.update(hud, firing, panels(fire(new GpuFireOrders.Badge(ENEMY_LOCUST, 9, 27.8, "")),
                  GpuPhysicalOptions.Snapshot.EMPTY), heads, false, KING_CRAB);
            assertEquals(List.of("King Crab", "PRONE"), plates.marker(KING_CRAB));

            // The tag names the unit as the client's label style does; a style that names none leaves the tag its
            // status words, and a unit without words its pip, even under the hover.
            List<UnitStatus> named = new ArrayList<>(roster);
            change(named, ATLAS, Map.of("label", "\"ACE\" (AS7-D)", "gunnery", 1, "piloting", 2));
            change(named, WARHAMMER, Map.of("label", ""));
            change(named, KING_CRAB, Map.of("label", ""));
            plates.state.inspected = KING_CRAB;
            plates.update(hud, status(GamePhase.MOVEMENT, named), NONE, heads, false, WARHAMMER);
            assertEquals(List.of("\"ACE\" (AS7-D)", ""), plates.marker(ATLAS));
            assertEquals("A 1/2", line(plates.tag(ATLAS), 1), "The same plate follows a change of crew");
            assertEquals(PIP, plates.marker(WARHAMMER), "Nothing to show: the hovered unit keeps its pip");
            assertEquals(List.of("", "PRONE"), plates.marker(KING_CRAB));
            hud.draw();
        });
    }

    /** With the nameplate key held the King Crab's tag overlaps the Timber Wolf's, which comes first. */
    @Test
    void theShownUnitsTagLiesOverTheOthersAndTheOrderReturnsWithoutIt() {
        GpuHudTestStage.run(hud -> {
            List<UnitStatus> roster = GpuHudFixtures.status().units();
            GpuBattleStatus.Snapshot moving = status(GamePhase.MOVEMENT, roster);
            Map<Integer, Vector2> heads = grid(roster);
            heads.put(TIMBER_WOLF, new Vector2(900, 500));
            heads.put(KING_CRAB, new Vector2(930, 506));
            Plates plates = new Plates(hud);
            plates.state.allNameplates = true;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            Table wolf = plates.tag(TIMBER_WOLF);
            Table crab = plates.tag(KING_CRAB);
            assertTrue(GpuHudTestStage.bounds(wolf).overlaps(GpuHudTestStage.bounds(crab)), "The two tags overlap");
            assertTrue(wolf.getZIndex() < crab.getZIndex(), "In the units' order the King Crab's is drawn last");

            // The Timber Wolf inspected: its tag lies over the King Crab's, also while the King Crab is hovered.
            plates.state.inspected = TIMBER_WOLF;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertTrue(wolf.getZIndex() > crab.getZIndex(), "The shown unit's tag is drawn last");
            plates.update(hud, moving, NONE, heads, false, KING_CRAB);
            assertTrue(wolf.getZIndex() > crab.getZIndex(), "The shown unit wins over the hovered one");

            // Deselected, the hovered Timber Wolf's tag is drawn last; without the hover the units' order returns.
            plates.state.inspected = Entity.NONE;
            plates.update(hud, moving, NONE, heads, false, TIMBER_WOLF);
            assertTrue(wolf.getZIndex() > crab.getZIndex(), "The hovered unit's tag is drawn last");
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertTrue(wolf.getZIndex() < crab.getZIndex(), "The order returns to the units'");
        });
    }

    @Test
    void theBotOrdersOverlayTagsTheUnitsAnAlliedBotSinglesOut() {
        GpuHudTestStage.run(hud -> {
            int opponent = 4;
            List<UnitStatus> roster = new ArrayList<>(GpuHudFixtures.status().units());
            change(roster, BATTLEMASTER, Map.of("ownerId", opponent));
            GpuBattleStatus.Snapshot moving = status(GamePhase.MOVEMENT, roster);
            GpuBots.Behavior behavior = new GpuBots.Behavior(null, null, Map.of(), CardinalEdge.NONE,
                  Map.of(TIMBER_WOLF, 1, KING_CRAB, 4), Set.of(ENEMY_LOCUST));
            GpuBots.BotRow bot = new GpuBots.BotRow(12, "Allied bot", AIType.PRINCESS, 0xFF82E2CE, true, 0, false,
                  behavior, BotStatus.NONE, List.of(), List.of(new GpuBots.EnemyPlayer(opponent, "Opponent", 0, true)),
                  Set.of(), false);
            GpuHudData orders = NONE.withBots(new GpuBots.Snapshot(List.of(bot), List.of(), Map.of()));
            Map<Integer, Vector2> heads = grid(roster);
            Plates plates = new Plates(hud);

            plates.update(hud, moving, orders, heads, false, Entity.NONE);
            Map<Integer, List<String>> expected = pips(roster);
            expected.put(ATLAS, List.of("Atlas", ""));
            expected.put(CONTACT, CONTACT_TAG);
            Map<Integer, List<String>> tagged = new TreeMap<>(expected);
            tagged.put(TIMBER_WOLF, List.of("Timber Wolf", "Highest priority"));
            tagged.put(KING_CRAB, List.of("King Crab", "Low priority"));
            tagged.put(BATTLEMASTER, List.of("BattleMaster", "Blood feud"));
            tagged.put(ENEMY_LOCUST, List.of("Locust", "Ignored"));
            assertEquals(tagged, plates.markers(roster), "The overlay tags the bot's priority, ignored and feud");
            hud.draw();

            plates.preferences = overlays(Map.of("botOrders", false));
            plates.update(hud, moving, orders, heads, false, Entity.NONE);
            assertEquals(expected, plates.markers(roster), "Without the overlay the tags go");
        });
    }

    @Test
    void aPendingDfaReplacesOnlyTheAttackersJumpUntilResolution() {
        GpuHudTestStage.run(hud -> {
            List<UnitStatus> roster = new ArrayList<>(GpuHudFixtures.status().units());
            change(roster, PANTHER, moved("Jumped", 2, true));
            change(roster, PANTHER, Map.of("dfaPending", true));
            change(roster, MARAUDER, moved("Jumped", 3, true));
            Map<Integer, Vector2> heads = grid(roster);
            Plates plates = new Plates(hud);
            plates.state.allNameplates = true;
            plates.update(hud, status(GamePhase.MOVEMENT, roster), NONE, heads, false, Entity.NONE);
            assertEquals("DFA PENDING +2", pill(plates.tag(PANTHER)));
            assertEquals("JUMPED +3", pill(plates.tag(MARAUDER)));
            plates.assertOnHeads(heads);
            hud.draw();

            change(roster, PANTHER, Map.of("done", false));
            plates.update(hud, status(GamePhase.FIRING, roster), NONE, heads, false, Entity.NONE);
            assertEquals("DFA PENDING +2", pill(plates.tag(PANTHER)));
            assertEquals("", pill(plates.tag(MARAUDER)));
            change(roster, PANTHER, Map.of("tmmShown", false));
            plates.update(hud, status(GamePhase.PHYSICAL, roster), NONE, heads, false, Entity.NONE);
            assertEquals("DFA PENDING", pill(plates.tag(PANTHER)));
            change(roster, PANTHER, Map.of("dfaPending", false));
            plates.update(hud, status(GamePhase.PHYSICAL_REPORT, roster), NONE, heads, false, Entity.NONE);
            assertEquals("", pill(plates.tag(PANTHER)));
        });
    }

    @Test
    void onlyAircraftWithPresentedLandingChecksReplaceHeld() {
        GpuHudTestStage.run(hud -> {
            var roster = new ArrayList<>(GpuHudFixtures.status().units());
            change(roster, WARHAMMER, moved("", 0, false));
            change(roster, WARHAMMER, Map.of("label", "Sparrowhawk SPR-H5"));
            change(roster, MARAUDER, moved("", 0, false));
            change(roster, MARAUDER, Map.of("label", "Boeing Jump Bomber"));
            change(roster, PANTHER, moved("", 0, false));
            var moving = status(GamePhase.MOVEMENT, roster);
            var plates = new Plates(hud);
            plates.state.allNameplates = true;
            int round = moving.round();
            var failed = new GpuReportLog.PsrItem(1, round, GamePhase.MOVEMENT, WARHAMMER, 6, 3, false, "",
                  GpuReportLog.CheckKind.LANDING, 30);
            var passed = new GpuReportLog.PsrItem(2, round, GamePhase.MOVEMENT, MARAUDER, 5, 5, true, "",
                  GpuReportLog.CheckKind.LANDING, 0);
            var log = new GpuReportLog.Snapshot(round, GamePhase.MOVEMENT, List.of(), Map.of(), List.of(),
                  List.of(failed, passed), List.of(), List.of());
            plates.state.history.accept(List.of(), UnitPlaybackFixture.scene(), log, unit -> false);
            plates.state.history.advance(0, ignored -> true);
            plates.update(hud, moving, NONE, grid(roster), false, Entity.NONE);
            hud.draw();
            assertEquals("LANDING FAILED", pill(plates.tag(WARHAMMER)));
            assertEquals("LANDED", pill(plates.tag(MARAUDER)));
            assertEquals("HELD", pill(plates.tag(PANTHER)));
        });
    }

    @Test
    void theMoveStatusOverlayDotsTheUnitsToMoveAndSaysHowTheOthersMoved() {
        GpuHudTestStage.run(hud -> {
            List<UnitStatus> roster = new ArrayList<>(GpuHudFixtures.status().units());
            change(roster, WARHAMMER, moved("Ran", 2, true));
            change(roster, TIMBER_WOLF, moved("Walked", 1, false));
            change(roster, MARAUDER, moved("", 0, false));
            GpuBattleStatus.Snapshot moving = status(GamePhase.MOVEMENT, roster);
            Map<Integer, Vector2> heads = grid(roster);
            Plates plates = new Plates(hud);

            // Every tag shown: the units to move lead with the amber dot, the moved ones end with their pill.
            plates.state.allNameplates = true;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            for (int id : List.of(ATLAS, PANTHER, LOCUST, KING_CRAB, BATTLEMASTER, ENEMY_LOCUST)) {
                assertTrue(dotted(plates.tag(id)), "unit " + id + " still moves");
                assertEquals("", pill(plates.tag(id)));
            }
            for (int id : List.of(WARHAMMER, TIMBER_WOLF, MARAUDER, CONTACT)) {
                assertFalse(dotted(plates.tag(id)), "unit " + id + " has no dot");
            }
            assertEquals("RAN +2", pill(plates.tag(WARHAMMER)));
            assertEquals("WALKED", pill(plates.tag(TIMBER_WOLF)), "Without a shown TMM the pill names the gait");
            assertEquals("HELD", pill(plates.tag(MARAUDER)), "A unit that held its position says so");
            assertEquals(List.of("Warhammer", ""), plates.marker(WARHAMMER));
            plates.assertOnHeads(heads);
            hud.draw();

            // Pips: the dot stands over the pip of each unit to move.
            plates.state.allNameplates = false;
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            float plain = plates.pip(WARHAMMER).getHeight();
            assertTrue(plates.pip(PANTHER).getHeight() > plain, "The Panther's pip carries the dot");
            plates.assertOnHeads(heads);

            // The overlay off, or another phase, marks nothing.
            plates.preferences = overlays(Map.of("moveStatus", false));
            plates.update(hud, moving, NONE, heads, false, Entity.NONE);
            assertEquals(plain, plates.pip(PANTHER).getHeight());
            assertFalse(dotted(plates.tag(ATLAS)));
            plates.preferences = GpuHudFixtures.preferences();
            plates.update(hud, status(GamePhase.FIRING, roster), NONE, heads, false, Entity.NONE);
            assertEquals(plain, plates.pip(PANTHER).getHeight());
            assertFalse(dotted(plates.tag(ATLAS)));

            // The acting Atlas's planned stand reads on its plate, and only once planned.
            GpuStandUp.Roll roll = new GpuStandUp.Roll(2, 7, List.of());
            plates.update(hud, moving, standing(new GpuStandUp(false, false, false, roll, null, true, null, false)), heads,
                  false, Entity.NONE);
            assertFalse(line(plates.tag(ATLAS), 2).contains("STAND"), "An unplanned stand reads nowhere");
            plates.update(hud, moving, standing(new GpuStandUp(false, true, false, roll, null, true, null, false)), heads,
                  false, Entity.NONE);
            assertTrue(line(plates.tag(ATLAS), 2).endsWith("STAND 7+"), line(plates.tag(ATLAS), 2));
            plates.update(hud, moving, standing(new GpuStandUp(true, true, false,
                  new GpuStandUp.Roll(2, TargetRoll.AUTOMATIC_SUCCESS, List.of()), null, true, null, false)), heads, false,
                  Entity.NONE);
            assertTrue(line(plates.tag(ATLAS), 2).endsWith("STAND"), "A stand without a roll");

            var destruct = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SELF_DESTRUCT, false, 4, 5, 83,
                  GpuUnitConditions.blast(300), false);
            var shutdown = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SHUTDOWN, 5);
            change(roster, PANTHER, Map.of("conditions", List.of(destruct, shutdown)));
            plates.update(hud, status(GamePhase.MOVEMENT, roster), NONE, heads, false, Entity.NONE);
            assertTrue(UiTestStage.texts(plates.tag(PANTHER)).containsAll(
                  List.of("SELF-DESTRUCT \u00B7 R4 FIRING", "SHUT DOWN")));
            plates.assertOnHeads(heads);
        });
    }

    /**
     * SHOW_NAMEPLATES (Alt) through the HUD's own keys: held, every unit has its tag from the next frame on, and a
     * press on one reaches the board; the window losing the focus ends it, as no release arrives then.
     */
    @Test
    void theHudShowsEveryTagWhileTheNameplateKeyIsHeldUntilTheWindowLosesTheFocus() {
        GpuHudTestStage.run(harness -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            GpuHud hud = new GpuHud(source, harness.theme.skin, new TestBatch(harness.host), new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                hud.resize(harness.width(), harness.height(), 1);
                List<UnitStatus> roster = GpuHudFixtures.status().units();
                GpuBoardSource.Frame frame = GpuHudFixtures.frame(GpuHudFixtures.status(), NONE);
                GpuHud.HudView view = new GpuHud.HudView(false, false, Map.of(), grid(roster), Map.of(), null,
                      Entity.NONE);
                Group root = hud.stage.getRoot();
                Map<Integer, List<String>> pips = pips(roster);
                pips.put(ATLAS, List.of("Atlas", ""));
                pips.put(CONTACT, CONTACT_TAG);
                hud.update(frame, view, null, GpuHudFixtures.preferences());
                assertEquals(pips, markers(root, roster));

                assertTrue(hud.keyDown(Keys.ALT_LEFT, KeyEvent.VK_ALT, ALT_DOWN_MASK));
                hud.update(frame, view, null, GpuHudFixtures.preferences());
                assertEquals(roster.size(), markers(root, roster).values().stream()
                      .filter(marker -> !marker.equals(PIP)).count(), "Every unit's tag");
                Rectangle tag = GpuHudTestStage.bounds(root.findActor("nameplate-" + KING_CRAB));
                Vector2 press = hud.stage.stageToScreenCoordinates(new Vector2(tag.x + tag.width / 2,
                      tag.y + tag.height / 2));
                assertFalse(hud.hit(Math.round(press.x), Math.round(press.y)), "A press on a plate reaches the board");

                hud.focusLost();
                hud.update(frame, view, null, GpuHudFixtures.preferences());
                assertEquals(pips, markers(root, roster), "The focus loss ends the plates");
            } finally {
                hud.dispose();
            }
        });
    }

    /** An orthographic camera keeps a point's screen place whatever its depth, so only the rule hides a plate. */
    @Test
    void anAnchorBehindTheCameraHasNoHead() {
        Camera camera = Camera.orthographic(1920, 1080);
        camera.position.set(0, 0, 100);
        camera.update();
        Vector2 ahead = GpuNameplates.project(camera, new Vector3(200, 100, 0));
        assertEquals(1160, ahead.x, .01f);
        assertEquals(640, ahead.y, .01f);
        assertNull(GpuNameplates.project(camera, new Vector3(200, 100, 300)), "No head behind the camera");
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * The fixture's roster with board label marks on every unit but the sensor contact, the King Crab prone and the
     * enemy Locust destroyed.
     */
    private static List<UnitStatus> roster() {
        List<UnitStatus> roster = new ArrayList<>();
        for (UnitStatus unit : GpuHudFixtures.status().units()) {
            roster.add(unit.sensorContact() ? unit
                  : GpuHudFixtures.with(unit, Map.of("marks", new GpuBattleStatus.Marks(0xFFE8C25A, 0xFF10C410, 0xFF10C410))));
        }
        change(roster, KING_CRAB, Map.of("statusWords", List.of(PRONE)));
        change(roster, ENEMY_LOCUST, Map.of("pending", false, "destroyed", true));
        return roster;
    }

    /** Every unit of {@link #roster} as the nameplate key shows it: its label over its status words. */
    private static Map<Integer, List<String>> allTags() {
        return new TreeMap<>(Map.of(ATLAS, List.of("Atlas", ""), WARHAMMER, List.of("Warhammer", ""),
              MARAUDER, List.of("Marauder", ""), PANTHER, List.of("Panther", ""), LOCUST, List.of("Locust", ""),
              TIMBER_WOLF, List.of("Timber Wolf", ""), KING_CRAB, List.of("King Crab", "PRONE"), BATTLEMASTER,
              List.of("BattleMaster", ""), CONTACT, CONTACT_TAG, ENEMY_LOCUST, List.of("Locust", "destroyed")));
    }

    /** Every unit's pip, to be overridden by the units that show a tag or nothing. */
    private static Map<Integer, List<String>> pips(List<UnitStatus> units) {
        Map<Integer, List<String>> pips = new TreeMap<>();
        units.forEach(unit -> pips.put(unit.id(), PIP));
        return pips;
    }

    /** Heads apart on a grid of five columns, so that every unit's tag can show without touching another. */
    private static Map<Integer, Vector2> grid(List<UnitStatus> units) {
        Map<Integer, Vector2> heads = new HashMap<>();
        for (UnitStatus unit : units) {
            heads.put(unit.id(), new Vector2(200 + (unit.id() - 1) % 5 * 380, 700 - (unit.id() - 1) / 5 * 300));
        }
        return heads;
    }

    /** The local turn of {@code phase} with the Atlas acting and the given units. */
    private static GpuBattleStatus.Snapshot status(GamePhase phase, List<UnitStatus> units) {
        GpuBattleStatus.Snapshot mock = GpuHudFixtures.status();
        return new GpuBattleStatus.Snapshot(mock.round(), phase, true, mock.localPlayerId(), ATLAS, mock.turns(),
              mock.turnIndex(), units, mock.initiative(), false);
    }

    private static GpuHudData panels(GpuFireOrders.Snapshot fire, GpuPhysicalOptions.Snapshot physical) {
        return GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, fire, physical, GpuUnitRecord.Snapshot.EMPTY);
    }

    /** The Atlas's orders on the Timber Wolf (A, primary, focused) and the BattleMaster (B). */
    private static GpuFireOrders.Snapshot fire(GpuFireOrders.Badge hoverBest) {
        return new GpuFireOrders.Snapshot(true, true, ATLAS,
              new GpuFireOrders.Focus(TargetKey.unit(TIMBER_WOLF), "Timber Wolf", null), -1, List.of(),
              List.of(new GpuFireOrders.Target(TargetKey.unit(TIMBER_WOLF), 'A', "Timber Wolf", true, 0, true, null),
                    new GpuFireOrders.Target(TargetKey.unit(BATTLEMASTER), 'B', "BattleMaster", false, 1, true,
                          null)), List.of(), 0, false, false, "", null, null, null, List.of(), hoverBest, Map.of(), 0,
              0, null);
    }

    /** The Atlas's plan without a route, its stand as given. */
    private static GpuHudData standing(GpuStandUp stand) {
        GpuMovePlan.Snapshot plan = new GpuMovePlan.Snapshot(true, true, false, ATLAS, GpuMovePlan.Mode.AUTO, false,
              "", List.of(), List.of(), List.of(), null, 0, 0, 3, EntityMovementType.MOVE_NONE, "", false, 0, 0, true,
              List.of(), false, false, true, Map.of(), Set.of(), 0, false, false,
              GpuMovePlan.Traits.MEK.withStand(stand));
        return GpuHudFixtures.panels(plan, GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY,
              GpuUnitRecord.Snapshot.EMPTY);
    }

    /** What changes in a unit done moving: its gait ("" for holding its position) and target movement modifier. */
    private static Map<String, ?> moved(String gait, int tmm, boolean tmmShown) {
        return Map.of("moved", gait, "tmm", tmm, "tmmShown", tmmShown, "canActNow", false, "pending", false, "done",
              true, "moveRgb", 0x6FCF97);
    }

    /** The test preferences with these overlay settings changed. */
    private static GpuBoardSource.UiPreferences overlays(Map<String, Boolean> changes) {
        return GpuHudFixtures.with(GpuHudFixtures.preferences(), Map.of("overlays",
              GpuHudFixtures.with(GpuBoardSource.UiPreferences.Overlays.DEFAULTS, changes)));
    }

    /** Replaces the roster unit {@code id} by itself with {@code changes}. */
    private static void change(List<UnitStatus> roster, int id, Map<String, ?> changes) {
        roster.set(id - 1, GpuHudFixtures.with(roster.get(id - 1), changes));
    }

    // ------------------------------------------------------------------ reading the plates

    /** The unit's marker under {@code root}: its tag's name and sub-line, {@link #PIP}, or null without one. */
    private static List<String> marker(Group root, int id) {
        Table tag = root.findActor("nameplate-" + id);
        if (tag != null) {
            return List.of(line(tag, 0), line(tag, 2));
        }
        return root.findActor("pip-" + id) != null ? PIP : null;
    }

    /** Every unit's marker by id under {@code root}, for the ids that have one. */
    private static Map<Integer, List<String>> markers(Group root, List<UnitStatus> units) {
        Map<Integer, List<String>> markers = new TreeMap<>();
        for (UnitStatus unit : units) {
            List<String> marker = marker(root, unit.id());
            if (marker != null) {
                markers.put(unit.id(), marker);
            }
        }
        return markers;
    }

    /** A tag's name (0), chip (1: weight class and skills) or sub-line (2). */
    private static String line(Table tag, int index) {
        List<Actor> labels = ((Table) tag.getChild(0)).getChildren().stream().filter(Label.class::isInstance)
              .toList();
        return ((Label) labels.get(index)).getText().toString();
    }

    /** Whether the tag's name row has the Move status overlay's dot. */
    private static boolean dotted(Table tag) {
        return ((Table) tag.getChild(0)).getChildren().stream().anyMatch(Image.class::isInstance);
    }

    /** The text of the tag's Move status pill, or "" without one. */
    private static String pill(Table tag) {
        for (Actor child : ((Table) tag.getChild(0)).getChildren()) {
            if (child instanceof Container<?> container && container.getActor() instanceof Label label) {
                return label.getText().toString();
            }
        }
        return "";
    }
}
