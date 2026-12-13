/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.child;
import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.children;
import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.value;
import static megamek.client.ui.gdx.UiKit.text;
import static megamek.client.ui.widget.SkinXMLHandler.BACKGROUND_IMAGE;
import static megamek.client.ui.widget.SkinXMLHandler.BL_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.BORDER;
import static megamek.client.ui.widget.SkinXMLHandler.BR_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.EDGE_ICON;
import static megamek.client.ui.widget.SkinXMLHandler.FONT_COLOR;
import static megamek.client.ui.widget.SkinXMLHandler.ICON;
import static megamek.client.ui.widget.SkinXMLHandler.NO_BORDER;
import static megamek.client.ui.widget.SkinXMLHandler.PLAIN;
import static megamek.client.ui.widget.SkinXMLHandler.TILED;
import static megamek.client.ui.widget.SkinXMLHandler.TILE_BACKGROUND;
import static megamek.client.ui.widget.SkinXMLHandler.TL_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.TR_CORNER;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.Label;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.gdx.UiButton;
import megamek.client.ui.gdx.UiChoice;
import megamek.client.ui.gdx.UiColorPicker;
import megamek.client.ui.gdx.UiDialog;
import megamek.client.ui.gdx.UiFileDialog;
import megamek.client.ui.gdx.UiKit;
import megamek.client.ui.gdx.UiSelect;
import megamek.client.ui.gdx.UiTextField;
import megamek.client.ui.widget.SkinSpecification;
import megamek.client.ui.widget.SkinSpecification.UIComponents;
import megamek.client.ui.widget.SkinXMLHandler;
import megamek.client.ui.widget.UnitDisplaySkinSpecification;
import megamek.common.Configuration;
import megamek.common.preference.PreferenceManager;
import megamek.common.util.fileUtils.MegaMekFile;
import org.w3c.dom.Element;

/** Edits the suite's XML widget skins in a start-screen card. */
final class StartSkinEditor {
    private static final UiFileDialog.Filter XML = new UiFileDialog.Filter("XML", "xml");
    private static final UiFileDialog.Filter IMAGES = new UiFileDialog.Filter("PNG, GIF, JPG, BMP",
          "png", "gif", "jpg", "jpeg", "bmp");

    private final UiKit kit;
    private final Stage stage;
    private final boolean motion;
    private final LobbyNativeDialogs dialogs;
    private final UiDialog dialog;
    private final UiFileDialog files;
    private final Table body;
    private UiDialog popup;
    private SkinDocument skin;
    private UIComponents selected = UIComponents.DefaultUIElement;

    StartSkinEditor(UiKit kit, Stage stage, boolean motion, LobbyNativeDialogs dialogs) {
        this.kit = kit;
        this.stage = stage;
        this.motion = motion;
        this.dialogs = dialogs;
        files = new UiFileDialog(kit);
        dialog = new UiDialog(kit, text("SkinEditor.SkinEditorDialog.Title"), () -> discard(this::close))
              .width("dialog.xl");
        body = dialog.body();
        body.defaults().left().growX().minWidth(0).padBottom(8);
        dialog.primary(text("SkinEditor.SaveSkinButton"), this::save).setName("skin-save");
        dialog.cancelButton(text("Close")).setName("skin-close");
        dialog.tool(text("SkinEditor.ResetSkinButton"), () -> discard(() -> load(skin.path()))).setName("skin-reset");
    }

    void open() {
        String configured = GUIPreferences.getInstance().getSkinFile();
        MegaMekFile chosen = new MegaMekFile(configured);
        if (!chosen.isFile()) {
            chosen = new MegaMekFile(Configuration.skinsDir(), configured);
        }
        Path fallback = Configuration.skinsDir().toPath().resolve("defaultSkin.xml");
        load(chosen.isFile() ? chosen.getFile().toPath() : fallback);
    }

    void load(Path path) {
        try {
            skin = SkinDocument.read(path);
            if (!skin.components().contains(selected)) {
                selected = UIComponents.DefaultUIElement;
            }
            fill();
            if (!dialog.isOpen()) {
                dialog.show(stage, motion);
            }
        } catch (IOException failure) {
            if (skin == null) {
                Path fallback = Configuration.skinsDir().toPath().resolve("defaultSkin.xml");
                if (!fallback.toAbsolutePath().normalize().equals(path.toAbsolutePath().normalize())) {
                    load(fallback);
                }
            }
            dialogs.message(text("CommonSettingsDialog.skinFileFail.title"), failure.getMessage());
        }
    }

    boolean requestClose() {
        if (!dialog.isOpen()) {
            return false;
        }
        if (popup == null && !files.isOpen() && !dialogs.isOpen()) {
            discard(this::close);
        }
        return true;
    }

