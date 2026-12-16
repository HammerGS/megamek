/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.text.BreakIterator;
import java.util.Locale;

/**
 * One reversible edit state. Indices are UTF-16 offsets so fields can address the
 * original string directly. Movement and deletion use user-perceived characters.
 */
record TextEdit(String text, int anchor, int cursor) {
    static final TextEdit EMPTY = new TextEdit("", 0, 0);

    boolean selected() { return anchor != cursor; }
    int start() { return Math.min(anchor, cursor); }
    int end() { return Math.max(anchor, cursor); }
    String selection() { return text.substring(start(), end()); }

    private BreakIterator boundaries() {
        var iterator = BreakIterator.getCharacterInstance(Locale.ROOT);
        iterator.setText(text);
        return iterator;
    }

    TextEdit moveTo(int position, boolean extend) {
        int next = Math.clamp(position, 0, text.length());
        if (next > 0 && next < text.length()) {
            var iterator = boundaries();
            if (!iterator.isBoundary(next)) {
                next = iterator.preceding(next);
            }
        }
        return new TextEdit(text, extend ? anchor : next, next);
    }

    TextEdit selectAll() {
        return new TextEdit(text, 0, text.length());
    }

    TextEdit replace(String value) {
        int position = start() + value.length();
        String result = text.substring(0, start()) + value + text.substring(end());
        return new TextEdit(result, position, position);
    }

    TextEdit delete(boolean forward, boolean word) {
        return (selected() ? this : move(forward, word, true)).replace("");
    }

    private boolean wordAt(int offset) {
        return offset < text.length() && Character.isLetterOrDigit(text.codePointAt(offset));
    }

    TextEdit wordAtCursor() {
        if (!wordAt(cursor)) {
            return this;
        }
        var iterator = boundaries();
        int left = cursor;
        int right = cursor;
        while (left > 0 && wordAt(iterator.preceding(left))) {
            left = iterator.current();
        }
        while (wordAt(right)) {
            right = iterator.following(right);
        }
        return new TextEdit(text, left, right);
    }

    TextEdit move(boolean forward, boolean word, boolean extend) {
        if (!extend && !word && selected()) {
            return moveTo(forward ? end() : start(), false);
        }
        var iterator = boundaries();
        int next = cursor;
        if (forward && next < text.length()) {
            if (word) {
                while (wordAt(next)) {
                    next = iterator.following(next);
                }
                while (next < text.length() && !wordAt(next)) {
                    next = iterator.following(next);
                }
            } else {
                next = iterator.following(next);
            }
        } else if (!forward && next > 0) {
            next = iterator.preceding(next);
            if (word) {
                while (next > 0 && !wordAt(next)) {
                    next = iterator.previous();
                }
                while (next > 0 && wordAt(iterator.preceding(next))) {
                    next = iterator.current();
                }
            }
        }
        return new TextEdit(text, extend ? anchor : next, next);
    }
}
