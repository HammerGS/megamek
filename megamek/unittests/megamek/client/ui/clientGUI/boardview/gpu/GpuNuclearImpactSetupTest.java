/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuTestSupport.onSwing;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.stream.Stream;

import megamek.common.Hex;
import megamek.common.OffBoardDirection;
import megamek.common.ResolvedAttack;
import megamek.common.board.Board;
import megamek.common.equipment.AmmoType;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.WeaponType;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Entity;
import megamek.common.units.Tank;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** A nuclear weapon's off-board launcher: the board source captures it once, and its shot keeps the nuclear type. */
class GpuNuclearImpactSetupTest {
    record Weapon(String name, String weapon, int type) {
        @Override
        public String toString() { return name; }
    }

    record Launcher(BoardScene.Unit unit, int equipment, ResolvedAttack.Shot profile) { }

    static Stream<Weapon> weapons() {
        return Stream.of(new Weapon("davy-crockett-m", "ISLongTom", 1),
              new Weapon("davy-crockett-aiv", "ISArrowIV", 1),
              new Weapon("alamo-type-ii", "AlamoMissile", 2),
              new Weapon("santa-ana-type-iii", "WhiteShark", 3));
    }

    /** The real observed off-board launcher in the source, so its sprite or model is prepared during loading. */
    private static Launcher launcher(GpuBoardFixture fixture, Weapon entry) throws Exception {
        Entity entity = new MekFileParser(new File("testresources/megamek/common/units/LRM Carrier.blk")).getEntity();
        entity.setId(900);
        entity.setOwner(fixture.player);
        var weapon = (WeaponType) EquipmentType.get(entry.weapon());
        assertNotNull(weapon, entry.weapon());
        AmmoType ammo = AmmoType.getMunitionsFor(weapon.getAmmoType()).stream().filter(candidate ->
              entry.type() == 1 ? candidate.getMunitionType().contains(AmmoType.Munitions.M_DAVY_CROCKETT_M)
                    : entry.type() == 2 ? candidate.getAmmoType() == AmmoType.AmmoTypeEnum.ALAMO
                          : candidate.hasFlag(AmmoType.F_SANTA_ANNA)).findFirst().orElseThrow();
        var gun = entity.addEquipment(weapon, Tank.LOC_BODY);
        gun.setLinked(entity.addEquipment(ammo, Tank.LOC_BODY));
        var profile = ResolvedAttack.Shot.capture(gun);
        assertNotNull(profile);
        assertEquals(entry.type(), profile.nuclearType(), "Actual weapon/ammo capture retains the nuclear type");
        entity.setOffBoard(20, OffBoardDirection.WEST);
        fixture.game.addEntity(entity, false);
        entity.deployOffBoard(fixture.game.getRoundCount());
        entity.setDeployed(true);
        entity.addOffBoardObserver(fixture.player.getTeam());
        fixture.source.refresh();
        // The source captures visible off-board positions in the scene itself. Reserve excludes those IDs.
        BoardScene.Unit unit = Stream.concat(fixture.source.takeFrame().scene().units().stream(),
                    fixture.source.reserveUnits().stream())
              .filter(candidate -> candidate.id() == entity.getId()).findFirst()
              .orElseThrow(() -> new AssertionError("The source did not capture launcher " + entity.getId()));
        assertNotNull(unit.image(), "The observed launcher has its real captured sprite");
        return new Launcher(unit, entity.getEquipmentNum(gun), profile);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("weapons")
    void observedLauncherHasCapturedArtworkAndTheActualNuclearMount(Weapon weapon) throws Exception {
        EquipmentType.initializeTypes();
        Board board = new Board(8, 8, Stream.generate(Hex::new).limit(64).toArray(Hex[]::new));
        try (GpuBoardFixture fixture = GpuBoardFixture.create(board)) {
            var launcher = onSwing(() -> launcher(fixture, weapon));
            var entity = fixture.game.getEntity(launcher.unit().id());
            assertNotNull(entity);
            assertTrue(entity.isOffBoard());
            assertFalse(board.contains(entity.getPosition()));
            assertFalse(entity.isDestroyed());
            assertNotNull(launcher.unit().image());
            assertTrue(launcher.unit().image().width() > 1);
            assertTrue(launcher.unit().image().height() > 1);
            var mount = entity.getEquipment(launcher.equipment());
            assertEquals(EquipmentType.get(weapon.weapon()), mount.getType());
            assertNotNull(mount.getLinked(), "The actual gun retains its real nuclear ammunition mount");
            assertEquals(weapon.type(), launcher.profile().nuclearType());
            var frame = fixture.source.takeFrame();
            assertEquals(1, Stream.concat(frame.scene().units().stream(), fixture.source.reserveUnits().stream())
                  .filter(unit -> unit.id() == launcher.unit().id()).count(),
                  "The source snapshots the launcher exactly once");
        }
    }
}
