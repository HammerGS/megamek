/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.badlogic.gdx.math.Vector3;
import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.Mounted;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Tank;
import org.junit.jupiter.api.Test;

class UnitAttackTest {
    @Test
    void infantryCasualtiesDistinguishRifleVolleysCannonRoundsAndHeat() {
        var rifle = hit("InfantryAutoRifle", 28);
        assertEquals(.52, rifle.infantryHitDamage(), .0001);
        assertEquals(0, MeepleCasualties.infantryCuts(rifle), "A platoon's combined rifle damage is not one heavy projectile");
        assertFalse(rifle.burnsInfantry());
        assertEquals(2, MeepleCasualties.infantryCuts(hit("ISAC2", 1)));
        assertEquals(3, MeepleCasualties.infantryCuts(hit("ISAC5", 1)));
        assertEquals(4, MeepleCasualties.infantryCuts(hit("ISAC20", 2)), "Infantry damage reduction does not turn a shell into a rifle");
        for (String weapon : List.of("ISMediumLaser", "InfantryLaserRifle", "InfantryPortableFlamer", "ISPPC", "ISPlasmaRifle")) {
            var heat = hit(weapon, 12);
            assertTrue(heat.burnsInfantry(), weapon);
            assertEquals(0, MeepleCasualties.infantryCuts(heat), "Heat carbonizes instead of shattering: " + weapon);
        }
    }

    private static UnitAttack hit(String name, int dealt) {
        var base = UnitPlaybackFixture.attack(UnitPlaybackFixture.unit(1, 1), UnitPlaybackFixture.unit(2, 2), ResolvedAttack.Kind.SHOT, true);
        var raw = base.result();
        var weapon = Mounted.createMounted(new Tank(), EquipmentType.get(name));
        var result = new ResolvedAttack(raw.id(), raw.kind(), raw.attacker(), raw.target(), raw.targetType(),
              0, name, raw.limb(), true, null, ResolvedAttack.Shot.capture(weapon))
              .withImpacts(List.of(new ResolvedAttack.Impact("*", false, dealt)));
        return new UnitAttack(new BoardScene.Combat(result, base.attacker(), base.target(), base.destination()));
    }

    @Test
    void machineGunRapidFireTriplesCosmeticRoundsInTwiceTheFiringTime() {
        for (String name : List.of("ISMG", "ISLightMG", "ISHeavyMG", "CLMG", "CLBAMG")) {
            var gun = Mounted.createMounted(new Tank(), EquipmentType.get(name));
            var normal = ResolvedAttack.Shot.capture(gun);
            gun.setRapidFire(true);
            var rapid = ResolvedAttack.Shot.capture(gun);
            var normalAttack = attack(normal);
            var rapidAttack = attack(rapid);
            assertEquals(1, normal.shots());
            assertEquals(normal.shots(), rapid.shots(), "Cosmetic rounds cannot replace the rules shot count");
            assertEquals(6, UnitAttack.roundCount(normal));
            assertEquals(18, UnitAttack.roundCount(rapid));
            assertEquals(2 * normalAttack.roundDelay(5, normal), rapidAttack.roundDelay(17, rapid), .0001f);
            assertTrue(rapidAttack.duration > normalAttack.duration);
            for (var profile : List.of(normal, rapid)) {
                var attack = attack(profile);
                float previousContact = 0;
                for (int round = 0; round < UnitAttack.roundCount(profile); round++) {
                    float delay = attack.roundDelay(round, profile);
                    float contact = attack.roundContactSeconds(profile, delay);
                    assertTrue(contact > previousContact, "Rounds must arrive successively, not all at once");
                    assertEquals(attack.flightSeconds, contact - UnitAttack.ANTICIPATION_SECONDS - delay, .0001f);
                    attack.seconds = UnitAttack.ANTICIPATION_SECONDS + delay + UnitAttack.RECOIL_KICK_SECONDS;
                    assertTrue(attack.recoil() > 0, "Every visible round needs recoil");
                    assertTrue(attack.aimWeight() > .99f, "Aiming cannot recover while still firing");
                    previousContact = contact;
                }
                assertEquals(previousContact, attack.contactSeconds, .0001f);
                attack.seconds = attack.duration;
                assertEquals(0, attack.recoil());
            }
        }
    }

    @Test
    void mixedMountsKeepTheirOwnTimingAndOtherCannonsKeepTheirRulesShotCount() {
        var gun = Mounted.createMounted(new Tank(), EquipmentType.get("ISMG"));
        gun.setRapidFire(true);
        var mg = ResolvedAttack.Shot.capture(gun);
        var cannon = ResolvedAttack.Shot.capture(Mounted.createMounted(new Tank(), EquipmentType.get("ISAC20")));
        var rotary = Mounted.createMounted(new Tank(), EquipmentType.get("ISRotaryAC5"));
        rotary.setMode("6-shot");
        rotary.newRound(1);
        var rac = ResolvedAttack.Shot.capture(rotary);
        assertEquals(1, UnitAttack.roundCount(cannon));
        assertEquals(6, UnitAttack.roundCount(rac));
        var mixed = attack(cannon, mg, rac);
        var single = attack(cannon);
        assertEquals(single.contactSeconds, mixed.roundContactSeconds(cannon, 0));
        assertEquals(single.contactSeconds, mixed.roundContactSeconds(rac, mixed.roundDelay(5, rac)));
        assertEquals(attack(mg).contactSeconds, mixed.contactSeconds);
        mixed.seconds = single.contactSeconds + UnitAttack.RECOVERY_SECONDS;
        assertTrue(mixed.aimWeight() > .99f, "The group must finish the longer MG burst before recovering");
        var launch = GpuMissileEffects.capture(mixed, new com.badlogic.gdx.math.Vector3[] { new com.badlogic.gdx.math.Vector3() },
              null, 1, 1, false, 42, cannon);
        assertEquals(1, GpuMissileEffects.progress(launch, 0, single.contactSeconds), .0001f,
              "A mixed bay's missiles cannot be slowed down by its MG burst");
    }

