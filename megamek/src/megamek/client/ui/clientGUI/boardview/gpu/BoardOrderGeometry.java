/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.BoardActionGeometry.*;
import static megamek.client.ui.clientGUI.boardview.gpu.GpuColor.alpha;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;
import jakarta.annotation.Nullable;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardMarks.Triangle;
import megamek.client.ui.clientGUI.boardview.gpu.GpuBoardTagProjection.HexTag;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.board.Coords;

/** Allied bot orders shared by both board views. Only the strikes and the pulse change between snapshots. */
final class BoardOrderGeometry {
    /**
     * The bot routes' strength: all of them while no allied bot lance or unit is selected, else the selection's at
     * full strength and the others faded.
     */
    private static final float ROUTE_SHOWN = .85f;
    private static final float ROUTE_FADED = .55f;
    /** Every this many dashes of a bot route, from the third, is a chevron pointing the way it goes. */
    private static final int ROUTE_CHEVRON_EVERY = 5;
    /** The selected bot route's pulse, against the plotted route's. */
    private static final float ROUTE_PULSE_SHARE = .7f;

    /** The chevrons fall steadily, one place every this many seconds. */
    private static final float STRIKE_STEP_SECONDS = 1f;
    /** In hex radii: the chevron's half width, its arms' height, how far its point drops and how deep it is. */
    private static final float CHEVRON_HALF_WIDTH = .4f;
    private static final float CHEVRON_ARM = .13f;
    private static final float CHEVRON_DROP = .26f;
    private static final float CHEVRON_DEPTH = .1f;
    /** In hex radii: the lowest chevron's point over the ground, and the step between chevrons. */
    private static final float CHEVRON_BASE = .5f;
    private static final float CHEVRON_STEP = .32f;
    /** Three chevrons show; a fourth comes in at the top as the lowest leaves. */
    private static final int CHEVRONS = 3;

    private final BoardSurface.Cache surfaces;
    private final GpuBoardReach reach;
    private BoardScene scene;
    private float radius;
    private boolean tactical;
    final GpuRoutePulse pulse = new GpuRoutePulse(ROUTE_PULSE_SHARE);
    /** What the route mesh shows: the routes, the selected units, the view and the terrain and geometry. */
    private List<BotRouteSpriteHandler.RouteLine> routesShown = List.of();
    private GpuBotOrderMarks.Ground groundShown = GpuBotOrderMarks.Ground.EMPTY;
    private Set<Integer> routesSelected = Set.of();
    /** The names the selected lances' role marks carry, by hex. */
    private List<HexTag> botTags = List.of();
    /** The fire mission hexes the 3D view hangs chevrons over, and how far their steps down have come. */
    private List<Strike> strikes = List.of();
    private float strikeClock;
    private Chevron chevron;
    private int routesRevision = -1;

    BoardOrderGeometry(BoardSurface.Cache surfaces, GpuBoardReach reach) {
        this.surfaces = surfaces;
        this.reach = reach;
    }

    static Set<Integer> selected(GpuHudState state) {
        GpuBotDock.Target selected = GpuBotDock.target(state);
        return selected == null ? Set.of() : Set.copyOf(selected.units());
    }

    void invalidate() { routesRevision = -1; }

    void advance(float seconds) {
        pulse.advance(seconds);
        strikeClock = (strikeClock + seconds) % STRIKE_STEP_SECONDS;
    }

    /**
     * The names the bot order marks carry: where a convoy leaves, each escort place, each fire mission hex and each
     * fallback hex.
     */
    List<HexTag> botTags() {
        return botTags;
    }

    /** A fire mission hex the chevrons come down on: its ground, the bot's colour and the mark's strength. */
    record Strike(Vector3 ground, int rgb, float strength) { }

    /** The fire mission hexes shown, for the chevrons over them. */
    List<Strike> strikes() {
        return strikes;
    }

