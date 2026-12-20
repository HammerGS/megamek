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

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.Configuration;
import megamek.common.units.Entity;
import org.megamek.render.math.MathUtils;

/**
 * Shows a unit's lost locations on its model. Each location is its own part of the model, named after the game's
 * abbreviation for it. Detached parts are hidden; destroyed attached locations receive burnt armor artwork.
 * Presentation only; works on one unit's own instance and never on the shared model.
 */
final class UnitDamageDisplay {
    private UnitDamageDisplay() { }

    /** Authored location node IDs, shared by the preview selector and location-aware models. */
    enum Location {
        ALL("*", "All locations"), HEAD("HD", "Head"), CENTER_TORSO("CT", "Center torso"),
        LEFT_TORSO("LT", "Left torso"), RIGHT_TORSO("RT", "Right torso"),
        LEFT_ARM("LA", "Left arm"), RIGHT_ARM("RA", "Right arm"),
        LEFT_LEG("LL", "Left leg"), RIGHT_LEG("RL", "Right leg"), CENTER_LEG("CL", "Center leg (tripod)"),
        FRONT_LEFT_LEG("FLL", "Front left leg (quad)"), FRONT_RIGHT_LEG("FRL", "Front right leg (quad)"),
        REAR_LEFT_LEG("RLL", "Rear left leg (quad)"), REAR_RIGHT_LEG("RRL", "Rear right leg (quad)");

        final String node;
        private final String label;
        Location(String node, String label) { this.node = node; this.label = label; }
        @Override public String toString() { return label; }
    }

    static final float ARMOR_WORN_LOSS = .5f;
    static final float ARMOR_STRIPPED_LOSS = 1f;
    static final float STRUCTURE_BATTERED_LOSS = .5f;
    static final float BODY_DAMAGE_1 = .25f;
    static final float BODY_DAMAGE_2 = .5f;
    static final float BODY_DAMAGE_3 = .75f;
    static final float BODY_DAMAGE_4 = 1f;

    enum Stage {
        ARMOR_WORN("armor-worn"), ARMOR_STRIPPED("armor-stripped"), STRUCTURE_BATTERED("structure-battered"),
        BODY_25("body-damage-25"), BODY_50("body-damage-50"), BODY_75("body-damage-75"), BODY_100("body-damage-100");
        final String file;
        Stage(String file) { this.file = file; }
    }

    /** Select one overlay: structural damage always takes precedence over armor damage. */
    static Stage locationStage(float armorLoss, float structureLoss) {
        if (structureLoss >= STRUCTURE_BATTERED_LOSS) { return Stage.STRUCTURE_BATTERED; }
        if (armorLoss >= ARMOR_STRIPPED_LOSS) { return Stage.ARMOR_STRIPPED; }
        return armorLoss >= ARMOR_WORN_LOSS ? Stage.ARMOR_WORN : null;
    }

    /** The tuning panel's damage preview: the whole-body stage of a share of the unit lost. */
    static Stage bodyStage(float loss) {
        if (loss >= BODY_DAMAGE_4) { return Stage.BODY_100; }
        if (loss >= BODY_DAMAGE_3) { return Stage.BODY_75; }
        if (loss >= BODY_DAMAGE_2) { return Stage.BODY_50; }
        return loss >= BODY_DAMAGE_1 ? Stage.BODY_25 : null;
    }

    /**
     * The whole-body stage of a damage level ({@code Entity.getDamageLevel}), the state the board label's damage tile
     * and the unit card show: light, moderate, heavy and crippled take the four stages in turn; undamaged none.
     */
    static Stage levelStage(int damageLevel) {
        return switch (damageLevel) {
            case Entity.DMG_LIGHT -> Stage.BODY_25;
            case Entity.DMG_MODERATE -> Stage.BODY_50;
            case Entity.DMG_HEAVY -> Stage.BODY_75;
            case Entity.DMG_CRIPPLED -> Stage.BODY_100;
            default -> null;
        };
    }

    /** Whole-body damage: {@code stage} over every part, or none without a stage. */
    static BoardScene.LocationDamage body(Stage stage) {
        return stage == null ? BoardScene.LocationDamage.NONE
              : new BoardScene.LocationDamage(Set.of(), Set.of(), Map.of("*", stage));
    }

