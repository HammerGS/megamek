/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.gdx.UiKit.onChange;
import static megamek.client.ui.gdx.UiKit.text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextButton;
import com.badlogic.gdx.utils.Align;
import jakarta.annotation.Nullable;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiTheme;
import megamek.common.equipment.MiscMounted;

/**
 * The ground dock's Lay mine form (mock 8, panel 6) in the dock's drawer, in place of MegaMek's mine and setting
 * dialogs: a row per mine the unit carries with what it does and how many are left, a vibrabomb's or EMP mine's
 * tonnage on a stepper. Its foot goes back to the dock or plans the chosen mine where the route ends; on the mine the
 * plan already lays, as it is set, it takes the mine back.
 */
final class GpuMineForm implements GpuMoreDrawer.Form {
    private static final float ROW = 46;
    private static final float GAP = 6;

    private final UiKit ui;
    private final BiConsumer<Integer, Integer> lay;
    private final Runnable cancel;
    private final Table body = new Table();
    private final Table foot = new Table();
    private final UiButton goButton;
    private final TextButton.TextButtonStyle rowStyle;
    private final Map<Integer, Row> rows = new HashMap<>();
    private final Map<Integer, Integer> settings = new HashMap<>();
    private List<GpuGroundActions.Mine> mines = List.of();
    private @Nullable String why;
    private String unit = "";
    private String hex = "";
    private int chosen = -1;
    private List<Object> structure = List.of();

    /** One mine's row: its button, its setting's read-out and stepper (null for a mine without one). */
    private record Row(UiButton button, @Nullable Label setting, @Nullable UiButton less, @Nullable UiButton more) { }

    /**
     * {@code back} closes the form; {@code lay} plans a mine: its equipment index, then its setting; {@code cancel}
     * takes the planned mine back.
     */
    GpuMineForm(UiKit ui, Runnable back, BiConsumer<Integer, Integer> lay, Runnable cancel) {
        this.ui = ui;
        this.lay = lay;
        this.cancel = cancel;
        body.top().left();
        body.setName("dock-mine-form");
        TextButton.TextButtonStyle hud = ui.skin.get("hud", TextButton.TextButtonStyle.class);
        rowStyle = new TextButton.TextButtonStyle(hud);
        rowStyle.up = ui.skin.getDrawable("row");
        rowStyle.over = ui.skin.getDrawable("row-over");
        rowStyle.checked = ui.skin.getDrawable("button-over");
        rowStyle.checkedOver = rowStyle.checked;
        rowStyle.fontColor = UiTheme.TEXT;
        rowStyle.checkedFontColor = Color.WHITE;
        rowStyle.checkedOverFontColor = Color.WHITE;
        UiButton backButton = ui.button("hud", null, text("GpuBoard.hud.flight.launch.back"), null);
        backButton.setName("dock-mine-back");
        onChange(backButton, back);
        goButton = ui.button("hud-main", null, "", null);
        goButton.setName("dock-mine-go");
        goButton.getLabel().setEllipsis(true);
        goButton.getCell(goButton.getLabel()).minWidth(0);
        onChange(goButton, this::go);
        foot.add(backButton).width(90).height(38);
        foot.add(goButton).growX().minWidth(0).height(38).padLeft(GAP);
    }

    /** Opens on {@code actions} of {@code unit}: the mine the plan lays chosen, else the first one left. */
    void open(GpuGroundActions actions, String unit, String hex) {
        settings.clear();
        GpuGroundActions.Mine laying = actions.laying();
        chosen = (laying != null) ? laying.index() : actions.mines().stream().filter(GpuMineForm::able)
              .mapToInt(GpuGroundActions.Mine::index).findFirst().orElse(-1);
        show(actions, unit, hex);
    }

    /** One frame's mines: new mines or counts rebuild the rows; the choice keeps to a mine still left. */
    void show(GpuGroundActions actions, String unit, String hex) {
        this.unit = unit;
        this.hex = hex;
        mines = actions.mines();
        why = actions.mineWhy();
        for (GpuGroundActions.Mine mine : mines) {
            settings.putIfAbsent(mine.index(), mine.setting());
        }
        List<Object> wanted = new ArrayList<>();
        for (GpuGroundActions.Mine mine : mines) {
            wanted.add(List.of(mine.index(), mine.type(), mine.left()));
        }
        if (!wanted.equals(structure)) {
            structure = wanted;
            if (mines.stream().noneMatch(mine -> (mine.index() == chosen) && (able(mine) || mine.planned()))) {
                chosen = mines.stream().filter(GpuMineForm::able).mapToInt(GpuGroundActions.Mine::index).findFirst()
                      .orElse(-1);
            }
            rebuild();
        }
        refresh();
    }

    String title() {
        return text("GpuBoard.hud.ground.mine.title", unit);
    }

    @Override
    public String lead() {
        return text("GpuBoard.hud.ground.mine.lead", hex);
    }

    @Override
    public Actor body() {
        return body;
    }

    @Override
    public Actor foot() {
        return foot;
    }

    /** Whether MegaMek can lay the mine: one is left and its type lays a minefield. */
    private static boolean able(GpuGroundActions.Mine mine) {
        return (mine.left() > 0) && (mine.type() != MiscMounted.MINE_COMMAND_DETONATED);
    }

    private void rebuild() {
        body.clearChildren();
        rows.clear();
        boolean first = true;
        for (GpuGroundActions.Mine mine : mines) {
            Row row = row(mine);
            rows.put(mine.index(), row);
            body.add(row.button()).growX().minWidth(0).height(ROW).padTop(first ? 0 : GAP).row();
            first = false;
        }
    }

