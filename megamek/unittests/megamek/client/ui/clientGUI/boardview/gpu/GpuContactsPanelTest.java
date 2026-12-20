/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.CONTACT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBattleStatus.UnitStatus;
import megamek.client.ui.clientGUI.boardview.gpu.GpuFirePreview.Contact;
import megamek.client.ui.clientGUI.boardview.gpu.GpuFirePreview.Line;
import megamek.client.ui.clientGUI.boardview.gpu.GpuFirePreview.Side;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Table;
import megamek.common.board.Coords;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The contacts panel in the right column as a player uses it: the enemies' rows, and during movement the fire
 * preview's rows with the open row's weapons and the guide toggles. The preview records are display values, as the
 * client would publish them.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuContactsPanelTest {
    private static final GpuBattleStatus.Snapshot MOCK = GpuHudFixtures.status();
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    private static final int LOCUST = 10;
    private static final String OUT_OF_ARC = Messages.getString("WeaponAttackAction.OutOfArc");

    /** The panel under test with the HUD state it reads and the menu it opens. */
    private static final class Panel {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuContextMenu menu = mock(GpuContextMenu.class);
        final GpuContactsPanel contacts;
        final Table root;

        Panel(GpuHudTestStage hud) {
            // Pinned open: unpinned, it shows as its rail until the pointer rests on it.
            state.contactsPinned = true;
            // The HUD's selection rule inspects an enemy: a row's click hands it the row's unit.
            contacts = new GpuContactsPanel(hud.kit, mock(GpuBoardSource.class), state, menu,
                  id -> state.inspected = id);
            root = (Table) contacts.actor();
            hud.window.addActor(root);
        }

        /**
         * One frame as the HUD gives it: the status through the state's focus rule, then the panel in the right
         * column, below the minimap and above the chat button, at most as tall as its content. The second pass
         * settles the wrapped lines, whose height follows the width of the first.
         */
        void show(GpuHudTestStage hud, GpuBattleStatus.Snapshot status, GpuFirePreview.Snapshot preview) {
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            status.units().stream().map(UnitStatus::icon).filter(Objects::nonNull).forEach(hud.sprites::add);
            GpuHud.Metrics metrics = GpuHud.Metrics.of(hud.width(), hud.height());
            GpuHudData panels = new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY,
                  GpuFireOrders.Snapshot.EMPTY, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY,
                  preview, GpuChat.Snapshot.EMPTY, GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE,
                  GpuPlayers.Snapshot.EMPTY);
            contacts.update(new GpuHud.Inputs(new GpuBoardSource.Frame(null, List.of(), null, List.of(), "", null, 0,
                  "", null, GpuReportLog.Snapshot.EMPTY, status, panels), GpuHud.HudView.EMPTY, null,
                  GpuHudFixtures.preferences(), metrics, List.of()));
            float top = 90 + (metrics.lowHeight() ? 180 : 210) + 12;
            for (int pass = 0; pass < 2; pass++) {
                root.setWidth(metrics.right());
                root.validate();
                float height = Math.min(root.getPrefHeight(), hud.height() - 70 - top);
                root.setBounds(hud.width() - metrics.gap() - metrics.right(), hud.height() - top - height,
                      metrics.right(), height);
                root.validate();
            }
            hud.draw();
        }

        <T extends Actor> T find(String name) {
            T actor = root.findActor(name);
            assertNotNull(actor, name);
            return actor;
        }

        /** The unit ids of the shown actors named {@code prefix} and an id, top to bottom. */
        List<Integer> ids(String prefix) {
            List<Integer> ids = new ArrayList<>();
            collect(root, prefix, ids);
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
    }

    @Test
    void aRowsClickInspectsItsEnemyWhichOpensItsWeaponsARightClickOpensItsMenuAndTheTogglesFlipTheGuides() {
        GpuHudTestStage.run(hud -> {
            Panel panel = new Panel(hud);
            // Unpinned, the panel is its rail, which lists the contacts as the open list does.
            panel.state.contactsPinned = false;
            panel.show(hud, MOCK, GpuFirePreview.Snapshot.NONE);
            assertTrue(panel.contacts.folded());
            assertEquals(List.of(TIMBER_WOLF, KING_CRAB, BATTLEMASTER, CONTACT, LOCUST), panel.ids("contacts-unit-"));
            panel.state.contactsPinned = true;
            GpuFirePreview.Snapshot preview = preview();
            panel.show(hud, MOCK, preview);

            // The open row is the inspected enemy: a row's click inspects its enemy, which opens its weapons; another
            // row's click moves both; the open row's click ends the inspection, which closes it.
            hud.click(panel.find("contacts-preview-" + KING_CRAB));
            panel.show(hud, MOCK, preview);
            assertEquals(KING_CRAB, panel.state.inspected);
            assertEquals(List.of(KING_CRAB), panel.ids("contacts-detail-"));
            hud.click(panel.find("contacts-preview-" + TIMBER_WOLF));
            panel.show(hud, MOCK, preview);
            assertEquals(List.of(TIMBER_WOLF), panel.ids("contacts-detail-"));
            // Its own weapons that cannot fire say why; of the enemy's, only those that can fire back are listed.
            List<String> detail = UiTestStage.texts(panel.find("contacts-detail-" + TIMBER_WOLF));
            assertTrue(detail.containsAll(List.of("AC/20", OUT_OF_ARC, "ER Medium Laser")), detail.toString());
            assertFalse(detail.contains("Machine Gun"), detail.toString());
            hud.click(panel.find("contacts-preview-" + TIMBER_WOLF));
            panel.show(hud, MOCK, preview);
            assertEquals(Entity.NONE, panel.state.inspected);
            assertEquals(List.of(), panel.ids("contacts-detail-"));
            // An enemy inspected elsewhere, on the board or in another list, opens its row too.
            panel.state.inspected = KING_CRAB;
            panel.show(hud, MOCK, preview);
            assertEquals(List.of(KING_CRAB), panel.ids("contacts-detail-"));
            panel.state.inspected = Entity.NONE;
            panel.show(hud, MOCK, preview);

            // A sensor contact's row has no weapons and no menu; a unit's right click opens its menu and nothing else.
            hud.click(panel.find("contacts-preview-" + CONTACT));
            UiTestStage.click(hud.stage, panel.find("contacts-preview-" + CONTACT), Buttons.RIGHT);
            verify(panel.menu, never()).open(any(), eq(CONTACT), anyFloat(), anyFloat());
            UiTestStage.click(hud.stage, panel.find("contacts-preview-" + KING_CRAB), Buttons.RIGHT);
            verify(panel.menu).open(eq(unit(KING_CRAB).position()), eq(KING_CRAB), anyFloat(), anyFloat());
            assertEquals(Entity.NONE, panel.state.inspected);

            // The guide toggles start pressed and flip the board's guides.
            assertTrue(panel.contacts.outgoingGuides() && panel.contacts.incomingGuides());
            hud.click(panel.find("contacts-outgoing"));
            assertFalse(panel.contacts.outgoingGuides());
            hud.click(panel.find("contacts-incoming"));
            assertFalse(panel.contacts.incomingGuides());
            hud.click(panel.find("contacts-outgoing"));
            assertTrue(panel.contacts.outgoingGuides());

            // Without a preview the column lists the contacts. Its header counts the enemies still to move, the
            // sensor contact not among them; a click inspects, and a right click opens a sensor contact's menu too.
            panel.show(hud, MOCK, GpuFirePreview.Snapshot.NONE);
            assertEquals(List.of("5", "4"), UiTestStage.texts(panel.find("contacts-header")).subList(1, 3));
            hud.click(panel.find("contacts-unit-" + BATTLEMASTER));
            assertEquals(BATTLEMASTER, panel.state.inspected);
            UiTestStage.click(hud.stage, panel.find("contacts-unit-" + CONTACT), Buttons.RIGHT);
            verify(panel.menu).open(eq(unit(CONTACT).position()), eq(CONTACT), anyFloat(), anyFloat());
        });
    }

    @Test
    void aLargeBattlesContactsAndPreviewScrollInTheirColumnAtEveryWindowSize() {
        GpuHudTestStage.run(hud -> {
            // 56 enemies in reach of the Atlas, each with the weapons of an open row.
            List<UnitStatus> units = new ArrayList<>(MOCK.units().stream()
                  .filter(unit -> unit.side() == GpuBattleStatus.Side.OWN).toList());
            int[] pattern = { TIMBER_WOLF, LOCUST, BATTLEMASTER };
            IntStream.range(0, 56).forEach(index -> units.add(copy(unit(pattern[index % 3]), 300 + index)));
            GpuBattleStatus.Snapshot large = new GpuBattleStatus.Snapshot(MOCK.round(), MOCK.phase(), true,
                  MOCK.localPlayerId(), ATLAS, MOCK.turns(), 0, units, List.of(), false);
            Side salvo = side(5, 7, line("AC/20", 5, 83.33), line("LRM 20", 5, 83.33), line("SRM 6", 5, 83.33),
                  line("Medium Laser", 8, 41.67), line("Medium Laser", 8, 41.67), blocked("Medium Laser"),
                  blocked("Medium Laser"));
            GpuFirePreview.Snapshot preview = preview(56, IntStream.range(0, 56).mapToObj(index -> new Contact(
                  300 + index, false, 6 + index / 8, salvo, side(4, 7, line("ER Large Laser", 5, 83.33)))).toList());
            Panel panel = new Panel(hud);
            panel.state.inspected = 300;
            for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
                hud.size(size[0], size[1]);
                for (GpuFirePreview.Snapshot shown : List.of(preview, GpuFirePreview.Snapshot.NONE)) {
                    panel.show(hud, large, shown);
                    // In the window, and no row or weapon line wider than the narrow column.
                    hud.assertLayout(panel.root);
                    assertEquals(shown.active() ? List.of(300) : List.of(), panel.ids("contacts-detail-"));
                    assertTrue(panel.<ScrollPane>find("contacts-list").isScrollY(), "the list scrolls at " + size[0]);
                }
            }
        });
    }

    /**
     * The Atlas's walk two hexes north: the Timber Wolf's and the King Crab's weapons, the Timber Wolf's return fire
     * with a weapon out of arc, the Locust out of reach and the Archer a sensor return.
     */
    private static GpuFirePreview.Snapshot preview() {
        return preview(2, List.of(
              new Contact(TIMBER_WOLF, false, 7, side(2, 3, line("AC/20", 8, 41.67), line("LRM 20", 4, 91.67),
                    blocked("Medium Laser")), side(2, 3, line("ER Large Laser", 3, 97.22),
                    line("ER Medium Laser", 5, 83.33), blocked("Machine Gun"))),
              new Contact(KING_CRAB, false, 9, side(1, 2, line("AC/20", 6, 72.22), blocked("Medium Laser")),
                    Side.NONE),
              new Contact(LOCUST, false, 11, side(0, 3), Side.NONE),
              new Contact(CONTACT, true, 13, Side.NONE, Side.NONE)));
    }

    /** A complete preview from the Atlas's destination with {@code count} targets and threats. */
    private static GpuFirePreview.Snapshot preview(int count, List<Contact> contacts) {
        return new GpuFirePreview.Snapshot(true, true, ATLAS, true, new Coords(14, 11), 0, 0, "Walked", 1, 0, "",
              false, count, count, contacts);
    }

    /** A salvo of {@code available} of {@code total} weapons, torso forward; its best roll is its first line's. */
    private static Side side(int available, int total, Line... lines) {
        return new Side("", 0, false, available, total, available == 0 ? TargetRoll.IMPOSSIBLE : lines[0].value(),
              available == 0 ? 0 : lines[0].odds(), List.of(lines));
    }

    private static Line line(String weapon, int value, double odds) {
        return new Line(weapon, "RT", value, odds, "");
    }

    private static Line blocked(String weapon) {
        return new Line(weapon, "CT(R)", TargetRoll.IMPOSSIBLE, 0, OUT_OF_ARC);
    }

    private static UnitStatus unit(int id) {
        return MOCK.units().stream().filter(unit -> unit.id() == id).findFirst().orElseThrow();
    }

    private static UnitStatus copy(UnitStatus unit, int id) {
        return new UnitStatus(id, unit.side(), unit.sensorContact(), unit.name(), unit.chassis(), unit.model(),
              unit.tons(), unit.weightClass(), unit.formation(), unit.pilot(), unit.gunnery(), unit.piloting(),
              unit.armor(), unit.structure(), unit.heat(), unit.heatRgb(), unit.heatCapacity(), unit.walk(), unit.run(),
              unit.jump(), unit.moved(), unit.mpUsed(), unit.hexesMoved(), unit.facing(), unit.tmm(),
              unit.canActNow(), unit.pending(), unit.done(), unit.destroyed(), unit.damageLevel(),
              unit.destroyedLocations(), unit.heatEffects(), unit.position(), unit.boardId(), unit.icon(),
              unit.statusWords(), unit.weightClassIndex(), unit.declaredAttacks(), unit.ownerId(), unit.statusTiles());
    }
}
