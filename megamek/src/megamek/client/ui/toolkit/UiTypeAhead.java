/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.toolkit;

import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** Incremental, case-insensitive keyboard selection for popup and directory rows. */
final class UiTypeAhead {
    static final long PAUSE_MS = 1000;

    private final StringBuilder typed = new StringBuilder();
    private long typedAt;

    void reset() {
        typed.setLength(0);
    }

    boolean type(char character, long now, int size, IntFunction<String> label, IntConsumer select) {
        if (size == 0 || Character.isISOControl(character)) {
            return false;
        }
        if (now - typedAt > PAUSE_MS) {
            reset();
        }
        if (character == ' ' && typed.isEmpty()) {
            return false;
        }
        typedAt = now;
        typed.append(character);
        String prefix = typed.toString();
        for (int i = 0; i < size; i++) {
            if (label.apply(i).regionMatches(true, 0, prefix, 0, prefix.length())) {
                select.accept(i);
                break;
            }
        }
        return true;
    }
}
