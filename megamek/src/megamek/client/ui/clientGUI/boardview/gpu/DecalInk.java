/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import megamek.common.board.BoardDecalArt;

/**
 * Material-backed board paint. The renderer, brush preview and plant clearance use the same coverage in
 * the stamp's local frame. All colours sample the original material. No decal page is written to disk.
 */
final class DecalInk {
    private static final int WHITE = 0xffffffff;
    private static final int YELLOW = 0xffffbf24;
    private static final int GREEN = 0xff44938c;

    private DecalInk() { }

    static boolean stencil(String id) {
        return id.startsWith("decal/") && BoardDecalArt.footprint(id).material() != null;
    }

    /** Position in the vendor map. The stamp retains its physical footprint and its heading on the board. */
    private record Frame(float u, float v, float width, float height) {
        static Frame of(String id, GodotMaterial material) {
            if (id.startsWith("decal/geysers/")) {
                // The rock mesh is in a 50-unit UV frame. Its apron is a 64-unit stamp about the throat.
                float[] vent = material.fittings();
                return new Frame(vent[1], vent[2], 64f / 50, 64f / 50);
            }
            return switch (id) {
                case "decal/urban/lane-arrow-left" -> new Frame(.52f, .515f, .37f, .97f);
                case "decal/urban/lane-arrow-right" -> new Frame(.52f, .515f, -.37f, .97f);
                case "decal/urban/lane-arrow-straight" -> new Frame(.5f, .515f, .46f, .97f);
                case "decal/urban/lane-arrow-straight-left" -> new Frame(.52f, .515f, .56f, .98f);
                case "decal/industrial/drain-grate" -> new Frame(.5f, .5f, 1.04f, 1.49f);
                default -> new Frame(.5f, .5f, 1, 1);
            };
        }
    }

    @FunctionalInterface
    private interface Stencil {
        /** ARGB coverage and secondary ink in the centre-relative unit square. */
        int shade(double x, double y);
    }

    static MaterialPixels read(String id) {
        var material = GpuMaterialMaps.board(BoardDecalArt.footprint(id).material());
        var source = GpuMaterialMaps.packPixels(material, GpuMaterialMaps.Layout.COLOR);
        var frame = Frame.of(id, material);
        var shape = shape(id);
        boolean repeat = id.startsWith("decal/geysers/");
        int width = source.width(), height = source.height();
        byte[] data = source.bytes();
        var layer = new byte[data.length];
        for (int y = 0, at = 0; y < height; y++) {
            double v = (y + .5) / height - .5;
            int row = (int) Math.floor((frame.v + frame.height * v) * height);
            for (int x = 0; x < width; x++, at += 4) {
                double u = (x + .5) / width - .5;
                int paint = shape.shade(u, v);
                if (paint == 0) { continue; }
                int column = (int) Math.floor((frame.u + frame.width * u) * width);
                if (!repeat && (row < 0 || row >= height || column < 0 || column >= width)) { continue; }
                int texel = (Math.floorMod(row, height) * width + Math.floorMod(column, width)) * 4;
                layer[at] = (byte) ((data[texel] & 255) * (paint >> 16 & 255) / 255);
                layer[at + 1] = (byte) ((data[texel + 1] & 255) * (paint >> 8 & 255) / 255);
                layer[at + 2] = (byte) ((data[texel + 2] & 255) * (paint & 255) / 255);
                layer[at + 3] = (byte) ((data[texel + 3] & 255) * (paint >>> 24) / 255);
            }
        }
        return new MaterialPixels(width, height, layer);
    }

