/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.client.ui.clientGUI.boardview.BoardFieldOfView;

/** One texel per hex, containing shared visibility results rather than painted board artwork. */
final class GpuFieldOfView {
    enum Style {
        DIMMED("Dimmed"), GRAYSCALE("Grayscale"), FOG_OF_WAR("Fog of war");

        final String label;

        Style(String label) {
            this.label = label;
        }
    }

    /** Outside visual LOS, unless a known sensor range also excludes the hex. */
    static final Style FOV_STYLE = Style.DIMMED;
    static final float FOV_DARKNESS = 0.65f;
    /** Artwork desaturation before shading: 0 keeps the original colors, 1 uses their luminance. */
    static final float DIMMED_DESATURATION = 0.25f;

    /** Outside both visual LOS and sensor coverage. */
    static final Style SENSOR_STYLE = Style.FOG_OF_WAR;
    static final float SENSOR_DARKNESS = 0.25f;

    static float emphasis(GpuHud hud) {
        return hud.deploymentOverlay() == GpuHudState.DeployOverlay.DAMAGE ? .8f : 0;
    }

    static boolean sameMask(BoardFieldOfView a, BoardFieldOfView b) {
        return a.width() == b.width() && a.height() == b.height() && a.hexes().equals(b.hexes());
    }

    /** Low bits classify LOS, bit 3 marks a distance-ring tint and bit 4 is outside sensor range. */
    static int rgba(BoardFieldOfView.Hex hex) {
        int state = hex.visibility().ordinal();
        if (hex.visibility() == BoardFieldOfView.Visibility.VISIBLE && (hex.tint() >>> 24) != 0) { state |= 8; }
        if (hex.outsideSensorRange()) { state |= 16; }
        return (hex.tint() << 8) | state;
    }

    static float edge(Camera camera) {
        float pixel = BoardCamera.worldUnitsPerPixel(camera) / BoardGeometry.height();
        return Math.max(0.004f, Math.min(0.04f, pixel * 1.5f));
    }

    static void effect(float[] result, int offset, BoardFieldOfView field, Style style, float darkness, float floor) {
        result[offset] = field.darken() ? Math.max(floor, field.darkenAlpha() / 255f * darkness) : 0;
        // GPU styles are explicit: the grayscale preference must not override Dimmed. An emphasized
        // shading (deployment's LOS overlay) also drains the colour, so the hexes in sight stand apart.
        result[offset + 1] = (style == Style.GRAYSCALE || floor > 0) && field.darken() ? 1 : 0;
        result[offset + 2] = style == Style.FOG_OF_WAR ? 1 : 0;
    }
}
