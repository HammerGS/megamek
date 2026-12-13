/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.List;

import com.badlogic.gdx.graphics.g3d.Environment;
import com.badlogic.gdx.graphics.g3d.Renderable;
import megamek.common.board.Coords;

/** One texel per board hex, in the local lights' texture (GpuLavaLighting.setHexes), which owns its GL copy. */
final class GpuBiomeSurface {
    /** The biome bits of a texel; R bits 4..7 above them flag the stencil quarters. */
    private static final int BIOME = 0x0f000000;
    /** G bit 4: a dry, same-biome/elevation two-ring neighbourhood; low G bits remain the aqueous palette. */
    private static final int UNIFORM_BIOME = 0x00100000;
    /** B bit 7: frozen land at one level within two rings, so no ice border reaches this cell (terrain-ice.glsl). */
    private static final int ICE_INTERIOR = 0x00008000;
    /**
     * In metres, as terrain-biome-mask.glsl: biome weights reach 14 m beyond a hex outline, a palette 5 m beyond it from
     * a position the noise moves up to 3 m along each axis. The margin covers float rounding at quarter edges.
     */
    private static final float COVER_REACH = 14, LIQUID_REACH = 5, LIQUID_WANDER = 3, MARGIN = .05f;
    private List<BoardScene.Tile> previous;
    private int[] pixels;
    private int width, height;
    private final GpuLavaLighting lights;
    private boolean active, iced;

    /** {@code lights} holds the table, in its texture. */
    GpuBiomeSurface(GpuLavaLighting lights) { this.lights = lights; }

    GpuLavaLighting lights() { return lights; }

    int width() { return active ? width : 0; }
    int height() { return active ? height : 0; }
    /** The board size where any hex shows ice, else zero: ice reads the texture without enabling the biomes. */
    int iceWidth() { return iced ? width : 0; }
    int iceHeight() { return iced ? height : 0; }

    /**
     * Whether a biome hex, a muddy bridge deck (its mud cover, terrain-biome.glsl) or liquids of two palettes are on the
     * board: only then can the stage change a fragment.
     */
    static boolean active(BoardScene scene) {
        int palettes = 0;
        for (var tile : scene.tiles()) {
            if (BoardBiome.kind(tile) != BoardScene.Biome.NONE || tile.deckMud()) { return true; }
            if (aqueous(tile)) { palettes |= 1 << GpuWaterShader.palette(tile.liquid()); }
        }
        return Integer.bitCount(palettes) > 1;
    }

    /**
     * Water the stage mixes by its palette: present, neither molten nor frozen. A palette reaches at most
     * {@code LIQUID_REACH + LIQUID_WANDER} (about 9 m) beyond its hex, so only two palettes among a hex and its
     * neighbours can change that hex's fragments.
     */
    static boolean aqueous(BoardScene.Tile tile) {
        return tile.liquid().present() && !tile.liquid().molten() && !tile.frozen();
    }

    /**
     * Whether the environment's sculpted ground compiles the biome stage (biomeMaskFlag): the board is {@link #active},
     * or the editor changes it. Without biomes the stage changes nothing. It is a feature of the environment's lighting
     * (GpuEnvironmentLighting.flags), so a board without biomes never shares their programs, and a change is a lighting
     * change behind the loading stage.
     */
    static void mark(Environment environment, boolean present) {
        GpuEnvironmentLighting.required(environment).biomes = present;
    }

    static String prefix(Renderable renderable) {
        var lighting = GpuEnvironmentLighting.of(renderable.environment);
        return lighting != null && lighting.biomes ? "#define biomeMaskFlag\n" : "";
    }

    /** Packed RGBA8, row major, shared by the two renderers. */
    record Table(int[] pixels, boolean iced) { }

    static Table table(BoardScene scene) {
        int w = scene == null ? 1 : scene.width(), h = scene == null ? 1 : scene.height();
        int[] next = new int[w * h];
        boolean anyIce = false;
        if (scene != null) {
            for (var tile : scene.tiles()) {
                var kind = BoardBiome.kind(tile);
                // R is Biome, plus the stencil's reached quarters (below); low G is aqueous palette + 1 (zero excludes
                // dry/frozen/molten tiles), B is the ice shown (1 frozen land, 2 frozen water, 3 detected black ice),
                // A is elevation + 64.
                int color = kind.ordinal() << 24;
                if (aqueous(tile)) { color |= (GpuWaterShader.palette(tile.liquid()) + 1) << 16; }
                boolean ice = tile.frozen() || tile.blackIce();
                color |= (!tile.frozen() ? tile.blackIce() ? 3 : 0 : tile.liquid().present() ? 2 : 1) << 8;
                // B's bit 2: no cover grows on its ground (the ground map, ground-map.frag), where a building stands or
                // stood, or the ground is scorched, airless or zero-gravity rock.
                if (tile.slab() || tile.asMade().slab() || tile.barren() || tile.bare()) { color |= 4 << 8; }
                anyIce |= ice;
                next[tile.coords().getY() * w + tile.coords().getX()] = color | Math.clamp(tile.elevation() + 64, 0, 255);
            }
            // The nine-hex stencil (terrain-biome-mask.glsl) only changes a fragment that a biome hex, or liquids of two
            // palettes, can reach: water of a single palette already takes that palette. Only hexes within two rings
            // of either can be reached; R bits 4..7 of their texels flag the reached quarters of their stencil cells,
            // and every other fragment skips the stencil after reading its own hex's texel.
            boolean[] nearBiome = new boolean[w * h];
            int[] palettesNear = new int[w * h];
            for (var tile : scene.tiles()) {
                int color = next[tile.coords().getY() * w + tile.coords().getX()];
                boolean biome = (color & BIOME) != 0;
                int liquid = (color >>> 16) & 0xff;
                if (!biome && liquid == 0) { continue; }
                for (Coords near : tile.coords().allAtDistanceOrLess(2)) {
                    if (inside(near, w, h)) {
                        int index = near.getY() * w + near.getX();
                        nearBiome[index] |= biome;
                        if (liquid != 0) { palettesNear[index] |= 1 << liquid; }
                    }
                }
            }
            for (int index = 0; index < next.length; index++) {
                if (nearBiome[index] || Integer.bitCount(palettesNear[index]) > 1) {
                    next[index] |= quarters(next, w, h, new Coords(index % w, index / w)) << 28;
                }
            }
            // Every possible stencil hex in this cell is within two rings. At their shared plateau height the
            // normalized coverage is exactly one, so the fragment can skip the whole stencil. Board edges and
            // mixed heights/biomes keep the ordinary path; ice bits are independent of this coverage metadata.
            for (int index = 0; index < next.length; index++) {
                if (uniformBiome(next, w, h, new Coords(index % w, index / w))) { next[index] |= UNIFORM_BIOME; }
            }
            if (anyIce) {
                int[] kinds = next.clone();
                for (int index = 0; index < next.length; index++) {
                    if (iceInterior(kinds, w, h, new Coords(index % w, index / w))) { next[index] |= ICE_INTERIOR; }
                }
            }
        }
        return new Table(next, anyIce);
    }

