/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** One frame's pose before visual effects. The caller owns the position and borrows the playback's motion. */
record UnitPlacement(Vector3 position, float facing, UnitMotion.Sample sample, UnitMotion motion,
      BoardScene.Unit placement) {
    /** The share of a hex's width between a hex's centre and each unit sharing it ({@link #stackOffsets}). */
    private static final float STACK_SPREAD = 0.22f;

    static UnitPlacement travel(BoardScene scene, BoardScene.Unit unit, UnitPlayback playback, Vector2 stackOffset) {
        Vector3 position = BoardGeometry.center(unit.location().coords(), unit.location().elevation());
        playback.placeDisplacement(unit, position);
        if (stackOffset != null) { position.add(stackOffset.x, stackOffset.y, 0); }
        float facing = unit.location().facing() * 60;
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

    /** Spread ground units sharing one hex in ID order, starting at north. Troops handle their own spacing. */
    static Map<Integer, Vector2> stackOffsets(BoardScene scene, Predicate<BoardScene.Unit> preview) {
        Map<Coords, List<Integer>> stacks = new HashMap<>();
        for (BoardScene.Unit unit : scene.units()) {
            if (unit.part() >= 0 || unit.airborne() || unit.attachment() != null || unit.sensorContact()
                  || unit.footprint().size() > 1 || UnitAnimator.troops(unit) || unit.dead() || preview.test(unit)) {
                continue;
            }
            stacks.computeIfAbsent(unit.location().coords(), ignored -> new ArrayList<>()).add(unit.id());
        }
        Map<Integer, Vector2> offsets = new HashMap<>();
        float radius = STACK_SPREAD * BoardGeometry.width();
        for (List<Integer> stack : stacks.values()) {
            if (stack.size() < 2) { continue; }
            java.util.Collections.sort(stack);
            for (int index = 0; index < stack.size(); index++) {
                float angle = MathUtils.PI2 * index / stack.size();
                offsets.put(stack.get(index),
                      new Vector2(MathUtils.sin(angle) * radius, MathUtils.cos(angle) * radius));
            }
        }
        return offsets;
    }
}