    /** The same tiles can be published with new unit poses. Only geometry and order changes need a new mesh. */
    boolean update(BoardScene next, boolean top, List<BotRouteSpriteHandler.RouteLine> routes,
          GpuBotOrderMarks.Ground ground, Set<Integer> selected) {
        boolean sameBoard = scene == next || scene != null && next != null
              && scene.tiles() == next.tiles() && scene.boardId() == next.boardId();
        scene = next;
        int geometry = BoardGeometry.revision();
        if (sameBoard && top == tactical && geometry == routesRevision && routes.equals(routesShown)
              && ground.equals(groundShown) && selected.equals(routesSelected)) {
            return false;
        }
        tactical = top;
        routesShown = routes;
        groundShown = ground;
        routesSelected = selected;
        routesRevision = geometry;
        botTags = List.of();
        strikes = List.of();
        radius = BoardGeometry.WIDTH / 2;
        pulse.begin(radius);
        return true;
    }

    boolean empty() { return scene == null || routesShown.isEmpty() && groundShown.isEmpty(); }

    void draw(Triangle sink) {
        if (empty()) { return; }
        var selected = routesSelected;
        var ground = groundShown;
        boolean pulsing = false;
        for (BotRouteSpriteHandler.RouteLine route : routesShown) {
            if (route.boardId() == scene.boardId()) {
                boolean chosen = route.unitIds().stream().anyMatch(selected::contains);
                float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
                botRoute(sink, route, strength, chosen, chosen && !pulsing ? pulse : null);
                pulsing |= chosen;
            }
        }
        if (ground.isEmpty()) { return; }
        List<HexTag> tags = new ArrayList<>();
        for (GpuBotOrderMarks.Leave leave : ground.leaves()) {
            boolean chosen = leave.unitIds().stream().anyMatch(selected::contains);
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (leave(sink, leave, strength, chosen) && chosen) {
                tags.add(new HexTag(leave.exit(), Messages.getString("GpuBoard.hud.botOrders.leaves")));
            }
        }
        for (GpuBotOrderMarks.Place place : ground.places()) {
            boolean chosen = selected.contains(place.place().unitId());
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (escortPlace(sink, place, strength, chosen) && chosen) {
                tags.add(new HexTag(place.place().from(),
                      Messages.getString("BotCommandPanel.Role.position." + place.place().position().name())));
            }
        }
        List<Strike> aimed = new ArrayList<>();
        // a planned hex carries the planned mission's tag, over a mission already fired at it
        Set<Coords> planned = new HashSet<>();
        ground.aims().stream().filter(GpuBotOrderMarks.Aim::planned).forEach(aim -> planned.addAll(aim.hexes()));
        for (GpuBotOrderMarks.Aim aim : ground.aims()) {
            boolean chosen = aim.planned() || aim.unitIds().stream().anyMatch(selected::contains);
            float strength = aim.planned() || selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            String order = Messages.getString("GpuBoard.hud.bots.artillery." + aim.order().name());
            String name = aim.planned() ? Messages.getString("GpuBoard.hud.bots.artillery.planned", order) : order;
            for (int index = 0; index < aim.hexes().size(); index++) {
                Coords hex = aim.hexes().get(index);
                Vector3 center = reticle(sink, hex, aim.rgb(), strength, chosen, !aim.planned());
                if (center == null) {
                    continue;
                }
                if (aim.planned() || !planned.contains(hex)) {
                    tags.add(new HexTag(hex, name, aim.numbers().get(index), aim.rgb()));
                }
                if (!aim.planned()) {
                    aimed.add(new Strike(center, aim.rgb(), strength));
                }
            }
        }
        strikes = List.copyOf(aimed);
        for (GpuBotOrderMarks.Scoot scoot : ground.scoots()) {
            boolean chosen = scoot.unitIds().stream().anyMatch(selected::contains);
            float strength = selected.isEmpty() ? ROUTE_SHOWN : chosen ? 1 : ROUTE_FADED;
            if (scootHex(sink, scoot, selected, strength, chosen)) {
                tags.add(new HexTag(scoot.hex(), Messages.getString("GpuBoard.hud.botOrders.scoot")));
            }
        }
        botTags = List.copyOf(tags);
    }

