/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Disposable;
import org.junit.jupiter.api.Test;

class SkinTest {
    @Test
    void namesAreLocalToATypeAndAliasesShareOwnership() {
        Skin skin = new Skin();
        Disposable resource = mock(Disposable.class);
        skin.add("default", resource, Disposable.class);
        skin.add("alias", resource, Disposable.class);
        skin.add("default", "caption");
        assertSame(resource, skin.get(Disposable.class));
        assertEquals("caption", skin.get(String.class));
        assertThrows(IllegalArgumentException.class, () -> skin.get("alias", String.class));
        skin.dispose();
        skin.dispose();
        verify(resource).dispose();
        assertFalse(skin.has("alias", Disposable.class));
    }

    @Test
    void tintAndInsetsAreLocalToTheVariantAndBatchStateIsRestored() {
        Skin skin = new Skin();
        TextureRegion region = new TextureRegion();
        skin.add("icon", region);
        Drawable base = skin.getDrawable("icon");
        base.setMinWidth(12);
        base.setLeftWidth(1);
        Color tint = new Color(1, .5f, 0, .5f);
        Drawable variant = skin.newDrawable("icon", tint);
        tint.set(Color.WHITE);
        variant.setLeftWidth(3);
        assertEquals(12, variant.getMinWidth());
        assertEquals(1, base.getLeftWidth());
        assertSame(base, skin.getDrawable("icon"));
        Batch batch = mock(Batch.class);
        when(batch.getColor()).thenReturn(new Color(.5f, .5f, .5f, .5f));
        when(batch.getPackedColor()).thenReturn(42f);
        variant.draw(batch, 1, 2, 3, 4);
        verify(batch).setColor(.5f, .25f, 0, .25f);
        verify(batch).draw(region, 1, 2, 3, 4);
        verify(batch).setPackedColor(42f);
    }
}
