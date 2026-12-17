/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/**
 * A page of pixels a batch draws from. The renderer that made it holds the GPU's copy until it is disposed. How it
 * is sampled is settled when it is made.
 */
public interface Texture {
    /** How a sample is taken between texels, and between the smaller copies of a page that has them. */
    enum Filter {
        /** The nearest texel of the full page. */
        NEAREST,
        /** A blend of the neighbouring texels of the full page. */
        LINEAR,
        /** A blend of neighbouring texels and of the two nearest smaller copies. */
        MIPMAP
    }

    int getWidth();

    int getHeight();

    Filter getFilter();

    void dispose();
}