    /**
     * A convoy's way off the board after its route, as its route is drawn: from its last flag to the edge hex it
     * leaves by, then an arrowhead past the edge. False when the board does not show the hex.
     */
    private boolean leave(Triangle sink, GpuBotOrderMarks.Leave leave, float strength, boolean selected) {
        BoardScene.Tile fromTile = scene.tile(leave.from());
        BoardScene.Tile exitTile = scene.tile(leave.exit());
        if (fromTile == null || exitTile == null) {
            return false;
        }
        Color color = alpha(rgb(BotRouteSpriteHandler.routeColor(leave.colorIndex()).getRGB()), strength);
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .055f : .04f;
        Vector3 from = on(fromTile, BoardGeometry.center(leave.from(), 0), .07f);
        Vector3 exit = on(exitTile, BoardGeometry.center(leave.exit(), 0), .07f);
        Vector3 off = switch (leave.edge()) {
            case NORTH -> new Vector3(0, 1, 0);
            case EAST -> new Vector3(1, 0, 0);
            case SOUTH -> new Vector3(0, -1, 0);
            default -> new Vector3(-1, 0, 0);
        };
        Vector3 edge = new Vector3(exit).mulAdd(off, .7f * radius);
        float travelled = 0;
        float length = from.dst(exit) / radius;
        if (length > .001f) {
            dashes(sink, from, exit, true, 0, length, .5f, length, halfWidth, color, null, true, tactical);
            travelled = length;
        }
        dashes(sink, exit, edge, true, travelled, .7f, length > .001f ? 0 : .3f, .7f, halfWidth, color, null,
              false, tactical);
        float arm = tactical ? 9 * PIXEL : .26f;
        Vector3 ahead = new Vector3(off).scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        Vector3 tip = point(edge, ahead, arm, across, 0);
        for (float side : new float[] { arm * .9f, -arm * .9f }) {
            segment(sink, point(edge, ahead, 0, across, side), tip, halfWidth * 1.3f, color);
        }
        return true;
    }

    /**
     * One escort's place round its convoy: its hex tinted and ringed in the escort's colour, and a thin tether to it
     * from the escort. False when the board does not show the hex.
     */
    private boolean escortPlace(Triangle sink, GpuBotOrderMarks.Place place, float strength, boolean selected) {
        Coords hex = place.place().hex();
        BoardScene.Tile tile = scene.tile(hex);
        Vector3[] fill = reach.fill(hex);
        if (tile == null || fill == null) {
            return false;
        }
        Color color = alpha(rgb(place.rgb()), strength);
        sink.fan(fill, alpha(rgb(place.rgb()), (selected ? .16f : .1f) * strength));
        if (tactical) {
            ring(scene, surfaces, sink, tile, (selected ? 2.2f : 1.5f) * PIXEL, .06f, 0, color);
        } else {
            ring(scene, surfaces, sink, tile, selected ? .07f : .05f, .06f, .03f, color);
        }
        Coords escort = place.place().from();
        BoardScene.Tile escortTile = scene.tile(escort);
        if (escortTile != null && !escort.equals(hex)) {
            tether(sink, escortTile, tile, color);
        }
        return true;
    }

    /** A thin dashed line over the ground from a unit's hex toward a hex it is meant to reach, stopping short of both. */
    private void tether(Triangle sink, BoardScene.Tile fromTile, BoardScene.Tile toTile, Color color) {
        Vector3 from = on(fromTile, BoardGeometry.center(fromTile.coords(), 0), .07f);
        Vector3 to = on(toTile, BoardGeometry.center(toTile.coords(), 0), .07f);
        float length = from.dst(to) / radius;
        float halfWidth = tactical ? PIXEL : .02f;
        float start = .5f / length;
        float end = 1 - .8f / length;
        int steps = Math.max(1, MathUtils.ceil(length / .25f));
        for (int step = 0; step < steps; step++) {
            float a = MathUtils.lerp(start, end, step / (float) steps);
            float b = MathUtils.lerp(start, end, (step + 1) / (float) steps);
            if (b > a) {
                segment(sink, above(from, to, a, true), above(from, to, b, true), halfWidth, color);
            }
        }
    }

