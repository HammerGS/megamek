/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;

/** One exterior or bay transition on UnitPlayback's clock. The poses belong to playback, never game state. */
final class UnitAttachmentMotion {
    static final float DURATION = 1.65f;
    static final float SPLASH_SECONDS = 1.1f;
    /** Long enough for a squad to file through the door one after another. */
    static final float BAY_DURATION = 2.4f;
    final BoardScene.AttachmentChange event;
    record Flight(Matrix4 origin, Vector3 outward, float lift, float clearance) { }
    record WaterEntry(Vector3 origin, float start) { }
    final Map<String, Flight> flights = new HashMap<>();
    private final Map<String, WaterEntry> entries = new LinkedHashMap<>();
    float seconds;
    boolean settled;

    UnitAttachmentMotion(BoardScene.AttachmentChange event) { this.event = event; }

    float duration() { return bay() ? BAY_DURATION : DURATION; }

    float progress() { return MathUtils.clamp(seconds / duration(), 0, 1); }

    boolean boarding() { return event.release() == BoardScene.Release.BOARD; }

    /** Into or out of the carrier's bay, through its door, rather than onto or off its hull. */
    boolean bay() { return event.release().bay(); }

    boolean embarking() { return event.release() == BoardScene.Release.EMBARK; }

    boolean thrown() { return !boarding() && !bay() && event.release() != BoardScene.Release.CLIMB_DOWN; }

    /** Each suit starts one burst when its own posed feet first reach open water. */
    Map<String, WaterEntry> waterEntries(BoardScene scene, UnitPose pose) {
        if (boarding() || bay()) { return Map.of(); }
        entries.values().removeIf(entry -> entry.start > seconds);
        if (pose == null) { return entries; }
        // One top-level container per suit. Skip its limbs before sampling the next member.
        for (int i = 0; i < pose.joints().size();) {
            var member = pose.joints().get(i);
            i = member.after();
            if (entries.containsKey(member.id)) { continue; }
            var bounds = member.bounds().mul(pose.transform);
            if (!bounds.isValid()) { continue; }
            var center = bounds.getCenter(new Vector3());
            var tile = BoardGeometry.tile(scene, center.x, center.y);
            if (tile == null || tile.waterDepth() <= 0 || tile.frozen() || tile.liquid().molten()) { continue; }
            float level = BoardGeometry.waterZ(tile);
            if (bounds.min.z <= level) {
                center.z = level + .25f;
                entries.put(member.id, new WaterEntry(center, seconds));
            }
        }
        return entries;
    }

    /**
     * The door a unit goes into or comes out of its carrier by: the middle of the rear of the carrier's {@code hull}
     * (models face +y), at its base, where {@code pose} draws it.
     */
    static Vector3 door(UnitPose hull, Matrix4 pose) {
        var box = hull.local();
        return new Vector3(box.getCenterX(), box.min.y, box.min.z).mul(pose);
    }

    float grip() { return boarding() ? UnitAttack.smooth(progress()) : 1 - UnitAttack.smooth(progress() * 4); }

    /**
     * A unit with no figures to walk goes into a bay whole: it slides from its place to the door and shrinks into it
     * over the last of the way, or grows out of it and slides to its place.
     *
     * @return how far its placement moved toward the door
     */
    Vector3 slide(Matrix4 transform, Vector3 door) {
        float reach = UnitAttack.smooth(embarking() ? progress() : 1 - progress());
        float size = Math.max(.001f, 1 - UnitAttack.smooth((reach - .4f) / .6f));
        Vector3 origin = transform.getTranslation(new Vector3());
        Vector3 shift = new Vector3(door).sub(origin).scl(reach);
        transform.mulLeft(new Matrix4().setToTranslation(new Vector3(origin).add(shift)).scale(size, size, size)
              .translate(-origin.x, -origin.y, -origin.z));
        return shift;
    }

    /** Exact endpoints with zero terminal velocity; a lateral bow keeps same-hex falls outside the hull. */
    static Vector3 trajectory(Vector3 origin, Vector3 destination, Vector3 outward, float progress,
          float lift, float clearance, Vector3 result) {
        float t = MathUtils.clamp(progress, 0, 1);
        float travel = UnitAttack.smooth(t);
        float arc = 16 * t * t * (1 - t) * (1 - t);
        return result.set(origin).lerp(destination, travel).mulAdd(outward, clearance * arc).add(0, 0, lift * arc);
    }
}
