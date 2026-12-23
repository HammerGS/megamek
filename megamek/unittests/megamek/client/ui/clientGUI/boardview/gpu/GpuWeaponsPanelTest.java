/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.ScrollPane;
import megamek.client.ui.widgets.Touchable;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.rolls.TargetRoll;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The weapons panel and the solution card in the slots the HUD gives them: what they show of the orders, the commands
 * their controls post, Esc and the card's close button, the read-only draft, their layout at the three window sizes,
 * the short column's scrolling with the selected row kept in view, a weapon row dragged to another place, and Alpha
 * Strike over a real FiringDisplay. The other orders are display values, as the fire orders publish them.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuWeaponsPanelTest {
    private static final GpuBattleStatus.Snapshot MOCK = GpuHudFixtures.status();
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    /** The Atlas's weapons in the Unit Display's order, by equipment number. */
    private static final int AC20 = 1;
    private static final int LRM = 2;
    private static final int SRM = 3;
    private static final int LASER_LA = 4;
    private static final int LASER_RA = 5;
    private static final int REAR = 6;
    private static final int REAR_2 = 7;
    /** The right column at 1920 x 1080, tall enough for every row, with the card under it. */
    private static final int COLUMN_X = 1590;
    private static final int COLUMN_TOP = 20;
    /** The narrow column at 1280 x 720, too short for its rows, with the card beside it. */
    private static final int COMPACT_X = 994;
    private static final int COMPACT_TOP = 282;
    private static final int COMPACT_BESIDE = 712;
    /** The top of the HUD's minimap above the column, and of a card beside the column. */
    private static final int MINIMAP_TOP = 90;
    private static final String DASH = "—";

    /** The panel and the card in their HUD slots, with the HUD state and the context menu. */
    private static final class Column {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuContextMenu menu;
        final GpuWeaponsPanel weapons;
        final GpuSolutionCard solution;
        final Container<Actor> weaponsSlot;
        final Container<Actor> solutionSlot;

        Column(GpuHudTestStage hud, GpuBoardSource source) {
            menu = new GpuContextMenu(hud.kit, source, state, id -> { }, hex -> null);
            weapons = new GpuWeaponsPanel(hud.kit, source, state, menu);
            solution = new GpuSolutionCard(hud.kit, source, state);
            weaponsSlot = slot(hud, weapons.actor());
            solutionSlot = slot(hud, solution.actor());
            Actor popover = menu.actor();
            popover.setBounds(0, 0, hud.width(), hud.height());
            hud.window.addActor(popover);
        }

        /** As GpuHud's panel slots: top-aligned, filling the width; the panel takes the presses on its area. */
        private static Container<Actor> slot(GpuHudTestStage hud, Actor actor) {
            actor.setTouchable(Touchable.enabled);
            Container<Actor> slot = new Container<>(actor).top().fillX();
            slot.setTouchable(Touchable.childrenOnly);
            hud.window.addActor(slot);
            return slot;
        }

        /** One frame: the status through the HUD state's rules, then the menu, the panel and the card. */
        Column update(GpuHudTestStage hud, GpuBattleStatus.Snapshot status, GpuFireOrders.Snapshot fire) {
            state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
            var frame = GpuHudFixtures.frame(status, GpuHudFixtures.panels(
                  GpuMovePlan.Snapshot.EMPTY, fire, GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY));
            var save = new BoardScene.Command(ClientGUI.FIRE_SAVE_WEAPON_ORDER + ":Save", true,
                  () -> { throw new AssertionError("Do not save the hidden display's entity"); });
            GpuHud.Inputs inputs = new GpuHud.Inputs(
                  GpuHudFixtures.with(frame, Map.of("globalCommands", List.of(save))),
                  GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences(),
                  GpuHud.Metrics.of(hud.width(), hud.height()), List.of());
            menu.update(inputs);
            weapons.update(inputs);
            solution.update(inputs);
            return this;
        }

        /**
         * Places both slots as GpuHud.layout places them and draws the frame: the column {@code width} wide at
         * {@code x} from {@code top} to 70 above the window's bottom, less the card and its 12-unit gap while the card
         * sits under it; the card beside the column at ({@code besideX}, 90) when {@code besideX} is not negative.
         */
        Column place(GpuHudTestStage hud, float x, float top, float width, float besideX) {
            float bottom = hud.height() - 70;
            float card = solution.actor().isVisible() ? solutionSlot.getPrefHeight() : 0;
            boolean under = besideX < 0 && card > 0;
            set(hud, weaponsSlot, x, top, width, (under ? bottom - card - 12 : bottom) - top);
            set(hud, solutionSlot, under ? x : besideX, under ? bottom - card : MINIMAP_TOP, width, card);
            weaponsSlot.validate();
            solutionSlot.validate();
            hud.draw();
            return this;
        }

        private static void set(GpuHudTestStage hud, Container<Actor> slot, float x, float top, float width,
              float height) {
            slot.setBounds(x, hud.height() - top - Math.max(0, height), width, Math.max(0, height));
        }

        <T extends Actor> T find(String name) {
            T actor = ((Group) weapons.actor()).findActor(name);
            if (actor == null) {
                actor = ((Group) solution.actor()).findActor(name);
            }
            assertNotNull(actor, name);
            return actor;
        }

        /** The shown texts under the named actor, in drawing order. */
        List<String> texts(String name) {
            return UiTestStage.texts(find(name));
        }

        UiPopover popover() {
            return ((Group) menu.actor()).findActor("context-menu-popover");
        }
    }

    /**
     * The orders as the panel and the card show them, and what the controls post: the slots remove, retarget and
     * assign; a name arms and selects its weapon, and a pill then focuses its enemy and assigns the armed weapon
     * once; the selected name deselects; a right click opens the weapon menu; the ammunition select loads the bin
     * chosen by its carrier and number; Esc disarms, then deselects, then goes on; the card's close button disarms
     * and deselects; Alpha Strike assigns every weapon to the focus.
     */
    @Test
    void thePanelAndTheCardShowTheOrdersAndTheirControlsPostTheCommands() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.fire()).thenReturn(fire);
            GpuUnitRecord records = mock(GpuUnitRecord.class);
            when(source.record()).thenReturn(records);
            Column column = new Column(hud, source);
            Consumer<GpuFireOrders.Snapshot> show = orders -> column.update(hud, firing(), orders).place(hud,
                  COLUMN_X, COLUMN_TOP, 310, -1);
            show.accept(twoTargets());
            assertEquals(List.of("WEAPONS", "5 / 7 queued", "SAVE AS DEFAULT"), column.texts("weapons-header"));
            hud.click(column.find(ClientGUI.FIRE_SAVE_WEAPON_ORDER));
            verify(records).saveWeaponOrder(ATLAS);
            assertEquals(List.of("A", "Timber Wolf", "B", "BattleMaster"), column.texts("weapons-pills"));
            assertEquals("Assign weapon → A · Timber Wolf", String.join(" ", column.texts("weapons-assign")));
            assertEquals(List.of("AC/20", "RT · 20 dmg · 7 heat", "[RT] AC/20  (8)", "7+", "58%", "A"),
                  column.texts("weapons-row-" + AC20));
            assertEquals(List.of("LRM 20", "LT · 1×20 dmg · 6 heat", "[LT] LRM 20  (11)", "8+", "42%",
                  "B"), column.texts("weapons-row-" + LRM));
            assertEquals(List.of("MEDIUM LASER", "CT(R) · 5 dmg · 3 heat · ", "rear arc only", DASH,
                  DASH), column.texts("weapons-row-" + REAR));
            assertEquals(List.of("HEAT IF FIRED", "0 → 24 · −20 at end = 4",
                  "No heat effects at the end of the turn"), column.texts("weapons-heat"));
            assertEquals("AC/20 → A · TIMBER WOLF · 7+", String.join("", column.texts("solution-header")));
            assertEquals(List.of("S 3", "M 6", "L 9", "Forward arc"), column.texts("solution-ranges"));
            assertEquals("Gunnery (Hayes) 3 · Attacker walk +1 · Target moved 3 hexes +1 · Medium range"
                  + " (5) +2", String.join(" ", column.texts("solution-modifiers")));
            assertEquals("Range 5 hexes · roll 2d6 ≥ 7 · 58%", String.join(" ", column.texts("solution-result")));

            // With the Timber Wolf focused its letter removes the attack; a weapon without a shot has a dead slot.
            hud.click(column.find("weapons-slot-" + LASER_LA));
            verify(fire).remove(LASER_LA);
            assertTrue(((UiButton) column.find("weapons-slot-" + REAR)).isDisabled());

            // Weapon-first: the LRM's name arms and selects it; the BattleMaster's pill assigns it once.
            hud.click(column.find("weapons-name-" + LRM));
            assertEquals(LRM, column.state.armedWeapon);
            verify(fire).selectWeapon(LRM);
            show.accept(twoTargets());
            // No assign line while a weapon is armed: its row shows it selected.
            Actor assignLine = ((Group) column.weapons.actor()).findActor("weapons-assign");
            assertTrue(assignLine == null || !UiTestStage.shown(assignLine), "no line for the armed weapon");
            hud.click(column.find("weapons-pill-" + BATTLEMASTER));
            verify(fire).focusTarget(TargetKey.unit(BATTLEMASTER));
            verify(fire).assign(LRM, TargetKey.unit(BATTLEMASTER));
            assertEquals(-1, column.state.armedWeapon);
            // The selected AC/20's name deselects it.
            hud.click(column.find("weapons-name-" + AC20));
            verify(fire).selectWeapon(-1);

            // A right click opens the weapon's menu.
            UiTestStage.click(hud.stage, column.find("weapons-row-" + AC20), Buttons.RIGHT);
            assertTrue(column.popover().isVisible());
            assertTrue(UiTestStage.texts(column.popover()).containsAll(List.of("AC/20", "RT · 20 dmg · 7 heat",
                  "Hide solution and arc")), "the AC/20's menu: " + UiTestStage.texts(column.popover()));
            column.menu.cancel();

            // The select lists the bins and posts the one picked, by carrier and number.
            hud.click(column.find("weapons-ammo-" + AC20));
            List<UiButton> bins = items(column.popover());
            assertEquals(List.of("[RT] AC/20  (8)", "[RT] AC/20 Armor-Piercing  (4)"), bins.stream()
                  .map(item -> item.getText().toString()).toList());
            hud.click(bins.get(1));
            verify(fire).setAmmo(AC20, new GpuUnitRecord.AmmoChoice(ATLAS, 12, "[RT] AC/20 Armor-Piercing  (4)"));

            // Esc disarms, then deselects, then goes on down the chain while the deselection is posted.
            clearInvocations(fire);
            column.state.armedWeapon = SRM;
            assertTrue(column.weapons.cancel());
            assertEquals(-1, column.state.armedWeapon);
            verify(fire, never()).selectWeapon(anyInt());
            assertTrue(column.weapons.cancel());
            verify(fire).selectWeapon(-1);
            assertFalse(column.weapons.cancel());

            // The card's close button disarms and deselects.
            clearInvocations(fire);
            column.state.armedWeapon = SRM;
            hud.click(column.find("solution-close"));
            verify(fire).selectWeapon(-1);
            assertEquals(-1, column.state.armedWeapon);

            // The focused King Crab has no attack: a "+" pill, and the slots retarget or assign to it.
            GpuFireOrders.Snapshot two = twoTargets();
            show.accept(orders(new GpuFireOrders.Focus(TargetKey.unit(KING_CRAB), "King Crab", null), AC20,
                  weapons(KING_CRAB, 9, 27.8), two.targets(), two.attacks(), two.solution()));
            assertEquals(List.of("+", "King Crab"), column.texts("weapons-pill-" + KING_CRAB));
            hud.click(column.find("weapons-slot-" + LASER_LA));
            verify(fire).retarget(LASER_LA, TargetKey.unit(KING_CRAB));
            UiButton plus = column.find("weapons-slot-" + REAR_2);
            assertEquals("+", plus.getText().toString());
            hud.click(plus);
            verify(fire).assign(REAR_2, TargetKey.unit(KING_CRAB));
            column.state.armedWeapon = SRM;
            hud.click(column.find("weapons-alpha-strike"));
            verify(fire).assignAll(TargetKey.unit(KING_CRAB));
            assertEquals(-1, column.state.armedWeapon);
        });
    }

    /** On another player's turn the own focus unit's draft is read-only, with no pills, slots, heat or card. */
    @Test
    void anotherPlayersTurnShowsTheDraftWithoutControls() {
        GpuHudTestStage.run(hud -> {
            GpuFireOrders.Snapshot draft = new GpuFireOrders.Snapshot(true, false, ATLAS, GpuFireOrders.Focus.NONE, -1,
                  List.of(), List.of(), List.of(attack(AC20, TIMBER_WOLF, "AC/20", "RT", "[RT] AC/20  (8)", 7, 58.3),
                  attack(LRM, BATTLEMASTER, "LRM 20", "LT", "[LT] LRM 20  (11)", 8, 41.7)), 0, false, false, "",
                  null, null, null, List.of(), null, Map.of(), 4, 0, null);
            Column column = new Column(hud, mock(GpuBoardSource.class)).update(hud,
                  status(GamePhase.FIRING, false, Entity.NONE), draft).place(hud, COLUMN_X, COLUMN_TOP, 310, -1);
            assertEquals(List.of("WEAPONS", "Atlas AS7-D · 2 drafted"), column.texts("weapons-header"));
            assertEquals(List.of("AC/20", "RT → Timber Wolf Prime", "[RT] AC/20  (8)", "7+", "58%", "LRM 20",
                  "LT → BattleMaster BLR-1G", "[LT] LRM 20  (11)", "8+", "42%"), column.texts("weapons-list"));
            assertFalse(column.solution.actor().isVisible(), "a draft has no solution");
            Group panel = (Group) column.weapons.actor();
            for (String control : List.of("weapons-heat", "weapons-pills", "weapons-alpha-strike",
                  "weapons-slot-" + AC20)) {
                assertNull(panel.findActor(control), control);
            }
            assertFalse(column.weapons.cancel(), "Esc goes on: nothing is armed or selected in a draft");
        });
    }

    /**
     * In the window, inside its own width, clear of the minimap and of each other at the three sizes, with a whole
     * weapon row above the fixed footer; a long target name ends in the ellipsis and the roll after it stays whole.
     */
    @Test
    void thePanelAndTheCardFitTheWindowAtEverySizeAndALongTargetNameLeavesTheRollWhole() {
        GpuHudTestStage.run(hud -> {
            GpuFireOrders.Snapshot three = threeTargets();
            List<GpuFireOrders.Target> targets = new ArrayList<>(three.targets());
            targets.set(0, target(TIMBER_WOLF, 'A', "Mad Cat (Timber Wolf) Prime", true, 0));
            GpuFireOrders.Snapshot fire = orders(three.focus(), AC20, three.weapons(), targets, three.attacks(),
                  three.solution());
            for (int[] size : new int[][] { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } }) {
                hud.size(size[0], size[1]);
                GpuHud.Metrics metrics = GpuHud.Metrics.of(size[0], size[1]);
                hud.window.clearChildren();
                Column column = new Column(hud, mock(GpuBoardSource.class)).update(hud, firing(), fire);
                float x = size[0] - metrics.gap() - metrics.right();
                float minimap = metrics.lowHeight() ? 178 : 208;
                minimap = Math.min(minimap, size[1] - MINIMAP_TOP - 12 - 70 - column.weapons.minimumHeight());
                float top = MINIMAP_TOP + minimap + 12;
                float card = column.solutionSlot.getPrefHeight();
                // GpuHud.layout: beside the column when the column would keep less than 430 units under the card.
                boolean beside = size[1] - top - 70 - card - 12 < 430;
                column.place(hud, x, top, metrics.right(), beside ? x - metrics.right() - 12 : -1);
                String at = " at " + size[0] + " x " + size[1];
                Rectangle map = new Rectangle(x, size[1] - MINIMAP_TOP - minimap, metrics.right(), minimap);
                hud.assertLayout(column.weapons.actor(), map, GpuHudTestStage.bounds(column.solution.actor()));
                hud.assertLayout(column.solution.actor(), map, GpuHudTestStage.bounds(column.weapons.actor()));
                assertTrue(visible(column.find("weapons-list"), column.find("weapons-row-" + AC20)),
                      "the fixed footer leaves room for a complete weapon row" + at);

                Label title = column.find("solution-title");
                Label roll = column.find("solution-roll");
                assertEquals(" · 7+", roll.getText().toString());
                assertTrue(title.getWidth() < title.getPrefWidth() - .5f, "the name is cut" + at);
                assertTrue(title.getTextLayout().width() <= title.getWidth() + .5f, "and drawn inside its cell");
                assertTrue(roll.getWidth() >= roll.getPrefWidth() - .5f, "the roll keeps its width" + at);
                Rectangle shown = GpuHudTestStage.bounds(roll);
                assertTrue(shown.x + shown.width <= GpuHudTestStage.bounds(column.find("solution-close")).x,
                      "the roll ends before the close button: " + shown);
            }
        });
    }

    /**
     * The short column scrolls its rows above the heat and Alpha Strike, which stay put. A newly selected row
     * scrolls into view, as little as needed, and stays there when a third target's pill takes a line from the
     * list; a scroll that left the selected row keeps its place.
     */
    @Test
    void theShortColumnScrollsItsRowsAboveTheFixedFooterAndKeepsTheSelectedRowInView() {
        GpuHudTestStage.run(hud -> {
            hud.size(1280, 720);
            Column column = new Column(hud, mock(GpuBoardSource.class));
            ScrollPane scroll = column.find("weapons-list");
            // The scroll runs before the frame is drawn; the list then moves smoothly, here at once.
            Consumer<GpuFireOrders.Snapshot> frame = fire -> {
                column.update(hud, firing(), fire).place(hud, COMPACT_X, COMPACT_TOP, 270, COMPACT_BESIDE);
                scroll.updateVisualScroll();
                hud.draw();
            };
            frame.accept(twoTargets());
            assertTrue(scroll.isScrollY(), "the rows scroll in the short column");
            assertFalse(visible(scroll, column.find("weapons-row-" + REAR_2)), "the last row starts out of view");
            Rectangle heat = GpuHudTestStage.bounds(column.find("weapons-heat"));
            Rectangle strike = GpuHudTestStage.bounds(column.find("weapons-alpha-strike"));
            assertTrue(heat.y + heat.height <= GpuHudTestStage.bounds(scroll).y + .5f, "the heat under the rows");
            assertTrue(strike.y >= GpuHudTestStage.bounds(column.weapons.actor()).y
                  && strike.y + strike.height <= heat.y, "Alpha Strike under the heat, inside the panel");

            frame.accept(selected(twoTargets(), REAR_2));
            assertTrue(visible(scroll, column.find("weapons-row-" + REAR_2)), "the selected last row is shown");
            assertEquals(scroll.getMaxY(), scroll.getScrollY(), .5f, "the list scrolled no further than needed");
            assertEquals(heat, GpuHudTestStage.bounds(column.find("weapons-heat")), "the heat stays put");
            assertEquals(strike, GpuHudTestStage.bounds(column.find("weapons-alpha-strike")));

            float list = scroll.getHeight();
            frame.accept(selected(threeTargets(), REAR_2));
            assertTrue(scroll.getHeight() < list, "the third pill takes a line from the list");
            assertTrue(visible(scroll, column.find("weapons-row-" + REAR_2)), "the selected last row stays shown");
            scroll.setScrollY(0);
            frame.accept(selected(twoTargets(), REAR_2));
            assertEquals(0, scroll.getScrollY(), .5f, "the list keeps a scroll that left the selected row");
        });
    }

    /**
     * A weapon dragged by its name onto another row posts its new place once it lands, even when new orders arrive
     * under the held pointer, without selecting, arming or assigning it. A drag that Esc cancels, or whose panel
     * leaves the declaration or hides under the overview, posts nothing.
     */
    @Test
    void aDraggedWeaponRowPostsItsNewPlaceOnceItLandsAndNothingWhenTheDragIsAbandoned() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.fire()).thenReturn(fire);
            Column column = new Column(hud, source);
            Consumer<GpuFireOrders.Snapshot> show = orders -> column.update(hud, firing(), orders).place(hud,
                  COLUMN_X, COLUMN_TOP, 310, -1);
            show.accept(twoTargets());

            Vector2 end = dragWeapon(hud, column, AC20, SRM);
            assertTrue(column.weapons.cancelDrag(), "Esc sends the dragged row home");
            drop(hud, end);

            end = dragWeapon(hud, column, AC20, SRM);
            show.accept(GpuFireOrders.Snapshot.EMPTY);
            drop(hud, end);
            show.accept(twoTargets());

            end = dragWeapon(hud, column, AC20, SRM);
            column.state.overview = true;
            show.accept(twoTargets());
            drop(hud, end);
            column.state.overview = false;
            show.accept(twoTargets());
            verify(fire, never()).moveWeapon(anyInt(), anyInt(), anyInt());

            // New orders must not rebuild the row out from under the pointer.
            end = dragWeapon(hud, column, AC20, SRM);
            show.accept(threeTargets());
            drop(hud, end);
            verify(fire).moveWeapon(ATLAS, AC20, SRM);
            verify(fire, never()).selectWeapon(anyInt());
            verify(fire, never()).assign(anyInt(), any(TargetKey.class));
            assertEquals(-1, column.state.armedWeapon, "Dragging a name must not click-to-arm it");
        });
    }

    /**
     * Over a real FiringDisplay: Alpha Strike is dead without a target; with the board's light woods focused it
     * declares every weapon that has a shot at them, and is dead again once they are all assigned.
     */
    @Test
    void alphaStrikeDeclaresEveryWeaponWithAShotAtTheFocus() throws Exception {
        try (GpuFiringFixture firing = GpuFiringFixture.firing()) {
            GpuHudTestStage.run(hud -> {
                Column column = new Column(hud, firing.board.source);
                Consumer<GpuFireOrders.Snapshot> show = orders -> column.update(hud, firing(), orders).place(hud,
                      COLUMN_X, COLUMN_TOP, 310, -1);
                show.accept(GpuFiringFixture.command(firing, fire -> { }));
                UiButton strike = column.find("weapons-alpha-strike");
                assertTrue(strike.isDisabled(), "no target yet");

                GpuFireOrders.Snapshot focused = GpuFiringFixture.command(firing,
                      fire -> fire.clickHex(new Coords(7, 2), 0, -1));
                show.accept(focused);
                Set<Integer> shots = focused.weapons().stream().filter(row -> row.value() != TargetRoll.IMPOSSIBLE)
                      .map(GpuFireOrders.WeaponRow::eqNum).collect(Collectors.toSet());
                assertTrue(shots.size() > 1 && shots.size() < focused.weapons().size(),
                      "some weapons have a shot at the woods, some have none: " + shots);
                hud.click(strike);
                GpuFireOrders.Snapshot assigned = GpuFiringFixture.command(firing, fire -> { });
                show.accept(assigned);
                assertEquals(shots, assigned.attacks().stream().map(GpuFireOrders.Attack::eqNum)
                      .collect(Collectors.toSet()));
                assertTrue(assigned.attacks().stream()
                      .allMatch(attack -> attack.target().equals(focused.focus().key())));
                assertTrue(strike.isDisabled(), "every weapon with a shot is assigned");
            });
        }
    }

    /** Presses a weapon's name and drags it onto another row, leaving the pointer held; returns where, in pixels. */
    private static Vector2 dragWeapon(GpuHudTestStage hud, Column column, int weapon, int destination) {
        Actor name = column.find("weapons-name-" + weapon);
        Vector2 start = hud.stage.stageToScreenCoordinates(
              name.localToStageCoordinates(new Vector2(name.getWidth() / 2, name.getHeight() - 8)));
        Actor target = column.find("weapons-row-" + destination);
        Vector2 end = hud.stage.stageToScreenCoordinates(
              target.localToStageCoordinates(new Vector2(target.getWidth() / 2, target.getHeight() / 2)));
        hud.stage.touchDown((int) start.x, (int) start.y, 0, Buttons.LEFT);
        for (int step = 1; step <= 10; step++) {
            hud.stage.touchDragged((int) (start.x + (end.x - start.x) * step / 10),
                  (int) (start.y + (end.y - start.y) * step / 10), 0);
        }
        return end;
    }

    /** Releases the held pointer and lets a dropped row land. */
    private static void drop(GpuHudTestStage hud, Vector2 end) {
        hud.stage.touchUp((int) end.x, (int) end.y, 0, Buttons.LEFT);
        UiTestStage.settle(hud.stage);
    }

    // ------------------------------------------------------------------ fixtures

    /** The Atlas's local declaration. */
    private static GpuBattleStatus.Snapshot firing() {
        return status(GamePhase.FIRING, true, ATLAS);
    }

    private static GpuBattleStatus.Snapshot status(GamePhase phase, boolean myTurn, int actor) {
        return new GpuBattleStatus.Snapshot(MOCK.round(), phase, myTurn, MOCK.localPlayerId(), actor, MOCK.turns(),
              0, MOCK.units(), List.of(), false);
    }

    /**
     * Five attacks on A (Timber Wolf, primary, focused) and B (BattleMaster); the AC/20 selected with its solution;
     * heat 0 to 24, 4 at the end.
     */
    private static GpuFireOrders.Snapshot twoTargets() {
        List<GpuFireOrders.Attack> attacks = List.of(attack(AC20, TIMBER_WOLF, "AC/20", "RT", "", 7, 58.3),
              attack(SRM, TIMBER_WOLF, "SRM 6", "LT", "", 7, 58.3),
              attack(LASER_LA, TIMBER_WOLF, "Medium Laser", "LA", "", 7, 58.3),
              attack(LASER_RA, TIMBER_WOLF, "Medium Laser", "RA", "", 7, 58.3),
              attack(LRM, BATTLEMASTER, "LRM 20", "LT", "", 8, 41.7));
        List<GpuFireOrders.Target> targets = List.of(target(TIMBER_WOLF, 'A', "Timber Wolf", true, 0),
              target(BATTLEMASTER, 'B', "BattleMaster", false, 1));
        GpuFireOrders.Solution solution = new GpuFireOrders.Solution(AC20, TargetKey.unit(TIMBER_WOLF),
              List.of(0, 3, 6, 9), "Forward arc", 5, List.of(new GpuFireOrders.Modifier("Gunnery (Hayes)", 3),
              new GpuFireOrders.Modifier("Attacker walk", 1), new GpuFireOrders.Modifier("Target moved 3 hexes", 1),
              new GpuFireOrders.Modifier("Medium range (5)", 2)), 7, 58.3, "", null);
        return orders(new GpuFireOrders.Focus(TargetKey.unit(TIMBER_WOLF), "Timber Wolf", null), AC20,
              weapons(TIMBER_WOLF, 7, 58.3), targets, attacks, solution);
    }

    /** {@link #twoTargets} with the right arm's laser on a third target, C, the King Crab. */
    private static GpuFireOrders.Snapshot threeTargets() {
        GpuFireOrders.Snapshot two = twoTargets();
        List<GpuFireOrders.Target> targets = new ArrayList<>(two.targets());
        targets.add(target(KING_CRAB, 'C', "King Crab", false, 1));
        List<GpuFireOrders.Attack> attacks = new ArrayList<>(two.attacks());
        attacks.set(3, attack(LASER_RA, KING_CRAB, "Medium Laser", "RA", "", 9, 27.8));
        return orders(two.focus(), AC20, two.weapons(), targets, attacks, two.solution());
    }

    /** The orders with another weapon selected (its solution left as it was). */
    private static GpuFireOrders.Snapshot selected(GpuFireOrders.Snapshot fire, int eqNum) {
        return orders(fire.focus(), eqNum, fire.weapons(), fire.targets(), fire.attacks(), fire.solution());
    }

    /** The Atlas's editable orders, heating it from 0 to 24. */
    private static GpuFireOrders.Snapshot orders(GpuFireOrders.Focus focus, int selected,
          List<GpuFireOrders.WeaponRow> weapons, List<GpuFireOrders.Target> targets,
          List<GpuFireOrders.Attack> attacks, GpuFireOrders.Solution solution) {
        return new GpuFireOrders.Snapshot(true, true, ATLAS, focus, selected, weapons, targets, attacks, 0, true, true,
              "", new GpuFireOrders.Heat(0, 24, "20", 4, "", List.of(), 31), solution, null, List.of(), null,
              Map.of(), 5, 0, null);
    }

    /**
     * The Atlas's seven weapons as the Unit Display lists them, each rolling {@code value} at {@code target} but
     * the LRM (8+ at the BattleMaster) and the first rear laser, which has no shot.
     */
    private static List<GpuFireOrders.WeaponRow> weapons(int target, int value, double odds) {
        return List.of(
              weapon(AC20, "AC/20", "RT", "20", 7, List.of(bin(11, "[RT] AC/20  (8)"),
                    bin(12, "[RT] AC/20 Armor-Piercing  (4)")), target, value, odds, ""),
              weapon(LRM, "LRM 20", "LT", "1×20", 6, List.of(bin(13, "[LT] LRM 20  (11)")), BATTLEMASTER, 8, 41.7, ""),
              weapon(SRM, "SRM 6", "LT", "2×6", 4, List.of(bin(14, "[LT] SRM 6  (9)"),
                    bin(15, "[LT] SRM 6 Inferno  (6)")), target, value, odds, ""),
              weapon(LASER_LA, "Medium Laser", "LA", "5", 3, List.of(), target, value, odds, ""),
              weapon(LASER_RA, "Medium Laser", "RA", "5", 3, List.of(), target, value, odds, ""),
              weapon(REAR, "Medium Laser", "CT(R)", "5", 3, List.of(), target, TargetRoll.IMPOSSIBLE, 0,
                    "rear arc only"),
              weapon(REAR_2, "Medium Laser", "CT(R)", "5", 3, List.of(), target, value, odds, ""));
    }

    private static GpuFireOrders.WeaponRow weapon(int eqNum, String name, String location, String damage, int heat,
          List<GpuUnitRecord.AmmoChoice> ammo, int target, int value, double odds, String reason) {
        return new GpuFireOrders.WeaponRow(eqNum, name, location, "", damage, heat, "", ammo, ammo.isEmpty() ? -1 : 0,
              ammo.isEmpty() ? List.of() : List.of(0), ammo.isEmpty() ? -1 : 8, TargetKey.unit(target), value, odds,
              reason, true, false, false, "");
    }

    /** A unit target in the front arc. */
    private static GpuFireOrders.Target target(int id, char letter, String name, boolean primary, int modifier) {
        return new GpuFireOrders.Target(TargetKey.unit(id), letter, name, primary, modifier, true, null);
    }

    /** One of the Atlas's own bins, by its number and Unit Display entry. */
    private static GpuUnitRecord.AmmoChoice bin(int eqNum, String label) {
        return new GpuUnitRecord.AmmoChoice(ATLAS, eqNum, label);
    }

    private static GpuFireOrders.Attack attack(int eqNum, int target, String weapon, String location, String ammo,
          int value, double odds) {
        return new GpuFireOrders.Attack(eqNum, TargetKey.unit(target), weapon, location, "", ammo,
              ammo.isEmpty() ? -1 : 8, value, odds, "");
    }

    // ------------------------------------------------------------------ reading the views

    /** Whether the row lies inside the list's visible part. */
    private static boolean visible(ScrollPane scroll, Actor row) {
        Rectangle view = GpuHudTestStage.bounds(scroll);
        Rectangle area = GpuHudTestStage.bounds(row);
        return area.y >= view.y - .5f && area.y + area.height <= view.y + view.height + .5f;
    }

    /** The items of the open popover's list. */
    private static List<UiButton> items(Actor actor) {
        List<UiButton> items = new ArrayList<>();
        if (actor instanceof UiMenuList list) {
            list.getChildren().forEach(child -> {
                if (child instanceof UiButton item) {
                    items.add(item);
                }
            });
        } else if (actor instanceof Group group) {
            group.getChildren().forEach(child -> items.addAll(items(child)));
        }
        return items;
    }
}
