/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Cursor.SystemCursor;
import megamek.client.ui.widgets.Cursor;
import megamek.client.ui.widgets.Host;

/** The OpenGL fallback's window, reached through the libGDX application in front. */
public final class GdxHost implements Host {
    public static final Host INSTANCE = new GdxHost();

    private GdxHost() {
    }

    @Override
    public boolean keyPressed(int key) {
        return Gdx.input != null && Gdx.input.isKeyPressed(key);
    }

    @Override
    public String clipboard() {
        return Gdx.app.getClipboard().getContents();
    }

    @Override
    public void clipboard(String text) {
        Gdx.app.getClipboard().setContents(text);
    }

    @Override
    public int width() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getWidth();
    }

    @Override
    public int height() {
        return Gdx.graphics == null ? 0 : Gdx.graphics.getHeight();
    }

    @Override
    public void cursor(Cursor shape) {
        if (Gdx.graphics != null) {
            Gdx.graphics.setSystemCursor(switch (shape) {
                case ARROW -> SystemCursor.Arrow;
                case HAND -> SystemCursor.Hand;
                case IBEAM -> SystemCursor.Ibeam;
                case MOVE -> SystemCursor.AllResize;
                case NOT_ALLOWED -> SystemCursor.NotAllowed;
            });
        }
    }
}
