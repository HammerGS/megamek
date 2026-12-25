/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudFixtures.ATLAS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiMenuList;
import megamek.client.ui.toolkit.UiPopover;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Keys;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import megamek.common.units.Targetable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * The target cards at the unit rectangles and heads the tests give them: what the cards of two and of three targets
 * list, what their controls post, a dragged row and Esc, a focused grip's Alt+Up/Down, and where the cards stand. The
 * orders are display values, as the fire orders publish them.
 */
@ExtendWith(GpuTestSupport.StagedData.class)
class GpuTargetCardsTest {
    private static final int TIMBER_WOLF = 6;
    private static final int KING_CRAB = 7;
    private static final int BATTLEMASTER = 8;
    /** The Atlas's weapons, by equipment number. */
    private static final int AC20 = 1;
    private static final int LRM = 2;
    private static final int SRM = 3;
    private static final int LASER_LA = 4;
    private static final int LASER_RA = 5;
    private static final int REAR = 7;

    /** The cards and the context menu their rows open, each filling the window. */
    private static final class Layer {
        final GpuHudState state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        final GpuContextMenu menu;
        final GpuTargetCards cards;

        Layer(GpuHudTestStage hud, GpuBoardSource source) {
            menu = new GpuContextMenu(hud.kit, source, state, id -> { }, hex -> null);
            cards = new GpuTargetCards(hud.kit, source, state, menu);
            for (Actor layer : List.of(cards.actor(), menu.actor())) {
                hud.window.addActor(layer);
                layer.setBounds(0, 0, hud.width(), hud.height());
            }
        }

        /** One HUD frame of the Atlas's declaration, drawn: the state's rules, the menu and the cards. */
        void update(GpuHudTestStage hud, GpuFireOrders.Snapshot fire, GpuHud.HudView view, List<Rectangle> panels) {
            GpuBattleStatus.Snapshot mock = GpuHudFixtures.status();
            GpuBoardSource.Frame frame = GpuHudFixtures.frame(new GpuBattleStatus.Snapshot(mock.round(),
                  GamePhase.FIRING, true, mock.localPlayerId(), ATLAS, mock.turns(), mock.turnIndex(), mock.units(),
                  mock.initiative(), false), GpuHudFixtures.panels(GpuMovePlan.Snapshot.EMPTY, fire,
                  GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY));
            state.update(frame.status(), GpuUnitRecord.Snapshot.EMPTY, false);
            GpuHud.Inputs inputs = new GpuHud.Inputs(frame, view, null, GpuHudFixtures.preferences(),
                  GpuHud.Metrics.of(hud.width(), hud.height()), panels);
            menu.update(inputs);
            cards.update(inputs);
            hud.draw();
        }

        Table card(int id) {
            return ((Group) cards.actor()).findActor("target-card-" + id);
        }

        UiPopover popover() {
            return ((Group) menu.actor()).findActor("context-menu-popover");
        }
    }

