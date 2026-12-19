/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

/**
 * The board view's quality switches: every feature whose cost or look is a choice, defined once with its label, help,
 * range, its value in each preset ({@link BoardSwitches.Preset}) and how a change reaches the GPU. A set of values is a
 * {@link BoardSwitches}; Low, Medium and High are named sets, any other is Custom. Code reads a switch from the set it was
 * handed, never a quality level. The constants' order is the Display page's order and the order of the defines in a
 * program's prefix (GpuCloudShadow.prefix).
 */
enum BoardSwitch {
    // label, min, max, step, its value in Low, Medium and High, how a change applies, its define, help.
    HIGH_SHADOWS("High-resolution shadows", 0, 1, 1, 0, 0, 1, Applies.LIVE, null,
          "Increase shadow map resolution for finer edges on rocks, plants and buildings. Uses more "
                + "video memory."),
    SPECULAR_ANTI_ALIASING("Specular anti-aliasing", 0, 1, 1, 0, 0, 1, Applies.DEFINE, "specularAntialiasingFlag",
          "Reduce sparkling on finely textured surfaces as the camera moves by softening very small "
                + "highlights."),
    TERRAIN_PARALLAX("Terrain parallax", 0, 1, 1, 0, 0, 1, Applies.DEFINE, "terrainParallaxFlag",
          "Give stones, cracks and paving joints visible depth as the camera turns. Enable Detailed "
                + "ground to extend this effect to natural terrain."),
    TESSELLATION("Tessellation", 0, 1, 1, 0, 0, 0, Applies.BUILD, null,
          "Round the edges of banks and cliffs and smooth their shadows. Requires OpenGL 4.0 and "
                + "rebuilds the board."),
    AMBIENT_OCCLUSION("Ambient occlusion", 0, 1, 1, 0, 0, 1, Applies.PROGRAMS, null,
          "Add soft shadows in crevices, around tree trunks and along the bases of cliffs and "
                + "buildings."),
    CONTACT_SHADOWS("Contact-hardening shadows", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "simpleShadowFlag",
          "Keep shadows sharp where they touch the casting object and soften their edges farther away."),
    DETAILED_SKY("Detailed sky lighting", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "analyticSkyFlag",
          "Use the sky image and a more detailed lighting model for reflections and sun highlights."),
    WATER_EFFECTS("Water effects", 0, 1, 1, 0, 1, 1, Applies.LIVE, null,
          "Animate waves, currents, foam, spray and wakes. Turn off for calm water with simple sky and sun lighting."),
    WATER_REFLECTIONS("Water reflections", 0, 1, 1, 0, 0, 1, Applies.LIVE, null,
          "Reflect terrain, buildings and units in water. Requires Water effects. Turning this off saves the most "
                + "GPU time when water fills the screen."),
    DETAILED_GROUND("Detailed ground", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "lighterGroundFlag",
          "Combine texture scales on natural ground and add fine detail to wetland pools. Allows "
                + "terrain parallax on natural ground."),
    LAYERED_COVER("Layered ground cover", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "oneCoverFlag",
          "Keep the full texture and relief of overlapping ground materials where they blend together."),
    RELIEF_PREPASS("Terrain depth", 0, 1, 1, 1, 1, 0, Applies.PROGRAMS, null,
          "Ambient occlusion always draws terrain depth first. Optimize overdraw also does this for "
                + "distant terrain and perspective views when ambient occlusion is off, to skip shading hidden "
                + "surfaces."),
    DETAIL_SCALE("Terrain detail scale", 1, 4, .5f, 3, 3, 1, Applies.LIVE, null,
          "Higher values switch to coarser terrain sooner, improving frame rate. Lower values keep fine "
                + "details visible farther away."),
    TERRAIN_ANISOTROPY("Terrain filtering", 1, 16, 1, 2, 2, GpuAssets.MATERIAL_ANISOTROPY, Applies.LIVE, null,
          "Higher anisotropic filtering keeps ground textures sharper when looking along a surface."),
    MEADOW_SHARE("Meadow grass", 0, 1, .05f, 0, .6f, 1, Applies.LIVE, null,
          "Set the fraction of grass blades to draw. At zero, grass blades are hidden even when Grass "
                + "blades is checked."),
    CROP_SHARE("Field plants", 0, 1, .05f, .75f, 1, 1, Applies.LIVE, null,
          "Set the fraction of crops to draw in fields."),
    GROUND_SECOND_LAYER("Second ground layer", 0, 1, 1, 0, 0, 1, Applies.VULKAN_GROUND, null,
          "Blend in cracked earth on desert flats, worn soil under grass and gravel along riverbanks."),
    GROUND_WEAR_THROUGH("Worn grass", 0, 1, 1, 1, 1, 1, Applies.VULKAN_GROUND, null,
          "Reveal patches of bare soil in worn grass. Requires Second ground layer.");

    /** How a change reaches the GPU. */
    enum Applies {
        /** Compiled in as {@link #define}: part of the lighting's program key, so a change goes behind the loading stage. */
        DEFINE,
        /** OpenGL uses this define to select a cheaper shader when the quality feature is off. */
        DEFINE_WHEN_OFF,
        /** No define, but it changes which programs draws take (depth twins, a pass's inputs): part of the key too. */
        PROGRAMS,
        /** A Vulkan-only setting that changes the ground layers in the scene. */
        VULKAN_GROUND,
        /** Rebuilds the terrain behind the loading stage. */
        BUILD,
        /** A uniform or a CPU value: the next frame. */
        LIVE
    }

    final String label;
    final String help;
    final float min, max, step;
    /** The value in Low, Medium and High, by {@link BoardSwitches.Preset} ordinal. */
    final float[] presets;
    final Applies applies;
    /** OpenGL feature define, or null when a switch has no matching preprocessor directive. */
    final String define;

    BoardSwitch(String label, float min, float max, float step, float low, float medium, float high, Applies applies,
          String define, String help) {
        this.label = label;
        this.min = min;
        this.max = max;
        this.step = step;
        this.presets = new float[] { low, medium, high };
        this.applies = applies;
        this.define = define;
        this.help = help;
    }

    /** Only offer controls the active renderer uses. */
    boolean available(boolean vulkan) {
        if (!vulkan) { return applies != Applies.VULKAN_GROUND && this != WATER_REFLECTIONS; }
        return switch (this) {
            case HIGH_SHADOWS, SPECULAR_ANTI_ALIASING, AMBIENT_OCCLUSION, CONTACT_SHADOWS, DETAILED_SKY,
                 WATER_EFFECTS, WATER_REFLECTIONS, DETAIL_SCALE, TERRAIN_ANISOTROPY, MEADOW_SHARE, CROP_SHARE,
                 GROUND_SECOND_LAYER, GROUND_WEAR_THROUGH -> true;
            default -> false;
        };
    }

    String label(boolean vulkan) {
        return vulkan && this == DETAILED_SKY ? "Directional sky reflections" : label;
    }

    String help(boolean vulkan) {
        if (!vulkan) { return help; }
        return switch (this) {
            case DETAILED_SKY -> "Reflect the sky according to the angle of dry surfaces. Wet surfaces and metals "
                  + "always use directional reflections.";
            default -> help;
        };
    }

    /** On or off, rather than a value. */
    boolean toggle() { return min == 0 && max == 1 && step == 1; }

    /** Whether this switch selects an OpenGL program in {@link BoardSwitches#programKey}. */
    boolean keyed() { return define != null || applies == Applies.PROGRAMS; }
}
