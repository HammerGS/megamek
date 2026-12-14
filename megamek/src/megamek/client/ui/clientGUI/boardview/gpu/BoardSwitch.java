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
    DETAILED_GROUND("Detailed ground", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "lighterGroundFlag",
          "Combine texture scales on natural ground and add fine detail to wetland pools. Allows "
                + "terrain parallax on natural ground."),
    DETAILED_FINISHES("Detailed material finishes", 0, 1, 1, 0, 0, 1, Applies.DEFINE_WHEN_OFF, "meanFinishFlag",
          "Vary roughness across natural ground, cliffs and meadow grass to give their highlights more "
                + "detail."),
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
    // Only second-layer and wear choices require Vulkan to rebuild the ground.
    GROUND_SECOND_LAYER("Second ground layer", 0, 1, 1, 0, 0, 1, Applies.PROGRAMS, null,
          "Blend a second material into the ground where grass meets bare soil or gravel mixes with a "
                + "riverbank."),
    GROUND_TONE_PATCHES("Natural color variation", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "Add lighter and darker patches to the ground and vary the color of meadow grass."),
    GROUND_SOIL_MANTLE("Soil mantle", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "Bare soil on banks and under rims where the cover ends, and the cap plates of dry crests, instead of bare "
                + "rock. Switching it rebuilds the board's shaders."),
    GROUND_WEAR_THROUGH("Worn grass", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "Reveal patches of bare soil where the grass has worn away."),
    GROUND_TURF_LIP("Turf lip", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "A two-level bank keeps a ragged lip of turf at its rim, broken turf on its shoulder and the root mat below "
                + "them. Switching it rebuilds the board's shaders."),
    GROUND_WALL_WEATHERING("Wall weathering", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "Cliffs weather by their height: a bleached rim, streaks running down from it and grime toward the foot. "
                + "Switching it rebuilds the board's shaders."),
    GROUND_POCKETS("Cover pockets", 0, 1, 1, 1, 1, 1, Applies.PROGRAMS, null,
          "Small pockets break the edge of grass and other cover into a fine fringe on banks and slopes, where without "
                + "them it ends in larger patches. Switching it rebuilds the board's shaders."),
    GROUND_TWO_SCALE_PATCHES("Fine ground patches", 0, 1, 1, 0, 0, 1, Applies.PROGRAMS, null,
          "Break up broad areas of turf and soil with smaller, irregular patches."),
    GROUND_WALL_READS("Varied cliff faces", 0, 1, 1, 0, 0, 1, Applies.PROGRAMS, null,
          "Tall cliffs and banks take their rock from a source that moves with height, so a face does not repeat its "
                + "pattern at every map period; fungal walls blend four offset patches. Off, a face shows the map "
                + "as it is, which is faster. Switching it rebuilds the board's shaders.");

    /** How a change reaches the GPU. */
    enum Applies {
        /** Compiled in as {@link #define}: part of the lighting's program key, so a change goes behind the loading stage. */
        DEFINE,
        /** OpenGL uses this define to select a cheaper shader when the quality feature is off. */
        DEFINE_WHEN_OFF,
        /** No define, but it changes which programs draws take (depth twins, a pass's inputs): part of the key too. */
        PROGRAMS,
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
        if (!vulkan) { return GroundFamilies.ON || !GroundFamilies.Rule.has(this); }
        return switch (this) {
            case HIGH_SHADOWS, SPECULAR_ANTI_ALIASING, AMBIENT_OCCLUSION, CONTACT_SHADOWS, DETAILED_SKY,
                 DETAIL_SCALE, TERRAIN_ANISOTROPY, MEADOW_SHARE, CROP_SHARE, GROUND_SECOND_LAYER,
                 GROUND_WEAR_THROUGH -> true;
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
            case GROUND_WEAR_THROUGH -> "Reveal patches of bare soil in worn grass. Requires Second ground layer.";
            default -> help;
        };
    }

    /** On or off, rather than a value. */
    boolean toggle() { return min == 0 && max == 1 && step == 1; }

    /**
     * Whether a change selects other programs: the switch is part of a program key (BoardSwitches#programKey). A
     * compact-ground rule's switch only while the compact ground is on: without it no program reads the rule.
     */
    boolean keyed() {
        return define != null
              || applies == Applies.PROGRAMS && (GroundFamilies.ON || !GroundFamilies.Rule.has(this));
    }
}