    private static Stencil shape(String id) {
        return switch (id) {
            case "decal/urban/crosswalk-worn" -> (x, y) ->
                  Math.abs(x) < .43 && Math.abs(y) < .31 && Math.abs(x * 8 - Math.rint(x * 8)) < .31 ? WHITE : 0;
            case "decal/urban/keep-clear-box" -> (x, y) -> Math.max(Math.abs(x), Math.abs(y)) < .443 ? WHITE : 0;
            case "decal/urban/loading-bay" -> (x, y) ->
                  Math.abs(y) < .232 && (Math.abs(x) < .333 ? Math.abs(y) > .204
                        : Math.abs(x) < .446 && stripe((x + .5 * y) * 17)) ? WHITE : 0;
            case "decal/urban/stop-line-worn" -> DecalInk::stop;
            case "decal/industrial/hazard-chevron-strip" -> (x, y) ->
                  Math.abs(x) < .481 && Math.abs(y) < .136 ? WHITE : 0;
            // Existing board files persist this spelling of the decal ID.
            // CHECKSTYLE IGNORE ForbiddenWords FOR 1 LINES
            case "decal/industrial/mech-service-bay" -> DecalInk::serviceBays;
            case "decal/industrial/coolant-service-zone" -> DecalInk::coolant;
            case "decal/industrial/cargo-drop-zone" -> DecalInk::cargo;
            case "decal/spaceport/cargo-pad" -> (x, y) -> corners(x, y) ? WHITE :
                  Math.abs(Math.abs(x) - .38) < .043 && Math.abs(y) < .154 && stripe((x + y) * 14) ? YELLOW : 0;
            case "decal/spaceport/vtol-landing-pad" -> DecalInk::landing;
            case "decal/spaceport/approach-chevrons" -> (x, y) -> {
                double run = y - Math.abs(x) * .85 + .39;
                return Math.abs(x) < .282 && run > 0 && run < .61 && run % .23 < .145 ? WHITE : 0;
            };
            case "decal/spaceport/blast-exclusion-ring" -> (x, y) -> {
                double r = Math.hypot(x, y);
                if (r > .398 && r < .476) { return notch(x, y, 8, .476) ? WHITE : 0; }
                return r > .299 && r < .389 && stripe(5.41 * Math.atan2(y, x) + r * 3.2) ? WHITE : 0;
            };
            case "decal/industrial/oil-spill" -> (x, y) -> spill(x, y, true);
            case "decal/industrial/coolant-spill" -> (x, y) -> spill(x, y, false);
            case "decal/damage/blast-scorch" -> DecalInk::scorch;
            case "decal/damage/laser-scoring" -> DecalInk::laser;
            case "decal/damage/autocannon-pockmarks" -> DecalInk::gunfire;
            case "decal/damage/rubble-scatter" -> (x, y) -> fragments(x, y, false);
            case "decal/damage/glass-scatter" -> (x, y) -> fragments(x, y, true);
            case "decal/damage/shattered-concrete" -> (x, y) ->
                  Math.hypot(x, y) < .36 + .123 * grit(x * 9, y * 9) ? WHITE : fragments(x, y, false);
            case "decal/geysers/water" -> apron(.349);
            case "decal/geysers/water-b" -> apron(.357);
            case "decal/geysers/magma" -> apron(.319);
            case "decal/geysers/magma-b" -> apron(.249);
            default -> (x, y) -> WHITE; // Vendor alpha alone defines the arrowheads, access hatch and drain.
        };
    }

    private static boolean stripe(double phase) { return phase - Math.floor(phase) < .53; }

    private static boolean notch(double x, double y, int count, double radius) {
        double angle = Math.atan2(y, x) * count / (2 * Math.PI);
        return Math.abs(angle - Math.rint(angle)) < (radius - Math.hypot(x, y)) * count * .31;
    }

    private static boolean corners(double x, double y) {
        double edge = Math.max(Math.abs(x), Math.abs(y));
        return edge < .447 && edge > .381 && Math.min(Math.abs(x), Math.abs(y)) > .204;
    }

    private static int cargo(double x, double y) {
        if (corners(x, y)) { return WHITE; }
        x = Math.abs(x);
        y = Math.abs(y);
        if (Math.abs(x - .306 + y * .79) < .037 && y < .091) { return YELLOW; }
        if (x > .138 || y > .13) { return 0; }
        return x > .121 || y > .112 || Math.abs(x - .089) < .009 || x < .046 ? WHITE : 0;
    }

    private static int serviceBays(double x, double y) {
        x = Math.abs(x);
        y = Math.abs(y);
        double boot = Math.abs(x - .203);
        if (x > .41 && x < .445 && y < .41) { return WHITE; }
        if (x < .013 && y < .445 && stripe(y * 9)) { return WHITE; }
        if (boot < .092 && Math.abs(y - .393) < .018) { return WHITE; }
        double outline = .158 - 1.08 * Math.abs(y - .226);
        return Math.abs(boot - Math.max(.035, outline)) < .019 && y < .399 ? WHITE : 0;
    }

    private static int landing(double x, double y) {
        double r = Math.hypot(x, y);
        if (r > .39 && r < .468) { return notch(x, y, 4, .468) ? YELLOW : 0; }
        if (r > .308 && r < .387 && Math.min(Math.abs(x), Math.abs(y)) > .018) { return WHITE; }
        return Math.abs(x) < .158 && Math.abs(y) < .198 && (Math.abs(x) > .076 || Math.abs(y) < .041) ? WHITE : 0;
    }

    private static int coolant(double x, double y) {
        double r = Math.hypot(x, y);
        if (r >= .422) { return r < .491 && notch(x, y, 4, .491) ? WHITE : 0; }
        if (r > .368 && r < .422 && Math.min(Math.abs(x), Math.abs(y)) > .015) { return GREEN; }
        if (y > .094 && Math.abs(x) < .204) {
            double wave = y - .193 - .016 * Math.sin(28 * x);
            return Math.min(Math.abs(wave), Math.abs(Math.abs(wave) - .058)) < .014 ? GREEN : 0;
        }
        double drop = y < -.051 ? Math.abs(x) - (y + .27) * .58 : Math.hypot(x, y + .051) - .127;
        return Math.abs(drop) < .019 ? GREEN : 0;
    }

