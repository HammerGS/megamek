/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.io.File;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;

import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.client.ui.clientGUI.boardview.TacticalStyle;
import megamek.common.Hex;
import megamek.common.HexTarget;
import megamek.common.Player;
import megamek.common.RangeType;
import megamek.common.actions.ArtilleryAttackAction;
import megamek.common.actions.ChargeAttackAction;
import megamek.common.actions.DfaAttackAction;
import megamek.common.actions.WeaponAttackAction;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.loaders.MekFileParser;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;
import megamek.common.units.Mek;
import megamek.common.units.Targetable;
import megamek.common.weapons.artillery.LongTom;
import megamek.common.weapons.lrms.innerSphere.ISLRM20;
import org.junit.jupiter.api.Test;

class GpuFiringCaptureTest {
    static Board board() {
        Hex[] hexes = new Hex[81];
        for (int y = 0; y < 9; y++) {
            for (int x = 0; x < 9; x++) {
                hexes[y * 9 + x] = new Hex(x >= 5 ? 2 : x == 4 && y >= 3 && y <= 5 ? 3 : 0);
            }
        }
        return new Board(9, 9, hexes);
    }

    /** The board records a direct weapon and an indirect LRM at the same target. Swing thread only. */
    static void attacks(GpuBoardFixture fixture) {
        try {
            fixture.game.setPhase(GamePhase.FIRING);
            fixture.entity.setPosition(new Coords(2, 4));
            Entity target = addTarget(fixture, 42, new Coords(7, 4));
            int direct = fixture.entity.getEquipmentNum(fixture.entity.getWeaponList().getFirst());
            fixture.view.addAttack(new WeaponAttackAction(fixture.entity.getId(), target.getId(), direct));
            fixture.view.addAttack(new WeaponAttackAction(fixture.entity.getId(), target.getId(), direct));
            fixture.game.getOptions().getOption(OptionsConstants.BASE_INDIRECT_FIRE).setValue(true);
            ISLRM20 type = new ISLRM20();
            type.adaptToGameOptions(fixture.game.getOptions());
            var indirect = fixture.entity.addEquipment(type, Mek.LOC_LEFT_ARM);
            indirect.setMode("Indirect");
            assertTrue(indirect.curMode().isIndirect());
            fixture.view.addAttack(new WeaponAttackAction(fixture.entity.getId(), target.getId(),
                  fixture.entity.getEquipmentNum(indirect)));
            assertEquals(3, fixture.view.getAttacks().size());
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    static Entity addTarget(GpuBoardFixture fixture, int id, Coords coords) throws Exception {
        Entity target = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        target.setId(id);
        target.setOwner(fixture.player);
        target.setPosition(coords);
        target.setDeployed(true);
        fixture.game.addEntity(target, false);
        return target;
    }

    @Test
    void chargeAndDfaArrowsFollowTheDisplayedMovementNotTheNextDeclaration() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            var units = GpuBoardFixture.addUnits(fixture, 2);
            SwingUtilities.invokeAndWait(() -> {
                Entity target = units.getFirst();
                var before = fixture.source.takeFrame().scene();
                fixture.game.addDisplacementAttack(new ChargeAttackAction(fixture.entity, target));
                fixture.view.refreshAttacks();
                fixture.source.refresh();
                var charge = fixture.source.takeFrame().scene();
                assertEquals(1, charge.firingLines().size());
                assertTrue(charge.duringPlayback(before, true).firingLines().isEmpty());
                fixture.game.addDisplacementAttack(new DfaAttackAction(units.getLast().getId(), target.getId(),
                      target.getPosition()));
                fixture.view.refreshAttacks();
                fixture.source.refresh();
                var both = fixture.source.takeFrame().scene();
                assertEquals(2, both.firingLines().size());
                assertEquals(charge.firingLines(), both.duringPlayback(charge, true).firingLines());
                assertEquals(both.firingLines(), before.duringPlayback(both, true).withPlaybackSelection(-1).firingLines());
                fixture.game.setPhase(GamePhase.PHYSICAL);
                fixture.source.refresh();
                assertEquals(both.firingLines(), fixture.source.takeFrame().scene().firingLines());
                fixture.game.setPhase(GamePhase.PHYSICAL_REPORT);
                fixture.source.refresh();
                assertTrue(fixture.source.takeFrame().scene().firingLines().isEmpty());
            });
        }
    }

