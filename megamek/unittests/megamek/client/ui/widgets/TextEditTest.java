/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TextEditTest {
    @Test
    void deletesOneGraphemeInEitherDirection() {
        var text = TextEdit.EMPTY.replace("café e\u0301👩‍💻!");
        var beforeMark = text.move(false, false, false);
        assertEquals("café e\u0301!", beforeMark.delete(false, false).text());
        var beforeIcon = beforeMark.move(false, false, false);
        assertEquals("café e\u0301!", beforeIcon.delete(true, false).text());
        assertEquals("café 👩‍💻!", beforeIcon.delete(false, false).text());
        assertEquals(beforeIcon, text.moveTo(beforeIcon.cursor() + 1, false));
    }

    @Test
    void selectionExtendsAcrossAnchorAndReplacesOnlySelectedText() {
        var text = TextEdit.EMPTY.replace("hello world");
        var backward = text.moveTo(5, true);
        assertEquals(" world", backward.selection());
        assertEquals("hello!", backward.replace("!").text());
        assertEquals("hello", backward.delete(true, false).text());
        assertEquals(5, backward.move(false, false, false).cursor());
        assertEquals(11, backward.move(true, false, false).cursor());
        var crossing = text.moveTo(5, false).moveTo(1, true).moveTo(11, true);
        assertEquals(" world", crossing.selection());
        assertEquals("hello world", text.text());
    }

    @Test
    void wordMovementSkipsSeparatorsAndStopsAtBothEnds() {
        var text = TextEdit.EMPTY.replace("one,  two");
        assertEquals("two", text.moveTo(7, false).wordAtCursor().selection());
        assertEquals("one", text.moveTo(0, false).wordAtCursor().selection());
        assertEquals(6, text.moveTo(0, false).move(true, true, false).cursor());
        assertEquals(6, text.moveTo(5, false).move(true, true, false).cursor());
        assertEquals(6, text.move(false, true, false).cursor());
        assertEquals(0, text.moveTo(6, false).move(false, true, false).cursor());
        assertEquals(text, text.move(true, true, false));
        assertEquals(TextEdit.EMPTY, text.selectAll().replace(""));
    }
}
