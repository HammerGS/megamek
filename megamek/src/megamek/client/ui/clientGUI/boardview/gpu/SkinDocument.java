/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.widget.SkinXMLHandler.BL_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.BORDER;
import static megamek.client.ui.widget.SkinXMLHandler.BR_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.EDGE;
import static megamek.client.ui.widget.SkinXMLHandler.EDGE_ICON;
import static megamek.client.ui.widget.SkinXMLHandler.EDGE_NAME;
import static megamek.client.ui.widget.SkinXMLHandler.ICON;
import static megamek.client.ui.widget.SkinXMLHandler.NAME;
import static megamek.client.ui.widget.SkinXMLHandler.NO_BORDER;
import static megamek.client.ui.widget.SkinXMLHandler.PLAIN;
import static megamek.client.ui.widget.SkinXMLHandler.TILED;
import static megamek.client.ui.widget.SkinXMLHandler.TL_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.TR_CORNER;
import static megamek.client.ui.widget.SkinXMLHandler.UI_ELEMENT;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.widget.SkinSpecification.UIComponents;
import megamek.utilities.xml.MMXMLUtility;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * One editable skin. Keeping its XML local preserves unknown entries, font settings and comments and leaves
 * the shared skin registry alone, including when the user cancels or a file fails to parse.
 */
final class SkinDocument {
    static final Set<UIComponents> REQUIRED = Set.of(UIComponents.DefaultButton, UIComponents.DefaultUIElement,
          UIComponents.UnitDisplay);
    private final Document xml;
    private final Map<UIComponents, Element> components = new EnumMap<>(UIComponents.class);
    private Path path;
    private boolean dirty;

    static SkinDocument read(Path file) throws IOException {
        try {
            return new SkinDocument(file, MMXMLUtility.newSafeDocumentBuilder().parse(file.toFile()));
        } catch (ParserConfigurationException | SAXException failure) {
            throw new IOException(failure.getMessage(), failure);
        }
    }

    private SkinDocument(Path file, Document xml) throws IOException {
        this.xml = xml;
        path = file.toAbsolutePath().normalize();
        Element root = xml.getDocumentElement();
        for (Element element : children(root, UI_ELEMENT)) {
            UIComponents component = UIComponents.getUIComponent(value(element, NAME, ""));
            if (component != null) {
                components.put(component, element);
            }
        }
        if (!"skin".equals(root.getNodeName()) || !components.containsKey(UIComponents.DefaultButton)
              || !components.containsKey(UIComponents.DefaultUIElement)) {
            throw new IOException(Messages.getString("CommonSettingsDialog.skinFileFail.msg"));
        }
        if (!components.containsKey(UIComponents.UnitDisplay)) {
            add(UIComponents.UnitDisplay);
        }
        dirty = false;
    }

    Path path() {
        return path;
    }

    boolean dirty() {
        return dirty;
    }

    List<UIComponents> components() {
        return List.copyOf(components.keySet());
    }

    Element component(UIComponents component) {
        return components.get(component);
    }

    void add(UIComponents component) {
        if (!components.containsKey(component)) {
            Element spec = append(xml.getDocumentElement(), UI_ELEMENT, "");
            append(spec, NAME, component.getComp());
            if (component != UIComponents.UnitDisplay) {
                append(spec, NO_BORDER, "true");
            }
            components.put(component, spec);
        }
    }

    void remove(UIComponents component) {
        if (!REQUIRED.contains(component) && components.containsKey(component)) {
            remove(components.remove(component));
        }
    }

    static List<Element> children(Element parent, String tag) {
        List<Element> result = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && tag.equals(element.getTagName())) {
                result.add(element);
            }
        }
        return result;
    }

    static @Nullable Element child(Element parent, String tag) {
        return children(parent, tag).stream().findFirst().orElse(null);
    }

    static String value(Element parent, String tag, String fallback) {
        Element entry = child(parent, tag);
        return entry == null ? fallback : entry.getTextContent();
    }

    void set(Element parent, String tag, String value) {
        Element entry = child(parent, tag);
        if (entry == null) {
            append(parent, tag, value);
        } else {
            set(entry, value);
        }
    }

    void set(Element entry, String value) {
        if (!entry.getTextContent().equals(value)) {
            entry.setTextContent(value);
            dirty = true;
        }
    }

    Element append(Element parent, String tag, String value) {
        Element entry = xml.createElement(tag);
        entry.setTextContent(value);
        parent.appendChild(entry);
        dirty = true;
        return entry;
    }

    void remove(Element entry) {
        entry.getParentNode().removeChild(entry);
        dirty = true;
    }

    void plain(Element spec, boolean plain) {
        Element flag = child(spec, PLAIN);
        if (plain && flag == null) {
            append(spec, PLAIN, "");
        } else if (!plain && flag != null) {
            remove(flag);
            if (child(spec, BORDER) == null) {
                set(spec, NO_BORDER, "true");
            }
        }
    }

    void borders(Element spec, boolean enabled) {
        set(spec, NO_BORDER, Boolean.toString(!enabled));
        if (enabled && child(spec, BORDER) == null) {
            Element border = append(spec, BORDER, "");
            for (String tag : List.of(TL_CORNER, TR_CORNER, BL_CORNER, BR_CORNER)) {
                append(border, tag, "");
            }
            for (String side : List.of("top", "bottom", "left", "right")) {
                addIcon(border, side);
            }
        }
    }

    static @Nullable Element edge(Element border, String side) {
        return children(border, EDGE).stream().filter(row -> side.equals(value(row, EDGE_NAME, "")))
              .findFirst().orElse(null);
    }

    void addIcon(Element border, String side) {
        Element edge = edge(border, side);
        if (edge == null) {
            edge = append(border, EDGE, "");
            append(edge, EDGE_NAME, side);
        }
        Element icon = xml.createElement(EDGE_ICON);
        edge.insertBefore(icon, child(edge, EDGE_NAME));
        append(icon, ICON, "");
        append(icon, TILED, "true");
    }

    /** Finish writing the new document before replacing the chosen file. */
    void save(Path target) throws IOException {
        Path file = target.toAbsolutePath().normalize();
        Path temporary = Files.createTempFile(file.getParent(), ".skin-", ".tmp");
        try {
            TransformerFactory factory = TransformerFactory.newInstance();
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_STYLESHEET, "");
            try (var out = Files.newOutputStream(temporary)) {
                factory.newTransformer().transform(new DOMSource(xml), new StreamResult(out));
            }
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            path = file;
            dirty = false;
        } catch (TransformerException failure) {
            throw new IOException(failure.getMessage(), failure);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
