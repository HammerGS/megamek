/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import megamek.common.units.EntityMovementMode;

/** Runtime composition of conventional infantry. Each part remains a separate rigid subtree for animation. */
final class InfantryVisual {
    private static final float[][] FOOT_SLOTS = { { -12, 9 }, { 12, 9 }, { 0, -10 }, { -17, -12 }, { 17, -12 }, { 0, 17 } };
    // Fixed slots preserve survivor placements when a casualty also reduces the number of transports.
    private static final float[][] VEHICLE_SLOTS = { { -24, 10, .30f }, { 24, -10, -.27f } };
    private static final float[][] PASSENGER_SLOTS = { { 6, 32, .5f }, { -4, -33, -.45f }, { -42, -24, .5f }, { 42, 26, -.5f } };

    private InfantryVisual() { }

    record Part(String id, String asset, float x, float y, float heading, float scale) { }

    static List<Part> parts(UnitModelState.Structure state, JsonNode components) {
        return parts(state, components, UnitModelSelection.figures(state.activeTroopers(), 6));
    }

    static List<Part> parts(UnitModelState.Structure state, JsonNode components, int count) {
        String iconTrooper = state.iconKey() == null ? null
              : components.path("troopersByIcon").path(state.iconKey()).asText(null);
        // A mounted figure already includes its transport; e.g. a cycle must not also acquire a buggy.
        String vehicle = iconTrooper == null ? components.path("vehicles").path(state.movement().name()).asText(null) : null;
        String trooper = iconTrooper == null ? components.required("trooper").asText() : iconTrooper;
        if (iconTrooper == null && state.movement() == EntityMovementMode.INF_JUMP) {
            trooper = components.path("jumpTrooper").asText(trooper);
        }
        String fieldGun = components.path("fieldGun").asText(null);
        int guns = fieldGun == null ? 0 : Math.min(state.fieldGuns(), state.activeTroopers());
        count = Math.max(count, guns);
        if (vehicle == null) {
            List<Part> result = new ArrayList<>();
            for (int slot = 0; slot < count; slot++) {
                result.add(figure(slot, slot, slot < guns ? fieldGun : trooper));
            }
            return List.copyOf(result);
        }
        // Keep one slot per gun even in a tiny motorized detachment.
        int transports = Math.min(count == 0 ? 0 : count <= 4 ? 1 : 2, count - guns);
        List<Part> result = new ArrayList<>();
        for (int slot = 0; slot < transports; slot++) {
            float[] place = VEHICLE_SLOTS[slot];
            result.add(new Part("vehicle-" + slot, vehicle, place[0], place[1], place[2], 2));
        }
        for (int slot = 0; slot < count - transports; slot++) {
            String asset = slot < guns ? fieldGun : trooper;
            if (slot < PASSENGER_SLOTS.length) {
                float[] place = PASSENGER_SLOTS[slot];
                result.add(new Part("trooper-" + slot, asset, place[0], place[1], place[2], 1));
            } else {
                result.add(figure(slot, slot, asset));
            }
        }
        return List.copyOf(result);
    }

    /**
     * The formation slot ({@link #FOOT_SLOTS}) of figure {@code member}, its container's number ({@code trooper-N}): a
     * soldier's own, a battle armour trooper's suit location less one ({@link BattleArmorVisual#parts}).
     */
    static int slot(UnitFamilyScale family, int member) {
        return Math.floorMod(family == UnitFamilyScale.BATTLE_ARMOR ? member - 1 : member, FOOT_SLOTS.length);
    }

    /** The formation slots a unit's figures stand in, bit N for slot N: the fighting holes it digs in. */
    static int slots(BoardScene.UnitModel model) {
        if (model == null || model.state() == null) { return 0; }
        var structure = model.state().structure();
        boolean armor = structure.family() == UnitFamilyScale.BATTLE_ARMOR;
        int slots = 0;
        for (int index = 0; index < model.figures() && (!armor || index < structure.members().size()); index++) {
            slots |= 1 << slot(structure.family(), armor ? structure.members().get(index) : index);
        }
        return slots;
    }

    static Part figure(int member, int slot, String trooper) {
        float[] position = FOOT_SLOTS[Math.floorMod(slot, FOOT_SLOTS.length)];
        return new Part("trooper-" + member, trooper,
              position[0], position[1], ((slot % 3) - 1) * .12f, 1);
    }
}
