/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.widgets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;

import com.badlogic.gdx.graphics.Texture;
import megamek.client.ui.widgets.ChangeListener.ChangeEvent;
import org.junit.jupiter.api.Test;

class SliderTest {
    private Slider slider() {
        Drawable track = new TextureRegionDrawable(new TextureRegion(mock(Texture.class)));
        track.setLeftWidth(3);
        track.setRightWidth(5);
        Drawable thumb = new TextureRegionDrawable(new TextureRegion(mock(Texture.class)));
        thumb.setMinWidth(13);
        thumb.setMinHeight(15);
        Slider slider = new Slider(-1.5f, 9.5f, 1, new Slider.SliderStyle(track, thumb));
        slider.setSize(108.5f, 26.5f);
        return slider;
    }

    @Test
    void dragReachesFractionalLimitsAndReportsTheFinalRelease() {
        Stage stage = StageTest.stage();
        Slider slider = slider();
        stage.addActor(slider);
        var changes = new ArrayList<Boolean>();
        slider.addListener(event -> event instanceof ChangeEvent && changes.add(slider.isDragging()));
        slider.setProgrammaticChangeEvents(false);
        slider.setValue(3.3f);
        assertEquals(3, slider.getValue());
        assertTrue(stage.touchDown(0, 14, 0, 0));
        assertEquals(-1.5f, slider.getValue());
        stage.touchDragged(140, 14, 0);
        assertEquals(9.5f, slider.getValue());
        stage.touchUp(140, 14, 0, 0);
        assertEquals(List.of(true, true, false), changes);
        assertFalse(slider.isDragging());
        assertEquals(9.5f, slider.getValue());
    }

    @Test
    void vetoRestoresTheValueAndCancellationNeverAppliesTheSentinelPosition() {
        Stage stage = StageTest.stage();
        Slider slider = slider();
        stage.addActor(slider);
        slider.addListener(event -> {
            if (event instanceof ChangeEvent && slider.getValue() > 6) {
                event.cancel();
            }
            return false;
        });
        assertTrue(stage.touchDown(52, 14, 0, 0));
        assertEquals(4, slider.getValue());
        stage.touchDragged(106, 14, 0);
        assertEquals(4, slider.getValue());
        stage.cancelTouchFocus();
        assertEquals(4, slider.getValue());
        assertFalse(slider.isDragging());
        slider.setDisabled(true);
        assertFalse(stage.touchDown(0, 14, 0, 0));
    }
}
