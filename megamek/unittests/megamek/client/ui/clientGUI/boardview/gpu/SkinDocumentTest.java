/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.child;
import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.children;
import static megamek.client.ui.clientGUI.boardview.gpu.SkinDocument.value;
import static megamek.client.ui.widget.SkinSpecification.UIComponents.DefaultButton;
import static megamek.client.ui.widget.SkinSpecification.UIComponents.DefaultUIElement;
import static megamek.client.ui.widget.SkinSpecification.UIComponents.PhaseDisplayButton;
import static megamek.client.ui.widget.SkinSpecification.UIComponents.UnitDisplay;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.w3c.dom.Element;

class SkinDocumentTest {
    @TempDir
    Path folder;

    @Test
    void readsAllBundledSkins() throws IOException {
        try (var files = Files.list(Path.of("mmconf", "skins"))) {
            var paths = files.filter(path -> path.toString().endsWith(".xml")).toList();
            assertFalse(paths.isEmpty());
            for (Path path : paths) {
                SkinDocument skin = SkinDocument.read(path);
                assertTrue(skin.components().containsAll(SkinDocument.REQUIRED), path.toString());
                assertFalse(skin.dirty());
            }
        }
    }

    @Test
    void savesWidgetAndUnitDisplayEditsWithoutChangingTheSourceOrDroppingOtherSettings() throws IOException {
        String xml = """
              <skin>
                  <!-- author's note -->
                  <UI_Element><name>defaultElement</name><plain/></UI_Element>
                  <UI_Element><name>defaultButton</name><no_border>true</no_border><font_size>15</font_size></UI_Element>
                  <UI_Element><name>extra</name><custom>retained</custom></UI_Element>
              </skin>
              """;
        Path source = Files.writeString(folder.resolve("source.xml"), xml);
        SkinDocument skin = SkinDocument.read(source);
        for (var component : SkinDocument.REQUIRED) {
            skin.remove(component);
            assertNotNull(skin.component(component));
        }
        assertFalse(skin.dirty());
        skin.add(PhaseDisplayButton);
        skin.remove(PhaseDisplayButton);
        assertNull(skin.component(PhaseDisplayButton));
        Element widget = skin.component(DefaultUIElement);
        skin.plain(widget, false);
        skin.borders(widget, true);
        Element border = child(widget, "border");
        skin.addIcon(border, "top");
        Element icon = children(SkinDocument.edge(border, "top"), "edgeIcon").getLast();
        skin.set(icon, "icon", "green & gray.png");
        skin.set(icon, "tiled", "false");
        skin.append(widget, "background_image", "../misc/image.png");
        skin.set(skin.component(DefaultButton), "font_color", "#90ffa0");
        skin.set(skin.component(UnitDisplay), "tab_general_idle", "general.png");
        assertTrue(skin.dirty());

        Path target = folder.resolve("copy.xml");
        skin.save(target);
        assertFalse(skin.dirty());
        assertEquals(target, skin.path());
        assertEquals(xml, Files.readString(source));
        assertTrue(Files.readString(target).contains("author's note"));
        assertTrue(Files.readString(target).contains("<custom>retained</custom>"));
        SkinDocument loaded = SkinDocument.read(target);
        widget = loaded.component(DefaultUIElement);
        assertNull(child(widget, "plain"));
        assertEquals("false", value(widget, "no_border", ""));
        assertEquals("../misc/image.png", value(widget, "background_image", ""));
        border = child(widget, "border");
        assertEquals(4, children(border, "edge").size());
        var icons = children(SkinDocument.edge(border, "top"), "edgeIcon");
        assertEquals(2, icons.size());
        assertEquals("green & gray.png", value(icons.getLast(), "icon", ""));
        assertEquals("false", value(icons.getLast(), "tiled", ""));
        assertEquals("15", value(loaded.component(DefaultButton), "font_size", ""));
        assertEquals("#90ffa0", value(loaded.component(DefaultButton), "font_color", ""));
        assertEquals("general.png", value(loaded.component(UnitDisplay), "tab_general_idle", ""));
    }

    @Test
    void rejectsFilesWithoutRequiredDefaultsAndKeepsEditsWhenSavingFails() throws IOException {
        Path invalid = Files.writeString(folder.resolve("other.xml"), "<skin/>");
        assertThrows(IOException.class, () -> SkinDocument.read(invalid));
        SkinDocument skin = SkinDocument.read(Path.of("mmconf", "skins", "plainSkin.xml"));
        Path before = skin.path();
        skin.add(PhaseDisplayButton);
        assertThrows(IOException.class, () -> skin.save(folder.resolve("missing/copy.xml")));
        assertEquals(before, skin.path());
        assertTrue(skin.dirty());
    }
}