    /**
     * One fire mission hex: a reticle in the bot's colour, a circle with four ticks across it, so it does not read as
     * one of the game's own artillery markers; a fired mission's is faintly {@code filled}. Its centre on the ground,
     * or null when the board does not show the hex.
     */
    private @Nullable Vector3 reticle(Triangle sink, Coords hex, int rgb, float strength, boolean selected,
          boolean filled) {
        BoardScene.Tile tile = scene.tile(hex);
        if (tile == null) {
            return null;
        }
        Color color = alpha(rgb(rgb), strength);
        Vector3 center = on(tile, BoardGeometry.center(hex, 0), .08f);
        float ringRadius = .5f;
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .045f : .035f;
        if (filled) {
            disc(sink, center, ringRadius, 32, alpha(rgb(rgb), (selected ? .16f : .1f) * strength));
        }
        annulus(sink, center, ringRadius - halfWidth, ringRadius + halfWidth, 32, color);
        for (int side = 0; side < 4; side++) {
            float angle = side * MathUtils.HALF_PI;
            Vector3 way = new Vector3(MathUtils.cos(angle), MathUtils.sin(angle), 0).scl(radius);
            segment(sink, new Vector3(center).mulAdd(way, ringRadius * .65f),
                  new Vector3(center).mulAdd(way, ringRadius * 1.35f), halfWidth, color);
        }
        return center;
    }

    /** In 3D the chevrons face the camera. Only the reticle is visible in the tactical view. */
    void drawStrikes(Camera camera, Triangle sink) {
        if (tactical || strikes.isEmpty()) { return; }
        if (chevron == null) { chevron = new Chevron(); }
        float moved = GUIPreferences.getInstance().getReduceMotion() ? 0 : strikeClock / STRIKE_STEP_SECONDS;
        for (int i = 0; i < strikes.size(); i++) {
            var strike = strikes.get(i);
            chevron.face(camera, strike, radius);
            for (int slot = 0; slot <= CHEVRONS; slot++) {
                float place = slot - moved;
                float fade = place < 0 ? 1 + place : Math.min(1, CHEVRONS - place);
                float near = 1 - .2f * MathUtils.clamp(place / (CHEVRONS - 1), 0, 1);
                float opacity = Math.min(1, strike.strength() / ROUTE_SHOWN) * fade * near;
                if (opacity > .01f) {
                    chevron.draw(sink, strike.ground(), radius, CHEVRON_BASE + place * CHEVRON_STEP, opacity);
                }
            }
        }
    }

    /** Both renderers copy triangles immediately. Reuse one slab for every step of every fire mission. */
    private static final class Chevron {
        private final Vector3 facing = new Vector3();
        private final Vector3 across = new Vector3();
        private final Vector3[] frontTop = row(), frontBottom = row(), backTop = row(), backBottom = row();
        private final Color face = new Color(), back = new Color(), under = new Color();
        private final Color ends = new Color(), lit = new Color();

        private static Vector3[] row() { return new Vector3[] { new Vector3(), new Vector3(), new Vector3() }; }

        void face(Camera camera, Strike strike, float size) {
            facing.set(camera.position).sub(strike.ground());
            facing.z = 0;
            if (facing.len2() < 1e-6f) {
                facing.set(-camera.direction.x, -camera.direction.y, 0);
            }
            if (facing.len2() < 1e-6f) { facing.set(0, -1, 0); }
            facing.nor().scl(size);
            across.set(facing.y, -facing.x, 0);
            face.set((strike.rgb() << 8) | 255);
            back.set(face).mul(.55f, .55f, .55f, 1);
            under.set(face).mul(.45f, .45f, .45f, 1);
            ends.set(face).mul(.7f, .7f, .7f, 1);
            lit.set(face).lerp(Color.WHITE, .4f);
        }

