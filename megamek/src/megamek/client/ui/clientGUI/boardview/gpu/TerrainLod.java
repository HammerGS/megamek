/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.common.board.Coords;

/** Render sampling only: the board's dimensions never choose terrain quality. */
enum TerrainLod {
    FULL(6, 1, true),
    MEDIUM(3, 2, true),
    COARSE(2, 3, false),
    DISTANT(1, 6, false),
    /**
     * The whole-board level (the user, 2026-11-15: a 50x700 or 255x255 board seen whole): every hex a 6-triangle fan at
     * its level from its tile alone, straight walls where the level changes and, on the chunk's edge, walls reaching a
     * level further down (BoardSurface#farWalls), water a fan at its surface. Chosen by the hex's size on screen alone
     * ({@link Tuning#farPixels}), the same at every preset.
     */
    FAR(1, 6, false);

    static final int CHUNK_SIZE = 8;
    private static final TerrainLod[] LEVELS = values();
    /** {@code farPixels}: FAR below this many px a hex on screen, whatever the detail scale; 0 never. */
    record Tuning(int fullPixels, int mediumPixels, float coarsePixels, float farPixels) {
        Tuning {
            if (mediumPixels < 1 || fullPixels < mediumPixels || !(coarsePixels > 0 && coarsePixels <= mediumPixels)
                  || !(farPixels >= 0)) {
                throw new IllegalArgumentException("Invalid terrain detail");
            }
        }

        /** No far level. */
        Tuning(int fullPixels, int mediumPixels, float coarsePixels) {
            this(fullPixels, mediumPixels, coarsePixels, 0);
        }

        /** DISTANT below a quarter of MEDIUM's threshold, FAR below {@link #FAR_PIXELS} on screen. */
        Tuning(int fullPixels, int mediumPixels) { this(fullPixels, mediumPixels, mediumPixels * .25f, FAR_PIXELS); }

        float threshold(int level) {
            return switch (level) {
                case 0 -> fullPixels;
                case 1 -> mediumPixels;
                default -> coarsePixels;
            };
        }
    }
    /**
     * The far level's size: below it a hex is drawn as its tile's fan (#FAR), at every preset. A whole 50x700 board at
     * 4K is about 6 px a hex.
     */
    static final float FAR_PIXELS = 8;
    /**
     * MEDIUM down to 8 px a hex (24 px at Medium's detail scale of 3): COARSE draws banks, cliffs and rocks with fewer
     * samples, a pop at play zooms where it took over at 24 (72 at Medium; the user, 2026-12-01). DISTANT as before.
     */
    static final Tuning DEFAULTS = new Tuning(64, 8, 6, FAR_PIXELS);
    private static Tuning tuning = DEFAULTS;
    static Tuning tuning() { return tuning; }
    /** Test hook. Threshold changes select cached meshes; they do not change the terrain's shape or invalidate its geometry. */
    static void tune(Tuning next) { tuning = next; }
    final int steps;
    final int rowStride;
    final boolean dressing;

    TerrainLod(int steps, int rowStride, boolean dressing) {
        this.steps = steps;
        this.rowStride = rowStride;
        this.dressing = dressing;
    }

    /**
     * Whether the build's switches ask for medium detail late ({@link BoardSwitch#DETAIL_SCALE}): coarse carries what
     * medium shows. The build in this thread's scope (TerrainSettings).
     */
    static boolean lateDetail() {
        return detailPixels(1, TerrainSettings.switchesInScope().get(BoardSwitch.DETAIL_SCALE)) < 1;
    }

    /**
     * Whether this detail carries the ground's small formations (rocks, planting pits): from medium, or coarse on a late
     * level, whose first close zoom would otherwise wait for each chunk's rebuild. They stand in the same places at every
     * detail.
     */
    boolean formations() {
        return dressing || this == COARSE && lateDetail();
    }

    /**
     * Nearest-point projected hex width, with separate refinement/coarsening thresholds to avoid oscillation; each level
     * taken at {@code detailScale} times the hex's size ({@link BoardSwitch#DETAIL_SCALE}).
     */
    static TerrainLod select(float pixels, TerrainLod current, float detailScale) {
        // The far level by the hex's size on screen alone, with the same hysteresis.
        if (pixels < tuning.farPixels() * (current == null ? 1 : current == FAR ? 1.1f : .9f)) { return FAR; }
        pixels = detailPixels(pixels, detailScale);
        int level = current == null ? 3 : Math.min(current.ordinal(), 3);
        while (level > 0 && pixels >= tuning.threshold(level - 1) * (current == null ? 1 : 1.1f)) { level--; }
        while (level < 3 && pixels < tuning.threshold(level) * .9f) { level++; }
        return LEVELS[level];
    }

    /** Whether this level is DISTANT or coarser: no planting, coarse road wear, the water's hull. */
    boolean distant() { return compareTo(DISTANT) >= 0; }

    /** Projected hex width adjusted by the terrain detail scale. */
    static float detailPixels(float pixels, float detailScale) { return pixels / detailScale; }

    static boolean sameChunk(Coords a, Coords b) {
        return a.getX() / CHUNK_SIZE == b.getX() / CHUNK_SIZE && a.getY() / CHUNK_SIZE == b.getY() / CHUNK_SIZE;
    }
}
