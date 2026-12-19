/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.common.ToHitData;
import megamek.common.board.Coords;
import megamek.server.SmokeCloud;

/** Per-hex palette codes and direction masks shared by the two ground-layer draws. */
final class BoardHexGrid {
    private BoardHexGrid() { }

    static final float[] CORNERS = { .5f, 0, 0, .25f, .5f, 0, -.25f, .5f, 0,
          -.5f, 0, 0, -.25f, -.5f, 0, .25f, -.5f, 0 };
    static final short[] TRIANGLES = { 0, 1, 2, 0, 2, 3, 0, 3, 4, 0, 4, 5 };

    // Fill codes of a_style.y bits 6-11; the shader's fill table follows them.
    static final int WOODS = 1;
    static final int JUNGLE = 4;
    static final int WATER = 7;
    static final int ICE = 11;
    static final int MAGMA = 12;
    static final int HAZARDOUS = 13;
    static final int MAGMA_CRUST = 14;
    /** A building of type 1-5 is BUILDING + type - 1; then the fuel tank and industry. */
    static final int BUILDING = 16;
    static final int FUEL_TANK = 21;
    static final int INDUSTRIAL = 22;
    // Arc codes of a_overlay.x.
    static final int REAR = 1;
    static final int SIDE = 2;
    static final int FRONT = 3;
    /** Side and front arcs meet in a dashed border this many hexes from the enemy. */
    static final int SIDE_BORDER_REACH = 3;
    /** The land plane lies this many levels over the highest hex top and structure, above anything the board draws. */
    static final int PLANE_HEADROOM = 6;
    /** Level shading: each level above the board's lowest lightens a hex this much, up to {@link #LEVEL_SHADE_MAX}. */
    static final float LEVEL_SHADE = .07f;
    static final float LEVEL_SHADE_MAX = .21f;