        void draw(Triangle sink, Vector3 ground, float size, float height, float opacity) {
            for (int i = 0; i < 3; i++) {
                float x = (i - 1) * CHEVRON_HALF_WIDTH;
                float bottom = height + (i == 1 ? 0 : CHEVRON_DROP);
                frontBottom[i].set(ground).mulAdd(across, x).mulAdd(facing, CHEVRON_DEPTH / 2)
                      .add(0, 0, bottom * size);
                frontTop[i].set(frontBottom[i]).add(0, 0, CHEVRON_ARM * size);
                backBottom[i].set(frontBottom[i]).mulAdd(facing, -CHEVRON_DEPTH);
                backTop[i].set(frontTop[i]).mulAdd(facing, -CHEVRON_DEPTH);
            }
            for (int i = 0; i < 2; i++) {
                sink.quad(backTop[i], backTop[i + 1], backBottom[i + 1], backBottom[i], back, opacity);
                sink.quad(frontBottom[i], frontBottom[i + 1], backBottom[i + 1], backBottom[i], under, opacity);
            }
            sink.quad(frontTop[0], frontBottom[0], backBottom[0], backTop[0], ends, opacity);
            sink.quad(frontTop[2], frontBottom[2], backBottom[2], backTop[2], ends, opacity);
            for (int i = 0; i < 2; i++) {
                sink.quad(frontTop[i], frontTop[i + 1], backTop[i + 1], backTop[i], lit, opacity);
                sink.quad(frontTop[i], frontTop[i + 1], frontBottom[i + 1], frontBottom[i], face, opacity);
            }
        }
    }

    /**
     * The hex a bot's guns fall back to: tinted, with a dashed border in the bot's colour, and a tether to it from each
     * selected gun. False when the board does not show the hex.
     */
    private boolean scootHex(Triangle sink, GpuBotOrderMarks.Scoot scoot, Set<Integer> selected, float strength,
          boolean chosen) {
        BoardScene.Tile tile = scene.tile(scoot.hex());
        Vector3[] fill = reach.fill(scoot.hex());
        if (tile == null || fill == null) {
            return false;
        }
        Color color = alpha(rgb(scoot.rgb()), strength);
        sink.fan(fill, alpha(rgb(scoot.rgb()), (chosen ? .14f : .08f) * strength));
        float halfWidth = tactical ? (chosen ? 1.1f : .8f) * PIXEL : chosen ? .035f : .025f;
        for (int direction = 0; direction < 6; direction++) {
            side(scene, surfaces, sink, tile, direction, halfWidth, true, color);
        }
        for (int index = 0; index < scoot.unitIds().size(); index++) {
            Coords from = scoot.from().get(index);
            BoardScene.Tile fromTile = scene.tile(from);
            if (selected.contains(scoot.unitIds().get(index)) && fromTile != null && !from.equals(scoot.hex())) {
                tether(sink, fromTile, tile, color);
            }
        }
        return true;
    }

