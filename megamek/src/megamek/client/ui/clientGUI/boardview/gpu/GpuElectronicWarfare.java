/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Objects;

import jakarta.annotation.Nullable;
import megamek.client.ui.clientGUI.boardview.BoardElectronicWarfare;
import megamek.client.ui.toolkit.UiTheme;
import megamek.common.board.Coords;
import megamek.common.board.HexTile;
import megamek.common.units.Entity;
import org.megamek.render.math.Color;

/**
 * The board's E(C)CM, one pass for both views (b11 design section 5). The 3D view shows faint ticks at the middle of
 * each field's edges; hovering or selecting an emitter opens its field: its outline, the hatch where it jams the
 * player's units, and a glow wave from the unit to the field's border that lights only the hexes no other field covers.
 * The Tactical View draws every outline (solid ECM, dashed ECCM) and the hatch on every jammed hex, as its Overlays
 * panel's Fields and Jamming settings choose; with Fields off it shows the 3D view's ticks and opens a field as the 3D
 * view does. Lines are mint for own and allied fields, coral for the enemy's.
 */
final class GpuElectronicWarfare {
    /** Whether the open field pulses; the Tuning panel switches it while the board runs. */
    static final boolean PULSE = true;
    /** The pulse's brightness; 0 shows none. */
    static final float PULSE_INTENSITY = 1;
    /** Seconds of the one pulse a field sends when it opens: the wave crosses the field in 78 % of it, then flashes. */
    static final float PULSE_DURATION = 1.85f;
    /** The pulse glows in the side colour with this much more chroma: the pastel side colours vanish on pavement. */
    private static final float PULSE_CHROMA = 1.6f;
    static final Color OWN_PULSE = chroma(UiTheme.MINT, PULSE_CHROMA);
    static final Color ENEMY_PULSE = chroma(UiTheme.CORAL, PULSE_CHROMA);

    // The values in use: render-thread state that GpuBoardTuning's controls edit and its Defaults restores.
    static boolean pulse = PULSE;
    static float pulseIntensity = PULSE_INTENSITY;
    static float pulseDuration = PULSE_DURATION;

    /** The field shown in full, and whether the pointer opened it or the selection did. */
    record Open(BoardElectronicWarfare.Source source, boolean hovered) { }

    /**
     * The open field: the hovered unit's, else the one emitted from the hovered hex, else the selected unit's. Fields
     * without a unit (chaff, mines) and fields TacOps ECCM negated never open.
     */
    static @Nullable Open open(BoardElectronicWarfare warfare, int hoveredUnit, @Nullable Coords hover, int selectedUnit) {
        BoardElectronicWarfare.Source onHex = null, chosen = null;
        for (BoardElectronicWarfare.Source source : warfare.sources()) {
            if (source.entityId() == Entity.NONE || source.suppressed()) { continue; }
            if (source.entityId() == hoveredUnit) { return new Open(source, true); }
            if (onHex == null && source.position().equals(hover)) { onHex = source; }
            if (chosen == null && source.entityId() == selectedUnit) { chosen = source; }
        }
        return onHex != null ? new Open(onHex, true) : chosen == null ? null : new Open(chosen, false);
    }

    /**
     * One RGBA texel per hex, in column order: the coverage bits, the number of sources (the pulse lights only 1),
     * and whether the hex lies in the open field.
     */
    static void texels(BoardElectronicWarfare warfare, @Nullable BoardElectronicWarfare.Source open,
          int[] table, int offset) {
        var hexes = warfare.hexes();
        for (int i = 0; i < hexes.size(); i++) {
            int hex = hexes.get(i);
            table[offset + i] = (hex & 63) << 24 | Math.min(255, BoardElectronicWarfare.count(hex)) << 16 | 255;
        }
        // Published sources contain only on-board hexes. Visit those directly instead of probing every coordinate.
        if (open != null) {
            for (Coords hex : open.hexes()) {
                table[offset + hex.getX() * warfare.height() + hex.getY()] |= 255 << 8;
            }
        }
    }

