/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.onChange;
import static megamek.client.ui.toolkit.UiKit.text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;

import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Drawable;
import megamek.client.ui.widgets.Label;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.TextButton;
import org.megamek.render.math.Color;

/**
 * The flight dock's Launch form (mock 7) in the dock's drawer: a box per bay and one for the docking collars, each
 * craft a row that ticks it for launch, with the control roll it makes when its door takes more than two; a bay's
 * meter fills with the craft it launches against its safe rate. Its foot goes back to the dock or plans the launch.
 */
final class GpuLaunchForm implements GpuMoreDrawer.Form {
    private static final float ROW = 30;
    private static final float GAP = 6;

    private final UiKit ui;
    private final BiConsumer<Map<Integer, List<Integer>>, Map<Integer, List<Integer>>> go;
    private final Table body = new Table();
    private final Table foot = new Table();
    private final UiButton goButton;
    private final TextButton.TextButtonStyle rowStyle;
    private final TextButton.TextButtonStyle overStyle;
    private final TextButton.TextButtonStyle goStyle;
    private final TextButton.TextButtonStyle riskyStyle;
    private final Set<Integer> chosen = new HashSet<>();
    private final Map<Integer, Row> rows = new HashMap<>();
    private final Map<Integer, BayView> bayViews = new HashMap<>();
    private final Label damage;
    private GpuFlightActions.Launching shown = GpuFlightActions.Launching.NONE;
    private String carrier = "";
    private List<Object> structure = List.of();

    /** One craft's row: its button, check box and roll chip. */
    private record Row(UiButton button, UiKit.Icon check, Label chip) { }

    /** One bay's box parts that follow the choice: its meter and the note under it. */
    private record BayView(GpuFlightMeter meter, Label note) { }

    /**
     * {@code back} closes the form; {@code go} plans the launch: the chosen unit ids by bay index, then by collar
     * index.
     */
    GpuLaunchForm(UiKit ui, Runnable back,
          BiConsumer<Map<Integer, List<Integer>>, Map<Integer, List<Integer>>> go) {
        this.ui = ui;
        this.go = go;
        body.top().left();
        body.setName("dock-launch-form");
        TextButton.TextButtonStyle hud = ui.skin.get("hud", TextButton.TextButtonStyle.class);
        rowStyle = new TextButton.TextButtonStyle(hud);
        rowStyle.up = ui.skin.getDrawable("row");
        rowStyle.over = ui.skin.getDrawable("row-over");
        rowStyle.checked = ui.skin.getDrawable("button-over");
        rowStyle.checkedOver = rowStyle.checked;
        rowStyle.fontColor = UiTheme.TEXT;
        rowStyle.checkedFontColor = Color.WHITE;
        rowStyle.checkedOverFontColor = Color.WHITE;
        overStyle = new TextButton.TextButtonStyle(rowStyle);
        overStyle.checked = ui.skin.newDrawable("button-auto", UiTheme.AMBER);
        overStyle.checkedOver = overStyle.checked;
        goStyle = ui.skin.get("hud-main", TextButton.TextButtonStyle.class);
        riskyStyle = new TextButton.TextButtonStyle(goStyle);
        riskyStyle.up = ui.skin.newDrawable("button-main", UiTheme.AMBER);
        riskyStyle.over = ui.skin.newDrawable("button-main-over", UiTheme.AMBER);
        riskyStyle.down = riskyStyle.over;
        damage = ui.label("", "hud-sub", 11, UiTheme.CORAL);
        damage.setEllipsis(true);
        damage.setName("dock-launch-damage");

        UiButton backButton = ui.button("hud", null, text("GpuBoard.hud.flight.launch.back"), null);
        backButton.setName("dock-launch-back");
        onChange(backButton, back);
        goButton = ui.button("hud-main", null, "", null);
        goButton.setName("dock-launch-go");
        goButton.getLabel().setEllipsis(true);
        goButton.getCell(goButton.getLabel()).minWidth(0);
        onChange(goButton, this::launch);
        foot.add(backButton).width(90).height(38);
        foot.add(goButton).growX().minWidth(0).height(38).padLeft(GAP);
    }

    /** Opens on {@code launching} of {@code carrier}: the craft its path launches ticked, or none. */
    void open(GpuFlightActions.Launching launching, String carrier) {
        chosen.clear();
        for (GpuFlightActions.Bay bay : all(launching)) {
            for (GpuFlightActions.Craft craft : bay.craft()) {
                if (craft.planned()) {
                    chosen.add(craft.id());
                }
            }
        }
        show(launching, carrier);
    }

