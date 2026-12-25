/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import megamek.client.ui.widgets.Batch;
import megamek.client.ui.widgets.Skin;
import megamek.common.board.Coords;
import megamek.common.units.Entity;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.megamek.render.math.Color;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanCellDrape;
import org.megamek.render.vulkan.VulkanShapes;
import org.megamek.render.vulkan.VulkanTarget;

/** The window owns the batch. Only the current presentation supplies its poses and target information. */
final class VulkanMarks implements GpuBoardMarks.Triangle, BoardRipples.Vertex {
    private final VulkanShapes bands;
    private final BoardCamera camera;
    private final VulkanTactical terrain;
    private final VulkanElectronicWarfare electronicWarfare;
    private final VulkanUnitBases bases;
    private final float[] lifted = new float[16];
    private int hoveredUnit;
    private Coords hoveredHex;
    private boolean statusBadges = true;
    private final VulkanShapes ranges, actions, damage, routes, strikes, mines, stamps, flight, path;
    private final VulkanShapes targets, arrivals;
    private final VulkanShapes guide;
    private List<BoardFlightGeometry.Projection> track = List.of();
    private long guideView = -1;
    private Coords guideHover;
    private boolean guiding;
    private final GpuBoardMarks.Incoming incoming = new GpuBoardMarks.Incoming();
    private final float[] glow = new float[21];
    private int corner;
    private BoardMinefields minefields;
    final BoardOrderGeometry orders;
    final GpuRoutePulse pulse = new GpuRoutePulse();
    private Map<GpuMovePlan.Band, Integer> colors = Map.of();
    private GpuMoveRoute.Ghost plotted;
    private GpuFacingRing.Preview facing;
    private boolean replot;
    private GpuHudData panels;
    private GpuBotOrderMarks.Ground groundOrders;
    private Set<Integer> selected;
    private float lastTime = Float.NaN;
    private final GpuBoardReach reach;
    private final float[] above = new float[16];
    private VulkanShapes output;
    private List<BoardScene.RangeBorder> borders = List.of();
    private List<BoardScene.FiringLine> captured = List.of(), lines = List.of();
    private GpuBattleStatus.Snapshot status;
    private final BoardSurface.Cache surfaces = new BoardSurface.Cache();
    private BoardScene scene;
    private GpuFireOrders.Snapshot fire;
    private GpuPhysicalOptions.Snapshot physical;
    private GpuMovePlan.Snapshot move;
    private boolean rebuild, overhead, replan, planTop;
    private boolean hidden;
    private final GpuBoardMarks marks = new GpuBoardMarks();
    private final Map<BoardScene.Unit, UnitFootprint.Pose> footprints = new IdentityHashMap<>();
    private long drawn = -1;
    private boolean tactical;
    private Color last;
    private float red, green, blue;

    VulkanMarks(VulkanShapes bands, VulkanCellDrape fields, VulkanScene.Picking ground, VulkanTactical terrain,
          BoardCamera camera, Skin skin) {
        this.bands = bands;
        this.camera = camera;
        surfaces.installed(ground.surfaces()::get);
        this.terrain = terrain;
        electronicWarfare = new VulkanElectronicWarfare(fields, ground.surfaces()::get);
        ranges = bands.retained(1);
        actions = bands.retained(2);
        damage = bands.retained(3);
        routes = bands.retained(4);
        strikes = bands.retained(5);
        mines = bands.retained(6);
        stamps = bands.retained(7);
        flight = bands.retained(8);
        bases = new VulkanUnitBases(skin, bands.retained(9));
        path = bands.retained(10);
        targets = bands.retained(11);
        arrivals = bands.retained(12);
        guide = bands.retained(14);
        guide.clear();
        path.clear();
        targets.clear();
        arrivals.clear();
        reach = new GpuBoardReach(surfaces);
        orders = new BoardOrderGeometry(surfaces, reach);
        routes.clear();
        strikes.clear();
        damage.clear();
        ranges.clear();
        actions.clear();
        mines.clear();
        stamps.clear();
        flight.clear();
    }

