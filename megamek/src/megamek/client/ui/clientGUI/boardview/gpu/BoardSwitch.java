/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/** Quality settings in Display order, with a range, step, defaults for each preset and help text. */
enum BoardSwitch {
    // label, min, max, step, its value in Low, Medium and High, help.
    HIGH_SHADOWS("High-resolution shadows", 0, 1, 1, 0, 0, 1,
          "Increase shadow map resolution for finer edges on rocks, plants and buildings. Uses more "
                + "video memory."),
    SPECULAR_ANTI_ALIASING("Specular anti-aliasing", 0, 1, 1, 0, 0, 1,
          "Reduce sparkling on finely textured surfaces as the camera moves by softening very small "
                + "highlights."),
    AMBIENT_OCCLUSION("Ambient occlusion", 0, 1, 1, 0, 0, 1,
          "Add soft shadows in crevices, around tree trunks and along the bases of cliffs and "
                + "buildings."),
    CONTACT_SHADOWS("Contact-hardening shadows", 0, 1, 1, 0, 0, 1,
          "Keep shadows sharp where they touch the casting object and soften their edges farther away."),
    DETAILED_SKY("Directional sky reflections", 0, 1, 1, 0, 0, 1,
          "Reflect the sky according to the angle of dry surfaces. Wet surfaces and metals "
                + "always use directional reflections."),
    WATER_EFFECTS("Water effects", 0, 1, 1, 0, 1, 1,
          "Animate waves, currents, foam, spray and wakes. Turn off for calm water with simple sky and sun lighting."),
    WATER_REFLECTIONS("Water reflections", 0, 1, 1, 0, 0, 1,
          "Reflect terrain, buildings and units in water. Requires Water effects. Turning this off saves the most "
                + "GPU time when water fills the screen."),
    DETAIL_SCALE("Terrain detail scale", 1, 4, .5f, 3, 3, 1,
          "Higher values switch to coarser terrain sooner, improving frame rate. Lower values keep fine "
                + "details visible farther away."),
    TERRAIN_ANISOTROPY("Terrain filtering", 1, 16, 1, 2, 2, GpuAssets.MATERIAL_ANISOTROPY,
          "Higher anisotropic filtering keeps ground textures sharper when looking along a surface."),
    MEADOW_SHARE("Meadow grass", 0, 1, .05f, 0, .6f, 1,
          "Set the fraction of grass blades to draw. At zero, grass blades are hidden even when Grass "
                + "blades is checked."),
    CROP_SHARE("Field plants", 0, 1, .05f, .75f, 1, 1,
          "Set the fraction of crops to draw in fields."),
    GROUND_SECOND_LAYER("Second ground layer", 0, 1, 1, 0, 0, 1,
          "Blend in cracked earth on desert flats, worn soil under grass and gravel along riverbanks."),
    GROUND_WEAR_THROUGH("Worn grass", 0, 1, 1, 1, 1, 1,
          "Reveal patches of bare soil in worn grass. Requires Second ground layer.");

    final String label;
    final String help;
    final float min, max, step;
    /** The value in Low, Medium and High, by {@link BoardSwitches.Preset} ordinal. */
    final float[] presets;

    BoardSwitch(String label, float min, float max, float step, float low, float medium, float high, String help) {
        this.label = label;
        this.min = min;
        this.max = max;
        this.step = step;
        this.presets = new float[] { low, medium, high };
        this.help = help;
    }

    /** On or off, rather than a value. */
    boolean toggle() { return min == 0 && max == 1 && step == 1; }
}