    void close() {
        files.close();
        if (popup != null) {
            closePopup();
        }
        dialog.close();
    }

    private void discard(Runnable action) {
        if (skin.dirty()) {
            dialogs.confirm(text("FileDialog.discard"), text("SkinEditor.discard", skin.path().getFileName()), action);
        } else {
            action.run();
        }
    }

    private void choose(UiFileDialog.Options options, Consumer<Path> accept) {
        files.show(stage, options, path -> {
            if (path != null) {
                accept.accept(path);
            }
        });
    }

    private void save() {
        String user = PreferenceManager.getClientPreferences().getUserDir();
        Path folder = !user.isBlank() && Files.isDirectory(Path.of(user)) ? Path.of(user) : skin.path().getParent();
        choose(new UiFileDialog.Options(text("SkinEditor.SaveSkinButton"), UiFileDialog.Mode.SAVE, "skin-save",
              folder, skin.path().getFileName().toString(), XML), path -> {
            try {
                skin.save(path);
                fill();
            } catch (IOException failure) {
                dialogs.message(text("FileDialog.errorTitle"), failure.getMessage());
            }
        });
    }

    private UiButton button(String name, String label, Runnable action) {
        UiButton button = kit.button("button-quiet-compact", null, label, null);
        button.setName("skin-" + name);
        UiKit.onChange(button, action);
        return button;
    }

    private UiChoice check(String name, String label, boolean checked, Consumer<Boolean> update) {
        UiChoice box = kit.check(text(label), checked);
        box.setName("skin-" + name);
        UiKit.onChange(box, () -> update.accept(box.isChecked()));
        return box;
    }

    private void section(String label) {
        body.add(kit.roleTypeLabel("overline", text(label), "text.secondary")).padTop(12).row();
    }

    private void fill() {
        body.clearChildren();
        Table header = new Table();
        Label path = kit.typeLabel(skin.path().toString(), "small", "text.secondary");
        path.setEllipsis(true);
        header.add(path).growX().minWidth(0).left();
        header.add(button("open", text("FileDialog.open"), () ->
              choose(new UiFileDialog.Options(text("SkinEditor.SkinEditorDialog.Title"), UiFileDialog.Mode.OPEN,
                    "skin-open", skin.path().getParent(), "", XML), file -> discard(() -> load(file)))));
        body.add(header).row();

        List<UIComponents> current = skin.components();
        UiSelect component = kit.tokenSelect(false, current.stream().map(UIComponents::getName).toArray(String[]::new));
        component.setName("skin-component");
        component.select(current.indexOf(selected));
        UiKit.onChange(component, () -> {
            selected = current.get(component.getSelectedIndex());
            fill();
        });
        Table controls = new Table();
        controls.add(component).growX().minWidth(0).padRight(8);
        UiButton add = button("add", text("SkinEditor.AddCompButton"), this::addComponent);
        add.setDisabled(current.size() == UIComponents.values().length);
        controls.add(add);
        UiButton remove = button("remove", text("SkinEditor.RemoveCompButton"), () -> {
            skin.remove(selected);
            selected = UIComponents.DefaultUIElement;
            fill();
        });
        remove.setDisabled(SkinDocument.REQUIRED.contains(selected));
        controls.add(remove);
        body.add(controls).row();

        Element spec = skin.component(selected);
        if (selected == UIComponents.UnitDisplay) {
            unitDisplay(spec);
        } else {
            widget(spec);
        }
        dialog.card().invalidateHierarchy();
    }

    private void addComponent() {
        List<UIComponents> available = Arrays.stream(UIComponents.values())
              .filter(component -> !skin.components().contains(component)).toList();
        UiSelect choose = kit.tokenSelect(false, available.stream().map(UIComponents::getName).toArray(String[]::new));
        choose.setName("skin-add-select");
        popup = new UiDialog(kit, text("SkinEditor.AddCompTitle"), this::closePopup).width("dialog.sm");
        popup.body().add(choose).growX().minWidth(0);
        popup.primary(text("SkinEditor.Add"), () -> {
            selected = available.get(choose.getSelectedIndex());
            skin.add(selected);
            closePopup();
            fill();
        }).setName("skin-add-ok");
        popup.cancelButton(text("Cancel"));
        popup.show(stage, motion);
    }

    private void closePopup() {
        popup.close();
        popup = null;
    }