    void update(BoardSource.Frame presented, GpuHudState hud, int hovered, Coords hex, boolean hideArrows,
          UnitPlayback playback, BoardSource.UiPreferences.Overlays overlays) {
        var scene = presented.scene();
        replot |= !Objects.equals(facing, hud.facingPreview) || move != presented.panels().move()
              || move.route().isEmpty() && hoveredUnit != hovered
              || !GpuBoardMarks.sameDrawing(this.scene, scene);
        facing = hud.facingPreview;
        hoveredUnit = hovered;
        hoveredHex = hex;
        statusBadges = overlays.statusBadges();
        terrain.update(scene, hex, !presented.panels().move().route().isEmpty(), camera.tactical(),
              presented.status().arc(), overlays.levelShading());
        electronicWarfare.update(scene, hex, hovered, overlays);
        incoming.update(playback.attacks());
        // The timeline keeps the minefields across boards. A new board draws them afresh.
        if (playback.minefields.update(scene, playback.busy()) || minefields != playback.minefields) {
            minefields = playback.minefields;
            begin(mines);
            minefields.draw(this);
        }
        if (reach.update(presented, hud, hovered)) {
            begin(damage);
            if (reach.visible()) { reach.draw(this); }
        }
        if (!borders.equals(scene.rangeBorders())) {
            begin(ranges);
            for (var contour : BoardFiringGeometry.rangeContours(scene)) {
                var color = new Color((contour.getFirst().border().rgb() << 8) | 255);
                for (var side : contour) {
                    BoardFiringGeometry.range(BoardFiringGeometry.rangeWall(scene, side), color, this);
                }
            }
        }
        borders = scene.rangeBorders();
        panels = presented.panels();
        groundOrders = GpuBotOrderMarks.withPlanned(panels.botGround(), hud.plannedFire);
        selected = panels.botRoutes().isEmpty() && groundOrders.isEmpty()
              ? Set.of() : BoardOrderGeometry.selected(hud);
        rebuild |= fire != panels.fire() || physical != panels.physical()
              || panels.physical().active() && !GpuBoardMarks.sameDrawing(this.scene, scene);
        replan |= move != panels.move()
              || move.traits().flight() != null && !GpuBoardMarks.sameDrawing(this.scene, scene);
        move = panels.move();
        guiding = presented.status().myTurn() && presented.status().phase().isMovement()
              && presented.status().actorId() == move.entityId() && !hud.turnLocked(presented.status());
        this.scene = scene;
        physical = panels.physical();
        if (captured != scene.firingLines() || status != presented.status() || fire != presented.panels().fire()
              || hidden != hideArrows) {
            captured = scene.firingLines();
            status = presented.status();
            fire = presented.panels().fire();
            hidden = hideArrows;
            var visible = hidden ? List.<BoardScene.FiringLine>of() : BoardFiringGeometry.lines(captured, status, fire);
            rebuild |= !lines.equals(visible);
            lines = visible;
        }
        // Use this frame's camera even before the unit pass switches between models and tactical tokens.
        marks.update(presented, hud, camera.tactical(), hovered);
        if (orders.update(scene, camera.tactical(), panels.botRoutes(), groundOrders, selected)) {
            begin(routes);
            orders.draw(this);
        }
    }

