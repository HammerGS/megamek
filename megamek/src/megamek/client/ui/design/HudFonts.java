/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.design;

import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Shape;
import java.awt.font.TextAttribute;
import java.awt.geom.AffineTransform;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;

import org.megamek.render.GlyphAtlas;

/** A window's shipped faces. Loading by file keeps the HUD independent of installed system fonts. */
public final class HudFonts {
    public static final String WORLD = "Noto Sans/NotoSans-Regular.ttf";
    public static final String SYMBOLS = "Noto Symbols 2/NotoSansSymbols2-Regular.ttf";
    public static final String BITTER = "Bitter/Bitter-Bold.ttf";

    /** A type role in stage units. Letter spacing is expressed in em. */
    public record Style(Face face, float size, float tracking) { }

    public static final Style BODY = new Style(Face.REGULAR, 13, 0);
    public static final Style SMALL = new Style(Face.REGULAR, 11.5f, 0);
    public static final Style CAPTION = new Style(Face.CONDENSED_SEMIBOLD, 10.5f, .14f);
    public static final Style BUTTON = new Style(Face.CONDENSED_SEMIBOLD, 12.5f, .08f);
    public static final Style MINI = new Style(Face.CONDENSED_SEMIBOLD, 11, .06f);
    public static final Style TITLE = new Style(Face.CONDENSED_BOLD, 16, .07f);
    public static final Style PHASE = new Style(Face.CONDENSED_BOLD, 23, .02f);

    /** The default cuts of both variable files are regular. The other cuts are made from the same outlines. */
    public enum Face {
        REGULAR("Roboto-VariableFont_wdth,wght.ttf", 400),
        MEDIUM("Roboto-Medium.ttf", 500),
        BOLD("Roboto-Bold.ttf", 700),
        ITALIC("Roboto-Italic-VariableFont_wdth,wght.ttf", 400),
        BOLD_ITALIC("Roboto-BoldItalic.ttf", 700),
        CONDENSED_MEDIUM("Roboto-CondensedMedium.ttf", 500),
        CONDENSED_SEMIBOLD("Roboto-CondensedSemiBold.ttf", 600),
        CONDENSED_BOLD("Roboto-CondensedBold.ttf", 700);

        public final String path;
        public final int weight;
        public final boolean condensed;

        Face(String file, int weight) {
            path = "Roboto/" + file;
            this.weight = weight;
            condensed = file.startsWith("Roboto-Condensed");
        }
    }

    private static final Map<Character, Character> LOOKALIKES = Map.of('⋯', '…', '⟐', '◈', '⌃', '^');
    private final File directory;
    private final GlyphAtlas.Fallbacks fallbacks;
    private final Map<String, Font> faces = new HashMap<>();

    public HudFonts(File directory) {
        this.directory = directory;
        // Bitter's arrows match the HUD at 80% of the em.
        fallbacks = new GlyphAtlas.Fallbacks(List.of(
              new GlyphAtlas.Face(face(SYMBOLS), 1), new GlyphAtlas.Face(face(BITTER), .8f)), LOOKALIKES);
    }

    public Font face(String path) {
        return faces.computeIfAbsent(path, this::read);
    }

    public static String upper(String text) { return text.toUpperCase(Locale.ROOT); }

    public Font at(Style style, float scale) {
        Font font = face(style.face.path).deriveFont(style.size * scale);
        return style.tracking == 0 ? font : font.deriveFont(Map.of(TextAttribute.TRACKING, style.tracking));
    }

    public GlyphAtlas atlas() {
        return new GlyphAtlas(fallbacks);
    }

    /** Top-down coverage and its offset from the pen at the baseline. */
    public record Mask(int x, int y, int width, int height, byte[] coverage) {
        /** Symbols outside the icon font use the image's alpha channel as coverage. */
        public static Mask fromImage(File file) {
            try {
                var image = ImageIO.read(file);
                if (image == null) {
                    throw new IOException("Unsupported image format");
                }
                int width = image.getWidth();
                int height = image.getHeight();
                byte[] coverage = new byte[width * height];
                for (int row = 0; row < height; row++) {
                    for (int column = 0; column < width; column++) {
                        coverage[row * width + column] = (byte) (image.getRGB(column, row) >>> 24);
                    }
                }
                return new Mask(0, 0, width, height, coverage);
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load HUD icon " + file, failure);
            }
        }
    }