    private void widget(Element spec) {
        boolean plain = child(spec, PLAIN) != null;
        boolean borders = child(spec, BORDER) != null && !Boolean.parseBoolean(value(spec, NO_BORDER, "false"));
        Table flags = new Table();
        flags.left();
        flags.add(check("plain", "SkinEditor.EnablePlain", plain, enabled -> {
            skin.plain(spec, enabled);
            fill();
        })).padRight(16);
        UiChoice borderToggle = check("borders", "SkinEditor.EnableBorders", borders, enabled -> {
            skin.borders(spec, enabled);
            fill();
        });
        borderToggle.setDisabled(plain);
        flags.add(borderToggle);
        body.add(flags).row();
        if (plain) {
            return;
        }

        section("SkinEditor.Background");
        Table backgrounds = new Table();
        backgrounds.left();
        backgrounds.add(check("tile", "SkinEditor.Tiled", Boolean.parseBoolean(value(spec, TILE_BACKGROUND, "true")),
              enabled -> skin.set(spec, TILE_BACKGROUND, Boolean.toString(enabled)))).expandX().left();
        backgrounds.add(button("background-add", text("SkinEditor.Add"), () -> {
            skin.append(spec, BACKGROUND_IMAGE, "");
            fill();
        }));
        body.add(backgrounds).row();
        int index = 0;
        for (Element image : children(spec, BACKGROUND_IMAGE)) {
            Table row = image("background-" + index++, image.getTextContent(), path -> skin.set(image, path));
            row.add(removeImage(image));
            body.add(row).row();
        }
        colors(spec);
        if (borders) {
            Element border = child(spec, BORDER);
            section("SkinEditor.Borders");
            display(border, "TLC", TL_CORNER, "");
            display(border, "TRC", TR_CORNER, "");
            display(border, "BLC", BL_CORNER, "");
            display(border, "BRC", BR_CORNER, "");
            edge(border, "top", "SkinEditor.TopEdge");
            edge(border, "bottom", "SkinEditor.BottomEdge");
            edge(border, "left", "SkinEditor.LeftEdge");
            edge(border, "right", "SkinEditor.RightEdge");
        }
    }

    private UiButton removeImage(Element element) {
        return button("remove-image", text("SkinEditor.RemoveButton"), () -> {
            skin.remove(element);
            fill();
        });
    }

    private void edge(Element border, String side, String label) {
        Table header = new Table();
        header.add(kit.typeLabel(text(label), "body.strong", "text.primary")).left().expandX();
        header.add(button(side + "-add", text("SkinEditor.Add"), () -> {
            skin.addIcon(border, side);
            fill();
        }));
        body.add(header).row();
        Element edge = SkinDocument.edge(border, side);
        if (edge == null) {
            return;
        }
        List<Element> icons = children(edge, EDGE_ICON);
        int index = 0;
        for (Element icon : icons) {
            String id = side + "-" + index++;
            Table row = image(id, value(icon, ICON, ""), path -> skin.set(icon, ICON, path));
            row.add(check(id + "-tile", "SkinEditor.Tiled", Boolean.parseBoolean(value(icon, TILED, "true")),
                  enabled -> skin.set(icon, TILED, Boolean.toString(enabled)))).padLeft(8);
            UiButton remove = removeImage(icon);
            remove.setDisabled(icons.size() == 1);
            row.add(remove);
            body.add(row).row();
        }
    }

    private void colors(Element spec) {
        List<Element> colors = children(spec, FONT_COLOR);
        Table row = new Table();
        row.left();
        row.add(kit.typeLabel(text("SkinEditor.Color"), "body.strong", "text.primary")).padRight(12);
        int index = 0;
        for (Element color : colors) {
            int rgb;
            try {
                rgb = Integer.decode(color.getTextContent()) & 0xFFFFFF;
            } catch (NumberFormatException invalid) {
                rgb = 0;
            }
            int initial = rgb;
            Image swatch = new Image(kit.skin.getDrawable(UiColorPicker.SWATCH));
            swatch.setColor(new Color((rgb << 8) | 0xFF));
            row.add(swatch).size(20);
            row.add(button("color-" + index++, UiColorPicker.text(rgb), () -> pick(color, initial))).padRight(8);
        }
        UiButton add = button("color-add", "+", () -> {
            skin.append(spec, FONT_COLOR, "#000000");
            fill();
        });
        add.setDisabled(colors.size() >= SkinSpecification.MAX_NUM_COLORS);
        row.add(add);
        UiButton remove = button("color-remove", "-", () -> {
            skin.remove(colors.getLast());
            fill();
        });
        remove.setDisabled(colors.isEmpty());
        row.add(remove);
        body.add(row).padTop(8).row();
    }

    private void pick(Element color, int initial) {
        popup = new UiDialog(kit, text("SkinEditor.ColorChoice"), this::closePopup).width("dialog.sm");
        UiColorPicker picker = new UiColorPicker(kit, rgb -> { }, rgb -> { });
        picker.value(initial);
        popup.body().add(picker).expandX();
        popup.primary(text("Okay"), () -> {
            skin.set(color, UiColorPicker.text(picker.value()));
            closePopup();
            fill();
        }).setName("skin-color-ok");
        popup.cancelButton(text("Cancel"));
        popup.show(stage, motion);
    }