    /** Camera moves only change the projection of these world triangles, never their sampling or pulse clock. */
    GpuMoveRoute.Ghost route(Map<GpuMovePlan.Band, Integer> next) {
        if (!replot && colors.equals(next)) { return plotted; }
        colors = next;
        replot = false;
        plotted = null;
        track = List.of();
        guideView = -1;
        begin(path);
        pulse.begin(BoardGeometry.WIDTH / 2);
        if (GpuMovePlan.drawsRoute(move)) {
            for (var unit : scene.units()) {
                if (unit.id() != move.entityId()) { continue; }
                var plan = GpuMoveRoute.build(scene, surfaces, move, unit, hoveredUnit, facing);
                track = BoardFlightGeometry.track(scene, surfaces, move, unit, plan);
                if (plan != null) {
                    plotted = plan.ghost();
                    plan.draw(scene, surfaces, move, colors, orders, pulse, this, this);
                }
                break;
            }
        }
        return plotted;
    }

    GpuRoutePulse plottedPulse() { return plotted == null ? null : pulse; }

    /** Prepare animated markings after posing the units. Keep draped order geometry across camera moves. */
    void prepare(float seconds, List<MeepleCasualties.Casualty> casualties, List<GpuArrivalCues.Arrival> notices) {
        var stamping = minefields == null ? List.<Coords>of() : minefields.stamping();
        if (!stamping.isEmpty()) {
            begin(stamps);
            minefields.drawStamps(this);
            BoardRipples.stamps(scene, minefields, stamping, this);
        } else if (stamps.triangleCount() != 0) {
            stamps.clear();
        }
        float elapsed = Float.isFinite(lastTime) ? Math.max(0, seconds - lastTime) : 0;
        lastTime = seconds;
        if (!notices.isEmpty()) {
            begin(arrivals);
            BoardRipples.arrivals(scene, notices, scene.boardId(), System.currentTimeMillis(), this);
        } else if (arrivals.triangleCount() != 0) { arrivals.clear(); }
        if (!incoming.empty()) {
            incoming.advance(elapsed);
            begin(targets);
            if (!camera.tactical()) {
                incoming.draw(scene, GpuBoardMarks.HIDDEN_OPACITY, this);
                targets.endHidden();
            }
            incoming.draw(scene, 1, this);
        } else if (targets.triangleCount() != 0) { targets.clear(); }
        orders.advance(elapsed);
        pulse.advance(elapsed);
        electronicWarfare.advance(elapsed);
        terrain.advance(elapsed);
        if (camera.tactical()) {
            bases.update(scene, status, footprints, marks.acting(), marks.focused(), hoveredUnit, hoveredHex,
                  camera, elapsed, statusBadges, casualties);
        }
        if (replan || planTop != camera.tactical()) {
            replan = false;
            planTop = camera.tactical();
            begin(flight);
            BoardFlightGeometry.draw(scene, surfaces, move, planTop, this, this);
        }
        updateGuide();
        if (!camera.tactical() && !orders.strikes().isEmpty()) {
            begin(strikes);
            orders.drawStrikes(camera.camera, this);
        } else if (strikes.triangleCount() != 0) {
            strikes.clear();
        }
    }

    private void updateGuide() {
        var hover = hoveredUnit == Entity.NONE ? hoveredHex : null;
        // The pathfinder can retain the previous preview while it searches for the new pointer hex.
        if (!guiding || track.isEmpty() || camera.tactical() || move.route().isEmpty() && !move.hover().isEmpty()
              && !move.hover().getLast().coords().equals(hover)) {
            if (guide.triangleCount() != 0) { guide.clear(); }
            guideView = -1;
            return;
        }
        if (guideView != camera.revision() || !Objects.equals(guideHover, hover)) {
            guideView = camera.revision();
            guideHover = hover;
            begin(guide);
            BoardFlightGeometry.guide(scene, surfaces, track, hover, camera.camera, this);
        }
    }

    Map<Coords, Integer> damageNumbers() { return reach.damageNumbers(); }

    /** The bases' badges over the board, in the HUD's pixel batch. */
    void drawBadges(Batch batch, Camera camera) {
        bases.drawBadges(batch, camera);
    }

    private void begin(VulkanShapes stream) {
        output = stream;
        output.clear();
        last = null;
    }

    void clearPoses() {
        footprints.clear();
        drawn = -1;
    }

