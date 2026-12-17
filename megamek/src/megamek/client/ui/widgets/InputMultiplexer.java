/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import java.util.List;
import java.util.function.Predicate;

/** Offers each event to its receivers in order, until one uses it. */
public class InputMultiplexer implements InputProcessor {
    private final List<InputProcessor> processors;

    public InputMultiplexer(InputProcessor... processors) {
        this.processors = List.of(processors);
    }

    public List<InputProcessor> getProcessors() { return processors; }

    private boolean offer(Predicate<InputProcessor> event) {
        for (InputProcessor processor : processors) {
            if (event.test(processor)) { return true; }
        }
        return false;
    }

    @Override public boolean keyDown(int key) { return offer(each -> each.keyDown(key)); }
    @Override public boolean keyUp(int key) { return offer(each -> each.keyUp(key)); }
    @Override public boolean keyTyped(char character) { return offer(each -> each.keyTyped(character)); }
    @Override public boolean touchDragged(int x, int y, int pointer) { return offer(each -> each.touchDragged(x, y, pointer)); }
    @Override public boolean mouseMoved(int x, int y) { return offer(each -> each.mouseMoved(x, y)); }
    @Override public boolean scrolled(float amountX, float amountY) { return offer(each -> each.scrolled(amountX, amountY)); }

    @Override
    public boolean touchDown(int x, int y, int pointer, int button) {
        return offer(each -> each.touchDown(x, y, pointer, button));
    }

    @Override
    public boolean touchUp(int x, int y, int pointer, int button) {
        return offer(each -> each.touchUp(x, y, pointer, button));
    }

    @Override
    public boolean touchCancelled(int x, int y, int pointer, int button) {
        return offer(each -> each.touchCancelled(x, y, pointer, button));
    }
}
