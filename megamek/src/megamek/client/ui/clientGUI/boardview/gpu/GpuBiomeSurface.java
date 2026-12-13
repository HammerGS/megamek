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
    private static final float LIQUID_REACH = 5, LIQUID_WANDER = 3, MARGIN = .05f;
    private static final int LIQUID = 0x000f0000;
    private static final int ELEVATION = 0xff;
    private static final int ICE = 0x300;
    private static final Reach[][] STENCIL = { stencil(0), stencil(1) };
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
        boolean anyIce = false, anyBiome = false;
        int palettes = 0;
        if (scene != null) {
            for (var tile : scene.tiles()) {
                var kind = BoardBiome.kind(tile);
                // R is Biome, plus the stencil's reached quarters (below); low G is aqueous palette + 1 (zero excludes
                // dry/frozen/molten tiles), B is the ice shown (1 frozen land, 2 frozen water, 3 detected black ice),
                // A is elevation + 64.
                int color = kind.ordinal() << 24;
                anyBiome |= kind != BoardScene.Biome.NONE;
                if (aqueous(tile)) {
                    int palette = GpuWaterShader.palette(tile.liquid());
                    palettes |= 1 << palette;
                    color |= (palette + 1) << 16;
                }
                boolean ice = tile.frozen() || tile.blackIce();
                color |= (!tile.frozen() ? tile.blackIce() ? 3 : 0 : tile.liquid().present() ? 2 : 1) << 8;
                // B's bit 2: no cover grows on its ground (the ground map, ground-map.frag), where a building stands or
                // stood, or the ground is scorched, airless or zero-gravity rock.
                if (tile.slab() || tile.asMade().slab() || tile.barren() || tile.bare()) { color |= 4 << 8; }
                anyIce |= ice;
                next[tile.coords().getY() * w + tile.coords().getX()] = color | Math.clamp(tile.elevation() + 64, 0, 255);
            }
            if (anyBiome || anyIce || Integer.bitCount(palettes) > 1) { markStencil(next, w, h); }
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

    /** Quarter masks reached by a neighbour's biome and liquid, respectively (terrain-biome-mask.glsl). */
    private record Reach(int dx, int dy, int biome, int liquid) { }

    /**
     * The search extends two rings. Its shape depends only on column parity: hex dimensions, offsets and
     * distances in metres all scale together. Compute each quarter's reach once, in local coordinates.
     */
    private static Reach[] stencil(int column) {
        var neighbours = new Coords(column, 0).allAtDistanceOrLess(2);
        var reaches = new Reach[neighbours.size()];
        float width = BoardGeometry.width(), height = BoardGeometry.height(), metre = BoardRelief.metres(1);
        for (int i = 0; i < reaches.length; i++) {
            var near = neighbours.get(i);
            float x = BoardGeometry.centerX(near), y = BoardGeometry.centerY(near);
            int biome = 0, liquid = 0;
            for (int quarter = 0; quarter < 4; quarter++) {
                float left = (column + (quarter & 1) * .5f) * width * .75f, right = left + width * .375f;
                float top = -((quarter >> 1) + column) * .5f * height, bottom = top - height * .5f;
                if (distance(left, right, bottom, top, x, y, MARGIN * metre)
                      < (BoardBiome.WET_EDGE_METRES + MARGIN) * metre) {
                    biome |= 1 << quarter;
                }
                if (distance(left, right, bottom, top, x, y, (LIQUID_WANDER + MARGIN) * metre)
                      < (LIQUID_REACH + MARGIN) * metre) {
                    liquid |= 1 << quarter;
                }
            }
            reaches[i] = new Reach(near.getX() - column, near.getY(), biome, liquid);
        }
        return reaches;
    }

    /** Read only the original fields, so quarter, plateau and ice flags can be written in place. */
    private static void markStencil(int[] colors, int w, int h) {
        int[] palettes = new int[4];
        for (int index = 0; index < colors.length; index++) {
            int x = index % w, y = index / w, own = colors[index];
            boolean uniform = (own & BIOME) != 0 && (own & LIQUID) == 0;
            boolean interior = (own & ICE) == 0x100; // Frozen land.
            int quarters = 0;
            Arrays.fill(palettes, 0);
            for (var reach : STENCIL[x & 1]) {
                int nx = x + reach.dx, ny = y + reach.dy;
                if (nx < 0 || nx >= w || ny < 0 || ny >= h) {
                    // Board edges require the regular biome stencil. Ice only compares existing neighbours.
                    uniform = false;
                    continue;
                }
                int color = colors[ny * w + nx];
                uniform &= ((own ^ color) & (BIOME | LIQUID | ELEVATION)) == 0;
                interior &= ((own ^ color) & (ICE | ELEVATION)) == 0;
                if ((color & BIOME) != 0) { quarters |= reach.biome; }
                int liquid = (color & LIQUID) >>> 16;
                if (liquid == 0) { continue; }
                for (int q = 0; q < 4; q++) {
                    if ((reach.liquid & (1 << q)) != 0) { palettes[q] |= 1 << liquid; }
                }
            }
            // A single palette needs no mixing. Two must reach the same quarter.
            for (int q = 0; q < 4; q++) {
                if (Integer.bitCount(palettes[q]) > 1) { quarters |= 1 << q; }
            }
            colors[index] |= quarters << 28;
            if (uniform) { colors[index] |= UNIFORM_BIOME; }
            if (interior) { colors[index] |= ICE_INTERIOR; }
        }
    }

    /**
     * The stencil's least distance from the outline of the hex centred at (x, y) to the rectangle grown by {@code grow}.
     * It grows with each absolute offset, so the rectangle's point nearest the centre on each axis gives it.
     */
    private static float distance(float left, float right, float bottom, float top, float x, float y, float grow) {
        return BoardBiome.hexDistance(Math.max(0, Math.max(left - grow - x, x - right - grow)),
              Math.max(0, Math.max(bottom - grow - y, y - top - grow)));
    }
}