    void pose(BoardScene.Unit unit, UnitPlacement travel, UnitPlacement.StackOffset shift) {
        var pose = new UnitFootprint.Pose(travel.placement(), travel.position(), travel.facing());
        if (shift != null) { pose.position().sub(shift.x(), shift.y(), 0); }
        footprints.put(unit, pose);
    }

    /** Camera motion and spinning sensor icons leave the positions of the rings unchanged. */
    int draw(VkCommandBuffer cmd, VulkanTarget target, VulkanCamera camera, boolean top) {
        // The E(C)CM lies under the other tactical markings.
        int calls = electronicWarfare.draw(cmd, target, camera, top);
        calls += terrain.draw(cmd, target, camera, top);
        try (var pass = bands.begin(cmd, target)) {
            calls += draw(pass, camera, top);
            calls += pass.draw(targets, top ? above : camera.camera);
            return calls + pass.light(arrivals, above);
        }
    }

    private int draw(VulkanShapes.Pass pass, VulkanCamera camera, boolean top) {
        int calls = 0;
        float[] view = camera.camera;
        if (top && bases.ground().triangleCount() != 0) {
            // Units cover the ground annotations.
            VulkanTactical.coplanar(view, lifted);
            lifted[14] += camera.annotationLift;
            calls += pass.draw(bases.ground(), lifted);
        }
        // Tactical overlays and a flight's plan sit above the unit bases and never write scene depth.
        System.arraycopy(view, 0, above, 0, 16);
        for (int i = 2; i < 16; i += 4) { above[i] = view[i + 1]; }
        calls += pass.draw(mines, top ? above : view);
        calls += pass.draw(stamps, top ? above : view);
        calls += pass.draw(damage, top ? above : view);
        if (routes.triangleCount() != 0) { calls += pass.draw(routes, top ? above : view); }
        calls += pass.draw(ranges, view);
        if (rebuild || overhead != top && physical.active()) {
            begin(actions);
            for (var line : lines) { BoardFiringGeometry.arrow(scene, line, this); }
            BoardActionGeometry.draw(scene, surfaces, fire, physical, top, this);
            overhead = top;
            rebuild = false;
        }
        if (actions.triangleCount() > 0) {
            calls += pass.draw(actions, top ? above : view);
        }
        if (guide.triangleCount() != 0) { calls += pass.draw(guide, above); }
        if (flight.triangleCount() != 0) { calls += pass.draw(flight, above); }
        if (path.triangleCount() != 0) { calls += pass.draw(path, above); }
        if (strikes.triangleCount() != 0) { calls += pass.draw(strikes, view); }
        if (marks.empty(top)) { return calls; }
        if (drawn != marks.revision() || top != tactical) {
            begin(bands);
            if (!top) {
                marks.draw(true, footprints::get, this);
                marks.drawDrifts(GpuBoardMarks.HIDDEN_OPACITY, this);
            }
            bands.endHidden();
            marks.draw(false, footprints::get, this);
            if (!top) { marks.drawDrifts(1, this); }
            drawn = marks.revision();
            tactical = top;
        }
        return calls + pass.draw(bands, view);
    }

    private void tint(Color color) {
        if (last != color) {
            red = GpuColor.linear(color.r);
            green = GpuColor.linear(color.g);
            blue = GpuColor.linear(color.b);
            last = color;
        }
    }

    @Override
    public void vertex(float x, float y, float z, Color color, float opacity) {
        tint(color);
        glow[corner++] = x;
        glow[corner++] = y;
        glow[corner++] = z;
        glow[corner++] = red;
        glow[corner++] = green;
        glow[corner++] = blue;
        glow[corner++] = opacity;
        if (corner == glow.length) {
            output.shaded(glow, 0);
            corner = 0;
        }
    }

    @Override
    public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float opacity) {
        tint(color);
        output.triangle(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z, red, green, blue, opacity);
    }
}
