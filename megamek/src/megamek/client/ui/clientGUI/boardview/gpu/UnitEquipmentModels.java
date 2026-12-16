/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.fasterxml.jackson.databind.JsonNode;
import megamek.client.ui.tileset.EquipmentModelPolicy;
import megamek.client.ui.tileset.UnitModelEquipment;

/** Canonical equipment mappings compiled by the art tools. Type policy is applied before any asset lookup. */
final class UnitEquipmentModels {
    private final JsonNode equipment;
    private final JsonNode fallbacks;

    /**
     * @param held {@code true} when the asset is the weapon drawn as a gun gripped in the fist. That shape is built
     *             at its finished size, so a mount's barrel length does not stretch it.
     */
    record Visual(String asset, String compact, String family, boolean fallback, boolean held) {
        Visual(String asset, String compact, String family, boolean fallback) {
            this(asset, compact, family, fallback, false);
        }
    }

    /** The placement profile that asks for a weapon to be drawn held in the fist. */
    static final String HELD = "held";
    /** Added to a profile's name for the version of it a launcher linked to Artemis uses, when the art has one. */
    static final String GUIDED = "-guided";

    UnitEquipmentModels(JsonNode catalog) {
        if (catalog.path("schema").asInt() != 2 || catalog.get("equipment") == null || catalog.get("fallbacks") == null) {
            throw new IllegalArgumentException("Invalid equipment model catalog");
        }
        equipment = catalog.get("equipment");
        fallbacks = catalog.get("fallbacks");
    }

    String family(UnitModelEquipment.Mount mount) {
        JsonNode entry = equipment.get(mount.internalName());
        return entry == null ? mount.family() : entry.path("bankFamily").asText(mount.family());
    }

    /** Shared props use the same canonical mapping as mounted equipment, without a location-specific style. */
    String asset(String internalName) {
        JsonNode entry = equipment.get(internalName);
        return entry == null ? null : entry.path("model").asText(null);
    }

    boolean hasProfile(UnitModelEquipment.Mount mount, String profile) {
        JsonNode entry = equipment.get(mount.internalName());
        return entry != null && entry.has("profiles") && entry.get("profiles").has(profile);
    }

    Visual resolve(UnitModelEquipment.Mount mount, JsonNode placement) {
        if (mount.policy() == EquipmentModelPolicy.NONE || mount.policy() == EquipmentModelPolicy.MEMBERS) {
            return null;
        }
        JsonNode entry = equipment.get(mount.internalName());
        if (entry == null) {
            String fallback = fallback(mount);
            return fallback == null ? null : new Visual(fallback, null, mount.family(), true);
        }
        String model = entry.required("model").asText();
        String style = placement.path("style").asText(mount.location().endsWith("A") ? "long" : "");
        // A light weapon (small and medium lasers) can take a style of its own at a mount, so one socket can draw
        // its heavy lasers long and its light ones short.
        if (entry.path("light").asBoolean() && placement.has("lightStyle")) {
            style = placement.required("lightStyle").asText();
        }
        JsonNode styles = entry.get("styles");
        if (styles != null) {
            model = styles.path(style).asText(model);
        }
        JsonNode profiles = entry.get("profiles");
        boolean held = false;
        if (profiles != null) {
            String profile = placement.path("profile").asText("");
            String profiled = mount.guided() ? profiles.path(profile + GUIDED).asText(null) : null;
            if (profiled == null) {
                profiled = profiles.path(profile).asText(null);
            }
            if (profiled != null) {
                model = profiled;
                held = HELD.equals(profile);
            }
        }
        return new Visual(model, entry.path("lowDetail").asText(fallback(mount)), family(mount),
              entry.path("fallback").asBoolean(), held);
    }

    String fallback(UnitModelEquipment.Mount mount) {
        if (!mount.policy().allowsFallback()) {
            return null;
        }
        String family = mount.policy() == EquipmentModelPolicy.PHYSICAL_WEAPON ? "physical" : mount.family();
        return fallbacks.path(family).asText(fallbacks.required("weapon").asText());
    }
}