    /** One frame's launching: new bays or craft rebuild the boxes; the choice keeps to the craft still aboard. */
    void show(GpuFlightActions.Launching launching, String carrier) {
        this.carrier = carrier;
        shown = launching;
        List<Object> wanted = new ArrayList<>();
        for (GpuFlightActions.Bay bay : all(launching)) {
            wanted.add(List.of(bay.index(), bay.number(), bay.smallCraft(), bay.doors(), bay.safe(),
                  bay.craft().stream().map(GpuFlightActions.Craft::id).toList()));
        }
        wanted.add(launching.damages());
        if (!wanted.equals(structure)) {
            structure = wanted;
            chosen.retainAll(all(launching).stream().filter(GpuFlightActions.Bay::able)
                  .flatMap(bay -> bay.craft().stream()).map(GpuFlightActions.Craft::id).toList());
            rebuild();
        }
        refresh();
    }

    String title() {
        return text("GpuBoard.hud.flight.launch.title", carrier);
    }

    @Override
    public String lead() {
        return text("GpuBoard.hud.flight.launch.lead", shown.velocity(), carrier);
    }

    @Override
    public Actor body() {
        return body;
    }

    @Override
    public Actor foot() {
        return foot;
    }

    /** The craft ticked for launch. */
    int chosen() {
        return chosen.size();
    }

    private static List<GpuFlightActions.Bay> all(GpuFlightActions.Launching launching) {
        List<GpuFlightActions.Bay> all = new ArrayList<>(launching.bays());
        all.addAll(launching.collars());
        return all;
    }

    private void rebuild() {
        body.clearChildren();
        rows.clear();
        bayViews.clear();
        boolean first = true;
        for (GpuFlightActions.Bay bay : shown.bays()) {
            body.add(box(bay, false)).growX().minWidth(0).padTop(first ? 0 : GAP + 2).row();
            first = false;
        }
        for (GpuFlightActions.Bay collar : shown.collars()) {
            body.add(box(collar, true)).growX().minWidth(0).padTop(first ? 0 : GAP + 2).row();
            first = false;
        }
        if (shown.damages()) {
            damage.setText(text("GpuBoard.hud.flight.launch.damages"));
            body.add(damage).growX().minWidth(0).left().padTop(GAP + 2).padLeft(2).row();
        }
    }

    /** A bay's or collar's box: its head, its craft two to a row, and a bay's rate meter. */
    private Table box(GpuFlightActions.Bay bay, boolean collar) {
        Table box = new Table();
        box.setBackground(ui.skin.getDrawable("row"));
        box.pad(7, 9, 9, 9);
        box.setName("dock-launch-bay-" + (collar ? "c" : "b") + bay.number());
        Table head = new Table();
        String kind = collar ? "GpuBoard.hud.flight.launch.collar"
              : bay.smallCraft() ? "GpuBoard.hud.flight.launch.smallCraft" : "GpuBoard.hud.flight.launch.fighters";
        Label name = ui.label(UiTheme.upper(text(kind, bay.number())), "hud-caption", 10, Color.WHITE);
        head.add(name).left();
        if (!collar) {
            Label doors = ui.label(text("GpuBoard.hud.flight.launch.doors", bay.doors()), "hud-sub", 10.5f,
                  UiTheme.MUTED);
            head.add(doors).left().padLeft(8);
        }
        head.add().expandX();
        Label right = bay.able()
              ? ui.label(collar ? "" : text("GpuBoard.hud.flight.launch.safe", bay.safe()), "hud-sub", 10.5f,
              UiTheme.MUTED)
              : ui.label(text("GpuBoard.hud.flight.launch.cantLaunch"), "hud-sub", 10.5f, UiTheme.CORAL);
        head.add(right).right();
        box.add(head).growX().minWidth(0).colspan(2).padBottom(GAP).row();
        List<GpuFlightActions.Craft> craft = bay.craft();
        for (int i = 0; i < craft.size(); i++) {
            Row row = row(craft.get(i), bay.able());
            rows.put(craft.get(i).id(), row);
            box.add(row.button()).growX().uniformX().minWidth(0).height(ROW)
                  .padLeft(i % 2 == 0 ? 0 : GAP).padTop(i < 2 ? 0 : GAP);
            if (i % 2 == 1) {
                box.row();
            }
        }
        if (craft.size() % 2 == 1) {
            box.add().growX().uniformX().padLeft(GAP);
            box.row();
        }
        if (!collar && bay.able()) {
            GpuFlightMeter meter = new GpuFlightMeter(ui, GpuFlightMeter.Kind.THRUST,
                  "dock-launch-meter-" + bay.number());
            Label note = ui.label("", "hud-sub", 10.5f, UiTheme.MUTED);
            note.setName("dock-launch-risk-" + bay.number());
            note.setEllipsis(true);
            bayViews.put(bay.number(), new BayView(meter, note));
            box.add(meter).growX().colspan(2).height(6).padTop(GAP + 3).row();
            box.add(note).growX().minWidth(0).colspan(2).left().padTop(4).row();
        }
        if (!bay.able()) {
            box.getColor().a = .5f;
        }
        return box;
    }