    /**
     * A volley's missiles land by the resolved cluster: its hits at distinct points on the target, each on a location
     * it struck, and its misses clear of even an enlarged target all through their flight; indirect fire arcs high.
     */
    @Test
    void aVolleysHitsLandOnTheirLocationsAndItsMissesNeverTouchTheTarget() throws Exception {
        var atlas = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        var selection = new BoardScene.UnitModel("units/modular/meks/atlas.json", null, "Atlas AS7-D", 1, 0,
              BoardScene.LocationDamage.NONE, UnitModelState.capture(atlas));
        var attacker = UnitPlaybackFixture.unit(1, 5);
        var victim = new BoardScene.Unit(2, -1, "Target", new BoardScene.Waypoint(new Coords(0, 1), 0, 3), null, false,
              null, 2, false, selection, 0);
        var models = GpuUnitModels.cpu();
        try {
            var model = models.get(selection, victim.id());
            var target = new GpuUnitInstance(model).pose();
            model.place(target, Vector3.Z, BoardGeometry.center(victim.location().coords(), 0), 180, victim);
            var placed = target.transform.cpy();
            var origin = BoardGeometry.center(attacker.location().coords(), 0).add(0, 0, 2 * BoardGeometry.level());
            for (boolean indirect : List.of(false, true)) {
                var base = UnitPlaybackFixture.attack(attacker, victim, ResolvedAttack.Kind.SHOT, true).result();
                var result = new ResolvedAttack(new UUID(12, indirect ? 2 : 1), base.kind(), base.attacker(),
                      base.target(), base.targetType(), 0, "ISLRM20", base.limb(), true, null,
                      new ResolvedAttack.Shot(indirect ? "Indirect" : "", Set.of(), false, false, 1, 20, indirect, 12));
                var attack = new UnitAttack(new BoardScene.Combat(result, attacker, victim, victim.location()));
                for (float size : List.of(1f, 3.5f)) {
                    target.transform.set(placed).scale(size, size, size);
                    var bounds = target.world();
                    for (int hits : List.of(0, 1, 10, 12, 20)) {
                        var launch = GpuMissileEffects.capture(attack, new Vector3[] { origin }, target, 20, hits,
                              indirect, 42);
                        int arrived = 0;
                        var points = new HashSet<Vector3>();
                        for (int missile = 0; missile < 20; missile++) {
                            if (bounds.contains(GpuMissileEffects.position(launch, missile, 1, new Vector3()))) {
                                arrived++;
                            }
                            if (launch.hit(missile)) {
                                points.add(launch.targets()[missile]);
                            } else {
                                for (int sample = 1; sample <= 100; sample++) {
                                    var at = GpuMissileEffects.position(launch, missile, sample / 100f, new Vector3());
                                    assertFalse(bounds.contains(at), "A miss never enters even a large target");
                                }
                            }
                            if (indirect) {
                                float midpoint = GpuMissileEffects.position(launch, missile, .5f, new Vector3()).z;
                                float straight = (origin.z + launch.targets()[missile].z) * .5f;
                                assertTrue(midpoint > straight + BoardGeometry.HEIGHT * .3f, "Indirect fire arcs high");
                            }
                        }
                        assertEquals(hits, arrived, "Only the resolved hits arrive inside the target");
                        assertEquals(hits, points.size(), "Each hit lands at a point of its own");
                    }
                }
                target.transform.set(placed);
                var located = new UnitAttack(new BoardScene.Combat(result.withImpacts(List.of(
                      new ResolvedAttack.Impact("LA", false, 5), new ResolvedAttack.Impact("RT", false, 5))),
                      attacker, victim, victim.location()));
                var launch = GpuMissileEffects.capture(located, new Vector3[] { origin }, target, 20, 10, indirect, 42);
                int[] struck = { 0, 0 };
                for (int missile = 0; missile < 20; missile++) {
                    for (int location = 0; location < 2; location++) {
                        var part = target.joint(location == 0 ? "LA" : "RT").bounds().mul(target.transform);
                        // Surface points and transformed bounds can differ by two float ULPs.
                        part.ext(part.min.cpy().sub(.00001f, .00001f, .00001f));
                        part.ext(part.max.cpy().add(.00001f, .00001f, .00001f));
                        if (launch.hit(missile) && part.contains(launch.targets()[missile])) { struck[location]++; }
                    }
                }
                assertArrayEquals(new int[] { 5, 5 }, struck, "Five hits each reach the left arm and the right torso");
            }
        } finally {
            models.dispose();
        }
    }

    private static UnitAttack attack(ResolvedAttack.Shot... profiles) {
        var combat = UnitPlaybackFixture.attack(UnitPlaybackFixture.unit(1, 1), UnitPlaybackFixture.unit(2, 2), ResolvedAttack.Kind.SHOT, true);
        var raw = combat.result();
        var mounts = java.util.stream.IntStream.range(0, profiles.length)
              .mapToObj(index -> new ResolvedAttack.Mount(1, index, profiles[index])).toList();
        var result = new ResolvedAttack(raw.id(), raw.kind(), raw.attacker(), raw.target(), raw.targetType(),
              0, "", raw.limb(), raw.hit(), mounts, profiles[0]);
        return new UnitAttack(new BoardScene.Combat(result, combat.attacker(), combat.target(), combat.destination()));
    }
}