    /**
     * Two targets list their attacks in fire order, a third collapses the cards without the focus. The controls post
     * the remove mark, "Set primary", "Clear all", a click on the card (which assigns the armed weapon once), a row's
     * right-click menu, the ammunition select by carrier and number, a row dropped on another's place, in one move
     * once it lands, and "Show attacks", which keeps its card open.
     */
    @Test
    void theCardsListEachTargetsAttacksAndTheirControlsPostTheOrders() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.fire()).thenReturn(fire);
            Layer layer = new Layer(hud, source);
            GpuHud.HudView view = view(Map.of(ATLAS, new Rectangle(900, 200, 60, 110), TIMBER_WOLF,
                  new Rectangle(1100, 520, 60, 110), BATTLEMASTER, new Rectangle(650, 560, 60, 110), KING_CRAB,
                  new Rectangle(400, 300, 60, 110)));
            layer.update(hud, twoTargets(), view, List.of());
            Table wolf = layer.card(TIMBER_WOLF);
            Table master = layer.card(BATTLEMASTER);
            assertEquals(List.of("A", "TIMBER WOLF", "PRIMARY", "AC/20", "[RT] AC/20  (8)", "7+", "58%", "SRM 6",
                  "[LT] SRM 6  (9)", "7+", "58%", "MEDIUM LASER", "LA · Energy", "7+", "58%", "MEDIUM LASER",
                  "RA · Energy", "7+", "58%"), texts(wolf));
            assertEquals(List.of("B", "BATTLEMASTER", "SET PRIMARY", "LRM 20", "[LT] LRM 20  (11)", "8+", "42%"),
                  texts(master));

            hud.click(wolf.findActor("card-remove-" + LASER_LA));
            verify(fire).remove(LASER_LA);
            hud.click(master.findActor("card-primary"));
            verify(fire).setPrimary(TargetKey.unit(BATTLEMASTER));
            hud.click(wolf.findActor("card-clear-all"));
            verify(fire).removeTarget(TargetKey.unit(TIMBER_WOLF));
            verify(fire, never()).focusTarget(any(TargetKey.class));

            // A click on the card focuses its enemy and assigns the armed weapon there once.
            layer.state.armedWeapon = REAR;
            hud.click(master.findActor("card-name"));
            verify(fire).focusTarget(TargetKey.unit(BATTLEMASTER));
            verify(fire).assign(REAR, TargetKey.unit(BATTLEMASTER));
            assertEquals(-1, layer.state.armedWeapon);

            // A row's right click opens the queued attack's menu; "Fire later" moves it.
            UiTestStage.click(hud.stage, wolf.findActor("card-row-2"), Buttons.RIGHT);
            assertTrue(layer.popover().isVisible());
            assertTrue(texts(layer.popover()).containsAll(List.of("SRM 6", "Fire earlier", "Fire later",
                  "Remove attack")), "the queued attack's menu: " + texts(layer.popover()));
            hud.click(items(layer.popover()).stream().filter(item -> item.getText().toString().equals("Fire later"))
                  .findFirst().orElseThrow());
            verify(fire).move(SRM, 1);

            // The select lists the AC/20's bins and loads the one picked, by carrier and number.
            hud.click(wolf.findActor("card-ammo-" + AC20));
            List<UiButton> bins = items(layer.popover());
            assertEquals(List.of("[RT] AC/20  (8)", "[RT] AC/20 Armor-Piercing  (4)"),
                  bins.stream().map(item -> item.getText().toString()).toList());
            hud.click(bins.get(1));
            verify(fire).setAmmo(AC20, new GpuUnitRecord.AmmoChoice(ATLAS, 12, "[RT] AC/20 Armor-Piercing  (4)"));

            // A dragged row goes home on Esc's first step and moves nothing.
            Vector2 first = middle(wolf.findActor("card-row-1"));
            hold(hud, wolf.findActor("card-row-3"), first);
            assertTrue(layer.cards.cancelDrag(), "Esc's first step ends the drag");
            assertFalse(layer.cards.cancelDrag());
            release(hud, first);
            UiTestStage.settle(hud.stage);
            verify(fire, never()).move(LASER_LA, -2);

            // Dropped on the first row, the left arm's laser takes its place, in one move once it lands.
            hold(hud, wolf.findActor("card-row-3"), first);
            release(hud, first);
            verify(fire, never()).move(LASER_LA, -2);
            UiTestStage.settle(hud.stage);
            verify(fire).move(LASER_LA, -2);
            verify(fire, never()).focusTarget(TargetKey.unit(TIMBER_WOLF));

            // With three targets the others collapse; "Show attacks" opens the King Crab's card and focuses it.
            clearInvocations(fire);
            layer.update(hud, threeTargets(), view, List.of());
            Table crab = layer.card(KING_CRAB);
            assertEquals(List.of("C", "KING CRAB", "SET PRIMARY", "1 attack assigned", "Show attacks"), texts(crab));
            assertNotNull(layer.card(TIMBER_WOLF).findActor("card-row-1"), "the focused card lists its attacks");
            hud.click(crab.findActor("card-clear-all"));
            verify(fire).removeTarget(TargetKey.unit(KING_CRAB));
            hud.click(crab.findActor("card-show"));
            verify(fire).focusTarget(TargetKey.unit(KING_CRAB));
            verify(fire, never()).assign(anyInt(), any(TargetKey.class));
            layer.update(hud, threeTargets(), view, List.of());
            assertNotNull(layer.card(KING_CRAB).findActor("card-row-5"), "opened while the Timber Wolf has the focus");
            assertNull(layer.card(BATTLEMASTER).findActor("card-row-4"));
        });
    }

    /**
     * A pressed grip takes the keyboard focus; Alt+Down and Alt+Up fly its row through the card's list and post the
     * fire orders' move once it lands, and are consumed, the key without Alt is not; when the new order arrives, the
     * grip of the same attack keeps the focus.
     */
    @Test
    void aFocusedGripReordersOnAltUpAndDownAndKeepsTheFocus() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.fire()).thenReturn(fire);
            Layer layer = new Layer(hud, source);
            GpuHud.HudView view = view(Map.of(ATLAS, new Rectangle(900, 200, 60, 110), TIMBER_WOLF,
                  new Rectangle(1100, 520, 60, 110), BATTLEMASTER, new Rectangle(650, 560, 60, 110)));
            layer.update(hud, twoTargets(), view, List.of());
            Actor grip = layer.card(TIMBER_WOLF).findActor("card-grip-" + SRM);
            hud.click(grip);
            assertSame(grip, hud.stage.getKeyboardFocus(), "a pressed grip holds the keyboard focus");

            hud.host.held.add(Keys.ALT_LEFT);
            assertTrue(hud.stage.keyDown(Keys.DOWN), "Alt+Down is the grip's");
            verify(fire, never()).move(anyInt(), anyInt());
            UiTestStage.settle(hud.stage);
            verify(fire).move(SRM, 1);
            assertSame(grip, hud.stage.getKeyboardFocus(), "the grip keeps the focus while its row flies");

            // The orders come back with the SRM after the left arm's laser: its grip, in row 3 now, keeps the focus.
            layer.update(hud, swapped(twoTargets(), 1, 2), view, List.of());
            Table wolf = layer.card(TIMBER_WOLF);
            assertSame(wolf.findActor("card-grip-" + SRM), hud.stage.getKeyboardFocus(),
                  "the attack's grip keeps the focus");
            assertEquals("SRM 6", texts(wolf.findActor("card-row-3")).getFirst(), "the third attack in fire order");
            assertTrue(hud.stage.keyDown(Keys.UP), "never forwarded as a called shot");
            UiTestStage.settle(hud.stage);
            verify(fire).move(SRM, -1);
            hud.host.held.clear();
            assertFalse(hud.stage.keyDown(Keys.UP), "Up without Alt goes on to the HUD's keys");
            UiTestStage.settle(hud.stage);
            verify(fire, times(2)).move(anyInt(), anyInt());
        });
    }

    /**
     * A card stands above its target where the view draws it: a unit's rectangle, the head alone of a unit without
     * one, or a terrain target's hex, whose full name wraps in the header. The rectangles handed to the board labels
     * are the cards as drawn, clear of the HUD's panels; a target the view does not draw has no card, and there is
     * none outside a declaration.
     */
    @Test
    void cardsStandAtTheTargetsTheViewDrawsAndHandTheirRectanglesToTheLabels() {
        GpuHudTestStage.run(hud -> {
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.fire()).thenReturn(fire);
            Layer layer = new Layer(hud, source);
            Map<Integer, Rectangle> units = Map.of(ATLAS, new Rectangle(900, 200, 60, 110), TIMBER_WOLF,
                  new Rectangle(1100, 520, 60, 110));
            Map<Integer, Vector2> heads = new HashMap<>(view(units).unitHeads());
            heads.put(BATTLEMASTER, new Vector2(500, 500));
            GpuHud.HudView view = new GpuHud.HudView(false, false, units, heads, Map.of(), null, Entity.NONE);
            layer.update(hud, twoTargets(), view, List.of());
            Map<TargetKey, Rectangle> placed = layer.cards.placed();
            assertEquals(List.of(TargetKey.unit(TIMBER_WOLF), TargetKey.unit(BATTLEMASTER)),
                  List.copyOf(placed.keySet()));
            Rectangle master = placed.get(TargetKey.unit(BATTLEMASTER));
            assertEquals(500, master.x + master.width / 2, 1, "centred over the head");
            assertTrue(master.y > 500, "above the head");
            placed.forEach((key, card) -> assertEquals(GpuHudTestStage.bounds(layer.card(key.id())), card));

            // A HUD panel where that card would go: the card keeps clear of it.
            Rectangle panel = new Rectangle(300, 520, 400, 150);
            layer.update(hud, twoTargets(), view, List.of(panel));
            Rectangle moved = layer.cards.placed().get(TargetKey.unit(BATTLEMASTER));
            assertFalse(GpuHudTestStage.overlap(moved, panel, 0), moved + " keeps clear of the panel " + panel);

            layer.update(hud, twoTargets(), GpuHud.HudView.EMPTY, List.of());
            assertTrue(layer.cards.placed().isEmpty(), "Off-screen cards reserve no space");
            assertFalse(layer.card(TIMBER_WOLF).isVisible());
            heads.remove(BATTLEMASTER);
            layer.update(hud, twoTargets(), new GpuHud.HudView(false, false, units, heads, Map.of(), null, Entity.NONE),
                  List.of());
            assertTrue(layer.card(TIMBER_WOLF).isVisible());
            assertFalse(layer.card(BATTLEMASTER).isVisible(), "a target behind the camera has no card");
            assertEquals(List.of(TargetKey.unit(TIMBER_WOLF)), List.copyOf(layer.cards.placed().keySet()));

            // A building with an attack: its card stands at the anchor the view gives its hex.
            TargetKey building = new TargetKey(Targetable.TYPE_BUILDING, 20007);
            String targetName = "Hex 0803 of Medium Building Building #20007 (Collapse)";
            GpuFireOrders.Snapshot atBuilding = orders(List.of(target(TIMBER_WOLF, 'A', "Timber Wolf", true, 0),
                        new GpuFireOrders.Target(building, 'B', targetName, false, 1, true, new Coords(7, 2))),
                  List.of(attack(AC20, TIMBER_WOLF, "AC/20", "RT", "Ballistic", "[RT] AC/20  (8)", 8, 7, 58.3),
                        new GpuFireOrders.Attack(LRM, building, "LRM 20", "LT", "Missile", "[LT] LRM 20  (11)", 11, 2,
                              100, "")));
            layer.update(hud, atBuilding, new GpuHud.HudView(false, false, units, heads, Map.of(), null, Entity.NONE,
                  Map.of(building, new Vector2(500, 500))), List.of());
            Rectangle card = layer.cards.placed().get(building);
            assertNotNull(card, "The hex's card is placed");
            assertEquals(500, card.x + card.width / 2, 1, "centred over the hex's anchor");
            assertTrue(card.y > 500, "above it");
            Label name = layer.card(building.id()).findActor("card-name");
            assertEquals(UiTheme.upper(targetName), name.getText().toString());
            assertTrue(name.getTextLayout().height() > name.getStyle().font.getLineHeight() * name.getFontScaleY());
            assertTrue(name.getTextLayout().width() <= name.getWidth(), "the full name fits inside the header");
            hud.click(name);
            verify(fire).focusTarget(building);

            layer.update(hud, GpuFireOrders.Snapshot.EMPTY, view, List.of());
            assertTrue(layer.cards.placed().isEmpty(), "no card outside a declaration");
            assertFalse(((Group) layer.cards.actor()).hasChildren());
        });
    }

    // ------------------------------------------------------------------ fixtures

    /**
     * Four attacks on A (the Timber Wolf, primary and focused) and the LRM on B (the BattleMaster), in fire order; the
     * AC/20 selected.
     */
    private static GpuFireOrders.Snapshot twoTargets() {
        List<GpuFireOrders.Attack> attacks = List.of(
              attack(AC20, TIMBER_WOLF, "AC/20", "RT", "Ballistic", "[RT] AC/20  (8)", 8, 7, 58.3),
              attack(SRM, TIMBER_WOLF, "SRM 6", "LT", "Missile", "[LT] SRM 6  (9)", 9, 7, 58.3),
              attack(LASER_LA, TIMBER_WOLF, "Medium Laser", "LA", "Energy", "", -1, 7, 58.3),
              attack(LASER_RA, TIMBER_WOLF, "Medium Laser", "RA", "Energy", "", -1, 7, 58.3),
              attack(LRM, BATTLEMASTER, "LRM 20", "LT", "Missile", "[LT] LRM 20  (11)", 11, 8, 41.7));
        return orders(List.of(target(TIMBER_WOLF, 'A', "Timber Wolf", true, 0),
              target(BATTLEMASTER, 'B', "BattleMaster", false, 1)), attacks);
    }

    /** The AC/20 moved to C, the King Crab; in fire order the primary's attacks, then B's, then C's. */
    private static GpuFireOrders.Snapshot threeTargets() {
        List<GpuFireOrders.Attack> attacks = List.of(
              attack(SRM, TIMBER_WOLF, "SRM 6", "LT", "Missile", "[LT] SRM 6  (9)", 9, 7, 58.3),
              attack(LASER_LA, TIMBER_WOLF, "Medium Laser", "LA", "Energy", "", -1, 7, 58.3),
              attack(LASER_RA, TIMBER_WOLF, "Medium Laser", "RA", "Energy", "", -1, 7, 58.3),
              attack(LRM, BATTLEMASTER, "LRM 20", "LT", "Missile", "[LT] LRM 20  (11)", 11, 8, 41.7),
              attack(AC20, KING_CRAB, "AC/20", "RT", "Ballistic", "[RT] AC/20  (8)", 8, 9, 27.8));
        return orders(List.of(target(TIMBER_WOLF, 'A', "Timber Wolf", true, 0),
              target(BATTLEMASTER, 'B', "BattleMaster", false, 1), target(KING_CRAB, 'C', "King Crab", false, 1)),
              attacks);
    }

    /** A unit target in the front arc. */
    private static GpuFireOrders.Target target(int id, char letter, String name, boolean primary, int modifier) {
        return new GpuFireOrders.Target(TargetKey.unit(id), letter, name, primary, modifier, true, null);
    }

    /** The orders with two attacks swapped in fire order, as the fire orders' move publishes them. */
    private static GpuFireOrders.Snapshot swapped(GpuFireOrders.Snapshot fire, int first, int second) {
        List<GpuFireOrders.Attack> attacks = new ArrayList<>(fire.attacks());
        attacks.set(first, fire.attacks().get(second));
        attacks.set(second, fire.attacks().get(first));
        return orders(fire.targets(), attacks);
    }

    /** The Atlas's editable orders, the Timber Wolf focused. */
    private static GpuFireOrders.Snapshot orders(List<GpuFireOrders.Target> targets,
          List<GpuFireOrders.Attack> attacks) {
        return new GpuFireOrders.Snapshot(true, true, ATLAS,
              new GpuFireOrders.Focus(TargetKey.unit(TIMBER_WOLF), "Timber Wolf", null), AC20, weapons(), targets,
              attacks, 0, true, true, "", null, null, null, List.of(), null, Map.of(), 5, 0, null);
    }

    /** The Atlas's weapons with ammunition (the AC/20's and the SRM's two bins, the LRM's one) and its lasers. */
    private static List<GpuFireOrders.WeaponRow> weapons() {
        return List.of(weapon(AC20, "AC/20", List.of(bin(11, "[RT] AC/20  (8)"),
                    bin(12, "[RT] AC/20 Armor-Piercing  (4)"))),
              weapon(LRM, "LRM 20", List.of(bin(13, "[LT] LRM 20  (11)"))),
              weapon(SRM, "SRM 6", List.of(bin(14, "[LT] SRM 6  (9)"), bin(15, "[LT] SRM 6 Inferno  (6)"))),
              weapon(LASER_LA, "Medium Laser", List.of()), weapon(LASER_RA, "Medium Laser", List.of()),
              weapon(REAR, "Medium Laser", List.of()));
    }

    private static GpuFireOrders.WeaponRow weapon(int eqNum, String name, List<GpuUnitRecord.AmmoChoice> ammo) {
        return new GpuFireOrders.WeaponRow(eqNum, name, "", "", "", 0, "", ammo, ammo.isEmpty() ? -1 : 0,
              ammo.isEmpty() ? List.of() : List.of(0), 0, TargetKey.unit(TIMBER_WOLF), 7, 58.3, "", true, false,
              false, "");
    }

    private static GpuUnitRecord.AmmoChoice bin(int eqNum, String label) {
        return new GpuUnitRecord.AmmoChoice(ATLAS, eqNum, label);
    }

    private static GpuFireOrders.Attack attack(int eqNum, int target, String weapon, String location, String kind,
          String ammo, int shots, int value, double odds) {
        return new GpuFireOrders.Attack(eqNum, TargetKey.unit(target), weapon, location, kind, ammo, shots, value,
              odds, "");
    }

    /** The view's facts of these unit rectangles, each unit's head at its top centre. */
    private static GpuHud.HudView view(Map<Integer, Rectangle> units) {
        Map<Integer, Vector2> heads = new HashMap<>();
        units.forEach((id, rect) -> heads.put(id, new Vector2(rect.x + rect.width / 2, rect.y + rect.height)));
        return new GpuHud.HudView(false, false, units, heads, Map.of(), null, Entity.NONE);
    }

    // ------------------------------------------------------------------ reading and pressing

    /** The shown texts at or below an actor but a card's footer, in drawing order. */
    private static List<String> texts(Actor actor) {
        List<String> texts = new ArrayList<>();
        if (!actor.isVisible() || "card-footer".equals(actor.getName())) {
            return texts;
        }
        if (actor instanceof Label label && !label.getText().isEmpty()) {
            texts.add(label.getText().toString());
        } else if (actor instanceof Group group) {
            group.getChildren().forEach(child -> texts.addAll(texts(child)));
        }
        return texts;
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

    /** The actor's middle in stage units. */
    private static Vector2 middle(Actor actor) {
        return actor.localToStageCoordinates(new Vector2(actor.getWidth() / 2, actor.getHeight() / 2));
    }

    /** Presses the actor at its middle and drags it to the stage point {@code to} in small steps, holding it there. */
    private static void hold(GpuHudTestStage hud, Actor actor, Vector2 to) {
        Vector2 from = middle(actor);
        Vector2 press = hud.stage.stageToScreenCoordinates(from.cpy());
        hud.stage.touchDown(Math.round(press.x), Math.round(press.y), 0, Buttons.LEFT);
        for (int step = 1; step <= 10; step++) {
            Vector2 point = hud.stage.stageToScreenCoordinates(from.cpy().lerp(to, step / 10f));
            hud.stage.touchDragged(Math.round(point.x), Math.round(point.y), 0);
        }
    }

    /** Releases the held pointer at a stage point. */
    private static void release(GpuHudTestStage hud, Vector2 at) {
        Vector2 point = hud.stage.stageToScreenCoordinates(at.cpy());
        hud.stage.touchUp(Math.round(point.x), Math.round(point.y), 0, Buttons.LEFT);
    }
}