    /**
     * The snapshot, the open field and its pulse clock belong to the render thread.
     */
    static final class State {
        private static final Coords ORIGIN = new Coords(0, 0);
        private BoardElectronicWarfare shown = BoardElectronicWarfare.EMPTY;
        private Open open;
        private float border;
        private int selected = Entity.NONE;
        private float pulseClock;

        /** The scene's snapshot, or none when it does not match the board (a board switch in flight). */
        static BoardElectronicWarfare shown(BoardScene scene) {
            BoardElectronicWarfare warfare = scene.electronicWarfare();
            return warfare.width() != scene.width() || warfare.height() != scene.height()
                  ? BoardElectronicWarfare.EMPTY : warfare;
        }

        /**
         * A field stays open for one pulse unless a new selection or hover opens another.
         * Returns true when the snapshot or the open field changed.
         */
        boolean update(BoardElectronicWarfare warfare, int selectedUnit, @Nullable Coords hover, int hoveredUnit) {
            boolean selectionChanged = selectedUnit != selected;
            selected = selectedUnit;
            Open opened = open(warfare, hoveredUnit, hover, selected);
            if (pulseTime() >= 0 && (opened == null || !opened.hovered() && !selectionChanged)
                  && warfare.sources().contains(open.source())) {
                opened = open;
            }
            if (opened != null && (open == null || !open.source().equals(opened.source()))) {
                pulseClock = 0;
            }
            if (warfare == shown && Objects.equals(opened, open)) { return false; }
            shown = warfare;
            open = opened;
            border = open == null ? 0 : open.source().hexes().stream()
                  .mapToInt(coords -> coords.distance(open.source().position())).max().orElse(0) + .5f;
            return true;
        }

        void advance(float deltaSeconds) {
            pulseClock += Math.min(Math.max(deltaSeconds, 0), .1f);
        }

        float pulseTime() {
            return open == null || !pulse || pulseIntensity <= 0 || pulseClock >= pulseDuration ? -1 : pulseClock;
        }

        BoardElectronicWarfare shown() {
            return shown;
        }

        void texels(int[] table, int offset) {
            GpuElectronicWarfare.texels(shown, open == null ? null : open.source(), table, offset);
        }

        /** The open field's edge, in hexes from its source. */
        float border() {
            return border;
        }

        /** The kinds the open field draws in full: its side's ECM and ECCM bits. */
        int openKinds() {
            if (open == null) { return 0; }
            var source = open.source();
            int ecm = source.own() ? BoardElectronicWarfare.OWN_ECM : BoardElectronicWarfare.ENEMY_ECM;
            int eccm = source.own() ? BoardElectronicWarfare.OWN_ECCM : BoardElectronicWarfare.ENEMY_ECCM;
            return (source.ecm() ? ecm : 0) | (source.eccm() ? eccm : 0);
        }

        /** The pulse's origin: the open source's hex centre, in board pixels (y down), or the origin's when none. */
        float centreX() {
            return HexTile.centerX(open == null ? ORIGIN : open.source().position(), BoardGeometry.TILE_WIDTH);
        }

        float centreY() {
            return -HexTile.centerY(open == null ? ORIGIN : open.source().position(), BoardGeometry.TILE_HEIGHT);
        }

        /** Whether the open field is the player's or an ally's, whose pulse glows mint rather than coral. */
        boolean ownPulse() {
            return open != null && open.source().own();
        }
    }

    /** The colour with its chroma scaled about its luminance, clamped. */
    private static Color chroma(Color color, float factor) {
        float luma = .2126f * color.r + .7152f * color.g + .0722f * color.b;
        return new Color(Math.min(1, Math.max(0, luma + (color.r - luma) * factor)),
              Math.min(1, Math.max(0, luma + (color.g - luma) * factor)),
              Math.min(1, Math.max(0, luma + (color.b - luma) * factor)), 1);
    }
}
