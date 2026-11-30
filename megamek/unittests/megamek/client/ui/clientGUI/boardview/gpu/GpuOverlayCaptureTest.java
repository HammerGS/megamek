/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.BoardClientState;
import megamek.client.ui.clientGUI.boardview.BoardTactical;
import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.common.Hex;
import megamek.common.SpecialHexDisplay;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import org.junit.jupiter.api.Test;

class GpuOverlayCaptureTest {
    private static final Coords EDITED = new Coords(0, 0), RETAINED = new Coords(0, 2);
    private static final Color ECM_COLOR = new Color(120, 40, 60, 83);

    @Test
    void dialogSelectionsAttackPreviewsHeatAndRulerEndpointsUseTheirOwnHexPlanes() throws Exception {
        try (var options = new GpuHexOverlayTest.Options(); GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                List<Coords> hexes = List.of(EDITED, new Coords(6, 5));
                fixture.view.setHighlightedEntityHexes(hexes);
                assertPlanes(marks(fixture.view).fills(), hexes, BoardTactical.Playback.HIDE_DURING_MOVEMENT);
                fixture.view.setHighlightedEntityHexes(List.of());

                var preferences = GUIPreferences.getInstance();
                boolean hazard = preferences.getDemolitionChargeHazardOutline();
                try {
                    fixture.view.setDemolitionChargeHighlightHexes(hexes);
                    for (boolean stripes : List.of(true, false)) {
                        preferences.setDemolitionChargeHazardOutline(stripes);
                        var fills = marks(fixture.view).fills();
                        assertEquals(hexes.size() * (stripes ? 2 : 1), fills.size());
                        assertPlanes(fills, hexes, BoardTactical.Playback.LIVE);
                        if (stripes) {
                            assertTrue(fills.stream().filter(fill -> fill.argb() != Color.BLACK.getRGB())
                                  .allMatch(fill -> fill.contours().size() > 1), "Hazard stripe gaps must survive capture");
                        }
                    }
                } finally {
                    preferences.setDemolitionChargeHazardOutline(hazard);
                    fixture.view.setDemolitionChargeHighlightHexes(List.of());
                }

                fixture.game.setPhase(GamePhase.FIRING);
                fixture.view.setStrafingCoords(hexes);
                assertPlanes(marks(fixture.view).fills(), hexes, BoardTactical.Playback.HIDE_DURING_MOVEMENT);
                fixture.view.setStrafingCoords(List.of());

                fixture.view.drawRuler(hexes.getFirst(), hexes.getLast(), Color.RED, Color.CYAN);
                assertTrue(marks(fixture.view).fills().isEmpty(),
                      "The native LOS model draws the elevated ray and its crosshairs, never ground draping");
                fixture.view.drawRuler(null, null, Color.RED, Color.CYAN);

                fixture.game.getBoard().addSpecialHexDisplay(RETAINED, new SpecialHexDisplay(
                      SpecialHexDisplay.Type.PLAYER_NOTE, SpecialHexDisplay.NO_ROUND, fixture.player,
                      SpecialHexDisplay.HEAT_MAP_PREFIX + "1:2:P prediction"));
                BoardTactical heat = marks(fixture.view);
                assertPlanes(heat.fills(), List.of(RETAINED), BoardTactical.Playback.HOLD_DURING_PLAYBACK);
                assertFalse(heat.labels().isEmpty(), "The turn label must accompany the predicted fill");
                assertFresh(fixture.view, heat);
            });
        }
    }

    private static void assertPlanes(List<BoardTactical.Fill> fills, List<Coords> coords, BoardTactical.Playback playback) {
        Set<BoardTactical.Point> owners = coords.stream().map(BoardTacticalGeometry::centre)
              .collect(Collectors.toSet());
        assertEquals(owners, fills.stream().map(BoardTactical.Fill::planeAnchor).collect(Collectors.toSet()));
        fills.forEach(fill -> assertEquals(playback, fill.playback()));
    }

    @Test
    void deploymentBordersRemainFloatingAtEveryClippedBoardEdge() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                GUIPreferences preferences = GUIPreferences.getInstance();
                boolean sheets = preferences.getShowMapSheets();
                var reference = new BoardTacticalGraphics();
                try {
                    preferences.setShowMapSheets(false);
                    fixture.player.setStartingPos(Board.START_ANY);
                    fixture.entity.setDeployed(false);
                    fixture.game.setPhase(GamePhase.DEPLOYMENT);
                    fixture.view.markDeploymentHexesFor(fixture.entity);
                    BoardTactical capture = marks(fixture.view);
                    List<BoardTactical.Fill> borders = capture.fills().stream()
                          .filter(fill -> fill.argb() == Color.YELLOW.getRGB()).toList();
                    assertEquals(7 * 6, borders.size(), "The real deployment painter covers the whole legal board");
                    reference.setClip(new Rectangle2D.Float(0, 0, (7 * .75f + .25f) * BoardGeometry.TILE_WIDTH,
                          6.5f * BoardGeometry.TILE_HEIGHT));
                    reference.setColor(Color.YELLOW);
                    for (int x = 0; x < 7; x++) {
                        for (int y = 0; y < 6; y++) {
                            BoardTactical.Fill border = borders.get(x * 6 + y);
                            assertNotNull(border.border(), "Deployment metadata at " + x + "," + y);
                            assertNotNull(border.planeAnchor(), "Deployment stays flat, including column/row zero");
                            assertTrue(border.border().zone(), "Only the selected deployer's legal hexes form a zone");
                            Coords coords = new Coords(x, y);
                            assertEquals(BoardTacticalGeometry.centre(coords), border.border().anchor());
                            BoardTacticalGraphics.draw(reference, BoardTactical.Playback.HIDE_DURING_MOVEMENT,
                                  graphics -> BoardTacticalGraphics.at(graphics, coords)
                                        .fill(BoardTacticalGeometry.ring(0, 1)));
                        }
                    }
                    assertEquals(reference.snapshot().fills(), borders.stream().map(fill ->
                          new BoardTactical.Fill(fill.contours(), fill.winding(), fill.argb(), fill.playback())).toList(),
                          "Floating metadata must preserve every original clipped XY contour and playback rule");
                    assertFresh(fixture.view, capture);
                    fixture.view.markDeploymentHexesFor(null);
                    fixture.view.setShowAllDeployment(true);
                    fixture.game.setPhase(GamePhase.SET_ARTILLERY_AUTO_HIT_HEXES);
                    BoardTactical allPlayers = marks(fixture.view);
                    assertEquals(7 * 6, allPlayers.fills().size());
                    for (var fill : allPlayers.fills()) {
                        assertEquals(fixture.player.getColour().getColour().getRGB(), fill.argb());
                        assertNotNull(fill.border());
                        assertNotNull(fill.planeAnchor());
                        assertFalse(fill.border().zone(), "All-player deployment borders must remain individually styled");
                    }
                } finally {
                    reference.dispose();
                    preferences.setShowMapSheets(sheets);
                }
            });
        }
    }

    @Test
    void coverageReusesUntouchedCommandsAndMatchesFreshCaptureAfterEveryInputChange() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                GUIPreferences preferences = GUIPreferences.getInstance();
                boolean sheets = preferences.getShowMapSheets();
                Color sheetColor = preferences.getMapsheetColor();
                try {
                    preferences.setShowMapSheets(false);
                    // E(C)CM reaches the 3D board as its own snapshot, never as these per-hex commands.
                    for (String name : List.of("ecmHexes", "eccmHexes", "ecmCenters", "eccmCenters")) {
                        setField(fixture.view, name, new HashMap<>(Map.of(EDITED, ECM_COLOR)));
                    }
                    fixture.game.getBoard().setEmbeddedBoard(41, RETAINED);
                    var marks = new BoardTacticalMarks();
                    BoardTactical before = marks.capture(fixture.view, false);
                    BoardTactical repeated = marks.capture(fixture.view, false);
                    assertEquals(before, repeated);
                    assertSame(before, repeated, "An unchanged immutable snapshot must reach the renderer by identity");
                    assertSame(fillAt(before, RETAINED), fillAt(repeated, RETAINED),
                          "Unchanged coverage must reuse its immutable drawing commands");
                    assertTrue(before.fills().stream().noneMatch(fill -> fill.argb() == ECM_COLOR.getRGB()),
                          "No E(C)CM wash or source ring in the 3D board's markings");

                    BoardTactical unembedded = marks.capture(fixture.view, false);
                    fixture.game.getBoard().setEmbeddedBoard(42, EDITED);
                    BoardTactical embedded = marks.capture(fixture.view, false);
                    assertNotEquals(unembedded, embedded);
                    assertEquals(fillAt(unembedded, RETAINED), fillAt(embedded, RETAINED));
                    assertFresh(fixture.view, embedded);
                    fixture.game.getBoard().embeddedBoardCoords().remove(EDITED);
                    assertEquals(unembedded, marks.capture(fixture.view, false));
                    assertFresh(fixture.view, unembedded);

                    Color firstSheet = new Color(43, 219, 117), nextSheet = new Color(231, 67, 152);
                    preferences.setMapSheetColor(firstSheet);
                    preferences.setShowMapSheets(true);
                    BoardTactical withSheets = marks.capture(fixture.view, false);
                    assertTrue(withSheets.fills().indexOf(fillAt(withSheets, RETAINED))
                          < withSheets.fills().indexOf(fill(withSheets, firstSheet)),
                          "All coverage precedes map-sheet borders, including overlapping edge hexes");
                    assertFresh(fixture.view, withSheets);
                    preferences.setMapSheetColor(nextSheet);
                    BoardTactical recoloredSheets = marks.capture(fixture.view, false);
                    assertNotEquals(withSheets, recoloredSheets);
                    assertFresh(fixture.view, recoloredSheets);
                    preferences.setShowMapSheets(false);
                    assertEquals(unembedded, marks.capture(fixture.view, false));
                    assertFresh(fixture.view, unembedded);

                    fixture.game.getBoard().setEmbeddedBoard(42, EDITED);
                    marks.capture(fixture.view, false);
                    fixture.game.setBoardDirect(board());
                    BoardTactical replacement = marks.capture(fixture.view, false);
                    assertTrue(replacement.fills().isEmpty(), "A same-sized replacement must not retain embedded markers");
                    assertFresh(fixture.view, replacement);
                } finally {
                    preferences.setShowMapSheets(sheets);
                    preferences.setMapSheetColor(sheetColor);
                }
            });
        }
    }

    @Test
    void liveMarksFollowTheirChangesAndEqualCapturesKeepOneSnapshot() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                fixture.game.getBoard().setEmbeddedBoard(41, RETAINED);
                var end = new TacticalMark.LosEnd(new Coords(3, 3));
                fixture.view.addMarks(List.of(end));
                var marks = new BoardTacticalMarks();
                BoardTactical shown = marks.capture(fixture.view, false);
                assertEquals(BoardTactical.Playback.LIVE, fill(shown, Color.RED).playback());
                assertSame(shown, marks.capture(fixture.view, false),
                      "New but equal live commands must also reuse the complete snapshot");
                fixture.view.removeMarks(List.of(end));
                BoardTactical hidden = marks.capture(fixture.view, false);
                assertFalse(hidden.fills().stream().anyMatch(fill -> fill.argb() == Color.RED.getRGB()));
                assertSame(fillAt(shown, RETAINED), fillAt(hidden, RETAINED));
                assertFresh(fixture.view, hidden);
                fixture.view.addMarks(List.of(new TacticalMark.LosEnd(new Coords(5, 5))));
                BoardTactical moved = marks.capture(fixture.view, false);
                assertEquals(BoardTactical.Playback.LIVE, fill(moved, Color.RED).playback());
                assertNotSame(shown, moved);
                assertFresh(fixture.view, moved);
            });
        }
    }

    private static BoardTactical.Fill fill(BoardTactical tactical, Color color) {
        return tactical.fills().stream().filter(fill -> fill.argb() == color.getRGB()).findFirst().orElseThrow();
    }

    /** The first command that covers the hex's centre, such as its embedded-board mark. */
    private static BoardTactical.Fill fillAt(BoardTactical tactical, Coords coords) {
        BoardTactical.Point centre = BoardTacticalGeometry.centre(coords);
        return tactical.fills().stream().filter(fill -> fill.shape().contains(centre.x(), centre.y())).findFirst()
              .orElseThrow();
    }

    private static BoardTactical marks(BoardClientState view) {
        return new BoardTacticalMarks().capture(view, false);
    }

    private static void assertFresh(BoardClientState view, BoardTactical incremental) {
        assertEquals(incremental, marks(view), "Reused commands must match an uncached capture");
    }

    private static void setField(BoardClientState view, String name, Object value) {
        try {
            Field field = BoardClientState.class.getDeclaredField(name);
            field.setAccessible(true);
            field.set(view, value);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private static Board board() {
        Hex[] hexes = new Hex[7 * 6];
        Arrays.setAll(hexes, index -> new Hex(0));
        Board board = new Board();
        board.newData(7, 6, hexes, null);
        return board;
    }
}
