/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.bot.princess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.WeaponMounted;
import megamek.common.game.Game;
import megamek.common.options.OptionsConstants;
import megamek.common.rules.RulesManager;
import megamek.common.units.Entity;
import megamek.common.units.Targetable;
import org.junit.jupiter.api.Test;

class ParallelFiringTest extends PrincessGameFixture {
    private record Shot(int target, int facing, boolean flipped, WeaponMounted weapon, AmmoMounted ammo) {}

    private record Result(int toHit, double probability, int heat, double damage, double criticals, double kill) {}

    private final Thread caller = Thread.currentThread();
    private final Map<Shot, Result> serial = new ConcurrentHashMap<>();
    private final Map<Shot, Result> workers = new ConcurrentHashMap<>();

    private class TestFireControl extends FireControl {
        boolean parallel;
        boolean failWorker;

        TestFireControl() {
            super(princess);
        }

        @Override
        boolean canParallelizeShots(Entity shooter, List<Targetable> targets, Game currentGame) {
            // Exercise the worker path even when the test JVM has only one processor.
            return parallel;
        }

        @Override
        WeaponFireInfo buildWeaponFireInfo(Entity shooter, Targetable target, WeaponMounted weapon,
              AmmoMounted ammo, Game currentGame, boolean guessToHit) {
            boolean worker = Thread.currentThread() != caller;
            if (worker && failWorker && shooter.getArmsFlipped() && shooter.getSecondaryFacing() != 0) {
                throw new IllegalStateException("Simulated failure after a twist and arm flip");
            }
            WeaponFireInfo info = super.buildWeaponFireInfo(shooter, target, weapon, ammo, currentGame, guessToHit);
            Shot shot = new Shot(target.getId(), shooter.getSecondaryFacing(), shooter.getArmsFlipped(), weapon, ammo);
            Result result = new Result(info.getToHit().getValue(), info.getProbabilityToHit(), info.getHeat(),
                  info.getExpectedDamage(), info.getExpectedCriticals(), info.getKillProbability());
            (worker ? workers : serial).put(shot, result);
            return info;
        }
    }

    private Entity setupShooter(String file) {
        game.setPhase(GamePhase.FIRING);
        Entity shooter = deploy(file, 1, new Coords(7, 7), 0);
        deploy("Atlas AS7-D.mtf", 2, new Coords(7, 4), 3);
        deploy("Bulldog Medium Tank.blk", 3, new Coords(9, 8), 4);
        deploy("Storm Raider STM-R4.mtf", 4, new Coords(7, 10), 0);
        princess.initialize();
        return shooter;
    }

    private static void assertSamePlan(FiringPlan expected, FiringPlan actual) {
        assertEquals(expected.getTarget(), actual.getTarget());
        assertEquals(expected.getUtility(), actual.getUtility());
        assertEquals(expected.getTwist(), actual.getTwist());
        assertEquals(expected.getFlipArms(), actual.getFlipArms());
        assertEquals(expected.getDirectionalMountFacings(), actual.getDirectionalMountFacings());
        assertEquals(expected.stream().map(WeaponFireInfo::getWeapon).toList(),
              actual.stream().map(WeaponFireInfo::getWeapon).toList());
        assertEquals(expected.stream().map(WeaponFireInfo::getAmmo).toList(),
              actual.stream().map(WeaponFireInfo::getAmmo).toList());
    }

