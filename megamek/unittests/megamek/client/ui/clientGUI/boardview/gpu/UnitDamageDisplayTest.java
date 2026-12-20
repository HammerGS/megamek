/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MegaMek.
 *
 * MegaMek is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MegaMek is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MegaMek was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Works on the part tree alone, which needs no graphics context. */
class UnitDamageDisplayTest {
    private final UnitPose.Part paint = UnitTestGeometry.triangle();

    private UnitPose.Joint part(String id, UnitPose.Joint... children) {
        UnitPose.Joint node = new UnitPose.Joint(id);
        node.parts.add(paint.copy());
        for (UnitPose.Joint child : children) {
            node.addChild(child);
        }
        return node;
    }

    /** The shape every Mek body has: legs under the hips, everything else under the center torso. */
    private GpuUnitInstance biped() {
        UnitPose model = new UnitPose();
        model.roots.add(part("pelvis",
              part("CT", part("LT"), part("RT"), part("HD"), part("LA"), part("RA")),
              part("LL", part("LL-shin")),
              part("RL", part("RL-shin"))));
        return new GpuUnitInstance(new GpuUnitModel(model));
    }

    private static boolean isWrecked(UnitPose instance, String id) {
        return instance.joint(id).parts.getFirst().material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX);
    }

    @Test
    void aLostArmIsNotDrawnAndNothingElseChanges() {
        var instance = biped();
        List<String> missing = UnitDamageDisplay.show(instance,
              new BoardScene.LocationDamage(Set.of("RA"), Set.of()));
        assertTrue(missing.isEmpty());
        assertFalse(instance.joint("RA").parts.getFirst().enabled());
        assertTrue(instance.joint("LA").parts.getFirst().enabled());
        assertFalse(isWrecked(instance, "RT"));
    }

    @Test
    void aLostLegIsBurntOutWithItsShinButStillDrawn() {
        var instance = biped();
        UnitDamageDisplay.show(instance, new BoardScene.LocationDamage(Set.of(), Set.of("LL")));
        assertTrue(isWrecked(instance, "LL"));
        assertTrue(isWrecked(instance, "LL-shin"));
        assertTrue(instance.joint("LL").parts.getFirst().enabled());
        assertFalse(isWrecked(instance, "RL"));
        assertEquals(GpuColor.linear(.22f), instance.joint("LL").parts.getFirst().finish().red());
    }

    @Test
    void aLostCenterTorsoDoesNotBurnOutTheLocationsHangingFromIt() {
        var instance = biped();
        UnitDamageDisplay.show(instance, new BoardScene.LocationDamage(Set.of(), Set.of("CT")));
        assertTrue(isWrecked(instance, "CT"));
        assertFalse(isWrecked(instance, "LA"));
        assertFalse(isWrecked(instance, "HD"));
    }

    @Test
    void theSharedModelAndOtherUnitsAreLeftAlone() {
        var damaged = biped();
        var model = damaged.visual();
        var shared = model.restPose().joint("LL").parts.getFirst().surface();
        UnitDamageDisplay.show(damaged, new BoardScene.LocationDamage(Set.of(), Set.of("LL")));
        assertTrue(isWrecked(damaged, "LL"));
        assertSame(shared, model.restPose().joint("LL").parts.getFirst().surface());
        assertSame(shared, new GpuUnitInstance(model).joint("LL").parts.getFirst().surface());
        assertEquals("paint", shared.id());
    }

    @Test
    void aLocationTheModelHasNoPartForIsReported() {
        var instance = biped();
        List<String> missing = UnitDamageDisplay.show(instance,
              new BoardScene.LocationDamage(Set.of("CL"), Set.of("FLL")));
        assertEquals(Set.of("CL", "FLL"), Set.copyOf(missing));
    }

    @ParameterizedTest
    @CsvSource({
          "false, 0,", "false, 0.24,", "false, 0.25, BODY_25", "false, 0.49, BODY_25",
          "false, 0.50, BODY_50", "false, 0.74, BODY_50", "false, 0.75, BODY_75",
          "false, 0.99, BODY_75", "false, 1, BODY_100",
          "true, 0,", "true, 0.24,", "true, 0.25, ARMOR_WORN", "true, 0.49, ARMOR_WORN",
          "true, 0.50, ARMOR_STRIPPED", "true, 0.74, ARMOR_STRIPPED",
          "true, 0.75, STRUCTURE_BATTERED", "true, 0.99, STRUCTURE_BATTERED"
    })
    void previewUsesExistingThresholdsForTheWholeUnit(boolean mek, float loss, UnitDamageDisplay.Stage stage) {
        var damage = UnitDamageDisplay.preview(BoardScene.LocationDamage.NONE, mek, loss);
        assertEquals(stage == null ? Map.of() : Map.of("*", stage), damage.stages());
        assertTrue(damage.removed().isEmpty());
        assertTrue(damage.wrecked().isEmpty());
    }

    @Test
    void disablingPreviewRestoresActualDamageWithoutChangingTheSnapshot() {
        var actual = new BoardScene.LocationDamage(Set.of("LA"), Set.of("RL"),
              Map.of("LT", UnitDamageDisplay.Stage.ARMOR_WORN));
        var preview = UnitDamageDisplay.preview(actual, true, .75f);
        assertEquals(actual.removed(), preview.removed());
        assertEquals(actual.wrecked(), preview.wrecked());
        assertEquals(Map.of("*", UnitDamageDisplay.Stage.STRUCTURE_BATTERED), preview.stages());
        assertTrue(UnitDamageDisplay.preview(actual, true, 0).stages().isEmpty());
        assertSame(actual, UnitDamageDisplay.preview(actual, true, -1));
        assertEquals(Map.of("LT", UnitDamageDisplay.Stage.ARMOR_WORN), actual.stages());
    }

    @Test
    void fullMekPreviewBurnsEveryPartWithoutDetachingIntactLocations() {
        var instance = biped();
        var damage = UnitDamageDisplay.preview(new BoardScene.LocationDamage(Set.of("LA"), Set.of()), true, 1);
        assertTrue(damage.stages().isEmpty(), "Destroyed damage has no armor or structure overlay");
        assertTrue(UnitDamageDisplay.show(instance, damage).isEmpty());
        assertTrue(UnitDamageDisplay.locationParts(instance, "*").stream()
              .allMatch(part -> part.material().endsWith(UnitDamageDisplay.WRECKED_SUFFIX)));
        assertFalse(instance.joint("LA").parts.getFirst().enabled());
        assertTrue(instance.joint("RA").parts.getFirst().enabled());
        assertTrue(instance.joint("LL-shin").parts.getFirst().enabled());
    }

    @Test
    void selectedLocationPreservesActualDamageElsewhereAndCanBeRepaired() {
        var actual = new BoardScene.LocationDamage(Set.of("LA"), Set.of("RL"),
              Map.of("LT", UnitDamageDisplay.Stage.ARMOR_STRIPPED, "RA", UnitDamageDisplay.Stage.ARMOR_WORN));
        var preview = UnitDamageDisplay.preview(actual, true, .75f, "RA");
        assertEquals(Map.of("LT", UnitDamageDisplay.Stage.ARMOR_STRIPPED, "RA", UnitDamageDisplay.Stage.STRUCTURE_BATTERED),
              preview.stages());
        assertEquals(actual.removed(), preview.removed());
        assertEquals(actual.wrecked(), preview.wrecked());
        var repaired = UnitDamageDisplay.preview(actual, true, 0, "RA");
        assertEquals(Map.of("LT", UnitDamageDisplay.Stage.ARMOR_STRIPPED), repaired.stages());
        assertSame(actual, UnitDamageDisplay.preview(actual, true, -1, "RA"));

        var destroyed = UnitDamageDisplay.preview(actual, true, 1, "RA");
        assertEquals(Set.of("RL", "RA"), destroyed.wrecked());
        assertEquals(repaired.stages(), destroyed.stages());
        var instance = biped();
        UnitDamageDisplay.show(instance, destroyed);
        assertTrue(isWrecked(instance, "RA"));
        assertFalse(isWrecked(instance, "CT"));
        assertFalse(instance.joint("LA").parts.getFirst().enabled());
        assertEquals(UnitDamageDisplay.Stage.ARMOR_WORN, actual.stages().get("RA"));
    }

    @Test
    void structureWinsOverArmor() {
        assertEquals(UnitDamageDisplay.Stage.STRUCTURE_BATTERED, UnitDamageDisplay.locationStage(1, .5f));
    }

    @Test
    void wreckedMaterialsStayDarkAndKeepTheirLinearColorContract() {
        var finish = new UnitGeometry.Finish(1, 1, 1, 1, 0, .64f, .4f, null);
        var part = new UnitPose.Part(paint.range, new UnitGeometry.Material("detail", finish));
        part.lamp(true);
        assertTrue(part.finish().emission() != 0);
        part.wreck();
        var burnt = part.finish();
        assertEquals(.03968191f, burnt.red(), .000001f, "The authored .22 wreck palette is decoded once");
        assertEquals(burnt.red(), burnt.green());
        assertEquals(burnt.red(), burnt.blue());
        assertEquals(1, burnt.alpha());
        assertEquals(0, burnt.emission());
        assertEquals(finish.roughness(), burnt.roughness());
        assertEquals(finish.metal(), burnt.metal());
        part.wreck();
        part.lamp(true);
        assertSame(burnt, part.finish());
    }
}
