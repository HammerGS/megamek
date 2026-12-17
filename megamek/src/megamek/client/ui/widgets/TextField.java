/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import com.badlogic.gdx.Input.Keys;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.utils.Align;

import megamek.client.ui.widgets.ChangeListener.ChangeEvent;

/** Editable HUD text. The string stays intact even when its font needs a replacement glyph. */
public class TextField extends Widget implements Disableable {
    public static final BiPredicate<TextField, Character> DIGITS = (field, c) -> Character.isDigit(c);

    public static class TextFieldStyle {
        public UiFont font;
        public UiFont messageFont;
        public Color fontColor;
        public Color focusedFontColor;
        public Color disabledFontColor;
        public Color messageFontColor;
        public Drawable cursor;
        public Drawable selection;
        public Drawable background;
        public Drawable focusedBackground;
        public Drawable disabledBackground;

        public TextFieldStyle() {
        }

        public TextFieldStyle(UiFont font, Color color, Drawable cursor, Drawable selection, Drawable background) {
            this.font = font;
            fontColor = color;
            this.cursor = cursor;
            this.selection = selection;
            this.background = background;
        }

        public TextFieldStyle(TextFieldStyle source) {
            this(source.font, source.fontColor, source.cursor, source.selection, source.background);
            messageFont = source.messageFont;
            messageFontColor = source.messageFontColor;
            focusedFontColor = source.focusedFontColor;
            disabledFontColor = source.disabledFontColor;
            focusedBackground = source.focusedBackground;
            disabledBackground = source.disabledBackground;
        }
    }

    private final FieldInput input = new FieldInput(this);
    private final Color tint = new Color();
    final Color textColor = new Color();
    private final boolean multiline;
    private boolean disabled;
    private boolean password;
    private boolean notifyOnSet;
    private int maxLength;
    private int alignment = Align.left;
    private String message;
    private BiPredicate<TextField, Character> filter;
    private BiConsumer<TextField, Character> listener;
    private TextFieldStyle style;
    private float blink;
    private float scroll;
    private int first;
    private TextLayout line;
    private TextLayout hint;
    private float origin;
    private TextEdit undo;
    private TextEdit redo;
    private long lastTyped;
    private boolean measure = true;
    private boolean showCaret;
    boolean traversal = true;
    TextEdit edit = TextEdit.EMPTY;
    String display;
    float[] positions;
    float bearing;

    public TextField(String value, Skin skin, String name) {
        this(value, skin.get(name, TextFieldStyle.class));
    }

    public TextField(String value, TextFieldStyle style) {
        this(value, style, false);
    }

    TextField(String value, TextFieldStyle style, boolean multiline) {
        this.multiline = multiline;
        this.style = style;
        setText(value);
        setSize(150, preferredHeight(textHeight()));
        addListener(input);
        addListener(new FocusListener() {
            @Override
            public void keyboardFocusChanged(FocusEvent event, Actor actor, boolean focused) {
                input.reset();
                blink = 0;
                invalidate();
            }
        });
    }

    public TextFieldStyle getStyle() { return style; }
    public String getText() { return edit.text(); }
    public String getSelection() { return edit.selection(); }
    public int getSelectionStart() { return edit.start(); }
    public int getCursorPosition() { return edit.cursor(); }
    @Override public boolean isDisabled() { return disabled; }
    public boolean isPasswordMode() { return password; }
    public void setFocusTraversal(boolean enabled) { traversal = enabled; }
    public void setProgrammaticChangeEvents(boolean enabled) { notifyOnSet = enabled; }
    public void setMaxLength(int limit) { maxLength = limit; }
    public void setMessageText(String value) {
        message = value;
        invalidate();
    }
    public void setTextFieldFilter(BiPredicate<TextField, Character> filter) { this.filter = filter; }
    public void setTextFieldListener(BiConsumer<TextField, Character> listener) { this.listener = listener; }

    public void setStyle(TextFieldStyle style) {
        this.style = style;
        measure = true;
        invalidateHierarchy();
    }

    public void setAlignment(int value) {
        alignment = value;
        invalidate();
    }

    public void setPasswordMode(boolean password) {
        if (this.password != password) {
            this.password = password;
            measure = true;
            invalidate();
        }
    }

    @Override
    public void setDisabled(boolean value) {
        disabled = value;
        invalidate();
        if (value && hasKeyboardFocus()) {
            getStage().setKeyboardFocus(null);
        }
    }