    private void comparePlans(Entity shooter) {
        TestFireControl control = new TestFireControl();
        Map<WeaponMounted, Double> ammo = princess.calcAmmoConservation(shooter);
        FiringPlan expected = control.getBestFiringPlan(shooter, princess.getHonorUtil(), game, ammo);
        assertFalse(expected.isEmpty());
        Map<Shot, Result> shots = Map.copyOf(serial);
        assertEquals(3, shots.keySet().stream().map(Shot::target).distinct().count());
        assertTrue(shots.keySet().stream().anyMatch(shot -> shot.facing() != 0));
        serial.clear();

        control.parallel = true;
        assertSamePlan(expected, control.getBestFiringPlan(shooter, princess.getHonorUtil(), game, ammo));
        assertTrue(serial.isEmpty());
        assertEquals(shots, workers);
        assertEquals(0, shooter.getSecondaryFacing());
        assertFalse(shooter.getArmsFlipped());

        if (shooter.canFlipArms()) {
            workers.clear();
            control.failWorker = true;
            assertSamePlan(expected, control.getBestFiringPlan(shooter, princess.getHonorUtil(), game, ammo));
            assertFalse(workers.isEmpty());
            assertEquals(shots, serial);
            assertEquals(0, shooter.getSecondaryFacing());
            assertFalse(shooter.getArmsFlipped());
        }
    }

    @Test
    void heatLimitedPlansAndSerialRetryAgreeOnEveryShot() {
        Entity shooter = setupShooter("Devastator DVS-X10 MUSE EARTH.mtf");
        shooter.heat = 6;
        assertTrue(shooter.canFlipArms());
        comparePlans(shooter);
    }

    @Test
    void turretFacingsAndAmmoChoicesMatchSerialPlanning() {
        Entity shooter = setupShooter("Bulldog Medium Tank.blk");
        comparePlans(shooter);
        assertTrue(workers.keySet().stream().anyMatch(shot -> shot.ammo() != null));
        assertEquals(6, workers.keySet().stream().map(Shot::facing).distinct().count());
    }

    @Test
    void tiedPlansKeepTheFirstTargetAndOriginalFacing() {
        Entity shooter = setupShooter("Devastator DVS-X10 MUSE EARTH.mtf");
        TestFireControl control = new TestFireControl() {
            @Override
            protected List<Targetable> getTargetableEnemyEntities(Entity unit, Game currentGame,
                  FireControlState state) {
                return List.of(game.getEntity(4), game.getEntity(2), game.getEntity(3));
            }
        };
        Map<WeaponMounted, Double> ammo = princess.calcAmmoConservation(shooter);
        // Make every shot fall below the firing threshold so all targets and facings tie.
        ammo.replaceAll((weapon, threshold) -> 1.0);
        FiringPlan expected = control.getBestFiringPlan(shooter, princess.getHonorUtil(), game, ammo);
        assertTrue(expected.isEmpty());
        assertEquals(game.getEntity(4), expected.getTarget());
        assertEquals(0, expected.getTwist());
        assertFalse(expected.getFlipArms());
        control.parallel = true;
        assertSamePlan(expected, control.getBestFiringPlan(shooter, princess.getHonorUtil(), game, ammo));
        assertFalse(workers.isEmpty());
    }

    @Test
    void smallOrStateChangingEvaluationsStaySerial() {
        Entity shooter = setupShooter("Bulldog Medium Tank.blk");
        FireControl control = princess.getFireControl(shooter);
        List<Targetable> targets = control.getTargetableEnemyEntities(shooter, game, princess.getFireControlState());
        assertEquals(PrincessWorkers.parallelism() > 1, control.canParallelizeShots(shooter, targets, game));
        assertFalse(control.canParallelizeShots(shooter, targets.subList(0, 2), game));
        RulesManager previousRules = Game.rulesManager;
        try {
            game.initializeRulesManager(OptionsConstants.RULES_TW);
            shooter.getAmmo().getFirst().setDumping(true);
            assertFalse(control.canParallelizeShots(shooter, targets, game));
            shooter.getAmmo().getFirst().setDumping(false);
        } finally {
            Game.rulesManager = previousRules;
        }
        shooter.setAlreadyTwisted(false);
        game.setPhase(GamePhase.TARGETING);
        shooter.setAlreadyTwisted(true);
        game.setPhase(GamePhase.FIRING);
        assertFalse(control.canParallelizeShots(shooter, targets, game));
        shooter.setAlreadyTwisted(false);
        shooter.setElevation(-1);
        assertFalse(control.canParallelizeShots(shooter, targets, game));
    }
}
