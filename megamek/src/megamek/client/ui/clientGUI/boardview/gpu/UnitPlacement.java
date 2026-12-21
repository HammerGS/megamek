/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import megamek.common.board.Coords;
import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/** One frame's pose before visual effects. The caller owns the position and borrows the playback's motion. */
record UnitPlacement(Vector3 position, float facing, UnitMotion.Sample sample, UnitMotion motion,
      BoardScene.Unit placement) {
    /** Linear lighting uses these shared display colors for the preview and its warning tint. */
    static final Color GHOST = new Color(.25f, .72f, .95f, 1);
    static final Color GHOST_GLOW = new Color(.15f, .43f, .57f, 1);
    static final Color HAZARD = Color.valueOf("FF554C");
    static final Color HAZARD_GLOW = new Color(HAZARD.r * .5f, HAZARD.g * .3f, HAZARD.b * .3f, 1);
    static final float GHOST_OPACITY = .75f;

    /** The share of a hex's width between a hex's centre and each unit sharing it ({@link #stackOffsets}). */
    private static final float STACK_SPREAD = 0.22f;
    private static final float[][] SEAM_ASIDE = { { 0, 0 }, { .6f, .8f }, { -.8f, .6f }, { -.6f, -.8f }, { .8f, -.6f } };

    record StackOffset(float x, float y) { }

    static UnitPlacement travel(BoardScene scene, BoardScene.Unit unit, UnitPlayback playback, StackOffset stackOffset) {
        Vector3 position = BoardGeometry.center(unit.location().coords(), unit.location().elevation());
        playback.placeDisplacement(unit, position);
        if (stackOffset != null) { position.add(stackOffset.x(), stackOffset.y(), 0); }
        float facing = unit.location().facing() * 60;
        if (unit.airborne()) { facing = playback.placeFlightPass(unit, position, facing); }
        UnitMotion motion = unit.sensorContact() ? null : playback.motions.get(unit.id());
        UnitMotion.Sample sample = motion == null ? UnitMotion.Sample.STILL : motion.sample();
        BoardScene.Unit placement = sample.placement(unit);
        if (motion != null && motion.isMoving()) {
            boolean airborne = sample.airborne(unit);
            Vector3 point = airborne ? motion.position() : motion.surfacePosition(scene);
            if (placement.footprint().size() > 1) {
                // A multi-hex path carries its own absolute elevation. Destination support varies along the way.
                position.set(point);
            } else {
                position.sub(motion.destination()).add(point);
            }
            facing = motion.facing();
            UnitFootprint.clearTerrain(scene, placement, position, facing, airborne);
        }
        return new UnitPlacement(position, facing, sample, motion, placement);
    }

    /** Snap dry ground in place. Return the bridge lift to add after any elevator and roof offsets. */
    static float ground(BoardScene scene, BoardScene.Tile tile, BoardScene.Tile underfoot, Vector3 position,
          boolean airborne, Function<Coords, BoardBridge.Shape> bridges) {
        float deckLift = airborne ? 0 : BoardBridge.unitLift(scene, underfoot, position, bridges);
        if (deckLift == 0 && tile != null && tile.waterDepth() == 0 && !tile.frozen() && !airborne
              && MathUtils.isEqual(position.z, tile.elevation() * BoardGeometry.level())) {
            position.z = BoardGeometry.groundZ(tile);
        }
        return deckLift;
    }

    @FunctionalInterface
    interface Roof {
        float deck(Coords at, float x, float y);
    }

    /** Follow only the roof deck, fading the rise over a quarter level as a unit steps or jumps off it. */
    static float roofLift(BoardScene.Tile tile, Vector3 position, Roof roof) {
        if (tile == null || tile.cover().structure() == 0 || tile.cover().height() <= 0) { return 0; }
        float level = BoardGeometry.level();
        float z = (tile.elevation() + tile.cover().height()) * level;
        float near = 1 - Math.abs(position.z - z) / (.25f * level);
        if (near <= 0) { return 0; }
        float aside = .3f * BoardGeometry.hexScale();
        for (float[] offset : SEAM_ASIDE) {
            float height = roof.deck(tile.coords(), position.x + offset[0] * aside, position.y + offset[1] * aside);
            if (Float.isFinite(height)) { return near * Math.clamp(height - z, 0, level / 2); }
        }
        return 0;
    }

    /** Avoid building a second terrain mesh at an ordinary stop. A candidate cut still needs a dug surface. */
    static boolean dug(BoardScene scene, BoardScene.Tile tile, BoardSurface.Cache surfaces) {
        return BoardGroundCut.digs(tile) && surfaces.get(scene, tile).dug();
    }

    /** Unrigged tokens have no feet to sample a strongpoint's cut floor. */
    static void pit(BoardScene scene, BoardScene.Tile tile, BoardSurface.Cache surfaces, Vector3 position) {
        if (tile == null || !dug(scene, tile, surfaces)) { return; }
        float dug = UnitLandingSupports.terrain(scene, position.x, position.y, surfaces);
        if (dug < position.z && position.z - dug < BoardGeometry.level()) { position.z = dug; }
    }

    /** Descend as a fatal impact plays. A rebuilt wreck rests at the same height and never hovers. */
    static boolean descend(BoardScene scene, BoardScene.Tile tile, BoardSurface.Cache surfaces, Vector3 position,
          boolean dead, UnitAttack death) {
        float progress = dead ? 1 : 0;
        if (death != null) { progress = death.event.result().crewLoss() ? 0 : death.deathProgress(); }
        if (progress <= 0) { return false; }
        float ground = UnitLandingSupports.ground(scene, position.x, position.y, surfaces);
        if (!Float.isFinite(ground) && tile != null) { ground = BoardGeometry.surfaceZ(tile); }
        if (Float.isFinite(ground)) { position.z = MathUtils.lerp(position.z, ground, progress); }
        return true;
    }

    /** A vehicle waiting outside a strongpoint's pit makes room for its whole turned footprint. */
    static Vector3 hide(BoardScene scene, BoardScene.Tile tile, BoardSurface.Cache surfaces, UnitPose instance,
          Vector3 position) {
        var box = instance.local();
        List<Vector3> hull = new ArrayList<>(4);
        for (int corner = 0; corner < 4; corner++) {
            hull.add(new Vector3((corner & 2) == 0 ? box.min.x : box.max.x, (corner & 1) == 0 ? box.min.y : box.max.y,
                  box.min.z).mul(instance.transform));
        }
        Vector3 hide = BoardGroundCut.hide(tile, surfaces.get(scene, tile).stands(), hull);
        if (hide != null) {
            instance.transform.trn(hide);
            position.add(hide);
        }
        return hide;
    }

    /**
     * An unplaced unit under the pointer has a pose in the scene while the battle status still lists it without a hex.
     * This also covers walk-on previews during movement. A unit placed on its entry hex is already solid. The local
     * player places only own units, and none aboard a carrier: a playback can still show that one walking into the bay.
     */
    static boolean placingPreview(BoardScene.Unit unit, GpuBattleStatus.Snapshot status) {
        if (status == null || unit.sensorContact() || unit.attachment() != null
              || !status.phase().isDeployment() && !status.phase().isMovement()) {
            return false;
        }
        for (GpuBattleStatus.UnitStatus listed : status.units()) {
            if (listed.id() == unit.id()) {
                return listed.position() == null && listed.side() == GpuBattleStatus.Side.OWN
                      && listed.deployWait() != GpuBattleStatus.Wait.CARRIED;
            }
        }
        return false;
    }

    /** Deployment warning key for the tile, or null when it poses no hazard. */
    static String hazard(BoardScene.Tile tile) {
        if (tile == null) {
            return null;
        }
        BoardLiquid.Kind liquid = tile.liquid() == null ? BoardLiquid.Kind.NONE : tile.liquid().kind();
        return tile.fireSmoke() != null && tile.fireSmoke().fire() > 0 ? "fire"
              : liquid == BoardLiquid.Kind.MAGMA || liquid == BoardLiquid.Kind.MAGMA_CRUST ? "magma"
              : liquid == BoardLiquid.Kind.HAZARDOUS ? "liquid"
              : tile.frozen() && tile.waterDepth() > 0 ? "ice"
              : tile.blackIce() ? "blackIce" : null;
    }

    /** Spread ground units sharing one hex in ID order, starting at north. Troops handle their own spacing. */
    static Map<Integer, StackOffset> stackOffsets(BoardScene scene, Predicate<BoardScene.Unit> preview) {
        Map<Coords, List<Integer>> stacks = new HashMap<>();
        for (BoardScene.Unit unit : scene.units()) {
            if (unit.part() >= 0 || unit.armedBuilding() || unit.airborne() || unit.attachment() != null || unit.sensorContact()
                  || unit.footprint().size() > 1 || UnitAnimator.troops(unit) || unit.dead() || preview.test(unit)) {
                continue;
            }
            stacks.computeIfAbsent(unit.location().coords(), ignored -> new ArrayList<>()).add(unit.id());
        }
        Map<Integer, StackOffset> offsets = new HashMap<>();
        float radius = STACK_SPREAD * BoardGeometry.width();
        for (List<Integer> stack : stacks.values()) {
            if (stack.size() < 2) { continue; }
            java.util.Collections.sort(stack);
            for (int index = 0; index < stack.size(); index++) {
                float angle = MathUtils.PI2 * index / stack.size();
                offsets.put(stack.get(index),
                      new StackOffset(MathUtils.sin(angle) * radius, MathUtils.cos(angle) * radius));
            }
        }
        return offsets;
    }
}
