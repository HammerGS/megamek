/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuHudTestStage.bounds;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuUnitPanelFixture.ATLAS;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuUnitPanelFixture.TANK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.boardview.RulerModel;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.Group;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TestBatch;
import megamek.client.ui.widgets.TextField;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Rectangle;
import org.megamek.render.math.Vector2;

/**
 * GpuHud's layout at the 900 x 600 window minimum, 1280 x 720 and 1920 x 1080: every screen of the battle with
 * stand-ins of the panels' sizes in place of the components, and the chat with both unit cards beside the real reports
 * and weapons panels.
 */
class GpuHudLayoutTest {
    private static final int[][] SIZES = { { 900, 600 }, { 1280, 720 }, { 1920, 1080 } };
    /** Stand-ins of this height fill their slot, as a long list does. */
    private static final float FILL = 2000;
    /** The card unit of the screens that show the unit sheet. */
    private static final int UNIT = 1;

    /** One screen of the battle: the panels it shows and the HUD state that shows them. */
    private record Screen(String name, GamePhase phase, boolean longHint, boolean overlays, List<String> panels) { }

    private static final List<String> BASE = List.of("phase-header", "forces-panel", "unit-card", "command-dock",
          "hint-line", "utility-bar", "minimap");
    private static final List<Screen> SCREENS = List.of(
          new Screen("movement", GamePhase.MOVEMENT, false, false, with("contacts-panel")),
          new Screen("firing", GamePhase.FIRING, false, false, with("weapons-panel", "solution-card")),
          new Screen("firing-extras", GamePhase.FIRING, true, false,
                with("weapons-panel", "solution-card", "conditions-card", "tactical-chip")),
          new Screen("initiative-extras", GamePhase.INITIATIVE, true, false,
                with("log-panel", "initiative-card", "tactical-chip")),
          new Screen("overlays", GamePhase.MOVEMENT, false, true,
                List.of("record-sheet", "chat-panel", "help-dialog", "toast-stack")),
          new Screen("overview", GamePhase.MOVEMENT, false, true, List.of("force-overview")));
    /** The initiative card names the phase and carries its own Continue: these wait for the board meanwhile. */
    private static final Set<String> HIDDEN_BY_INITIATIVE = Set.of("phase-header", "command-dock");
    /** Every slotted component actor, by name. */
    private static final List<String> SLOTTED = List.of("phase-header", "initiative-card", "conditions-card",
          "forces-panel", "unit-card", "record-sheet", "utility-bar", "tactical-chip", "hint-line",
          "minimap", "contacts-panel", "weapons-panel", "log-panel", "solution-card", "command-dock",
          "chat-panel", "force-overview", "help-dialog", "menu-panel", "players-panel",
          "toast-stack");
    /** The full-width shortcut line sits behind these side panels, which may cover it. */
    private static final Set<String> HINT_COVERING_PANELS = Set.of("phase-header", "forces-panel", "unit-card",
          "record-sheet", "utility-bar", "minimap", "contacts-panel", "weapons-panel", "solution-card", "log-panel");

    /** The Atlas's one weapon of the firing turn. */
    private static final GpuFireOrders.WeaponRow WEAPON = new GpuFireOrders.WeaponRow(8, "AC/20", "RT", "", "20", 7,
          "", List.of(), -1, List.of(), 8, TargetKey.unit(TANK), 7, 58.3, "", true, false, false, "");

    /** A test body with the harness and a HUD in its window. */
    private interface Body {
        void run(GpuHudTestStage harness, GpuHud hud) throws Exception;
    }

    @Test
    void panelsNeverOverlapAndStayInTheWindowAtEverySize() {
        GpuBoardSource source = mock(GpuBoardSource.class);
        when(source.record()).thenReturn(mock(GpuUnitRecord.class));
        withHud(source, (harness, hud) -> {
            for (int[] size : SIZES) {
                harness.size(size[0], size[1]);
                hud.resize(size[0], size[1], 1);
                for (Screen screen : SCREENS) {
                    check(hud, harness, screen);
                }
            }
        });
    }

