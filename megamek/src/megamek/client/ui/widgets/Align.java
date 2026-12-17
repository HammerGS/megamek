/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

/** Where content sits in its box. An axis without an edge flag is centred. */
public final class Align {
    public static final int center = 1;
    public static final int top = 2;
    public static final int bottom = 4;
    public static final int left = 8;
    public static final int right = 16;
    public static final int topLeft = top | left;
    public static final int topRight = top | right;

    private Align() {
    }

    public static boolean isLeft(int align) { return (align & left) != 0; }
    public static boolean isRight(int align) { return (align & right) != 0; }
    public static boolean isTop(int align) { return (align & top) != 0; }
    public static boolean isBottom(int align) { return (align & bottom) != 0; }
}