    void update(BoardScene scene) {
        if (pixels != null && (scene == null || previous == scene.tiles())) { return; }
        int w = scene == null ? 1 : scene.width(), h = scene == null ? 1 : scene.height();
        Table table = table(scene);
        int[] next = table.pixels();
        previous = scene == null ? null : scene.tiles();
        active = scene != null && active(scene);
        iced = table.iced();
        if (pixels != null && w == width && h == height && Arrays.equals(next, pixels)) { return; }
        lights.setHexes(next, w);
        pixels = next; width = w; height = h;
    }

    private static boolean uniformBiome(int[] colors, int w, int h, Coords hex) {
        int identityMask = BIOME | 0x000f0000 | 0xff;
        int identity = colors[hex.getY() * w + hex.getX()] & identityMask;
        if ((identity & BIOME) == 0 || (identity & 0x000f0000) != 0) { return false; }
        for (Coords near : hex.allAtDistanceOrLess(2)) {
            if (!inside(near, w, h) || (colors[near.getY() * w + near.getX()] & identityMask) != identity) {
                return false;
            }
        }
        return true;
    }

    /**
     * Bits 0..3: the quarters of the hex's stencil cell (left/right half of its column, upper/lower half of its row,
     * as terrain-biome-mask.glsl divides them) that a biome or two palettes reach. The hexes within two rings include
     * every hex of the stencil anywhere in the cell.
     */
    private static int quarters(int[] colors, int w, int h, Coords hex) {
        float width = BoardGeometry.width(), height = BoardGeometry.height(), metre = BoardRelief.metres(1);
        List<Coords> near = hex.allAtDistanceOrLess(2);
        int bits = 0;
        for (int quarter = 0; quarter < 4; quarter++) {
            float left = (hex.getX() + (quarter & 1) * .5f) * width * .75f, right = left + width * .375f;
            float top = -(hex.getY() + (quarter >> 1) * .5f + (hex.getX() & 1) * .5f) * height, bottom = top - height * .5f;
            boolean covered = false;
            int palettes = 0;
            for (Coords coords : near) {
                if (!inside(coords, w, h)) { continue; }
                int color = colors[coords.getY() * w + coords.getX()];
                float x = BoardGeometry.centerX(coords), y = BoardGeometry.centerY(coords);
                if ((color & BIOME) != 0 && distance(left, right, bottom, top, x, y, MARGIN * metre)
                      < (COVER_REACH + MARGIN) * metre) {
                    covered = true;
                    break;
                }
                int liquid = (color >>> 16) & 0xff;
                if (liquid != 0 && distance(left, right, bottom, top, x, y, (LIQUID_WANDER + MARGIN) * metre)
                      < (LIQUID_REACH + MARGIN) * metre) { palettes |= 1 << liquid; }
            }
            if (covered || Integer.bitCount(palettes) > 1) { bits |= 1 << quarter; }
        }
        return bits;
    }

    /**
     * The stencil's least distance from the outline of the hex centred at (x, y) to the rectangle grown by {@code grow}.
     * It grows with each absolute offset, so the rectangle's point nearest the centre on each axis gives it.
     */
    private static float distance(float left, float right, float bottom, float top, float x, float y, float grow) {
        return BoardBiome.hexDistance(Math.max(0, Math.max(left - grow - x, x - right - grow)),
              Math.max(0, Math.max(bottom - grow - y, y - top - grow)));
    }

    private static boolean iceInterior(int[] tiles, int w, int h, Coords coords) {
        int own = tiles[coords.getY() * w + coords.getX()];
        if (((own >>> 8) & 3) != 1) { return false; }
        for (Coords near : coords.allAtDistanceOrLess(2)) {
            if (!inside(near, w, h)) { continue; }
            int tile = tiles[near.getY() * w + near.getX()];
            if (((tile >>> 8) & 3) != 1 || (tile & 0xff) != (own & 0xff)) { return false; }
        }
        return true;
    }

    private static boolean inside(Coords coords, int w, int h) {
        return coords.getX() >= 0 && coords.getY() >= 0 && coords.getX() < w && coords.getY() < h;
    }
}