    /**
     * One bot route over the ground, from its lead unit through its waypoints, in the movement route's dashes and its
     * banner colour: every few dashes a chevron pointing the way it goes, and a disc on each turning point the bot
     * planned. The line stops short of the unit and of each flag; the selected route's is wider. {@code lit}, when not
     * null, pulses along it.
     */
    private void botRoute(Triangle sink, BotRouteSpriteHandler.RouteLine route, float strength, boolean selected,
          @Nullable GpuRoutePulse lit) {
        Color color = alpha(rgb(route.color().getRGB()), strength);
        float halfWidth = tactical ? (selected ? 2.2f : 1.5f) * PIXEL : selected ? .055f : .04f;
        List<Coords> points = route.points();
        List<Vector3> at = new ArrayList<>();
        for (Coords coords : points) {
            BoardScene.Tile tile = scene.tile(coords);
            at.add(tile == null ? null : on(tile, BoardGeometry.center(coords, 0), .07f));
        }
        float travelled = 0;
        int hexes = 0;
        for (int i = 1; i < at.size(); i++) {
            Vector3 a = at.get(i - 1);
            Vector3 b = at.get(i);
            if (a == null || b == null) {
                continue;
            }
            float length = a.dst(b) / radius;
            if (length < .001f) {
                continue;
            }
            if (lit != null) {
                trace(lit, a, b, false, true, travelled, length, color);
            }
            float start = i == 1 && route.fromUnit() ? .6f : .3f;
            dashes(sink, a, b, true, travelled, length, start, length - .5f, halfWidth, color, lit, true, tactical);
            travelled += length;
            hexes += points.get(i - 1).distance(points.get(i));
        }
        for (Coords turn : route.turns()) {
            BoardScene.Tile tile = scene.tile(turn);
            if (tile != null) {
                disc(sink, on(tile, BoardGeometry.center(turn, 0), .07f), tactical ? 4 * PIXEL : .085f, 16, color);
            }
        }
        Vector3 last = at.isEmpty() ? null : at.getLast();
        if (lit != null && travelled > 0 && last != null) {
            lit.arrive(List.of(route.unitIds(), points), hexes, last, rgb(route.color().getRGB()));
        }
    }

    private Vector3 above(Vector3 a, Vector3 b, float t, boolean draped) {
        return GpuMoveRoute.above(scene, surfaces, a, b, t, draped);
    }

    /**
     * A route's dashes along one leg from {@code a} to {@code b}, {@code length} hex radii long and {@code travelled}
     * radii along the route: {@code flat}, one line dashed 7 pixels on, 5 off along the whole route (flat.js:44), as
     * the Tactical View draws bot routes; else dashes .24 radii long every .42 from the leg's start, as the plotted
     * route has in both views. They start at {@code start} radii into the leg, none
     * starts at {@code end} or later, and none runs past the leg. With {@code chevrons} every
     * {@link #ROUTE_CHEVRON_EVERY}th from the third is a chevron pointing toward {@code b}. {@code lit}, when not null,
     * lights each as its head passes.
     */
    private void dashes(Triangle sink, Vector3 a, Vector3 b, boolean draped, float travelled, float length,
          float start, float end, float halfWidth, Color color, @Nullable GpuRoutePulse lit, boolean chevrons, boolean flat) {
        float on = flat ? 7 * PIXEL : GpuMoveRoute.DASH_LENGTH;
        float period = flat ? 12 * PIXEL : GpuMoveRoute.DASH_PERIOD;
        float first = flat ? (float) Math.floor((travelled + start) / period) * period - travelled : start;
        int index = 0;
        for (float d = first; d < end; d += period) {
            float from = Math.max(d, start);
            float to = Math.min(d + on, flat ? end : length);
            if (to <= from) {
                continue;
            }
            if (chevrons && index++ % ROUTE_CHEVRON_EVERY == 2) {
                chevron(sink, a, b, draped, (from + to) / 2 / length, travelled + (from + to) / 2, halfWidth, color,
                      lit);
            } else {
                dash(sink, above(a, b, from / length, draped), above(a, b, to / length, draped), halfWidth,
                      travelled + (from + to) / 2, color, lit);
            }
        }
    }

    /** A chevron at {@code t} of the leg from {@code a} to {@code b}, pointing toward {@code b}. */
    private void chevron(Triangle sink, Vector3 a, Vector3 b, boolean draped, float t, float distance, float halfWidth,
          Color color, @Nullable GpuRoutePulse lit) {
        float arm = tactical ? 7 * PIXEL : .2f;
        Vector3 ahead = new Vector3(b.x - a.x, b.y - a.y, 0).nor().scl(radius);
        Vector3 across = new Vector3(ahead.y, -ahead.x, 0);
        Vector3 middle = lerp(a, b, t);
        Vector3 tip = point(middle, ahead, arm / 2, across, 0);
        Vector3 tipAt = above(tip, tip, 0, draped);
        for (float side : new float[] { arm * .8f, -arm * .8f }) {
            Vector3 wing = point(middle, ahead, -arm / 2, across, side);
            dash(sink, above(wing, wing, 0, draped), tipAt, halfWidth, distance, color, lit);
        }
    }