    // The stop bar and lettering face the same way as the lane arrows.
    private static int stop(double x, double y) {
        if (Math.abs(x) < .402 && y > -.222 && y < -.111) { return WHITE; }
        double v = y - .071;
        if (Math.abs(v) > .138) { return 0; }
        if (x < -.19) {
            double u = x + .284;
            if (Math.abs(u) > .079) { return 0; }
            return Math.abs(v) > .093 || Math.abs(v) < .021 || Math.abs(u - Math.copySign(.057, v)) < .024 ? WHITE : 0;
        }
        if (x < 0) { return Math.abs(x + .095) < (v < -.092 ? .079 : .027) ? WHITE : 0; }
        if (x < .19) {
            double u = Math.abs(x - .095);
            return u < .079 && (u > .033 || Math.abs(v) > .093) ? WHITE : 0;
        }
        if (x < .206 || x > .363) { return 0; }
        return x < .256 || v < .027 && (x > .318 || v < -.094 || v > -.02) ? WHITE : 0;
    }

    private static double rand(int x, int y) {
        int bits = x * 0x68bc21eb ^ y * 0x2369d165;
        bits = (bits ^ bits >>> 16) * 0x7feb352d;
        return ((bits ^ bits >>> 15) & 65535) / 65535.0;
    }

    private static double grit(double x, double y) {
        int i = (int) Math.floor(x), j = (int) Math.floor(y);
        double u = x - i, v = y - j;
        return (1 - v) * ((1 - u) * rand(i, j) + u * rand(i + 1, j))
              + v * ((1 - u) * rand(i, j + 1) + u * rand(i + 1, j + 1)) - .5;
    }

    private static int opacity(double alpha) {
        return (int) (255 * Math.clamp(alpha, 0, 1)) << 24 | 0x00ffffff;
    }

    private static Stencil apron(double radius) {
        return (x, y) -> {
            double d = Math.hypot(x, y);
            double edge = radius + .14 * grit(7 * x + 1, 7 * y) + .038 * grit(32 * x, 32 * y);
            return opacity(.5 + (edge - d) / .108);
        };
    }

    private static int spill(double x, double y, boolean oil) {
        double r = Math.hypot(x, y);
        double d = r - .246 - .414 * grit(5 * x, 5 * y) - .118 * grit(18 * x, 18 * y);
        if (d > .03) { return r < .473 && grit(42 * x, 42 * y) > .438 ? 0x99ffffff : 0; }
        if (oil && d > -.028) { return 0xbfffab43; }
        return opacity(.72 - d * .54);
    }

    private static int scorch(double x, double y) {
        double r = Math.hypot(x, y);
        double ray = Math.pow(Math.abs(Math.sin(5 * Math.atan2(y, x) + .86)), 13);
        return opacity(1.31 - r / (.244 + ray * .115) + .66 * grit(x * 17, y * 17));
    }

    private static int laser(double x, double y) {
        double u = (x - y) * .7071, v = (x + y) * .7071;
        double run = u / (1 - 2.43 * Math.abs(v));
        if (Math.abs(v) > .19 || Math.abs(run) > .565) { return 0; }
        double d = Math.abs(v - Math.rint(v * 7) / 7 + .018 * grit(x * 34, y * 34));
        double edge = .033 * (1.0 - 3 * run * run);
        return d < edge * .58 ? 0xed552a19 : d < edge ? 0xccffb366 : 0;
    }

    private static final double[] SHOTS = { -.31, -.32, -.17, -.093, -.057, -.23, .113, .069, .293, .01, .216, .317 };

    private static int gunfire(double x, double y) {
        for (int i = 0; i < SHOTS.length; i += 2) {
            double d = Math.hypot(x - SHOTS[i], y - SHOTS[i + 1]);
            if (d < .091) {
                double edge = d + .037 * grit(x * 49, y * 49);
                return edge < .032 ? 0xff352b27 : edge < .052 ? WHITE : opacity(2.5 - 30 * edge);
            }
        }
        return 0;
    }

    private static int fragments(double x, double y, boolean glass) {
        double d = Math.hypot(x, y);
        if (d > .475) { return 0; }
        double grid = glass ? 8 : 22;
        int i = (int) Math.floor(x * grid), j = (int) Math.floor(y * grid);
        double amount = rand(i, j);
        if (amount < d * 1.64) { return 0; }
        double u = x * grid - i - .5, v = y * grid - j - .5;
        double angle = rand(i + 21, j + 11) * 6.283;
        double along = u * Math.cos(angle) + v * Math.sin(angle);
        double across = v * Math.cos(angle) - u * Math.sin(angle);
        if (glass) { return Math.abs(across) < .31 * (.46 + along) && Math.abs(along) < .42 ? 0xbaffffff : 0; }
        return Math.abs(along) + .73 * Math.abs(across) < amount * .52 ? WHITE : 0;
    }
}