    private static Mask mask(Shape outline, int border) {
        var box = outline.getBounds();
        box.grow(border, border);
        return new Mask(box.x, box.y, box.width, box.height, GlyphAtlas.coverage(outline, box, border));
    }

    public Mask icon(String path, int size, int codePoint) {
        Font font = face(path).deriveFont((float) size);
        if (!font.canDisplay(codePoint)) {
            throw new IllegalStateException("No glyph for U+" + Integer.toHexString(codePoint) + " in " + path);
        }
        return mask(GlyphAtlas.symbol(font, codePoint).getOutline(), 0);
    }

    /** The layout box stays fixed while the display mask follows the window's scale. A space has no mask. */
    public record Glyph(int advance, int left, int top, int width, int height, Mask mask) { }

    /** Bitmap labels use four measurement pixels per stage unit to preserve fractional advances. */
    public final class Raster {
        private final Font layout;
        private final float pixels;
        private final int border, tracking;
        public final int descent, lineHeight, capHeight;
        public final float scale;

        /** The display outline keeps the layout's proportions at any scale, so ink and advances stay in step. */
        public Raster(String path, float size, float spacing, float outline, float displayScale) {
            layout = face(path).deriveFont((float) Math.max(1, Math.round(4 * size)));
            scale = displayScale;
            pixels = layout.getSize() * scale / 4;
            tracking = Math.round(spacing * size * 4);
            border = Math.round(4 * outline);
            var metrics = layout.getLineMetrics("Hx", GlyphAtlas.CONTEXT);
            lineHeight = Math.round(metrics.getHeight());
            descent = -(int) Math.ceil(metrics.getDescent());
            capHeight = (int) Math.round(GlyphAtlas.symbol(layout, 'H').getVisualBounds().getHeight());
        }

        public int spaceAdvance() {
            return Math.round(GlyphAtlas.symbol(layout, ' ').getGlyphMetrics(0).getAdvanceX());
        }

        /** The face that draws a character, and the character it draws in its place. */
        private record Drawn(GlyphAtlas.Face face, int codePoint) { }

        private Drawn drawn(int codePoint) {
            if (layout.canDisplay(codePoint)) { return new Drawn(new GlyphAtlas.Face(layout, 1), codePoint); }
            char[] text = Character.toChars(codePoint);
            GlyphAtlas.Face face = fallbacks.resolve(layout, text, 0, text.length);
            return face == null ? null : new Drawn(face, Character.codePointAt(text, 0));
        }

        public Glyph glyph(int codePoint) {
            Drawn drawn = drawn(codePoint);
            if (drawn == null) { return null; }
            var vector = GlyphAtlas.symbol(drawn.face().at(layout.getSize2D()), drawn.codePoint());
            int advance = Math.round(vector.getGlyphMetrics(0).getAdvanceX()) + tracking;
            Shape outline = vector.getOutline();
            var box = outline.getBounds();
            if (box.isEmpty()) { return new Glyph(advance, 0, 0, advance, 0, null); }
            box.grow(border, border);
            if (pixels != layout.getSize()) {
                outline = GlyphAtlas.symbol(drawn.face().at(pixels), drawn.codePoint()).getOutline();
            }
            return new Glyph(advance, box.x, box.y, box.width, box.height, mask(outline, border));
        }

        /**
         * The ink of a character that has some, its display outline starting {@code shift} of a screen pixel
         * right of the pen. Text between whole pixels draws from the nearest of these masks instead of moving each
         * letter to a pixel of its own. The letter's advance and box stay those of {@link #glyph}.
         */
        public Mask shifted(int codePoint, float shift) {
            Drawn drawn = drawn(codePoint);
            Shape outline = GlyphAtlas.symbol(drawn.face().at(pixels), drawn.codePoint()).getOutline();
            return mask(AffineTransform.getTranslateInstance(shift, 0).createTransformedShape(outline), border);
        }
    }

    private Font read(String path) {
        File file = new File(directory, path);
        try {
            return Font.createFont(Font.TRUETYPE_FONT, file);
        } catch (FontFormatException | IOException ex) {
            throw new IllegalStateException("Cannot load HUD font " + file, ex);
        }
    }
}