    /** A dash of a route, {@code distance} hex radii along it; {@code lit}, when not null, lights it as it passes. */
    void dash(Triangle sink, Vector3 from, Vector3 to, float halfWidth, float distance, Color color,
          @Nullable GpuRoutePulse lit) {
        segment(sink, from, to, halfWidth, color);
        if (lit != null) {
            lit.mark(from, to, halfWidth, distance, color);
        }
    }

    /**
     * Hands the pulse the route's line from {@code a} to {@code b} as the route is drawn, kept over the ground or along
     * the jump's arc, from {@code from} hex radii along the route.
     */
    void trace(GpuRoutePulse lit, Vector3 a, Vector3 b, boolean jump, boolean draped, float from, float length,
          Color color) {
        int steps = jump ? 24 : Math.max(1, MathUtils.ceil(length / .25f));
        for (int step = 0; step <= steps; step++) {
            float t = step / (float) steps;
            Vector3 point = jump ? GpuMoveRoute.arc(a, b, t) : above(a, b, t, draped);
            float ground = draped ? UnitLandingSupports.surface(scene, point.x, point.y, surfaces)
                  : lerp(a, b, t).z - GpuMoveRoute.LIFT * radius;
            lit.point(point, Float.isFinite(ground) ? ground : point.z - GpuMoveRoute.LIFT * radius,
                  from + t * length, color);
        }
    }

    static Vector3 point(Vector3 center, Vector3 ahead, float along, Vector3 across, float aside) {
        return new Vector3(center).mulAdd(ahead, along).mulAdd(across, aside);
    }

    // Primitives. Sizes are in hex radii, as the prototype's (its hex radius is 1); dy lifts above the surface.

    static void disc(Triangle sink, Vector3 center, float discRadius, int segments, Color color) {
        float size = discRadius * BoardGeometry.WIDTH / 2;
        for (int i = 0; i < segments; i++) {
            float from = MathUtils.PI2 * i / segments;
            float to = MathUtils.PI2 * (i + 1) / segments;
            sink.triangle(center, new Vector3(center).add(MathUtils.cos(from) * size, MathUtils.sin(from) * size, 0),
                  new Vector3(center).add(MathUtils.cos(to) * size, MathUtils.sin(to) * size, 0), color, color.a);
        }
    }

    /** A flat ring round {@code center}, from {@code inner} to {@code outer} radii. */
    private void annulus(Triangle sink, Vector3 center, float inner, float outer, int segments, Color color) {
        for (int i = 0; i < segments; i++) {
            float from = MathUtils.PI2 * i / segments;
            float to = MathUtils.PI2 * (i + 1) / segments;
            sink.quad(around(center, from, outer), around(center, to, outer), around(center, to, inner),
                  around(center, from, inner), color, color.a);
        }
    }

    /** The point {@code distance} radii from {@code center} at {@code angle}, flat. */
    private Vector3 around(Vector3 center, float angle, float distance) {
        return new Vector3(center).add(MathUtils.cos(angle) * distance * radius,
              MathUtils.sin(angle) * distance * radius, 0);
    }

    private Vector3 on(BoardScene.Tile tile, Vector3 point, float dy) {
        return GpuMoveRoute.on(scene, surfaces, tile, point, dy);
    }

    private static Vector3 lerp(Vector3 a, Vector3 b, float t) {
        return new Vector3(a).lerp(b, t);
    }

    static Color rgb(int rgb) {
        return new Color(((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, 1);
    }
}