    @Test
    void aPendingChargeDoesNotTrackAnUnidentifiedTarget() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create()) {
            var target = GpuBoardFixture.addUnits(fixture, 1).getFirst();
            SwingUtilities.invokeAndWait(() -> {
                var enemy = new Player(42, "Red");
                enemy.setTeam(2);
                fixture.game.addPlayer(enemy.getId(), enemy);
                target.setOwner(enemy);
                fixture.game.addDisplacementAttack(new ChargeAttackAction(fixture.entity, target));
                fixture.view.refreshAttacks();
                fixture.game.getOptions().getOption(OptionsConstants.ADVANCED_DOUBLE_BLIND).setValue(true);
                fixture.game.getOptions().getOption(OptionsConstants.ADVANCED_TAC_OPS_SENSORS).setValue(true);
                fixture.source.refresh();
                assertTrue(fixture.source.takeFrame().scene().firingLines().isEmpty());
                target.addBeenDetectedBy(fixture.player);
                fixture.source.refresh();
                assertTrue(fixture.source.takeFrame().scene().firingLines().isEmpty());
                target.addBeenSeenBy(fixture.player);
                fixture.source.refresh();
                assertEquals(1, fixture.source.takeFrame().scene().firingLines().size());
            });
        }
    }

    @Test
    void nativeLinesKeepBothModesAndEntityElevationsWithoutGroundArrowPixels() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                attacks(fixture);
                fixture.source.refresh();
                assertEquals(3, fixture.view.getAttacks().size(), "Capturing the frame preserves the orders");
                BoardScene scene = fixture.source.takeFrame().scene();
                assertEquals(2, scene.firingLines().size());
                assertEquals(List.of(false, true), scene.firingLines().stream().map(BoardScene.FiringLine::indirect).toList());
                for (var line : scene.firingLines()) {
                    assertEquals(1, line.source().elevation());
                    assertEquals(3, line.target().elevation());
                    assertEquals(fixture.entity.getId(), line.attackerId());
                    assertEquals(TargetKey.unit(42), line.targetKey());
                }
                fixture.view.clearAllAttacks();
                fixture.source.refresh();
                BoardScene cleared = fixture.source.takeFrame().scene();
                assertTrue(cleared.firingLines().isEmpty());
                // An already published scene remains immutable when orders are cleared on Swing.
                assertEquals(2, scene.firingLines().size());
            });
        }
    }

    @Test
    void splitFireKeepsTargetIdentityWhenUnitsShareAHexAndRemovedAttacksGo() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                attacks(fixture);
                try {
                    for (int id : List.of(43, 44)) {
                        addTarget(fixture, id, new Coords(7, 4));
                    }
                    var attacker = addTarget(fixture, 45, fixture.entity.getPosition());
                    fixture.view.addAttack(new WeaponAttackAction(attacker.getId(), 42,
                          attacker.getEquipmentNum(attacker.getWeaponList().getFirst())));
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
                int weapon = fixture.entity.getEquipmentNum(fixture.entity.getWeaponList().getFirst());
                fixture.view.addAttack(new WeaponAttackAction(fixture.entity.getId(), 43, weapon));
                fixture.source.refresh();
                var lines = fixture.source.takeFrame().scene().firingLines();
                assertEquals(4, lines.size(), "Stacked attackers and targets must retain their identities");
                assertEquals(Set.of(TargetKey.unit(42), TargetKey.unit(43)),
                      lines.stream().map(BoardScene.FiringLine::targetKey).collect(Collectors.toSet()));
                assertEquals(List.of(TargetKey.unit(42)), lines.stream().filter(line -> line.attackerId() == 45)
                      .map(BoardScene.FiringLine::targetKey).toList());
                assertEquals(3, lines.stream().filter(line -> line.attackerId() == fixture.entity.getId()).count(),
                      "Repeated weapons from the same attacker still share a trace");
                fixture.view.removeAttacksFor(fixture.game.getEntity(45));
                fixture.source.refresh();
                var remaining = fixture.source.takeFrame().scene().firingLines();
                assertEquals(3, remaining.size());
                assertTrue(remaining.stream().allMatch(line -> line.attackerId() == fixture.entity.getId()),
                      "A removed attacker's lines go with it");
            });
        }
    }

    @Test
    void artilleryUsesItsAttackPhaseAndHexTargetsUseTheirTerrainHeight() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    var artillery = fixture.entity.addEquipment(new LongTom(), Entity.LOC_NONE);
                    artillery.setLocation(Mek.LOC_LEFT_ARM);
                    HexTarget target = new HexTarget(new Coords(7, 7), 0, Targetable.TYPE_HEX_ARTILLERY);
                    for (GamePhase phase : List.of(GamePhase.FIRING, GamePhase.FIRING_REPORT, GamePhase.TARGETING,
                          GamePhase.TARGETING_REPORT, GamePhase.OFFBOARD, GamePhase.OFFBOARD_REPORT)) {
                        fixture.game.setPhase(phase);
                        fixture.view.clearAllAttacks();
                        fixture.view.addAttack(new ArtilleryAttackAction(fixture.entity.getId(), target.getTargetType(),
                              target.getId(), fixture.entity.getEquipmentNum(artillery), fixture.game));
                        fixture.source.refresh();
                        var lines = fixture.source.takeFrame().scene().firingLines();
                        assertEquals(1, lines.size());
                        assertEquals(phase != GamePhase.FIRING && phase != GamePhase.FIRING_REPORT, lines.getFirst().indirect());
                        assertEquals(2.15f, lines.getFirst().target().elevation(), 0.001f);
                        assertEquals(TargetKey.of(target), lines.getFirst().targetKey(),
                              "A hex target is named as its attack names it, never as an unrelated unit");
                    }
                } catch (Exception error) {
                    throw new IllegalStateException(error);
                }
            });
        }
    }

    @Test
    void weaponBordersAndSurfaceRegionsUseTheirOwnNativeGeometry() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                BoardScene before = fixture.source.takeFrame().scene();
                Coords weaponHex = new Coords(2, 2), sensorHex = new Coords(6, 2), objectiveHex = new Coords(6, 6);
                var weapon = new TacticalMark.WeaponRange(weaponHex, 63, RangeType.RANGE_SHORT);
                var label = new TacticalMark.RangeLabel(weaponHex, RangeType.RANGE_SHORT);
                var sensor = new TacticalMark.SensorRange(sensorHex, 63, TacticalStyle.SENSORS);
                var objective = new TacticalMark.ControlZone(objectiveHex, 63, Color.CYAN);
                fixture.view.addMarks(List.of(weapon, sensor, objective));
                fixture.source.refresh();
                BoardScene scene = fixture.source.takeFrame().scene();
                assertEquals(1, scene.rangeBorders().size());
                assertEquals(63, scene.rangeBorders().getFirst().edges());
                assertEquals(weaponHex, scene.rangeBorders().getFirst().coords());
                assertEquals("S", scene.rangeBorders().getFirst().label());
                assertFalse(scene.tactical().fills().isEmpty(), "Sensor and objective borders must survive as native geometry");
                fixture.view.addMarks(List.of(label));
                fixture.source.refresh();
                BoardScene withLabel = fixture.source.takeFrame().scene();
                assertEquals(scene.tactical(), withLabel.tactical());
                assertEquals(megamek.client.ui.clientGUI.boardview.BoardTactical.SCROLLING_RANGE_LABELS ? List.of() : List.of(
                      new BoardScene.RangeLabel(weaponHex,
                            TacticalStyle.rangeColor(RangeType.RANGE_SHORT).getRGB(), "S")),
                      withLabel.rangeLabels());
                assertEquals(withLabel.rangeLabels(), withLabel.withUnits(List.of()).rangeLabels(),
                      "Playback must retain the range lettering");
                assertEquals(withLabel.tactical(), withLabel.withUnits(List.of()).tactical());
                Coords neighbor = weaponHex.translated(0);
                fixture.view.removeMarks(List.of(weapon, label));
                fixture.source.refresh();
                assertTrue(fixture.source.takeFrame().scene().rangeBorders().isEmpty());
                assertTrue(fixture.source.takeFrame().scene().rangeLabels().isEmpty());
                assertEquals(megamek.client.ui.clientGUI.boardview.BoardTactical.SCROLLING_RANGE_LABELS ? 0 : 1, withLabel.rangeLabels().size(),
                      "Removing a mark must not mutate an already published snapshot");
                fixture.view.removeMarks(List.of(sensor, objective));
                fixture.source.refresh();
                assertTrue(fixture.source.takeFrame().scene().rangeBorders().isEmpty());
                assertTrue(fixture.source.takeFrame().scene().rangeLabels().isEmpty());
            });
        }
    }

    @Test
    void everyBracketPublishesItsLabelAndColorAndFlatMarkersUseTheSamePalette() throws Exception {
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board())) {
            SwingUtilities.invokeAndWait(() -> {
                List<String> labels = List.of("min", "S", "M", "L", "E");
                for (int bracket = RangeType.RANGE_MINIMUM; bracket <= RangeType.RANGE_EXTREME; bracket++) {
                    Coords coords = new Coords(bracket + 1, 2);
                    var border = new TacticalMark.WeaponRange(coords, 63, bracket);
                    var marker = new TacticalMark.RangeLabel(coords, bracket);
                    fixture.view.addMarks(List.of(border, marker));
                    fixture.source.refresh();
                    var captured = fixture.source.takeFrame().scene().rangeBorders().stream()
                          .filter(range -> range.coords().equals(coords)).findFirst().orElseThrow();
                    assertEquals(labels.get(bracket), captured.label());
                    int rgb = TacticalStyle.rangeColor(bracket).getRGB();
                    assertEquals(rgb, captured.rgb(), "Native contours must use the shared range color");
                    if (!megamek.client.ui.clientGUI.boardview.BoardTactical.SCROLLING_RANGE_LABELS) {
                        var label = fixture.source.takeFrame().scene().rangeLabels().stream()
                              .filter(range -> range.coords().equals(coords)).findFirst().orElseThrow();
                        assertEquals(captured.label(), label.label());
                        assertEquals(rgb, label.rgb(), "Flat letters and contours must use the same color");
                    }
                    fixture.view.removeMarks(List.of(border));
                    fixture.source.refresh();
                    assertTrue(fixture.source.takeFrame().scene().rangeBorders().isEmpty());
                    fixture.view.removeMarks(List.of(marker));
                }
                Coords coords = new Coords(2, 2);
                BoardScene before = fixture.source.takeFrame().scene();
                fixture.view.addMarks(List.of(new TacticalMark.HexText(coords, "X", Color.CYAN)));
                fixture.source.refresh();
                BoardScene after = fixture.source.takeFrame().scene();
                assertTrue(after.tactical().fills().size() > before.tactical().fills().size());
            });
        }
    }
}