    /**
     * Shows the screen with stand-ins: its panels are all there, inside the window and clear of each other, but for
     * the side panels over the shortcut line; the panel bounds the components receive cover them; and the forces list
     * is as tall as its content.
     */
    private static void check(GpuHud hud, GpuHudTestStage harness, Screen screen) {
        // The stand-ins take the open forces list's and conditions card's slots, not the rail's or the strip's.
        hud.state.forcesPinned = true;
        hud.state.conditionsExpanded = true;
        if (hud.state.logOpen() != screen.panels().contains("log-panel")) {
            hud.state.toggleLog();
        }
        hud.state.chatOpen = screen.panels().contains("chat-panel");
        hud.state.overview = screen.panels().contains("force-overview");
        hud.state.recordOpen = screen.panels().contains("record-sheet");
        // The unit sheet shows the card unit's record: an own unit, inspected.
        hud.state.inspected = hud.state.recordOpen ? UNIT : Entity.NONE;
        hud.state.dialog = screen.panels().contains("help-dialog") ? GpuHudState.Dialog.HELP : GpuHudState.Dialog.NONE;
        GpuHud.Metrics metrics = GpuHud.Metrics.of(harness.width(), harness.height());
        for (String name : SLOTTED) {
            swap(hud, name, screen.panels().contains(name), size(name, screen, metrics));
        }
        GpuBoardSource.Frame frame = frame(screen);
        hud.update(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
        hud.draw();
        String where = screen.name() + " at " + harness.width() + " x " + harness.height();
        List<Actor> shown = shown(hud, screen);
        for (Actor actor : shown) {
            harness.assertLayout(actor, screen.overlays() ? new Rectangle[0] : shown.stream()
                  .filter(other -> other != actor && !hintUnderSidePanel(actor, other))
                  .map(GpuHudTestStage::bounds).toArray(Rectangle[]::new));
        }
        List<Rectangle> panels = hud.panelBounds();
        for (Actor actor : shown) {
            Rectangle area = bounds(actor);
            assertTrue(actor.getName().equals("toast-stack") || panels.stream().anyMatch(bound -> covers(bound, area)),
                  actor.getName() + " at " + area + " is outside the panel bounds " + panels + " in " + where);
        }
        Actor hint = find(hud, "hint-line");
        if (shown.contains(hint)) {
            Container<?> slot = (Container<?>) hint.getParent();
            Actor dockLayer = find(hud, "command-dock").getParent().getParent();
            assertFalse(slot.getClip(), "Side panels cover the shortcut line; its slot does not crop it");
            assertEquals(slot.getPrefWidth(), hint.getWidth(), .5f, "The whole shortcut line in " + where);
            assertTrue(slot.getParent().getParent() == dockLayer.getParent()
                  && slot.getParent().getZIndex() < dockLayer.getZIndex(), "Every panel draws above it");
            assertTrue(!screen.longHint() || shown.stream()
                  .filter(actor -> HINT_COVERING_PANELS.contains(actor.getName()))
                  .anyMatch(actor -> bounds(actor).overlaps(bounds(hint))), "A long line reaches under a panel");
        }
        // A long forces list ends above the unit card, as checked above; a short one keeps its height at its top.
        if (shown.contains(find(hud, "forces-panel"))) {
            Rectangle filled = bounds(find(hud, "forces-panel"));
            swap(hud, "forces-panel", true, new float[] { 300, 150 });
            hud.update(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
            hud.draw();
            Rectangle brief = bounds(find(hud, "forces-panel"));
            assertEquals(150, brief.height, .5f, "A short forces list keeps its height in " + where);
            assertEquals(filled.y + filled.height, brief.y + brief.height, .5f, "and its top in " + where);
        }
    }

    /**
     * The own Atlas and an enemy tank on the two cards, in a report phase beside the log and in the firing turn
     * beside the weapons panel with its one weapon: the cards, the column, the dock, the minimap and the opened chat
     * keep clear of each other, and the chat keeps its draft and its place over the forces overview.
     */
    @Test
    void theChatAndBothUnitCardsFitBesideTheReportsAndTheWeaponsAtEverySize() throws Exception {
        try (GpuUnitPanelFixture fixture = GpuUnitPanelFixture.create()) {
            GpuBoardSource.Frame own = fixture.frame(ATLAS);
            GpuBoardSource.Frame enemy = fixture.frame(TANK);
            SwingUtilities.invokeAndWait(fixture.board.source::refresh);
            BoardScene scene = fixture.board.source.takeFrame().scene();
            GpuBoardSource source = mock(GpuBoardSource.class);
            GpuFireOrders fire = mock(GpuFireOrders.class);
            when(source.record()).thenReturn(mock(GpuUnitRecord.class));
            when(source.fire()).thenReturn(fire);
            withHud(source, (harness, hud) -> {
                for (int[] size : SIZES) {
                    harness.size(size[0], size[1]);
                    hud.resize(size[0], size[1], 1);
                    for (GamePhase phase : List.of(GamePhase.FIRING_REPORT, GamePhase.FIRING)) {
                        GpuBoardSource.Frame frame = frame(own, enemy, scene, phase);
                        hud.state.overview = false;
                        hud.state.chatOpen = false;
                        if (hud.state.logOpen() != phase.isReport()) {
                            hud.state.toggleLog();
                        }
                        show(hud, frame);
                        hud.state.pick(ATLAS);
                        hud.select(TANK);
                        show(hud, frame);
                        Actor card = find(hud, "unit-card");
                        Actor other = find(hud, "other-unit-card");
                        Actor column = find(hud, phase.isReport() ? "log-panel" : "weapons-panel");
                        Actor dock = find(hud, "command-dock");
                        Actor minimap = find(hud, "minimap");
                        harness.assertLayout(card, bounds(other), bounds(dock));
                        harness.assertLayout(other, bounds(column), bounds(dock));
                        harness.assertLayout(column, bounds(other));
                        if (minimap.ascendantsVisible()) {
                            harness.assertLayout(minimap, bounds(column), bounds(other));
                        }
                        if (!phase.isReport()) {
                            // A lone weapon has nothing to sort among: a drag neither lifts it out of the panel nor
                            // resizes the panel, which would make room for the minimap, and a click still selects it.
                            Rectangle before = bounds(column);
                            boolean mapShown = minimap.ascendantsVisible();
                            Actor name = find(hud, "weapons-name-" + WEAPON.eqNum());
                            Vector2 grip = hud.stage.stageToScreenCoordinates(name.localToStageCoordinates(
                                  new Vector2(name.getWidth() / 2, name.getHeight() - 8)));
                            assertTrue(hud.stage.touchDown(Math.round(grip.x), Math.round(grip.y), 0, Buttons.LEFT));
                            hud.stage.touchDragged(Math.round(grip.x), Math.round(grip.y) + 20, 0);
                            show(hud, frame);
                            assertTrue(name.isDescendantOf(column), "a single weapon must not lift for sorting");
                            assertEquals(before, bounds(column), "dragging must not move or resize the panel");
                            assertEquals(mapShown, minimap.ascendantsVisible());
                            hud.stage.cancelTouchFocus();
                            hud.stage.touchUp(Math.round(grip.x), Math.round(grip.y) + 20, 0, Buttons.LEFT);
                            UiTestStage.settle(hud.stage);
                            show(hud, frame);
                            UiTestStage.click(hud.stage, name, Buttons.LEFT);
                            verify(fire).selectWeapon(WEAPON.eqNum());
                            clearInvocations(fire);
                        }

                        // The chat opens in the right column; dragging its bottom edge up shortens it and keeps
                        // what was typed.
                        UiTestStage.click(hud.stage, find(hud, "chat-button"), Buttons.LEFT);
                        show(hud, frame);
                        Actor chat = find(hud, "chat-panel");
                        TextField field = (TextField) find(hud, "chat-input");
                        field.setText("Draft survives resizing");
                        float height = chat.getHeight();
                        Vector2 edge = UiTestStage.move(hud.stage, find(hud, "chat-resize"));
                        assertTrue(hud.stage.touchDown((int) edge.x, (int) edge.y, 0, Buttons.LEFT));
                        hud.stage.touchDragged((int) edge.x, (int) edge.y - 50, 0);
                        hud.stage.touchUp((int) edge.x, (int) edge.y - 50, 0, Buttons.LEFT);
                        show(hud, frame);
                        assertTrue(chat.getHeight() <= height && chat.getHeight() >= height - 51,
                              "the chat was " + height + " and is " + chat.getHeight());
                        assertEquals("Draft survives resizing", field.getText());
                        harness.assertLayout(chat, bounds(card), bounds(other), bounds(dock));
                        hud.state.overview = true;
                        show(hud, frame);
                        Vector2 typing = field.localToStageCoordinates(new Vector2(10, 10));
                        assertTrue(hud.stage.hit(typing.x, typing.y, true).isDescendantOf(chat),
                              "the chat stays usable over the forces overview");
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------ fixtures

    /** Runs {@code body} with a HUD over {@code source} in the harness's window. */
    private static void withHud(GpuBoardSource source, Body body) {
        GpuHudTestStage.run(harness -> {
            GpuHud hud = new GpuHud(source, harness.theme.skin, new TestBatch(harness.host), new BoardCamera(),
                  mock(GpuBoardTuning.class), new GpuPlaybackHistory(new UnitPlayback()));
            try {
                body.run(harness, hud);
            } finally {
                hud.dispose();
            }
        });
    }

    /** Two frames: the second settles wrapped labels at their new column widths, as the render loop does. */
    private static void show(GpuHud hud, GpuBoardSource.Frame frame) {
        for (int pass = 0; pass < 2; pass++) {
            hud.update(frame, GpuHud.HudView.EMPTY, null, GpuHudFixtures.preferences());
            hud.draw();
        }
    }

    private static Actor find(GpuHud hud, String name) {
        return hud.stage.getRoot().findActor(name);
    }

    /**
     * The enemy tank's frame in {@code phase} with the Atlas's record beside it: a report without a turn, or the
     * Atlas's firing turn with its one weapon.
     */
    private static GpuBoardSource.Frame frame(GpuBoardSource.Frame own, GpuBoardSource.Frame enemy, BoardScene scene,
          GamePhase phase) {
        GpuBattleStatus.Snapshot status = enemy.status();
        GpuFireOrders.Snapshot fire = phase.isReport() ? GpuFireOrders.Snapshot.EMPTY
              : new GpuFireOrders.Snapshot(true, true, ATLAS, GpuFireOrders.Focus.NONE, -1, List.of(WEAPON),
                    List.of(), List.of(), 0, false, false, "", null, null, null, List.of(), null, Map.of(), 1, 0,
                    null);
        GpuHudData p = enemy.panels();
        return GpuHudFixtures.frame(new GpuBattleStatus.Snapshot(status.round(), phase, !phase.isReport(),
              status.localPlayerId(), phase.isReport() ? Entity.NONE : ATLAS, List.of(), 0, status.units(), List.of(),
              false), new GpuHudData(p.phase(), p.move(), fire, p.physical(), p.record(), p.preview(), p.chat(),
              p.toasts(), p.los(), p.players(), own.panels().record()), scene);
    }

    /**
     * The local turn of the screen's phase; the weapons panel shows while the fire orders are active, the contacts
     * panel while the move's fire preview is.
     */
    private static GpuBoardSource.Frame frame(Screen screen) {
        GpuFireOrders.Snapshot fire = !screen.panels().contains("weapons-panel") ? GpuFireOrders.Snapshot.EMPTY
              : new GpuFireOrders.Snapshot(true, true, 1, GpuFireOrders.Focus.NONE, -1, List.of(), List.of(),
                    List.of(), 0, false, false, "", null, null, null, List.of(), null, Map.of(), 0, 0, null);
        GpuFirePreview.Snapshot preview = !screen.panels().contains("contacts-panel") ? GpuFirePreview.Snapshot.NONE
              : new GpuFirePreview.Snapshot(true, true, UNIT, false, new Coords(5, 5), 0, 0, "None", 0, 0, "", false,
                    0, 0, List.of());
        GpuBattleStatus.UnitStatus unit = new GpuBattleStatus.UnitStatus(UNIT, GpuBattleStatus.Side.OWN, false,
              "Atlas AS7-D", "Atlas", "AS7-D", 100, "Assault", "", "Pilot", 4, 5, 1, 1, 0, 0, "30", 3, "5", 0, "", 0,
              0, 0, 0, false, false, false, false, Entity.DMG_NONE, List.of(), "", new Coords(5, 5), 0, null,
              List.of(), 0, 0, Player.PLAYER_NONE, List.of());
        return GpuHudFixtures.frame(GpuHudFixtures.status(3, screen.phase(), true, 1, 0, unit),
              new GpuHudData(GpuBoardActions.PhaseInfo.EMPTY, GpuMovePlan.Snapshot.EMPTY, fire,
                    GpuPhysicalOptions.Snapshot.EMPTY, GpuUnitRecord.Snapshot.EMPTY, preview, GpuChat.Snapshot.EMPTY,
                    GpuToasts.Snapshot.EMPTY, RulerModel.Snapshot.NONE, GpuPlayers.Snapshot.EMPTY));
    }

    /** A panel's size as measured on the design, width by height; fill-width slots ignore the width. */
    private static float[] size(String name, Screen screen, GpuHud.Metrics metrics) {
        boolean moving = screen.phase() == GamePhase.MOVEMENT;
        return switch (name) {
            case "phase-header" -> new float[] { 417, 60 };
            // The card grows by a chip line outside movement, which a window of 800 or less hides.
            case "unit-card" -> new float[] { metrics.left(), metrics.lowHeight() ? 226 : moving ? 222 : 252 };
            case "command-dock" -> new float[] { metrics.dock(),
                  moving ? 174 : screen.phase() == GamePhase.FIRING ? 158 : 116 };
            // A long shortcut line reaches under both side columns.
            case "hint-line" -> new float[] { screen.longHint() ? 1500 : 590, 13 };
            case "utility-bar" -> new float[] { 690, 34 };
            case "minimap" -> new float[] { metrics.right(), metrics.lowHeight() ? 180 : 210 };
            case "solution-card" -> new float[] { metrics.right(), 145 };
            case "tactical-chip" -> new float[] { 153, 32 };
            case "conditions-card" -> new float[] { 260, 140 };
            case "initiative-card" -> new float[] { 560, 290 };
            case "record-sheet" -> new float[] { 260, 400 };
            case "help-dialog" -> new float[] { 620, 560 };
            case "toast-stack" -> new float[] { 420, 40 };
            default -> new float[] { 300, FILL };
        };
    }

    private static boolean hintUnderSidePanel(Actor first, Actor second) {
        return first.getName().equals("hint-line") && HINT_COVERING_PANELS.contains(second.getName())
              || second.getName().equals("hint-line") && HINT_COVERING_PANELS.contains(first.getName());
    }

    /** Puts a stand-in of the given size where the named component's actor is, visible or hidden. */
    @SuppressWarnings("unchecked")
    private static void swap(GpuHud hud, String name, boolean visible, float[] size) {
        Actor current = find(hud, name);
        // Only the size counts, as for a component that fits its content to its slot.
        Table standIn = new Table() {
            @Override
            public float getMinWidth() {
                return 0;
            }

            @Override
            public float getMinHeight() {
                return 0;
            }

            @Override
            public float getPrefWidth() {
                return size[0];
            }

            @Override
            public float getPrefHeight() {
                return size[1];
            }
        };
        standIn.setName(name);
        standIn.setVisible(visible);
        Group parent = current.getParent();
        if (parent instanceof Container<?> container) {
            ((Container<Actor>) container).setActor(standIn);
        } else {
            ((Table) parent).getCell(current).setActor(standIn);
        }
    }

    /** The stand-ins shown on screen, with every panel of the screen among them. */
    private static List<Actor> shown(GpuHud hud, Screen screen) {
        List<String> expected = screen.overlays() ? screen.panels() : screen.panels().stream()
              .filter(name -> !screen.phase().isInitiative() || !HIDDEN_BY_INITIATIVE.contains(name)).toList();
        List<Actor> shown = new ArrayList<>();
        for (String name : expected) {
            Actor actor = find(hud, name);
            if (actor.ascendantsVisible()) {
                shown.add(actor);
            } else {
                // The narrow layouts hide the hint line, and the chip hides where the top row has no room for it.
                assertTrue(name.equals("hint-line") || name.equals("tactical-chip"),
                      name + " is not shown in " + screen.name());
            }
        }
        return shown;
    }

    private static List<String> with(String... panels) {
        return Stream.concat(BASE.stream(), Stream.of(panels)).toList();
    }

    /** True when {@code bound} contains {@code area}, give or take half a unit. */
    private static boolean covers(Rectangle bound, Rectangle area) {
        return area.x >= bound.x - .5f && area.y >= bound.y - .5f
              && area.x + area.width <= bound.x + bound.width + .5f
              && area.y + area.height <= bound.y + bound.height + .5f;
    }
}
