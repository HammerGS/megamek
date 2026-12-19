/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** How a picture of one size is drawn in a box of another. */
public enum Scaling {
    /** Over the whole box, whatever the picture's proportions. */
    STRETCH,
    /** As large as fits inside the box, in its own proportions. */
    FIT,
    /** As small as covers the box, in its own proportions. */
    FILL,
    /** At its own size. */
    NONE;

    public float width(float sourceWidth, float sourceHeight, float targetWidth, float targetHeight) {
        return switch (this) {
            case STRETCH -> targetWidth;
            case NONE -> sourceWidth;
            case FIT, FILL -> sourceWidth * scale(sourceWidth, sourceHeight, targetWidth, targetHeight);
        };
    }

    public float height(float sourceWidth, float sourceHeight, float targetWidth, float targetHeight) {
        return switch (this) {
            case STRETCH -> targetHeight;
            case NONE -> sourceHeight;
            case FIT, FILL -> sourceHeight * scale(sourceWidth, sourceHeight, targetWidth, targetHeight);
        };
    }

    private float scale(float sourceWidth, float sourceHeight, float targetWidth, float targetHeight) {
        float target = targetHeight / targetWidth;
        float source = sourceHeight / sourceWidth;
        boolean across = this == FIT ? target > source : target < source;
        return across ? targetWidth / sourceWidth : targetHeight / sourceHeight;
    }
}