    private Row row(GpuGroundActions.Mine mine) {
        boolean able = able(mine);
        UiButton button = ui.button("hud", null, "", null);
        button.setName("dock-mine-" + mine.index());
        button.setStyle(rowStyle);
        button.clearChildren();
        button.pad(0, 10, 0, 10);
        String icon = switch (mine.type()) {
            case MiscMounted.MINE_VIBRABOMB -> "vibrabomb";
            case MiscMounted.MINE_EMP -> "emp";
            case MiscMounted.MINE_INFERNO -> "flame";
            default -> "mine";
        };
        UiKit.Icon glyph = ui.icon(icon, 18, Color.WHITE);
        button.icons.add(glyph);
        button.add(glyph).padRight(10);
        Table lines = new Table();
        Label name = ui.label(UiTheme.upper(mine.name()), "hud-caption", 11, Color.WHITE);
        name.setEllipsis(true);
        String detail = !able ? text(mine.left() > 0 ? "GpuBoard.hud.ground.mine.notLaid"
              : "GpuBoard.hud.ground.mine.none") : text("GpuBoard.hud.ground.mine.does" + mine.type());
        Label sub = ui.label(detail, "hud-sub", 10.5f, UiTheme.MUTED);
        sub.setEllipsis(true);
        lines.add(name).growX().minWidth(0).left().row();
        lines.add(sub).growX().minWidth(0).left().padTop(2);
        button.add(lines).growX().minWidth(0);
        Label setting = null;
        UiButton less = null;
        UiButton more = null;
        if (mine.set() && able) {
            less = stepper("\u2212", mine.index(), -GpuGroundActions.SETTING_STEP);
            setting = ui.label("", "hud-medium", 12, Color.WHITE);
            setting.setAlignment(Align.center);
            more = stepper("+", mine.index(), GpuGroundActions.SETTING_STEP);
            button.add(less).size(26, 26).padLeft(8);
            button.add(setting).width(52);
            button.add(more).size(26, 26);
        }
        Label left = ui.label(able ? text("GpuBoard.hud.ground.mine.left", mine.left()) : "", "hud-sub", 10.5f,
              UiTheme.MUTED);
        button.add(left).right().padLeft(12);
        button.setDisabled(!able && !mine.planned());
        if (!able && !mine.planned()) {
            button.getColor().a = .5f;
        }
        int index = mine.index();
        onChange(button, () -> {
            chosen = index;
            refresh();
        });
        return new Row(button, setting, less, more);
    }

    private UiButton stepper(String sign, int index, int step) {
        UiButton button = ui.button("hud-mini", null, sign, null);
        button.setName("dock-mine-" + index + (step < 0 ? "-less" : "-more"));
        onChange(button, () -> {
            int setting = settings.getOrDefault(index, GpuGroundActions.LEAST_SETTING) + step;
            settings.put(index, Math.clamp(setting, GpuGroundActions.LEAST_SETTING, GpuGroundActions.MOST_SETTING));
            chosen = index;
            refresh();
        });
        return button;
    }

    /** The rows' choice and settings, and the go button for them. */
    private void refresh() {
        GpuGroundActions.Mine pick = null;
        for (GpuGroundActions.Mine mine : mines) {
            Row row = rows.get(mine.index());
            if (row == null) {
                continue;
            }
            row.button().pressed(mine.index() == chosen);
            if (mine.index() == chosen) {
                pick = mine;
            }
            if (row.setting() != null) {
                int setting = settings.getOrDefault(mine.index(), mine.setting());
                row.setting().setText(text("GpuBoard.hud.ground.mine.tons", setting));
                row.less().setDisabled(setting <= GpuGroundActions.LEAST_SETTING);
                row.more().setDisabled(setting >= GpuGroundActions.MOST_SETTING);
            }
        }
        if (pick == null) {
            goButton.setText(UiTheme.upper(text("GpuBoard.hud.ground.mine.pick")));
            goButton.setDisabled(true);
        } else if (pick.planned() && (!pick.set() || (settings.getOrDefault(pick.index(), pick.setting())
              == pick.setting()))) {
            goButton.setText(UiTheme.upper(text("GpuBoard.hud.ground.mine.cancel")));
            goButton.setDisabled(false);
        } else if ((why != null) && mines.stream().noneMatch(GpuGroundActions.Mine::planned)) {
            goButton.setText(UiTheme.upper(why));
            goButton.setDisabled(true);
        } else {
            goButton.setText(UiTheme.upper(pick.set() ? text("GpuBoard.hud.ground.mine.laySet", pick.name(),
                  settings.getOrDefault(pick.index(), pick.setting())) : text("GpuBoard.hud.ground.mine.lay",
                  pick.name())));
            goButton.setDisabled(!able(pick));
        }
    }

    /**
     * A click on the hex the mine goes in: lays the chosen mine when the button would lay it. Returns whether the
     * chosen mine is now planned there.
     */
    boolean layHere() {
        GpuGroundActions.Mine pick = mines.stream().filter(mine -> mine.index() == chosen).findFirst().orElse(null);
        if (pick == null) {
            return false;
        }
        int setting = settings.getOrDefault(pick.index(), pick.setting());
        if (pick.planned() && (!pick.set() || (setting == pick.setting()))) {
            return true;
        }
        if (goButton.isDisabled()) {
            return false;
        }
        lay.accept(pick.index(), setting);
        return true;
    }

    private void go() {
        GpuGroundActions.Mine pick = mines.stream().filter(mine -> mine.index() == chosen).findFirst().orElse(null);
        if (pick == null) {
            return;
        }
        int setting = settings.getOrDefault(pick.index(), pick.setting());
        if (pick.planned() && (!pick.set() || (setting == pick.setting()))) {
            cancel.run();
        } else {
            lay.accept(pick.index(), setting);
        }
    }
}