    private Table image(String name, String initial, Consumer<String> update) {
        Table row = new Table();
        UiTextField field = kit.input(initial, true);
        field.setName("skin-path-" + name);
        UiKit.onChange(field, () -> update.accept(field.getText()));
        row.add(field).growX().minWidth(0);
        UiButton browse = kit.button("button-quiet-compact", "folder", null, null);
        browse.setName("skin-browse-" + name);
        Path root = Configuration.widgetsDir().toPath().toAbsolutePath().normalize();
        kit.tip(browse, true).getActor().setText(text("SkinEditor.imagePath", root));
        UiKit.onChange(browse, () -> choose(new UiFileDialog.Options(text("FileDialog.open"),
              UiFileDialog.Mode.OPEN, "skin-images", root, "", IMAGES), file -> {
                  Path absolute = file.toAbsolutePath().normalize();
                  String path = root.getRoot().equals(absolute.getRoot()) ? root.relativize(absolute).toString()
                        : absolute.toString();
                  field.setText(path.replace('\\', '/'));
                  update.accept(field.getText());
              }));
        row.add(browse);
        return row;
    }

    private void display(Element spec, String label, String tag, String fallback) {
        Table row = new Table();
        row.add(kit.typeLabel(text("SkinEditor." + label), "small", "text.secondary")).width(185).left();
        row.add(image(tag, value(spec, tag, fallback), path -> skin.set(spec, tag, path))).growX().minWidth(0);
        body.add(row).row();
    }

    private void unitDisplay(Element spec) {
        UnitDisplaySkinSpecification defaults = new UnitDisplaySkinSpecification();
        section("SkinEditor.TabImages");
        display(spec, "generalTabIdle", SkinXMLHandler.GeneralTabIdle, defaults.getGeneralTabIdle());
        display(spec, "generalTabActive", SkinXMLHandler.GeneralTabActive, defaults.getGeneralTabActive());
        display(spec, "pilotTabIdle", SkinXMLHandler.PilotTabIdle, defaults.getPilotTabIdle());
        display(spec, "pilotTabActive", SkinXMLHandler.PilotTabActive, defaults.getPilotTabActive());
        display(spec, "armorTabIdle", SkinXMLHandler.ArmorTabIdle, defaults.getArmorTabIdle());
        display(spec, "armorTabActive", SkinXMLHandler.ArmorTabActive, defaults.getArmorTabActive());
        display(spec, "systemsTabIdle", SkinXMLHandler.SystemsTabIdle, defaults.getSystemsTabIdle());
        display(spec, "systemsTabActive", SkinXMLHandler.SystemsTabActive, defaults.getSystemsTabActive());
        display(spec, "weaponsTabIdle", SkinXMLHandler.WeaponsTabIdle, defaults.getWeaponsTabIdle());
        display(spec, "weaponsTabActive", SkinXMLHandler.WeaponsTabActive, defaults.getWeaponsTabActive());
        display(spec, "extrasTabIdle", SkinXMLHandler.ExtrasTabIdle, defaults.getExtrasTabIdle());
        display(spec, "extraTabActive", SkinXMLHandler.ExtraTabActive, defaults.getExtraTabActive());
        display(spec, "cornerIdle", SkinXMLHandler.CornerIdle, defaults.getCornerIdle());
        display(spec, "cornerActive", SkinXMLHandler.CornerActive, defaults.getCornerActive());
        section("SkinEditor.Borders");
        display(spec, "backgroundTile", SkinXMLHandler.BackgroundTile, defaults.getBackgroundTile());
        display(spec, "topLine", SkinXMLHandler.TopLine, defaults.getTopLine());
        display(spec, "bottomLine", SkinXMLHandler.BottomLine, defaults.getBottomLine());
        display(spec, "leftLine", SkinXMLHandler.LeftLine, defaults.getLeftLine());
        display(spec, "rightLine", SkinXMLHandler.RightLine, defaults.getRightLine());
        display(spec, "topLeftCorner", SkinXMLHandler.TopLeftCorner, defaults.getTopLeftCorner());
        display(spec, "topRightCorner", SkinXMLHandler.TopRightCorner, defaults.getTopRightCorner());
        display(spec, "bottomLeftCorner", SkinXMLHandler.BottomLeftCorner, defaults.getBottomLeftCorner());
        display(spec, "bottomRightCorner", SkinXMLHandler.BottomRightCorner, defaults.getBottomRightCorner());
        display(spec, "mekOutline", SkinXMLHandler.MekOutline, defaults.getMekOutline());
    }
}
