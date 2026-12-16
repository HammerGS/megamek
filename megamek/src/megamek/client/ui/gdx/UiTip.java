/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.actions.Actions;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Tooltip;
import com.badlogic.gdx.scenes.scene2d.ui.Value;
import com.badlogic.gdx.scenes.scene2d.ui.Widget;

/** Help text belongs to the control. Only a hovered control needs a measured body in its window's renderer. */
public final class UiTip extends Tooltip<Widget> {
    public interface Renderer {
        Widget tooltip(UiTip tip, Stage stage);
    }

    private final Actor owner;
    private final UiTheme.TipStyle style;
    private String text = "", shown = "";

    UiTip(Actor owner, UiTheme.TipStyle style) {
        super(null);
        this.owner = owner;
        this.style = style;
        getContainer().background(style.background());
        owner.addListener(this);
    }

    public void setText(CharSequence value) {
        String next = value == null ? "" : value.toString();
        if (next.equals(text)) { return; }
        text = next;
        display(text);
    }

    public String text() { return text; }
    public String shown() { return shown; }
    public UiTheme.TipStyle style() { return style; }

    private void display(String value) {
        if (value.equals(shown)) { return; }
        shown = value;
        if (getActor() instanceof Label label) { label.setText(value); }
        else if (getActor() != null) { getActor().invalidateHierarchy(); }
    }

    // The first mouse move or click can arrive before the stage dispatches enter during act().
    @Override
    public boolean mouseMoved(InputEvent event, float x, float y) {
        return getActor() != null && super.mouseMoved(event, x, y);
    }

    @Override
    public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
        return getActor() != null && super.touchDown(event, x, y, pointer, button);
    }

    @Override
    public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
        if (pointer != -1 || fromActor != null && fromActor.isDescendantOf(owner)) { return; }
        String cut = UiKit.cutText(owner, event.getTarget());
        if (cut == null && text.isEmpty()) { return; }
        display(cut == null ? text : text.isEmpty() ? cut : cut + "\n" + text);
        prepare(event.getStage());
        super.enter(event, x, y, pointer, fromActor);
    }

    void prepare(Stage stage) {
        if (getActor() != null) { return; }
        if (stage.getBatch() instanceof Renderer renderer) {
            setActor(renderer.tooltip(this, stage));
            getContainer().width(Value.prefWidth);
        } else {
            Label label = new Label(shown, style.label());
            label.setWrap(true);
            setActor(label);
            getContainer().width(style.width());
            if (style.fit()) {
                getContainer().width(new Value() {
                    private final GlyphLayout measure = new GlyphLayout();

                    @Override
                    public float get(Actor context) {
                        measure.setText(label.getStyle().font, label.getText());
                        return Math.min(style.width(), (float) Math.ceil(measure.width * label.getFontScaleX()));
                    }
                });
            }
        }
        getActor().addAction(Actions.forever(Actions.run(() -> {
            if (!owner.ascendantsVisible()) { hide(); }
        })));
    }
}