    /** Render-thread preview only. Actual destroyed/detached locations retain priority over the slider. */
    static BoardScene.LocationDamage preview(BoardScene.LocationDamage actual, boolean mek, float loss) {
        return preview(actual, mek, loss, "*");
    }

    static BoardScene.LocationDamage preview(BoardScene.LocationDamage actual, boolean mek, float loss, String location) {
        if (loss < 0 || location == null) { return actual; }
        boolean all = "*".equals(location);
        var stages = new java.util.HashMap<>(actual.stages());
        if (all) { stages.clear(); }
        else { stages.remove(location); }
        if (mek && loss >= 1) {
            var wrecked = new java.util.HashSet<>(actual.wrecked());
            wrecked.add(location);
            return new BoardScene.LocationDamage(actual.removed(), wrecked, stages);
        }
        Stage stage = mek ? locationStage(Math.min(1, loss * 2), Math.max(0, loss * 2 - 1)) : bodyStage(loss);
        if (stage != null) { stages.put(location, stage); }
        return new BoardScene.LocationDamage(actual.removed(), actual.wrecked(), stages);
    }

    record Transform(float cos, float sin, float offsetU, float offsetV) { }

    static Transform transform(int seed) {
        float angle = (seed & 0xFFFF) * (MathUtils.PI2 / 65536);
        float scale = .8f + ((seed >>> 16) & 255) * (.4f / 255);
        return new Transform(MathUtils.cos(angle) * scale, MathUtils.sin(angle) * scale,
              ((seed >>> 8) & 0xFFF) / 64f, (seed >>> 20) / 64f);
    }

    static File artwork(Stage stage) {
        String name = stage == null ? "destroyed-armor" : stage.file;
        return new File(Configuration.dataDir(), "models/units/textures/" + name + ".png");
    }

    static final String WRECKED_SUFFIX = "-wrecked";
    /** Stable across instance rebuilds, damage stages, camera changes and animation; distinct for each named part. */
    static int seed(int unitId, String node) {
        int seed = 31 * unitId + node.hashCode();
        seed = (seed ^ (seed >>> 16)) * 0x7FEB352D;
        seed = (seed ^ (seed >>> 15)) * 0x846CA68B;
        return seed ^ (seed >>> 16);
    }

    enum Wreck { NONE, BODY, PARTS }

    /** A later attack may need the destroyed participant again. Keep soldiers in their captured state. */
    static Wreck prepareWreck(UnitPose pose, GpuUnitModel model) {
        if (model.rigs().stream().anyMatch(UnitRig::trooper)) { return Wreck.NONE; }
        if (model.rigs().stream().noneMatch(UnitRig::mek)) { return Wreck.BODY; }
        pose.forParts("*", (joint, part) -> part.wreck());
        return Wreck.PARTS;
    }

    /**
     * Applies the damage to a fresh instance. It does not undo earlier damage, so give it an instance that shows
     * none.
     *
     * @return the abbreviations the model has no part for, which therefore show nothing; empty when all were found
     */
    static List<String> show(UnitPose pose, BoardScene.LocationDamage damage) {
        List<String> missing = new ArrayList<>();
        for (String location : damage.removed()) {
            if (!pose.forParts(location, (joint, part) -> part.remove())) { missing.add(location); }
        }
        for (String location : damage.wrecked()) {
            if (!pose.forParts(location, (joint, part) -> part.wreck())) { missing.add(location); }
        }
        return missing;
    }

    /**
     * The drawn pieces of one location: the part named after it and its own sub-parts, such as {@code LL-shin} under
     * {@code LL}. Other locations that merely hang from it, as the arms hang from the center torso, are left out.
     * The wildcard {@code *} includes every part for whole-unit damage previews and non-Mek overlays.
     *
     * @return the pieces, empty if the model has no part of that name
     */
    static List<UnitPose.Part> locationParts(UnitPose instance, String location) {
        List<UnitPose.Part> parts = new ArrayList<>();
        instance.forParts(location, (node, part) -> parts.add(part));
        return parts;
    }

    static boolean subPart(String location, String child) {
        return child.startsWith(location + "-") || child.startsWith(location + "@");
    }
}
