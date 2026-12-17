/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.gdx;

import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Container;
import megamek.client.ui.widgets.InputEvent;
import megamek.client.ui.widgets.InputListener;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Stage;
import megamek.client.ui.widgets.Value;
import megamek.client.ui.widgets.Widget;

/** Help text belongs to the control. Only a hovered control needs a measured body in its window's renderer. */
public final class UiTip extends InputListener {
    public interface Renderer {
        Widget tooltip(UiTip tip, Stage stage);
    }

    private static float delay = 2;
    private final Container<Widget> box = new Container<>();
    private boolean instant;
    private final Actor owner;
    private final UiTheme.TipStyle style;
    private String text = "", shown = "";

    UiTip(Actor owner, UiTheme.TipStyle style) {
        this.owner = owner;
        this.style = style;
        box.setBackground(style.background());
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

    public static void setDelay(float seconds) { delay = seconds; }
    public void setInstant(boolean value) { instant = value; }
    public Container<Widget> getContainer() { return box; }
    public Widget getActor() { return box.getActor(); }

    public void hide() {
        if (owner.getStage() != null) {
            owner.getStage().getTooltips().hide(box);
        }
    }

    @Override
    public boolean mouseMoved(InputEvent event, float x, float y) {
        event.getStage().getTooltips().move(box, event);
        return false;
    }

    @Override
    public boolean touchDown(InputEvent event, float x, float y, int pointer, int button) {
        hide();
        return false;
    }

    @Override
    public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
        if (pointer == -1 && !owner.isAscendantOf(toActor)) {
            hide();
        }
    }

    @Override
    public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
        if (pointer != -1 || fromActor != null && fromActor.isDescendantOf(owner)) { return; }
        String cut = UiKit.cutText(owner, event.getTarget());
        if (cut == null && text.isEmpty()) { return; }
        display(cut == null ? text : text.isEmpty() ? cut : cut + "\n" + text);
        prepare(event.getStage());
        event.getStage().getTooltips().request(owner, box, event, instant ? 0 : delay);
    }

    void prepare(Stage stage) {
        if (getActor() != null) { return; }
        if (stage.getBatch() instanceof Renderer renderer) {
            box.setActor(renderer.tooltip(this, stage));
            box.width(Value.PREF_WIDTH);
        } else {
            Label label = new Label(shown, style.label());
            label.setWrap(true);
            box.setActor(label);
            box.width(style.width());
            if (style.fit()) {
                box.width(new Value() {
                    private final GlyphLayout measure = new GlyphLayout();

                    @Override
                    public float get(Actor context) {
                        measure.setText(label.getStyle().font, label.getText());
                        return Math.min(style.width(), (float) Math.ceil(measure.width * label.getFontScaleX()));
                    }
                });
            }
        }
    }
}