    /**
     * The hexsides that bound a height change, as bits by MegaMek direction: the cliffs this hex tops (bits 0-5), the
     * cliffs a neighbour tops over this hex (6-11), and this hex's 1-level (12-17) and 2-level steps down (18-23). A
     * drop is a cliff by {@link BoardRim#high}, the Classic stroke's rule, which counts a Cliff Top exit at any drop;
     * other drops of 1 or 2 levels are steps. The board's edge bounds nothing.
     */
    static int edges(BoardScene scene, BoardScene.Tile tile) {
        int bits = 0;
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile neighbor = scene.neighbor(tile, direction);
            if (neighbor == null) { continue; }
            int drop = tile.elevation() - neighbor.elevation();
            if (drop > 0 && BoardRim.high(tile, direction, drop)) {
                bits |= 1 << direction;
            } else if (drop == 1 || drop == 2) {
                bits |= 1 << (direction + (drop == 1 ? 12 : 18));
            }
            int rise = -drop;
            if (rise > 0 && BoardRim.high(neighbor, (direction + 3) % 6, rise)) {
                bits |= 1 << (direction + 6);
            }
        }
        return bits;
    }

    /**
     * The hex's fill code (bits 6-11) and the hexsides its area ends at (bits 0-5): a structure, else a liquid, else
     * woods or jungle. A structure ends where its hex has no exit (the building's own continuation), a liquid where the
     * neighbour holds none, woods where the neighbour has none; at the board's edge only a structure ends.
     */
    static int area(BoardScene scene, BoardScene.Tile tile) {
        int fill = fill(tile);
        if (fill == 0) { return 0; }
        int outline = 0;
        for (int direction = 0; direction < 6; direction++) {
            BoardScene.Tile neighbor = scene.neighbor(tile, direction);
            boolean ends;
            if (fill >= BUILDING) {
                ends = fill == INDUSTRIAL ? neighbor == null || fill(neighbor) != INDUSTRIAL
                      : (tile.cover().exits() & (1 << direction)) == 0;
            } else {
                ends = neighbor != null && kind(fill(neighbor)) != kind(fill);
            }
            if (ends) { outline |= 1 << direction; }
        }
        return fill << 6 | outline;
    }

    /** The fill code of a tile: a structure, else a liquid or ice, else woods or jungle by density; 0 for none. */
    static int fill(BoardScene.Tile tile) {
        BoardScene.Cover cover = tile.cover();
        if (cover.structure() == BoardScene.Cover.FUEL_TANK) { return FUEL_TANK; }
        if (cover.structure() == BoardScene.Cover.INDUSTRIAL) { return INDUSTRIAL; }
        if (cover.structure() > 0) { return BUILDING + Math.min(cover.structure(), 5) - 1; }
        if (tile.frozen() && tile.water()) { return ICE; }
        switch (tile.liquid().kind()) {
            case MAGMA -> { return MAGMA; }
            case MAGMA_CRUST -> { return MAGMA_CRUST; }
            case HAZARDOUS -> { return HAZARDOUS; }
            case WATER -> { return WATER + Math.clamp(tile.waterDepth(), 0, 3); }
            default -> { }
        }
        if (cover.woods() > 0) { return (cover.jungle() ? JUNGLE : WOODS) + Math.min(cover.woods(), 3) - 1; }
        return 0;
    }

    /** The area a fill belongs to: 0 none, 1 woods or jungle, 2 a liquid or ice, 3 a structure. */
    private static int kind(int fill) {
        return fill == 0 ? 0 : fill < WATER ? 1 : fill < BUILDING ? 2 : 3;
    }

    /**
     * Smoke (bits 0-1: 0 none, 1 light, 2 heavy), fire (bit 2) and whether the mark lies on the liquid's surface
     * (bit 3) rather than the land plane.
     */
    static int marks(BoardScene.Tile tile) {
        BoardFireSmoke fireSmoke = tile.fireSmoke();
        int smoke = fireSmoke.smoke() <= SmokeCloud.SMOKE_NONE ? 0 : fireSmoke.density() > 1 ? 2 : 1;
        boolean liquid = tile.liquid().present() && !tile.frozen();
        return smoke | (fireSmoke.fire() > 0 ? 4 : 0) | (liquid ? 8 : 0);
    }

    /**
     * A hex's arc marks: its code ({@link #REAR}, {@link #SIDE}, {@link #FRONT}, 0 outside the reach), its distance
     * from the enemy, the hexsides where a rear hex meets one that is not (solid rays) and those where a side hex
     * meets a front hex within {@link #SIDE_BORDER_REACH} (dashed).
     */
    static float[] overlay(BoardScene scene, GpuBattleStatus.Arc arc, Coords coords) {
        int code = code(arc, coords);
        if (code == 0) { return new float[4]; }
        int rays = 0;
        int dashes = 0;
        int distance = coords.distance(arc.origin());
        for (int direction = 0; direction < 6; direction++) {
            Coords next = coords.translated(direction);
            if (scene.tile(next) == null) { continue; }
            int other = code(arc, next);
            if (code == REAR && other != REAR && other != 0) { rays |= 1 << direction; }
            if (code == SIDE && other == FRONT && distance <= SIDE_BORDER_REACH) { dashes |= 1 << direction; }
        }
        return new float[] { code, distance, rays, dashes };
    }

    /** The arc a hex lies in: rear, side or front by the captured side table; 0 outside its reach. */
    static int code(GpuBattleStatus.Arc arc, Coords coords) {
        Integer side = arc.sides().get(coords);
        if (side == null) { return 0; }
        return switch (side) {
            case ToHitData.SIDE_REAR, ToHitData.SIDE_REAR_LEFT, ToHitData.SIDE_REAR_RIGHT -> REAR;
            case ToHitData.SIDE_LEFT, ToHitData.SIDE_RIGHT, ToHitData.SIDE_FRONT_LEFT, ToHitData.SIDE_FRONT_RIGHT -> SIDE;
            default -> FRONT;
        };
    }
}