    public void setCursorPosition(int position) {
        select(edit.moveTo(position, false));
    }

    public void selectAll() {
        select(edit.selectAll());
    }

    void select(TextEdit next) {
        edit = next;
        lastTyped = 0;
        blink = 0;
        invalidate();
    }

    public void setText(String value) {
        if (getText().equals(value)) {
            return;
        }
        String text = accepted(value == null ? "" : value, 0);
        if (apply(new TextEdit(text, 0, 0), notifyOnSet)) {
            scroll = 0;
            undo = redo = null;
        }
    }

    private String accepted(String value, int retained) {
        var result = new StringBuilder(value.length());
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                if (i < value.length() && value.charAt(i) == '\n') {
                    i++;
                }
                cp = '\n';
            }
            if (Character.isISOControl(cp) && !(multiline && cp == '\n')) {
                continue;
            }
            if (Character.isSurrogate((char) cp) && Character.isBmpCodePoint(cp)) {
                continue;
            }
            if (filter != null && (!Character.isBmpCodePoint(cp) || !filter.test(this, (char) cp))) {
                continue;
            }
            if (maxLength > 0 && retained + result.length() + Character.charCount(cp) > maxLength) {
                break;
            }
            result.appendCodePoint(cp);
        }
        return result.toString();
    }

    void insert(String text, boolean typing) {
        String accepted = accepted(text, getText().length() - (edit.end() - edit.start()));
        if (!accepted.isEmpty()) {
            change(edit.replace(accepted), typing);
        }
    }

    void typed(char character) {
        if (listener != null) {
            listener.accept(this, character);
        }
    }

    void change(TextEdit next, boolean typing) {
        TextEdit previous = edit;
        long now = System.nanoTime();
        boolean group = typing && lastTyped != 0 && now - lastTyped < 750_000_000L;
        if (apply(next, true) && edit == next) {
            if (!group) {
                undo = previous;
            }
            lastTyped = typing ? now : 0;
            redo = null;
        }
    }

    void undo(boolean forward) {
        TextEdit previous = edit;
        TextEdit next = forward ? redo : undo;
        if (next != null && apply(next, true) && edit == next) {
            redo = forward ? null : previous;
            undo = forward ? previous : null;
        }
    }

    private boolean apply(TextEdit next, boolean notify) {
        TextEdit previous = edit;
        select(next);
        measure = true;
        if (notify && !previous.text().equals(next.text()) && fire(new ChangeEvent())) {
            select(previous);
            measure = true;
            return false;
        }
        return true;
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (hasKeyboardFocus() && !disabled) {
            blink = (blink + delta) % .64f;
            input.repeat(delta);
        }
    }

    boolean navigate(int key, boolean extend, boolean word) {
        switch (key) {
            case Keys.HOME -> select(edit.moveTo(0, extend));
            case Keys.END -> select(edit.moveTo(getText().length(), extend));
            case Keys.LEFT, Keys.RIGHT -> select(edit.move(key == Keys.RIGHT, word && !password, extend));
            default -> { return false; }
        }
        return true;
    }

    protected Drawable getBackgroundDrawable() {
        if (disabled && style.disabledBackground != null) {
            return style.disabledBackground;
        }
        return hasKeyboardFocus() && style.focusedBackground != null ? style.focusedBackground : style.background;
    }

    private float textHeight() {
        return style.font.getCapHeight() - 2 * style.font.getDescent();
    }

    float preferredHeight(float text) {
        Drawable bg = style.background;
        return bg == null ? text : Math.max(bg.getMinHeight(), text + bg.getTopHeight() + bg.getBottomHeight());
    }

    @Override public float getPrefWidth() { return 150; }
    @Override public float getPrefHeight() { return preferredHeight(textHeight()); }

    float innerWidth() {
        Drawable bg = getBackgroundDrawable();
        return bg == null ? getWidth() : Math.max(0, getWidth() - bg.getLeftWidth() - bg.getRightWidth());
    }

    /** The first bearing aligns the text to the inner edge. The final caret follows the last ink. */
    private void measureText() {
        display = password ? "•".repeat(getText().length()) : getText();
        String line = multiline ? display.replace('\n', ' ') : display;
        bearing = line.isEmpty() ? 0 : -style.font.glyph(line.codePointAt(0)).left() * style.font.scale();
        positions = style.font.positions(line);
        measure = false;
    }

    @Override
    public void layout() {
        if (measure) {
            measureText();
        }
        float width = innerWidth();
        layoutText(width);
        hint = null;
        if (display.isEmpty() && message != null) {
            var font = style.messageFont == null ? style.font : style.messageFont;
            hint = font.layout(message, 0, message.length(), font.scale(), width, alignment, false, true);
        }
    }

    void layoutText(float width) {
        int cursor = edit.cursor();
        int length = display.length();
        // Keep the neighboring character visible when the caret reaches an edge.
        var boundaries = edit.boundaries();
        float before = positions[cursor == 0 ? 0 : boundaries.preceding(cursor)];
        float after = positions[cursor == length ? length : boundaries.following(cursor)];
        scroll = Math.min(Math.max(scroll, after - width), before);
        scroll = Math.max(0, Math.min(scroll, positions[length] - width));
        first = 0;
        while (first < length && positions[first] < scroll) {
            first = boundaries.following(first);
        }
        int last = first;
        while (last < length) {
            int next = boundaries.following(last);
            if (positions[next] > scroll + width) {
                break;
            }
            last = next;
        }
        line = first < last ? style.font.layout(display, first, last) : null;
        origin = -scroll;
        if (!Align.isLeft(alignment)) {
            float extra = width - (positions[last] - positions[first] + bearing);
            origin = (Align.isRight(alignment) ? extra : Math.round(extra / 2)) - positions[first];
        }
    }

    void selectAt(float x, float y, boolean extend) {
        validate();
        var bg = getBackgroundDrawable();
        int index = closest(x - (bg == null ? 0 : bg.getLeftWidth()) - origin - bearing, 0, display.length());
        select(edit.moveTo(index, extend));
    }

    int closest(float point, int start, int end) {
        var boundaries = edit.boundaries();
        int left = start;
        while (left < end) {
            int right = boundaries.following(left);
            if (point < (positions[left] + positions[right]) * .5f) {
                return left;
            }
            left = right;
        }
        return end;
    }

    float textY(Drawable bg) {
        float insets = bg == null ? 0 : bg.getBottomHeight() - bg.getTopHeight();
        return getY() + (getHeight() + insets + style.font.getCapHeight()) * .5f;
    }

    private Color ink() {
        if (disabled && style.disabledFontColor != null) {
            return style.disabledFontColor;
        }
        return hasKeyboardFocus() && style.focusedFontColor != null ? style.focusedFontColor : style.fontColor;
    }

    @Override
    public void draw(Batch batch, float parentAlpha) {
        validate();
        Drawable bg = getBackgroundDrawable();
        tint.set(getColor());
        tint.a *= parentAlpha;
        batch.setColor(tint);
        if (bg != null) {
            bg.draw(batch, getX(), getY(), getWidth(), getHeight());
        }
        boolean showHint = hint != null && !hasKeyboardFocus();
        Color color = showHint && style.messageFontColor != null ? style.messageFontColor : ink();
        textColor.set(color.r, color.g, color.b, color.a * tint.a);
        float x = getX() + (bg == null ? 0 : bg.getLeftWidth());
        float y = textY(bg);
        if (showHint) {
            var font = style.messageFont == null ? style.font : style.messageFont;
            font.draw(batch, hint, x, y, textColor);
        } else {
            showCaret = hasKeyboardFocus() && !disabled && blink < .32f && style.cursor != null;
            drawText(batch, x, y);
        }
    }

    void drawText(Batch batch, float x, float y) {
        float bottom = y - style.font.getCapHeight() + style.font.getDescent();
        if (hasKeyboardFocus() && edit.selected() && style.selection != null) {
            float left = Math.max(0, origin + positions[edit.start()]);
            float right = Math.min(innerWidth(), origin + positions[edit.end()]);
            if (right > left) {
                style.selection.draw(batch, x + bearing + left, bottom, right - left, textHeight());
            }
        }
        if (line != null) {
            style.font.draw(batch, line, x + origin + positions[first], y, textColor);
        }
        drawCaret(batch, x + origin + bearing + positions[edit.cursor()], bottom, textHeight());
    }

    void drawCaret(Batch batch, float x, float bottom, float height) {
        if (showCaret) {
            batch.setColor(tint);
            style.cursor.draw(batch, x, bottom, style.cursor.getMinWidth(), height);
        }
    }
}