    private Row row(GpuFlightActions.Craft craft, boolean able) {
        UiButton button = ui.button("hud", "checkbox-off", craft.name(), null);
        button.setName("dock-launch-craft-" + craft.id());
        style(button, rowStyle);
        button.setText(craft.name());
        button.pad(0, 8, 0, 8);
        button.left();
        button.getLabel().setEllipsis(true);
        button.getLabel().setAlignment(Align.left);
        button.getCell(button.getLabel()).growX().minWidth(0).padLeft(7);
        UiKit.Icon check = (UiKit.Icon) button.icons.getFirst();
        button.getCell(check).minWidth(check.getPrefWidth());
        Label chip = ui.label("", "hud-caption", 9.5f, UiTheme.AMBER);
        button.add(chip).right().padLeft(6);
        button.setDisabled(!able);
        int id = craft.id();
        onChange(button, () -> {
            if (!chosen.remove(id)) {
                chosen.add(id);
            }
            refresh();
        });
        return new Row(button, check, chip);
    }

    /** A craft row's style, its name in the medium face a new style would reset. */
    private static void style(UiButton button, TextButton.TextButtonStyle style) {
        button.setStyle(style);
        UiKit.size(button.getLabel(), "hud-medium", 12);
    }

    /** Ticks, roll chips, meters and the go button for the choice. */
    private void refresh() {
        int launching = 0;
        int rolls = 0;
        for (GpuFlightActions.Bay bay : all(shown)) {
            boolean collar = shown.collars().contains(bay);
            List<GpuFlightActions.Craft> going = bay.craft().stream().filter(c -> chosen.contains(c.id())).toList();
            int[] modifiers = collar ? new int[going.size()] : bay.modifiers(going.size());
            Map<Integer, Integer> modifier = new HashMap<>();
            for (int i = 0; i < going.size(); i++) {
                modifier.put(going.get(i).id(), modifiers[i]);
            }
            for (GpuFlightActions.Craft craft : bay.craft()) {
                Row row = rows.get(craft.id());
                if (row == null) {
                    continue;
                }
                boolean on = chosen.contains(craft.id());
                int extra = modifier.getOrDefault(craft.id(), 0);
                row.button().pressed(on);
                TextButton.TextButtonStyle style = on && (extra > 0) ? overStyle : rowStyle;
                if (row.button().getStyle() != style) {
                    style(row.button(), style);
                }
                Drawable box = ui.skin.getDrawable(on ? "icon-checkbox-on" : "icon-checkbox-off");
                row.check().setDrawable(box);
                Color tint = !on ? UiTheme.MUTED : extra > 0 ? UiTheme.AMBER : UiTheme.MINT;
                row.button().iconColors.put(row.check(), tint);
                if (on && (extra > 0)) {
                    GpuFlight.Roll roll = craft.roll(extra);
                    row.chip().setText(UiTheme.upper(text("GpuBoard.hud.flight.launch.roll", roll.label(),
                          roll.odds())));
                    rolls++;
                } else {
                    row.chip().setText("");
                }
            }
            launching += going.size();
            BayView view = bayViews.get(bay.number());
            if ((view != null) && !collar) {
                view.meter().set(going.size(), bay.safe(), Math.max(bay.craft().size(), bay.safe()));
                long rolling = going.stream().filter(c -> modifier.getOrDefault(c.id(), 0) > 0).count();
                view.note().setText(rolling > 0
                      ? text("GpuBoard.hud.flight.launch.meterRolls", going.size(), bay.safe(), rolling)
                      : text("GpuBoard.hud.flight.launch.meter", going.size(), bay.safe()));
                view.note().setColor(rolling > 0 ? UiTheme.AMBER : UiTheme.MUTED);
            }
        }
        boolean armed = shown.planned() > 0;
        if (launching == 0) {
            goButton.setText(UiTheme.upper(text(armed ? "GpuBoard.hud.flight.launch.cancel"
                  : "GpuBoard.hud.flight.launch.pick")));
            goButton.setDisabled(!armed);
        } else {
            goButton.setText(UiTheme.upper(rolls > 0
                  ? text("GpuBoard.hud.flight.launch.goRolls", launching, rolls)
                  : text("GpuBoard.hud.flight.launch.go", launching)));
            goButton.setDisabled(false);
        }
        TextButton.TextButtonStyle style = (launching > 0) && ((rolls > 0) || shown.damages()) ? riskyStyle : goStyle;
        if (goButton.getStyle() != style) {
            goButton.setStyle(style);
        }
    }

    /** Plans the ticked craft by the index their bay or collar has on the server, in each bay's order. */
    private void launch() {
        Map<Integer, List<Integer>> bays = new TreeMap<>();
        Map<Integer, List<Integer>> collars = new TreeMap<>();
        for (GpuFlightActions.Bay bay : all(shown)) {
            List<Integer> going = bay.craft().stream().map(GpuFlightActions.Craft::id).filter(chosen::contains)
                  .toList();
            if (bay.able() && !going.isEmpty()) {
                (shown.collars().contains(bay) ? collars : bays).merge(bay.index(), going, (a, b) -> {
                    List<Integer> both = new ArrayList<>(a);
                    both.addAll(b);
                    return both;
                });
            }
        }
        go.accept(bays, collars);
    }
}
