/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input.Keys;

/** Mouse selection, keyboard commands and character input for both field shapes. */
final class FieldInput extends ClickListener {
    private final TextField field;
    private int repeatKey = Keys.UNKNOWN;
    private float repeatDelay;
    private char highSurrogate;

    FieldInput(TextField field) {
        this.field = field;
    }

    void reset() {
        highSurrogate = 0;
        repeatKey = Keys.UNKNOWN;
    }

    @Override
    public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
        if (field.isDisabled() || !super.touchDown(event, x, y, pointer, button)) {
            return false;
        }
        if (field.getStage().setKeyboardFocus(field)) {
            field.select(field.edit.moveTo(field.positionAt(x, y), Modifiers.shift()));
        }
        return true;
    }

    @Override
    public void touchDragged(InputEvent event, float x, float y, int pointer) {
        super.touchDragged(event, x, y, pointer);
        if (field.hasKeyboardFocus() && !field.isDisabled()) {
            field.select(field.edit.moveTo(field.positionAt(x, y), true));
        }
    }

    @Override
    public void clicked(InputEvent event, float x, float y) {
        if (!field.hasKeyboardFocus() || field.isDisabled()) {
            return;
        }
        switch (getTapCount() % 4) {
            case 2 -> field.select(field.isPasswordMode() ? field.edit.selectAll() : field.edit.wordAtCursor());
            case 3 -> field.selectAll();
            default -> { }
        }
    }

    private void copy(boolean cut) {
        if (field.isPasswordMode() || !field.edit.selected()) {
            return;
        }
        Gdx.app.getClipboard().setContents(field.getSelection());
        if (cut) {
            field.change(field.edit.replace(""), false);
        }
    }

    private void paste() {
        String text = Gdx.app.getClipboard().getContents();
        if (text != null) {
            field.insert(text, false);
        }
    }

    @Override
    public boolean keyDown(InputEvent event, int key) {
        if (!field.hasKeyboardFocus() || field.isDisabled()) {
            return false;
        }
        boolean command = Modifiers.ctrl();
        boolean shift = Modifiers.shift();
        if (command) {
            switch (key) {
                case Keys.C, Keys.INSERT -> copy(false);
                case Keys.X -> copy(true);
                case Keys.V -> paste();
                case Keys.A -> field.selectAll();
                case Keys.Z -> field.undo(shift);
                case Keys.Y -> field.undo(true);
                default -> { return navigate(key, shift, true); }
            }
            return true;
        }
        if (shift && key == Keys.INSERT) {
            paste();
            return true;
        }
        return navigate(key, shift, false);
    }

    private boolean navigate(int key, boolean shift, boolean word) {
        if (!field.navigate(key, shift, word)) {
            return false;
        }
        if (key == Keys.LEFT || key == Keys.RIGHT || key == Keys.UP || key == Keys.DOWN) {
            repeatKey = key;
            repeatDelay = .4f;
        }
        return true;
    }

    void repeat(float delta) {
        if (repeatKey != Keys.UNKNOWN) {
            repeatDelay -= delta;
            if (repeatDelay <= 0) {
                repeatDelay = .1f;
                field.navigate(repeatKey, Modifiers.shift(), Modifiers.ctrl());
            }
        }
    }

    @Override
    public boolean keyUp(InputEvent event, int key) {
        if (key == repeatKey) {
            repeatKey = Keys.UNKNOWN;
            return true;
        }
        return false;
    }

    @Override
    public boolean keyTyped(InputEvent event, char character) {
        if (!field.hasKeyboardFocus() || field.isDisabled()) {
            return false;
        }
        char pending = highSurrogate;
        highSurrogate = 0;
        switch (character) {
            case '\b', 127 -> field.change(field.edit.delete(character == 127, Modifiers.ctrl()), false);
            case '\t' -> {
                if (field.traversal) {
                    traverse(Modifiers.shift() ? -1 : 1);
                }
            }
            case '\r', '\n' -> field.insert("\n", true);
            default -> {
                if (Character.isISOControl(character) || (Modifiers.ctrl() && !Modifiers.alt())) {
                    return false;
                }
                if (Character.isHighSurrogate(character)) {
                    highSurrogate = character;
                    return true;
                }
                if (Character.isLowSurrogate(character)) {
                    if (pending == 0) {
                        return false;
                    }
                    field.insert(new String(new char[] { pending, character }), true);
                } else {
                    field.insert(String.valueOf(character), true);
                }
            }
        }
        field.typed(character);
        return true;
    }

    private void traverse(int direction) {
        Stage stage = field.getStage();
        List<TextField> fields = new ArrayList<>();
        collect(stage.getRoot(), fields);
        if (!fields.isEmpty()) {
            int index = Math.floorMod(fields.indexOf(field) + direction, fields.size());
            TextField next = fields.get(index);
            if (stage.setKeyboardFocus(next)) {
                next.selectAll();
            }
        }
    }

    private void collect(Group group, List<TextField> fields) {
        for (Actor actor : group.getChildren()) {
            if (!actor.isVisible() || actor.getTouchable() == Touchable.disabled) {
                continue;
            }
            if (actor instanceof TextField next && next.traversal && !next.isDisabled()) {
                fields.add(next);
            } else if (actor instanceof Group child) {
                collect(child, fields);
            }
        }
    }
}
