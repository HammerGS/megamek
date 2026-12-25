/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import megamek.common.units.EntityMovementType;
import megamek.common.units.ProneCause;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector3;

/** A render-only timeline; advancing it never writes to Entity or MovePath. */
final class UnitMotion {
    // Animation-clock seconds, independent of hex/model scale. Normal playback advances this clock at half real time.
    static final double WALK_SECONDS_PER_HEX = .2;
    static final double RUN_SECONDS_PER_HEX = WALK_SECONDS_PER_HEX / 1.5;
    static final double SPRINT_SECONDS_PER_HEX = WALK_SECONDS_PER_HEX / 2;
    static final double JUMP_SECONDS_PER_HEX = .175;
    /**
     * An airborne fighter's pace: far quicker than any ground unit's, and its whole flight within
     * {@link #FLIGHT_MAX_SECONDS}, however many hexes its velocity carries it.
     */
    static final double FLIGHT_SECONDS_PER_HEX = .035;
    static final double FLIGHT_MAX_SECONDS = 1.6;
    private static final double FLIGHT_TURN_SECONDS_PER_FACING = .06;
    private static final double JUMP_DURATION_SCALE = 1.1;
    static final double MIN_UNIT_SPEED = .65;
    static final double MAX_UNIT_SPEED = 2.5;
    /** The hexes over which travel would reach its pace from nothing, and brakes to a stop. */
    static final double RAMP_HEXES = 2.5;
    /**
     * The share of its pace at which travel sets off, gaining speed as it would have from nothing: from nothing, a unit
     * spent 3.2 hex paces in its first hex, most of the ramp's time. A stretch too short to brake from it sets off slower.
     */
    static final double LAUNCH_SPEED = .3;
    static final double DEFAULT_SPEED_GAIN_PER_HEX = .03;
    private static final double TURN_SPEED_DROP_PER_FACING = .3;
    private static final double MIN_CORNER_SPEED = .5;
    private static final double CORNER_RADIUS_HEXES = .35;
    private static final double REFERENCE_MOVE_MP = 4;
    private static final double REFERENCE_JUMP_MP = 3;
    static final double TURN_SECONDS_PER_FACING = .25;
    static final double POSTURE_SECONDS = .4;
    private static final double BLEND_SECONDS = .18;
    /** After a fall lands, the body rebounds off the ground and settles: for how long, and how far back up it tips. */
    static final double REBOUND_SECONDS = .16;
    private static final float REBOUND = .08f;
    static final float FORMATION_SETTLE_SECONDS = .3f;
    static final float JUMP_DESTINATION_CLEARANCE = 3;
    private static final float JUMP_ARC_LIFT = 1;
    // Reference visual acceleration at 1g, before jump pacing; horizontal range never scales it.
    private static final double JUMP_GRAVITY = 20;
    private static final double MIN_JUMP_GRAVITY = .25;
    private static final double POWERED_JUMP_FRACTION = .2;
    static final float MAX_JUMP_TILT = 28;
    private static final float DESCENT_FLAME = .45f;
    static final float BOARD_SECONDS = .45f;
    static final float UNLOAD_SECONDS = .6f;
    static final double LANDING_GEAR_SECONDS = .45;
    // Maximum start-time jitter on the animation clock. Zero restores synchronized group movement.
    static final double GROUP_START_JITTER_SECONDS = .16;

    enum Speed {
        HALF("0.5x", .5), NORMAL("1x", 1), DOUBLE("2x", 2), QUADRUPLE("4x", 4), INSTANT("", 0);

        final String label;
        final double rate;

        Speed(String label, double multiplier) {
            this.label = label;
            rate = multiplier * .5;
        }

        Speed next() {
            return values()[(ordinal() + 1) % values().length];
        }
    }
    /** Powered ascent opposes gravity; descent follows it. Horizontal travel may add supported airtime at the apex. */
    private record JumpArc(float start, float end, float apex, double ascent, double descent, double duration, Easing horizontal) {
        float progress(double seconds) {
            return horizontal.progress(seconds * horizontal.duration() / duration);
        }

        float elevation(double seconds) {
            if (seconds < ascent) {
                return start + (apex - start) * lift(seconds / ascent);
            }
            if (seconds > duration - descent) {
                return end + (apex - end) * lift((duration - seconds) / descent);
            }
            return apex;
        }

        float descentProgress(double seconds) {
            return (float) Math.clamp((seconds - duration + descent) / descent, 0, 1);
        }

        float tilt(double seconds, double horizontalDistance) {
            // Sample the trajectory, independent of rendering frame rate; exhaust inherits the resulting body pose.
            double delta = .001;
            double horizontalSpeed = horizontalDistance * BoardGeometry.height()
                  * (progress(seconds + delta) - progress(seconds - delta));
            double verticalSpeed = BoardGeometry.level() * (elevation(seconds + delta) - elevation(seconds - delta));
            float angle = (float) Math.toDegrees(Math.atan2(horizontalSpeed, Math.max(0, verticalSpeed)));
            double launch = Math.clamp(seconds / (ascent * POWERED_JUMP_FRACTION), 0, 1);
            // Finish recovery at the apex, before a fast low-gravity climb flattens its trajectory.
            double recover = Math.clamp((seconds - ascent * .75) / (ascent * .25), 0, 1);
            return (float) (Math.min(MAX_JUMP_TILT, angle) * launch * launch * (3 - 2 * launch)
                  * (1 - recover * recover * (3 - 2 * recover)));
        }

        /** Ease into launch or out of landing, with a parabolic approach to the apex and zero endpoint velocity. */
        private static float lift(double fraction) {
            double t = Math.clamp(fraction, 0, 1);
            if (t < POWERED_JUMP_FRACTION) {
                double u = t / POWERED_JUMP_FRACTION;
                return (float) (2 * POWERED_JUMP_FRACTION * u * u * u * (1 - u / 2));
            }
            return (float) (1 - (1 - t) * (1 - t) / (1 - POWERED_JUMP_FRACTION));
        }

        private static double timeAtHeight(double fraction) {
            double low = 0, high = 1;
            for (int i = 0; i < 24; i++) {
                double mid = (low + high) / 2;
                if (lift(mid) < fraction) { low = mid; } else { high = mid; }
            }
            return (low + high) / 2;
        }
    }
    private record Playback(List<BoardScene.Waypoint> path, double duration, JumpArc jump, EntityMovementType type,
          boolean transport, long sequence, List<Travel> travel, List<GearPause> gear, List<PosturePause> postures,
          List<Pivot> pivots, double stagger, double settle) {
        double end() { return duration + stagger + settle; }

        Pivot pivot(double seconds) {
            for (int i = 0; i < pivots.size(); i++) {
                var pivot = pivots.get(i);
                if (seconds < pivot.start) { break; }
                if (seconds < pivot.end) { return pivot; }
            }
            return null;
        }
    }

    /** Delayed children sample the same route and clock; they never own another movement timeline. */
    record Group(Playback playback, double seconds) {
        private double memberTime(int unit, String member) {
            int slot = Integer.parseInt(member.substring("trooper-".length()));
            return seconds - Math.floorMod(slot * 5 + unit * 3 + (int) playback.sequence(), 7) / 6.0 * playback.stagger();
        }

        Sample member(int unit, String member) {
            double time = memberTime(unit, member);
            if (time < 0 || time + 1e-9 >= playback.duration()) {
                return new Sample(false, EntityMovementType.MOVE_NONE, time < 0 ? 0 : 1, 0, 0, 1,
                      arrivalHeading(playback.path()), time < 0 ? Float.POSITIVE_INFINITY : (float) (time - playback.duration()), null);
            }
            return sample(playback, time, facing(playback, time));
        }

        Vector3 offset(int unit, String member) {
            return position(playback, memberTime(unit, member)).sub(position(playback, seconds));
        }
    }
    /** Cubic velocity ramps integrated to position; short routes lower peak speed at the same acceleration scale. */
    private record Easing(double baseDuration, double rampUp, double rampDown, double from, double peak, double to,
          double travelSeconds, double[] clock) {
        static Easing of(double seconds, double distance) {
            return of(seconds, distance, 0, 0);
        }

        static Easing of(double seconds, double distance, double from, double to) {
            if (distance == 0) {
                return new Easing(seconds * 2, seconds, seconds, 0, 1, 0, seconds, null);
            }
            double peak = Math.max(Math.max(from, to), Math.min(1,
                  Math.sqrt((distance / RAMP_HEXES + from * from + to * to) / 2)));
            double rampUp = 2 * RAMP_HEXES * seconds / distance * (peak - from);
            double rampDown = 2 * RAMP_HEXES * seconds / distance * (peak - to);
            double cruise = Math.max(0, seconds - (from + peak) * rampUp / 2 - (to + peak) * rampDown / 2) / peak;
            return new Easing(rampUp + cruise + rampDown, rampUp, rampDown, from, peak, to, seconds, null);
        }

        double duration() { return clock == null ? baseDuration : clock[clock.length - 1]; }

        double timeAtProgress(double progress) {
            double low = 0, high = duration();
            for (int i = 0; i < 24; i++) {
                double mid = (low + high) / 2;
                if (progress(mid) < progress) { low = mid; } else { high = mid; }
            }
            return (low + high) / 2;
        }

        /** Integrate the distance-dependent gain once; all consumers then sample this immutable clock. */
        Easing withSpeedGain(double offset, double distance, double totalDistance, double gain) {
            if (gain <= 0 || totalDistance <= 2 * RAMP_HEXES || distance == 0) {
                return this;
            }
            int segments = Math.max(128, (int) Math.ceil(distance * 64));
            double[] times = new double[segments + 1];
            double step = baseDuration / segments;
            for (int i = 1; i <= segments; i++) {
                double traveled = offset + distance * baseProgress((i - .5) * step);
                times[i] = times[i - 1] + step / speedGain(traveled, totalDistance, gain);
            }
            return new Easing(baseDuration, rampUp, rampDown, from, peak, to, travelSeconds, times);
        }

        private static double speedGain(double distance, double totalDistance, double gain) {
            double middle = totalDistance - 2 * RAMP_HEXES;
            double traveled = Math.clamp(distance - RAMP_HEXES, 0, middle);
            double blend = Math.min(.5, middle / 2);
            // Ease growth into and out of the middle, without moving either configured ramp boundary.
            if (traveled < blend) {
                traveled = blendGrowth(traveled, blend);
            } else if (traveled > middle - blend) {
                traveled = middle - blendGrowth(middle - traveled, blend);
            }
            return 1 + gain * traveled;
        }

        private static double blendGrowth(double distance, double blend) {
            double fraction = distance / blend;
            return distance * fraction * (2 - fraction);
        }

        float progress(double seconds) {
            double time = clock == null ? seconds : baseDuration * distanceProgress(clock, seconds / duration());
            return (float) baseProgress(time);
        }

        private double baseProgress(double seconds) {
            if (baseDuration == 0) {
                return seconds < 0 ? 0 : 1;
            }
            double time = Math.clamp(seconds, 0, baseDuration);
            if (time < rampUp) {
                return (from * time + (peak - from) * rampDistance(time, rampUp)) / travelSeconds;
            }
            if (time > baseDuration - rampDown) {
                double remaining = baseDuration - time;
                return 1 - (to * remaining + (peak - to) * rampDistance(remaining, rampDown)) / travelSeconds;
            }
            return ((from + peak) * rampUp / 2 + peak * (time - rampUp)) / travelSeconds;
        }

        private static double rampDistance(double time, double ramp) {
            double t = time / ramp;
            return ramp * t * t * t * (1 - t / 2);
        }
    }
    /** Prefix distances keep the feet in phase across pivots, reversals and extra waypoint records. */
    private record Travel(double start, double end, Easing easing, double[] distances, float steps, float stride,
          float direction, float pivots, float pivot) {
        double distance() { return distances[distances.length - 1]; }

        Travel timed(double start, double end, Easing easing) {
            return new Travel(start, end, easing, distances, steps, stride, direction, pivots, pivot);
        }
    }
    /**
     * The feet can finish a turn while the first stride begins, or start one while braking. Preserve the
     * midpoint and heading of the turn. The two cubics meet there with the same angular velocity.
     */
    private record Pivot(double start, double middle, double end, float from, float turns, float before,
                         double rampIn, double rampOut) {
        float fraction(double seconds) {
            boolean entry = seconds < middle;
            double half = entry ? middle - start : end - middle;
            double t = (entry ? seconds - start : end - seconds) / half;
            double slope = 3 * half / (end - start);
            double part = .5 * t * t * (3 - 2 * t + (t - 1) * slope);
            return (float) (entry ? part : 1 - part);
        }

        /** Blend each foot's turning arc with the adjacent straight or lateral stride. */
        float turn(double seconds) {
            double weight = seconds < middle ? (seconds - start) / rampIn : (end - seconds) / rampOut;
            return Math.copySign(60 * (float) smooth(Math.min(1, weight)), turns);
        }
    }

    private record GearPause(int waypoint, boolean retract, double start, double end) { }
    private record PosturePause(BoardScene.Waypoint from, BoardScene.Waypoint to, double start, double end,
          double blend, double launch) {
        // Only the last stride overlaps a ground fall. Finish the handoff before splash or impact.
        double elapsed(double seconds) {
            double t = seconds - start;
            if (t >= blend) { return t; }
            if (t <= -blend) { return 0; }
            return t + blend * smooth((blend - t) / (2 * blend));
        }

        double travelTime(double seconds) {
            double t = (seconds - start + 2 * blend) / (3 * blend);
            return seconds - blend * smooth(t);
        }

        // Start the next stride at rest, then meet the route clock at full speed.
        double leaving(double seconds) {
            double t = seconds - end + launch;
            return end + t * t / (4 * launch);
        }
    }
    /**
     * How a unit stands or lies. While it falls or gets up, {@code upright} and {@code lying} are its facings standing
     * and lying, in degrees; NaN otherwise.
     */
    record Posture(float crouch, float fallen, megamek.common.units.FallSide side, boolean rising, float progress, float kneel,
          float upright, float lying) {
        static final float ROLL_END = .8f;

        static Posture of(ProneCause cause, megamek.common.units.FallSide side, boolean hullDown) {
            return new Posture(cause == ProneCause.VOLUNTARY ? 1 : 0,
                  cause == ProneCause.FORCED || cause == ProneCause.UNKNOWN ? 1 : 0, side, false, 1,
                  hullDown && (cause == null || cause == ProneCause.NONE) ? 1 : 0, Float.NaN, Float.NaN);
        }
        static Posture of(BoardScene.Waypoint point) {
            return of(point.proneCause(), point.fallSide(), Boolean.TRUE.equals(point.hullDown()));
        }

        /**
         * How far the body is turned from the facing the unit reports, in degrees counterclockwise, while it falls, lies
         * or gets up ({@link #lyingTurn}); it turns only by the least that takes as it goes down, and never spins.
         */
        float turn() {
            if (fallen == 0) { return 0; }
            float turned = lyingTurn(side);
            if (Float.isNaN(lying)) { return turned; }
            // The reported facing turns from upright to lying with the fall (facing); the body, to lying less that turn.
            return (shortest(upright, lying) - shortest(upright, lying - turned)) * fallen;
        }

        /**
         * How far a fallen body lies turned from its facing, in degrees counterclockwise. It falls onto the side it fell
         * on, which leads it down. Total Warfare turns the facing to where the unit fell, so the body lies with its head
         * along its facing; Core keeps the facing, and so does the body.
         */
        static float lyingTurn(megamek.common.units.FallSide side) {
            return megamek.common.game.Game.rulesManager instanceof megamek.common.rules.totalwarfare.TWRulesManager
                  ? lead(side) : 0;
        }

        /** Tipped {@code degrees} over onto the side the unit falls on, in the body's own frame. */
        static Quaternion tip(megamek.common.units.FallSide side, float degrees) {
            return new Quaternion(tipAxis(side), degrees);
        }

        static Vector3 tipAxis(megamek.common.units.FallSide side) {
            float lead = lead(side);
            return new Vector3(-MathUtils.cosDeg(lead), MathUtils.sinDeg(lead), 0);
        }

        /**
         * Getting up, {@code progress} of the way, in the body's own frame. Lying turned as it fell ({@link #lyingTurn}),
         * with its head along its facing it rolls onto its front as it stands. Otherwise it gets up the way it fell.
         */
        static Quaternion rising(megamek.common.units.FallSide side, float progress) {
            float turned = lyingTurn(side);
            if (turned == 0) { return tip(side, 90 * (1 - progress)); }
            // Roll around the body's length, easing out before the feet take over the turn.
            return tip(megamek.common.units.FallSide.FRONT, 90 * (1 - progress))
                  .mul(new Quaternion(Vector3.Z, turned * (1 - roll(progress, ROLL_END))));
        }

        static float roll(float progress, float duration) {
            float t = Math.min(1, progress / duration);
            return t + t * t * (1 - t);
        }

        /** Where the side the unit falls on faces, in degrees clockwise from its front. */
        static float lead(megamek.common.units.FallSide side) {
            return side == null ? 0 : switch (side) {
                case FRONT -> 0;
                case RIGHT -> 90;
                case REAR -> 180;
                case LEFT -> -90;
            };
        }

        /** The turn from one heading to another the short way, in degrees, as {@link MathUtils#lerpAngleDeg} turns. */
        static float shortest(float from, float to) {
            return ((to - from) % 360 + 540) % 360 - 180;
        }
    }
    record LandingGear(float deployment, BoardScene.Waypoint ground) { }
    enum Stage { BOARD, DRIVE, UNLOAD }
    record JumpJets(long sequence, float flame, float smoke, float seconds, Playback playback) {
        float smoke(double seconds) { return 1 - progress(playback, seconds); }
        float tilt() {
            return playback.jump().tilt(seconds, horizontalDistance(playback.path().getFirst(), playback.path().getLast()));
        }
    }
    record Boarding(long sequence, Stage stage, float progress, int origin, int destination, float arrivalHeading,
          List<BoardScene.Waypoint> path) {
        Vector3 position(float progress) {
            float step = Math.clamp(progress, 0, 1) * (path.size() - 1);
            int index = Math.min((int) step, path.size() - 2);
            return curve(path, index, step - index, false);
        }

        float heading(float progress) {
            float step = Math.clamp(progress, 0, 1) * (path.size() - 1);
            int index = Math.min((int) step, path.size() - 2);
            var tangent = curve(path, index, step - index, true);
            if (tangent.x == 0 && tangent.y == 0) {
                return MathUtils.lerpAngleDeg(path.get(index).facing() * 60, path.get(index + 1).facing() * 60, step - index);
            }
            return MathUtils.atan2(tangent.x, tangent.y) * MathUtils.radiansToDegrees;
        }
    }
    /** Derived from this timeline; animation never guesses movement type or posture from the final Entity. */
    record Sample(boolean moving, EntityMovementType type, float progress, float steps, float turn,
          float forward, float heading, float settledSeconds, ProneCause proneCause, Boarding boarding, JumpJets jets,
          BoardScene.AeroState aeroState, LandingGear gear, long sequence, Group group, Posture posture, float lateral,
          float stride, float pivots, float activity) {
        Sample(boolean moving, EntityMovementType type, float progress, float steps, float turn,
              float forward, float heading, float settledSeconds, ProneCause proneCause, Boarding boarding, JumpJets jets,
              BoardScene.AeroState aeroState, LandingGear gear, long sequence, Group group) {
            this(moving, type, progress, steps, turn, forward, heading, settledSeconds, proneCause, boarding, jets, aeroState, gear, sequence, group,
                  null, 0, forward < -.001f ? -steps : steps, 0, envelope(moving, progress));
        }
        Sample(boolean moving, EntityMovementType type, float progress, float steps, float turn,
              float forward, float heading, float settledSeconds, ProneCause proneCause) {
            this(moving, type, progress, steps, turn, forward, heading, settledSeconds, proneCause, null, null, null, null, 0, null);
        }

        private static float envelope(boolean moving, float progress) {
            return moving ? Math.clamp(Math.min(progress, 1 - progress) * 12, 0, 1) : 0;
        }

        /** Keep the grounded footprint while gear moves, even when the final game snapshot already has one flight hex. */
        BoardScene.Unit placement(BoardScene.Unit unit) {
            if (gear == null || gear.ground().footprint().isEmpty()) {
                return unit;
            }
            return new BoardScene.Unit(unit.id(), unit.part(), unit.name(), gear.ground(), unit.image(), unit.sensorContact(),
                  unit.annotations(), unit.height(), false, unit.model(), unit.outlineRgb(), gear.ground().footprint(), unit.attachment(), unit.heat());
        }

        BoardScene.AeroState aeroState(BoardScene.Unit unit) {
            return moving ? aeroState : unit.location().aeroState();
        }

        boolean airborne(BoardScene.Unit unit) {
            var state = aeroState(unit);
            return state == null ? unit.airborne() : state != BoardScene.AeroState.LANDED;
        }

        Sample member(int unit, String container) {
            return group == null || container == null || !container.startsWith("trooper-") ? this : group.member(unit, container);
        }
        static final Sample STILL = new Sample(false, EntityMovementType.MOVE_NONE, 1, 0, 0, 1, 0,
              Float.POSITIVE_INFINITY, null);
    }
    private final ArrayDeque<Playback> remaining = new ArrayDeque<>();
    private final BoardSurface.Cache surfaces;
    private final Vector3 position = new Vector3();
    private float facing;
    private double elapsed;
    private float arrivalHeading;
    private float settledSeconds = Float.POSITIVE_INFINITY;
    private long sequence;
    private Boarding arrival;
    private Playback arrivedGroup;
    private Playback arrivedPlayback;
    private ProneCause arrivedProne;

    public UnitMotion(BoardScene.Waypoint initial) {
        this(initial, new BoardSurface.Cache());
    }

    UnitMotion(BoardScene.Waypoint initial, BoardSurface.Cache surfaces) {
        this.surfaces = surfaces;
        snap(initial);
    }

    public void snap(BoardScene.Waypoint location) {
        remaining.clear();
        position.set(BoardGeometry.center(location.coords(), location.elevation()));
        facing = location.facing() * 60;
        arrivalHeading = facing;
        settledSeconds = Float.POSITIVE_INFINITY;
        arrival = null;
        arrivedGroup = null;
        arrivedPlayback = null;
        arrivedProne = null;
        elapsed = 0;
    }

    public void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP) {
        append(path, type, jumpMP, false);
    }

    public void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP, boolean transport) {
        append(path, type, jumpMP, transport, 0);
    }

    void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP, boolean transport, int movementMP) {
        append(path, type, jumpMP, transport, movementMP, 0);
    }

    void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP, boolean transport, int movementMP, int members) {
        append(path, type, jumpMP, transport, movementMP, members, DEFAULT_SPEED_GAIN_PER_HEX, 1);
    }

    void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP, boolean transport, int movementMP, int members,
          double speedGainPerHex, double gravity) {
        append(path, type, jumpMP, transport, movementMP, members, speedGainPerHex, gravity, false);
    }

    /** {@code through}: the unit does not brake for the path's end, where what follows takes it on (#rampTravel). */
    void append(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP, boolean transport, int movementMP, int members,
          double speedGainPerHex, double gravity, boolean through) {
        if (path.isEmpty()) {
            return;
        }
        List<BoardScene.Waypoint> points = new ArrayList<>();
        if (isMoving()) {
            points.add(remaining.getLast().path().getLast());
        }
        for (BoardScene.Waypoint point : path) {
            if (points.isEmpty() || !points.getLast().samePose(point)) {
                points.add(point);
            } else if (!point.footprint().isEmpty()) {
                points.set(points.size() - 1, point);
            }
        }
        if (!isMoving()) {
            snap(points.getFirst());
        }
        if (points.size() < 2) {
            return;
        }
        if (type != EntityMovementType.MOVE_JUMP) {
            blendTravelTurns(points);
        }
        transport &= type != EntityMovementType.MOVE_JUMP;
        remaining.add(playback(List.copyOf(points), type, jumpMP, transport, ++sequence, movementMP,
              members > 1 && !transport ? GROUP_START_JITTER_SECONDS : 0,
              members > 0 && !transport ? FORMATION_SETTLE_SECONDS : 0, Math.max(0, speedGainPerHex), gravity, through));
    }

    /** A failed check on the next step cannot change the approach to this corner. */
    private static boolean canTurnThrough(BoardScene.Waypoint from, BoardScene.Waypoint at, BoardScene.Waypoint to) {
        return !from.coords().equals(at.coords()) && !at.coords().equals(to.coords())
              && !changesGear(from, at) && !changesGear(at, to) && !changesPosture(from, at)
              && (!changesPosture(at, to) || falls(at, to));
    }

    /** Only the render copy folds intermediate facing steps into travel. */
    private static void blendTravelTurns(List<BoardScene.Waypoint> path) {
        for (int first = 1; first < path.size() - 1; first++) {
            int last = first;
            while (last + 1 < path.size() && path.get(first).samePoseExceptFacing(path.get(last + 1))) {
                last++;
            }
            if (last > first && last < path.size() - 1
                  && canTurnThrough(path.get(first - 1), path.get(last), path.get(last + 1))
                  && Math.abs(UpperBodyTurn.shortestTurn(heading(path.get(last), path.get(last + 1))
                        - heading(path.get(first - 1), path.get(first)))) < 179.99) {
                path.subList(first, last).clear();
            }
        }
    }

    static boolean changesGear(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        return from != null && from.aeroState() != null && to.aeroState() != null
              && (from.aeroState() == BoardScene.AeroState.LANDED) != (to.aeroState() == BoardScene.AeroState.LANDED);
    }

    /** Each leg earns its own travel time. Boarding and gear dwell never make the intervening travel faster. */
    private static Playback playback(List<BoardScene.Waypoint> path, EntityMovementType type, int jumpMP,
          boolean transport, long sequence, int movementMP, double stagger, double settle, double speedGainPerHex, double gravity,
          boolean through) {
        List<PosturePause> postures = new ArrayList<>();
        if (type == EntityMovementType.MOVE_JUMP) {
            JumpArc arc = jumpArc(path, jumpMP, gravity);
            double end = addPosture(postures, path.getFirst(), path.getLast(), arc.duration(), 0);
            return new Playback(path, end, arc, type, false, sequence,
                  List.of(), List.of(), List.copyOf(postures), List.of(), stagger, settle);
        }
        // A fighter in flight is already at speed: it neither sets off from nothing nor brakes to a stop.
        double flightPace = flightPace(path);
        boolean ramps = type != EntityMovementType.MOVE_NONE && flightPace == 0;
        double time = transport ? BOARD_SECONDS : 0;
        List<GearPause> gear = new ArrayList<>();
        List<Travel> travel = new ArrayList<>();
        int blockStart = 0;
        float steps = 0, stride = 0, pivots = 0;
        for (int i = 1; i < path.size(); i++) {
            var from = path.get(i - 1);
            var to = path.get(i);
            boolean standing = changesPosture(from, to) && (to.proneCause() == null || to.proneCause() == ProneCause.NONE)
                  && !Boolean.TRUE.equals(to.hullDown());
            if (standing) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                time = addPosture(postures, from, to, time, 0);
                blockStart = travel.size();
            }
            boolean changes = changesGear(path.get(i - 1), path.get(i));
            boolean takeoff = path.get(i - 1).aeroState() == BoardScene.AeroState.LANDED;
            if (changes && takeoff) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                gear.add(new GearPause(i - 1, true, time, time + LANDING_GEAR_SECONDS));
                time += LANDING_GEAR_SECONDS;
                blockStart = travel.size();
            }
            double[] distances = travelDistances(path, i - 1);
            double seconds = flightPace > 0
                  ? flightSeconds(path.get(i - 1), path.get(i), distances[distances.length - 1], flightPace)
                  : travelSeconds(path.get(i - 1), path.get(i), distances[distances.length - 1], type, movementMP);
            float distance = (float) distances[distances.length - 1];
            boolean turningInPlace = seconds > 0 && distance == 0;
            float pivot = turningInPlace ? pivotTurn(from, to) : 0;
            // The server normally sends an in-place stand followed by a separate step or turn.
            // Only overlap a real departure. A stand alone, a new fall or a gear change stays in place.
            if (ramps && !transport && !changes && (distance > 0 || pivot != 0) && !postures.isEmpty()) {
                var rise = postures.getLast();
                if (rise.end() == time && rise.to().proneCause() == ProneCause.NONE && falls(rise.to(), rise.from())) {
                    postures.set(postures.size() - 1, new PosturePause(rise.from(), rise.to(), rise.start(),
                          rise.end(), 0, Math.min(BLEND_SECONDS, seconds)));
                }
            }
            // One acceleration curve per uninterrupted turn, including turns longer than 180 degrees.
            if (turningInPlace && (i == 1 || pivot * pivotTurn(path.get(i - 2), from) <= 0)) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                blockStart = travel.size();
            }
            double end = time + seconds;
            float direction = distance > 0 && MathUtils.cosDeg(heading(from, to) - from.facing() * 60) < -.001f ? -1 : 1;
            travel.add(new Travel(time, end, null, distances, steps, stride, direction, pivots, Math.abs(pivot)));
            steps += distance;
            stride += distance * direction;
            pivots += Math.abs(pivot);
            time = end;
            if (turningInPlace && (i + 1 == path.size() || pivot * pivotTurn(to, path.get(i + 1)) <= 0)) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                blockStart = travel.size();
            }
            if (changes && !takeoff) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                gear.add(new GearPause(i, false, time, time + LANDING_GEAR_SECONDS));
                time += LANDING_GEAR_SECONDS;
                blockStart = travel.size();
            }
            if (!standing && changesPosture(from, to)) {
                if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex); }
                double postureStart = type == EntityMovementType.MOVE_NONE
                      ? Math.max(travel.getLast().start(), time - POSTURE_SECONDS) : time;
                double blend = ramps && !changes && distance > 0 && falls(from, to)
                      ? Math.min(BLEND_SECONDS, (time - travel.getLast().start()) * .5) : 0;
                time = Math.max(time, addPosture(postures, from, to, postureStart, blend));
                blockStart = travel.size();
            }
        }
        if (ramps) { time += rampTravel(travel, blockStart, path, speedGainPerHex, through ? 1 : 0); }
        return new Playback(path, time + (transport ? UNLOAD_SECONDS : 0), null, type, transport, sequence,
              List.copyOf(travel), List.copyOf(gear), List.copyOf(postures),
              ramps && pivots > 0 ? pivotBlends(path, travel, postures) : List.of(), stagger, settle);
    }

    private static List<Pivot> pivotBlends(List<BoardScene.Waypoint> path, List<Travel> travel, List<PosturePause> postures) {
        List<Pivot> pivots = new ArrayList<>();
        int posture = 0;
        for (int i = 0; i < travel.size(); i++) {
            var first = travel.get(i);
            if (first.pivot() == 0) { continue; }
            int begin = i;
            float turns = pivotTurn(path.get(i), path.get(i + 1));
            while (i + 1 < travel.size() && travel.get(i + 1).easing() == first.easing()) {
                i++;
                turns += pivotTurn(path.get(i), path.get(i + 1));
            }
            var last = travel.get(i);
            double lead = 0, tail = 0;
            double window = Math.min(BLEND_SECONDS, (last.end() - first.start()) / 3);
            while (posture < postures.size() && postures.get(posture).end() <= first.start()) {
                var pause = postures.get(posture++);
                if (pause.end() == first.start()) { lead = pause.launch(); }
            }
            if (begin > 0) {
                var before = travel.get(begin - 1);
                if (before.distance() > 0 && Math.abs(before.end() - first.start()) < 1e-9) {
                    lead = Math.min(window, .5 * (before.end() - before.start()));
                }
            }
            if (i + 1 < travel.size()) {
                var after = travel.get(i + 1);
                if (after.distance() > 0 && Math.abs(last.end() - after.start()) < 1e-9) {
                    tail = Math.min(window, .5 * (after.end() - after.start()));
                }
            }
            pivots.add(new Pivot(first.start() - lead, (first.start() + last.end()) * .5, last.end() + tail,
                  path.get(begin).facing(), turns, first.pivots(), lead > 0 ? lead : window, tail > 0 ? tail : window));
        }
        return List.copyOf(pivots);
    }

    private static float pivotTurn(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        // A single waypoint can carry both the recovery and its new facing.
        boolean pivot = from.samePoseExceptFacing(to) || (from.coords().equals(to.coords()) && from.elevation() == to.elevation()
              && to.proneCause() == ProneCause.NONE && falls(to, from));
        return pivot ? UpperBodyTurn.shortestTurn((to.facing() - from.facing()) * 60) / 60 : 0;
    }

    static boolean changesPosture(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        return from != null && ((from.proneCause() != null && to.proneCause() != null && from.proneCause() != to.proneCause())
              || (from.hullDown() != null && to.hullDown() != null && !from.hullDown().equals(to.hullDown())));
    }

    /** A visible, adjacent relocation or fall without a supplied path. Deployment/teleports stay instantaneous. */
    static boolean forcedChange(BoardScene.Unit before, BoardScene.Unit after) {
        if (before == null || before.sensorContact() || after.sensorContact() || before.airborne() || after.airborne()) { return false; }
        var from = before.location();
        var to = after.location();
        return from.coords().distance(to.coords()) == 1
              || from.coords().equals(to.coords()) && (changesPosture(from, to) || from.elevation() != to.elevation());
    }

    private static double addPosture(List<PosturePause> pauses, BoardScene.Waypoint from, BoardScene.Waypoint to, double time, double blend) {
        if (!changesPosture(from, to)) {
            return time;
        }
        pauses.add(new PosturePause(from, to, time, time + POSTURE_SECONDS, blend, 0));
        return time + POSTURE_SECONDS;
    }

    private static double rampTravel(List<Travel> travel, int first, List<BoardScene.Waypoint> path, double speedGainPerHex) {
        return rampTravel(travel, first, path, speedGainPerHex, 0);
    }

    /**
     * Anticipate corners, preserve their exit momentum, and build speed through the middle of the continuous route, which
     * ends at no more than {@code arrival} of the pace: 0 stops there.
     */
    private static double rampTravel(List<Travel> travel, int first, List<BoardScene.Waypoint> path, double speedGainPerHex,
          double arrival) {
        if (first == travel.size()) {
            return 0;
        }
        double start = travel.get(first).start(), duration = travel.getLast().end() - start;
        if (duration == 0) {
            return 0;
        }
        List<Integer> corners = new ArrayList<>();
        corners.add(first);
        for (int i = first + 1; i < travel.size(); i++) {
            if (cornerSpeed(path, i) < 1) {
                corners.add(i);
            }
        }
        corners.add(travel.size());
        double[] distances = new double[corners.size() - 1];
        double[] speeds = new double[corners.size()];
        speeds[0] = LAUNCH_SPEED;
        for (int block = 0; block < distances.length; block++) {
            for (int i = corners.get(block); i < corners.get(block + 1); i++) {
                distances[block] += travel.get(i).distance();
            }
            speeds[block + 1] = block == distances.length - 1 ? arrival : cornerSpeed(path, corners.get(block + 1));
            speeds[block + 1] = Math.min(speeds[block + 1], Math.sqrt(speeds[block] * speeds[block] + distances[block] / RAMP_HEXES));
        }
        // Short stretches may never reach the corner cap; propagate braking requirements back from the destination.
        for (int block = distances.length - 1; block >= 0; block--) {
            speeds[block] = Math.min(speeds[block], Math.sqrt(speeds[block + 1] * speeds[block + 1] + distances[block] / RAMP_HEXES));
        }
        double time = start, offset = 0, totalDistance = Arrays.stream(distances).sum();
        for (int block = 0; block < distances.length; block++) {
            int begin = corners.get(block), end = corners.get(block + 1);
            double oldStart = travel.get(begin).start(), seconds = travel.get(end - 1).end() - oldStart;
            Easing easing = Easing.of(seconds, distances[block], speeds[block], speeds[block + 1])
                  .withSpeedGain(offset, distances[block], totalDistance, speedGainPerHex);
            offset += distances[block];
            double scale = seconds == 0 ? 1 : easing.duration() / seconds;
            for (int i = begin; i < end; i++) {
                Travel leg = travel.get(i);
                travel.set(i, leg.timed(time + (leg.start() - oldStart) * scale,
                      time + (leg.end() - oldStart) * scale, easing));
            }
            time = travel.get(end - 1).end();
        }
        return time - start - duration;
    }

    private static double horizontalDistance(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        return Math.hypot(BoardGeometry.centerX(to.coords()) - BoardGeometry.centerX(from.coords()),
              BoardGeometry.centerY(to.coords()) - BoardGeometry.centerY(from.coords())) / BoardGeometry.height();
    }

    private static double travelDistance(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        double vertical = (to.elevation() - from.elevation()) * BoardGeometry.level() / BoardGeometry.height();
        return Math.hypot(horizontalDistance(from, to), vertical);
    }

    private static double unitSpeed(int mp, double reference) {
        return mp <= 0 ? 1 : Math.clamp(mp / reference, MIN_UNIT_SPEED, MAX_UNIT_SPEED);
    }

    private static double travelSeconds(BoardScene.Waypoint from, BoardScene.Waypoint to, double distance,
          EntityMovementType type, int movementMP) {
        double pace = switch (type) {
            case MOVE_NONE -> .45;
            case MOVE_SPRINT, MOVE_VTOL_SPRINT, MOVE_SKID -> SPRINT_SECONDS_PER_HEX;
            case MOVE_RUN, MOVE_VTOL_RUN, MOVE_SUBMARINE_RUN, MOVE_OVER_THRUST -> RUN_SECONDS_PER_HEX;
            default -> WALK_SECONDS_PER_HEX;
        };
        double unitSpeed = unitSpeed(movementMP, REFERENCE_MOVE_MP);
        if (movementMP > 0) {
            // The game already includes walking/running/sprinting and damage/heat modifiers in this MP snapshot.
            pace = WALK_SECONDS_PER_HEX / unitSpeed;
        }
        double turn = Math.abs(UpperBodyTurn.shortestTurn((to.facing() - from.facing()) * 60))
              / 60 * TURN_SECONDS_PER_FACING / unitSpeed;
        // Moving turns are timed by their speed cap. Only a standalone pivot needs a stationary interval; a fall turns
        // the unit as it goes down, not before.
        return distance > 0 ? distance * pace : falls(from, to) ? 0 : turn;
    }

    /** An airborne flight's seconds per hex, or 0 when the path is not one: it takes off or lands on the way. */
    private static double flightPace(List<BoardScene.Waypoint> path) {
        if (path.size() < 2 || path.stream().anyMatch(point -> point.aeroState() != BoardScene.AeroState.AIRBORNE)) {
            return 0;
        }
        double distance = 0;
        for (int i = 1; i < path.size(); i++) {
            distance += travelDistance(path.get(i - 1), path.get(i));
        }
        return distance == 0 ? FLIGHT_SECONDS_PER_HEX : Math.min(FLIGHT_SECONDS_PER_HEX, FLIGHT_MAX_SECONDS / distance);
    }

    private static double flightSeconds(BoardScene.Waypoint from, BoardScene.Waypoint to, double distance, double pace) {
        return distance > 0 ? distance * pace
              : Math.abs(UpperBodyTurn.shortestTurn((to.facing() - from.facing()) * 60)) / 60 * FLIGHT_TURN_SECONDS_PER_FACING;
    }

    private static JumpArc jumpArc(List<BoardScene.Waypoint> points, int jumpMP, double gravity) {
        BoardScene.Waypoint start = points.getFirst();
        BoardScene.Waypoint end = points.getLast();
        float ceiling = start.elevation() + Math.max(0, jumpMP);
        float apex = Math.max(Math.max(start.elevation(), end.elevation()),
              Math.min(ceiling, end.elevation() + JUMP_DESTINATION_CLEARANCE));
        for (BoardScene.Waypoint point : points) {
            apex = Math.max(apex, Math.min(ceiling, point.elevation()));
        }
        // At zero/very low gravity, the packs provide a bounded assisted arc and a positive landing acceleration.
        double effectiveGravity = Math.max(MIN_JUMP_GRAVITY, Double.isFinite(gravity) ? gravity : 1);
        float clearance = points.stream().map(BoardScene.Waypoint::elevation).max(Float::compare).orElse(0f) + JUMP_ARC_LIFT;
        apex = (float) Math.max(clearance, start.elevation() + (apex + JUMP_ARC_LIFT - start.elevation()) / effectiveGravity);
        // Gravity resists the powered climb. Squared resistance lets low-g jets reach even the taller arc sooner.
        double climbAcceleration = JUMP_GRAVITY / (effectiveGravity * effectiveGravity);
        double ascent = Math.sqrt(2 * (apex - start.elevation()) / (climbAcceleration * (1 - POWERED_JUMP_FRACTION)));
        double descent = Math.sqrt(2 * (apex - end.elevation()) / (JUMP_GRAVITY * effectiveGravity * (1 - POWERED_JUMP_FRACTION)));
        double distance = horizontalDistance(start, end);
        Easing horizontal = Easing.of(Math.max(.001, distance * JUMP_SECONDS_PER_HEX / unitSpeed(jumpMP, REFERENCE_JUMP_MP)), distance);
        double duration = Math.max(horizontal.duration(), ascent + descent);
        double dx = BoardGeometry.centerX(end.coords()) - BoardGeometry.centerX(start.coords());
        double dy = BoardGeometry.centerY(end.coords()) - BoardGeometry.centerY(start.coords());
        // Delay crossing raised intermediate waypoints until they are cleared, without slowing vertical flight.
        for (int index = 1; index < points.size() - 1; index++) {
            double progress = distance == 0 ? 0
                  : ((BoardGeometry.centerX(points.get(index).coords()) - BoardGeometry.centerX(start.coords())) * dx
                        + (BoardGeometry.centerY(points.get(index).coords()) - BoardGeometry.centerY(start.coords())) * dy) / (dx * dx + dy * dy);
            if (progress <= 0 || progress >= 1) { continue; }
            double time = horizontal.timeAtProgress(progress) / horizontal.duration();
            float elevation = points.get(index).elevation();
            if (elevation > start.elevation()) {
                duration = Math.max(duration, ascent * JumpArc.timeAtHeight((elevation - start.elevation()) / (apex - start.elevation())) / time);
            }
            if (elevation > end.elevation()) {
                duration = Math.max(duration, descent * JumpArc.timeAtHeight((elevation - end.elevation()) / (apex - end.elevation())) / (1 - time));
            }
        }
        return new JumpArc(start.elevation(), end.elevation(), apex,
              ascent * JUMP_DURATION_SCALE, descent * JUMP_DURATION_SCALE, duration * JUMP_DURATION_SCALE, horizontal);
    }

    public void advance(double seconds, double speed) {
        if (!isMoving()) {
            settledSeconds = speed <= 0 ? Float.POSITIVE_INFINITY : settledSeconds + (float) (Math.max(0, seconds) * speed);
            return;
        }
        if (speed <= 0) {
            finish();
            return;
        }
        elapsed += Math.max(0, seconds) * speed;
        while (isMoving() && elapsed + 1e-9 >= remaining.getFirst().end()) {
            Playback completed = remaining.removeFirst();
            BoardScene.Waypoint end = completed.path().getLast();
            position.set(BoardGeometry.center(end.coords(), end.elevation()));
            facing = end.facing() * 60;
            arrivalHeading = arrivalHeading(completed.path());
            arrival = boarding(completed, completed.duration());
            arrivedGroup = completed.stagger() > 0 ? completed : null;
            arrivedPlayback = completed;
            arrivedProne = end.proneCause();
            settledSeconds = (float) completed.settle();
            elapsed = Math.max(0, elapsed - completed.end());
        }
        if (!isMoving()) {
            settledSeconds += (float) elapsed;
            elapsed = 0;
            return;
        }
        Playback playback = remaining.getFirst();
        position.set(position(playback, elapsed));
        facing = facing(playback, elapsed);
    }

    private static float facing(Playback playback, double seconds) {
        var posture = posture(playback, seconds);
        if (posture != null && !posture.rising() && !Float.isNaN(posture.lying())) {
            // A fall turns the unit to its resolved facing as it goes down, from the way it faced as it began.
            return (posture.upright() + Posture.shortest(posture.upright(), posture.lying()) * posture.fallen() + 360) % 360;
        }
        return travelFacing(playback, seconds);
    }

    private static float travelFacing(Playback playback, double seconds) {
        var pivot = playback.pivot(seconds);
        if (pivot != null) {
            float angle = (pivot.from() + pivot.turns() * pivot.fraction(seconds)) * 60;
            return angle - 360 * (float) Math.floor(angle / 360);
        }
        float progress = progress(playback, seconds);
        if (playback.jump() != null) {
            return MathUtils.lerpAngleDeg(playback.path().getFirst().facing() * 60,
                  playback.path().getLast().facing() * 60, progress);
        }
        float step = progress * (playback.path().size() - 1);
        int index = Math.min((int) step, playback.path().size() - 2);
        var from = playback.path().get(index);
        var to = playback.path().get(index + 1);
        // A fall's change of facing is no turn on the way there: the fall makes it (facing).
        float toFacing = falls(from, to) ? from.facing() : to.facing();
        var tangent = curve(playback.path(), index, step - index, true);
        if (tangent.x == 0 && tangent.y == 0) {
            return MathUtils.lerpAngleDeg(from.facing() * 60, toFacing * 60, step - index);
        }
        float direction = MathUtils.atan2(tangent.x, tangent.y) * MathUtils.radiansToDegrees;
        float entry = heading(from, to);
        float exit = cornerRadius(playback.path(), index + 1) > 0
              ? heading(to, playback.path().get(index + 2)) : entry;
        // Heading offsets preserve reverse/lateral movement while the body follows the shared curve tangent.
        return (direction + MathUtils.lerpAngleDeg(from.facing() * 60 - entry,
              toFacing * 60 - exit, step - index) + 360) % 360;
    }

    /** Whether the unit falls over between the two waypoints. */
    static boolean falls(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        return from != null && Posture.of(to).fallen() > Posture.of(from).fallen();
    }

    /** How far down a fall is at {@code t} of its time: it topples, gathering speed until it hits the ground. */
    static float fall(float t) {
        t = Math.clamp(t, 0, 1);
        return t * t * (.4f + .6f * t);
    }

    private static Vector3 position(Playback playback, double seconds) {
        float progress = progress(playback, seconds);
        if (playback.jump() != null) {
            var start = playback.path().getFirst();
            var end = playback.path().getLast();
            var position = BoardGeometry.center(start.coords(), start.elevation())
                  .lerp(BoardGeometry.center(end.coords(), end.elevation()), progress);
            position.z = playback.jump().elevation(seconds) * BoardGeometry.level();
            return position;
        }
        float step = progress * (playback.path().size() - 1);
        int index = Math.min((int) step, playback.path().size() - 2);
        return curve(playback.path(), index, step - index, false);
    }

    public void finish() {
        if (isMoving()) {
            var last = remaining.getLast();
            float heading = arrivalHeading(last.path());
            snap(last.path().getLast());
            arrivalHeading = heading;
            arrival = boarding(last, last.duration());
        }
        settledSeconds = Float.POSITIVE_INFINITY;
        arrivedGroup = null;
        arrivedPlayback = null;
    }

    record WaterImpact(Vector3 position, float age, float drop, float facing, long sequence) { }

    /** A fall's splash is sampled from the posture clock, so pausing, skipping and low frame rates agree. */
    WaterImpact waterImpact(BoardScene scene, float standingHeight, float lifetime) {
        Playback playback = isMoving() ? remaining.getFirst() : arrivedPlayback;
        if (playback == null) { return null; }
        // Arrival already counted the settle interval in settledSeconds.
        double time = isMoving() ? elapsed : playback.duration() + playback.stagger() + settledSeconds;
        WaterImpact impact = null;
        for (var pause : playback.postures()) {
            if (time < pause.start() || time > pause.end() + lifetime) { continue; }
            if (!falls(pause.from(), pause.to())) { continue; }
            BoardScene.Tile water = scene.tile(pause.to().coords());
            if (water == null || !water.liquid().present() || water.liquid().molten() || water.frozen()) { continue; }
            // The last stride blends into the fall but has settled by impact. A shove can still
            // carry the body through the surface, even when it comes to rest fully submerged.
            boolean displaced = playback.type() == EntityMovementType.MOVE_NONE
                  && (!pause.from().coords().equals(pause.to().coords()) || pause.from().elevation() != pause.to().elevation());
            float base = pause.to().elevation();
            float submerged = water.elevation() - (displaced ? Math.max(base, pause.from().elevation()) : base);
            if (base >= water.elevation() || submerged >= standingHeight) { continue; }
            // Sample the lowest exposed part of the torso. At depth two a superheavy's waist is already underwater.
            float contactHeight = Math.max(1, submerged) + .15f;
            float level = BoardGeometry.level();
            float surface = BoardGeometry.waterZ(water);
            double contact = pause.start() + (pause.end() - pause.start()) * .65;
            // With planted feet only the fall curve changes. Avoid rebuilding the whole route and pose at each sample.
            for (int step = 0; step <= 32; step++) {
                float fraction = step / 32f;
                double at = pause.start() + (pause.end() - pause.start()) * fraction;
                float z = base * level;
                if (displaced) {
                    var point = position(playback, at);
                    if (!BoardGeometry.contains(water.coords(), point.x, point.y)) { continue; }
                    z = point.z;
                }
                if (z + level * (contactHeight - .9f * fall(fraction)) <= surface) {
                    contact = at;
                    break;
                }
            }
            float age = (float) (time - contact);
            if (age < 0 || age > lifetime) { continue; }
            var point = displaced ? position(playback, contact) : BoardGeometry.center(water.coords(), base);
            if (displaced && !BoardGeometry.contains(water.coords(), point.x, point.y)) {
                point = BoardGeometry.center(water.coords(), base);
            }
            point.z = surface + .25f;
            float drop = Math.max(0, pause.from().elevation() - water.elevation());
            var side = pause.to().fallSide();
            float heading = pause.to().facing() * 60 + Posture.lead(side) - Posture.lyingTurn(side);
            impact = new WaterImpact(point, age, drop, heading, playback.sequence());
        }
        return impact;
    }

    private static float arrivalHeading(List<BoardScene.Waypoint> path) {
        var end = path.getLast();
        for (int index = path.size() - 2; index >= 0; index--) {
            var from = path.get(index);
            if (!from.coords().equals(end.coords())) {
                return heading(from, end);
            }
        }
        return end.facing() * 60;
    }

    public boolean isMoving() {
        return !remaining.isEmpty();
    }

    double remainingSeconds() {
        return remaining.stream().mapToDouble(Playback::end).sum() - elapsed;
    }

    public Vector3 position() {
        return position;
    }

    /** Grounded road travel follows the rendered cut/ramp without changing the game path. */
    public Vector3 surfacePosition(BoardScene scene) {
        if (!isMoving() || remaining.getFirst().jump() != null) {
            return position;
        }
        return surfacePosition(remaining.getFirst(), elapsed, position, scene);
    }

    private Vector3 surfacePosition(Playback playback, double seconds, Vector3 position, BoardScene scene) {
        if (playback.jump() != null) { return position; }
        int index = Math.min((int) (progress(playback, seconds) * (playback.path().size() - 1)), playback.path().size() - 2);
        BoardScene.Waypoint from = playback.path().get(index), to = playback.path().get(index + 1);
        BoardScene.Tile start = scene.tile(from.coords()), end = scene.tile(to.coords());
        if (start == null || end == null || start.water() || end.water()
              || from.elevation() != start.elevation() || to.elevation() != end.elevation()) {
            return position;
        }
        for (int direction = 0; direction < 6; direction++) {
            if (from.coords().translated(direction).equals(to.coords())
                  && BoardSurface.hasRoadApproach(start, end, direction)) {
                BoardScene.Tile tile = BoardGeometry.contains(from.coords(), position.x, position.y) ? start : end;
                return new Vector3(position.x, position.y, surfaces.height(scene, tile, position.x, position.y));
            }
        }
        return position;
    }

    /** Read-only camera samples use the actual travel curve, jump arc and support surfaces without advancing time. */
    List<UnitFootprint.Pose> framingPath(BoardScene scene, BoardScene.Unit unit) {
        if (!isMoving()) { return List.of(new UnitFootprint.Pose(unit, position, facing)); }
        var playback = remaining.getFirst();
        List<Double> times = new ArrayList<>();
        if (playback.jump() != null) {
            for (int i = 0; i <= 32; i++) { times.add(playback.jump().duration() * i / 32); }
            times.add(playback.jump().ascent());
            times.add(playback.jump().duration() - playback.jump().descent());
        } else {
            for (var leg : playback.travel()) {
                for (int i = 0; i <= 4; i++) { times.add(leg.start() + (leg.end() - leg.start()) * i / 4); }
            }
            times.add(0.0);
            times.add(playback.duration());
        }
        List<UnitFootprint.Pose> result = new ArrayList<>();
        for (double time : times) {
            var point = surfacePosition(playback, time, position(playback, time), scene);
            float heading = facing(playback, time);
            UnitFootprint.clearTerrain(scene, unit, point, heading, unit.airborne() || playback.jump() != null);
            result.add(new UnitFootprint.Pose(unit, point, heading));
        }
        return result;
    }

    public Vector3 destination() {
        BoardScene.Waypoint last = isMoving() ? remaining.getLast().path().getLast() : null;
        return last == null ? new Vector3(position) : BoardGeometry.center(last.coords(), last.elevation());
    }

    public float facing() {
        return facing;
    }

    Sample sample() {
        if (!isMoving()) {
            return new Sample(false, EntityMovementType.MOVE_NONE, 1, 0, 0, 1, arrivalHeading, settledSeconds, arrivedProne, arrival, null, null, null, sequence,
                  arrivedGroup == null ? null : new Group(arrivedGroup, arrivedGroup.duration() + arrivedGroup.stagger() + settledSeconds),
                  rebound(), 0, 0, 0, 0);
        }
        Playback playback = remaining.getFirst();
        Sample pose = sample(playback, elapsed, facing);
        if (playback.stagger() == 0) { return pose; }
        return new Sample(pose.moving(), pose.type(), pose.progress(), pose.steps(), pose.turn(), pose.forward(), pose.heading(),
              pose.settledSeconds(), pose.proneCause(), pose.boarding(), pose.jets(), pose.aeroState(), pose.gear(), pose.sequence(),
              new Group(playback, elapsed), pose.posture(), pose.lateral(), pose.stride(), pose.pivots(), pose.activity());
    }

    /**
     * Just after the fall that ended the movement hit the ground: the body bouncing back up off it, a second time a third
     * as high, as a dropped ball does; null otherwise.
     */
    private Posture rebound() {
        var last = arrivedPlayback == null || arrivedPlayback.postures().isEmpty() ? null : arrivedPlayback.postures().getLast();
        if (last == null || !falls(last.from(), last.to())) { return null; }
        double since = settledSeconds + arrivedPlayback.duration() - last.end();
        if (since < 0 || since >= REBOUND_SECONDS) { return null; }
        float t = (float) (since / REBOUND_SECONDS);
        float lift = t < .63f ? MathUtils.sin(MathUtils.PI * t / .63f) : MathUtils.sin(MathUtils.PI * (t - .63f) / .37f) / 3;
        var down = Posture.of(last.to());
        return new Posture(down.crouch(), 1 - REBOUND * lift, down.side(), false, 1, down.kneel(), Float.NaN, Float.NaN);
    }

    private static Sample sample(Playback playback, double seconds, float facing) {
        float progress = progress(playback, seconds);
        float step = progress * (playback.path().size() - 1);
        int index = Math.min((int) step, playback.path().size() - 2);
        var from = playback.path().get(index);
        var to = playback.path().get(index + 1);
        float distance, stride, pivots;
        float turn = UpperBodyTurn.shortestTurn((to.facing() - from.facing()) * 60);
        var state = aeroState(from, to);
        float dx, dy;
        if (playback.jump() == null) {
            var leg = playback.travel().get(index);
            float traveled = distanceAt(leg.distances(), step - index);
            distance = leg.steps() + traveled;
            stride = leg.stride() + leg.direction() * traveled;
            var pivot = playback.pivot(seconds);
            if (state == null || state == BoardScene.AeroState.LANDED) {
                turn = pivot == null ? 0 : pivot.turn(seconds);
            }
            pivots = pivot == null ? leg.pivots() + leg.pivot() * (step - index)
                  : pivot.before() + Math.abs(pivot.turns()) * pivot.fraction(seconds);
            var tangent = curve(playback.path(), index, step - index, true);
            dx = tangent.x;
            dy = tangent.y;
        } else {
            distance = (float) (horizontalDistance(playback.path().getFirst(), playback.path().getLast()) * progress);
            stride = distance;
            pivots = 0;
            dx = BoardGeometry.centerX(playback.path().getLast().coords()) - BoardGeometry.centerX(playback.path().getFirst().coords());
            dy = BoardGeometry.centerY(playback.path().getLast().coords()) - BoardGeometry.centerY(playback.path().getFirst().coords());
        }
        float direction = dx == 0 && dy == 0 ? facing : MathUtils.atan2(dx, dy) * MathUtils.radiansToDegrees;
        ProneCause posture = playback.path().getFirst().proneCause();
        for (PosturePause pause : playback.postures()) {
            if (seconds < pause.end()) {
                break;
            }
            posture = pause.to().proneCause();
        }
        JumpJets jets = null;
        if (playback.jump() != null && seconds < playback.jump().duration()) {
            float descent = playback.jump().descentProgress(seconds);
            float flame = MathUtils.lerp(DESCENT_FLAME, 1, 1 - descent * descent * (3 - 2 * descent));
            jets = new JumpJets(playback.sequence(), flame, 1 - progress, (float) seconds, playback);
        }
        LandingGear gear = landingGear(playback, seconds);
        return new Sample(seconds < playback.duration(), playback.type(), progress, distance,
              turn,
              MathUtils.cosDeg(direction - facing), direction, (float) Math.max(0, seconds - playback.duration()), posture, boarding(playback, seconds), jets,
              gear == null ? state : BoardScene.AeroState.LANDED, gear, playback.sequence(), null, posture(playback, seconds),
              MathUtils.sinDeg(direction - facing), stride, pivots, activity(playback, seconds, progress));
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    /** Fade locomotion in simulation time, independent of route length and waypoint density. */
    private static float activity(Playback playback, double seconds, float progress) {
        if (playback.jump() != null || playback.transport() || playback.type() == EntityMovementType.MOVE_NONE
              || (playback.postures().isEmpty() && playback.travel().getFirst().easing() == null)) {
            return Sample.envelope(seconds < playback.duration(), progress);
        }
        double start = playback.travel().getFirst().start();
        double end = playback.travel().getLast().end();
        // Bound the gait by the surrounding postures. A failed stand has no travel between them.
        for (int i = 0; i < playback.postures().size(); i++) {
            var pause = playback.postures().get(i);
            if (seconds < pause.end() - pause.launch()) {
                end = pause.start() + pause.blend();
                break;
            }
            start = pause.end() - pause.launch();
        }
        return (float) smooth(Math.clamp(Math.min(seconds - start, end - seconds) / BLEND_SECONDS, 0, 1));
    }

    private static Posture posture(Playback playback, double seconds) {
        var point = playback.path().getFirst();
        var side = point.fallSide();
        for (PosturePause pause : playback.postures()) {
            if (seconds < pause.start() - pause.blend()) {
                break;
            }
            if (seconds < pause.end()) {
                float t = (float) (pause.elapsed(seconds) / POSTURE_SECONDS);
                // A fall gathers speed until it hits the ground; any other change of posture eases in and out.
                t = falls(pause.from(), pause.to()) ? fall(t) : (float) smooth(t);
                var from = Posture.of(pause.from());
                var to = Posture.of(pause.to());
                boolean rising = from.fallen() > to.fallen();
                // Falling or getting up, from the way the unit faced as it began (a jump's, as it landed) to the facing it
                // ends with.
                boolean turns = from.fallen() != to.fallen();
                float before = !turns ? Float.NaN : playback.jump() != null ? travelFacing(playback, pause.start())
                      : pause.from().facing() * 60;
                float after = turns ? pause.to().facing() * 60 : Float.NaN;
                return new Posture(MathUtils.lerp(from.crouch(), to.crouch(), t), MathUtils.lerp(from.fallen(), to.fallen(), t),
                      to.side() == null ? from.side() : to.side(), rising, t, MathUtils.lerp(from.kneel(), to.kneel(), t),
                      rising ? after : before, rising ? before : after);
            }
            point = pause.to();
            if (point.fallSide() != null) { side = point.fallSide(); }
        }
        return point.proneCause() == null && point.hullDown() == null ? null
              : Posture.of(point.proneCause(), side, Boolean.TRUE.equals(point.hullDown()));
    }

    private static LandingGear landingGear(Playback playback, double seconds) {
        for (GearPause pause : playback.gear()) {
            if (seconds >= pause.start() && seconds < pause.end()) {
                float progress = (float) ((seconds - pause.start()) / (pause.end() - pause.start()));
                float smooth = progress * progress * (3 - 2 * progress);
                return new LandingGear(pause.retract() ? 1 - smooth : smooth, playback.path().get(pause.waypoint()));
            }
        }
        return null;
    }

    /** Keep supports hidden throughout a flight/landing segment, including its last approach to the ground. */
    private static BoardScene.AeroState aeroState(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        if (from.aeroState() == null || to.aeroState() == null) {
            return null;
        }
        if (from.aeroState() == BoardScene.AeroState.AIRBORNE || to.aeroState() == BoardScene.AeroState.AIRBORNE) {
            return BoardScene.AeroState.AIRBORNE;
        }
        return from.aeroState() == BoardScene.AeroState.LANDED && to.aeroState() == BoardScene.AeroState.LANDED
              ? BoardScene.AeroState.LANDED : BoardScene.AeroState.ELEVATED;
    }

    private static float progress(Playback playback, double seconds) {
        if (playback.jump() != null) {
            return playback.jump().progress(seconds);
        }
        // Ease continuous travel once; boarding, gear, posture and stationary turns delimit blocks.
        for (int i = 0; i < playback.postures().size(); i++) {
            var pause = playback.postures().get(i);
            if (seconds < pause.start() - 2 * pause.blend()) { break; }
            if (pause.launch() > 0 && seconds > pause.end() - pause.launch() && seconds < pause.end() + pause.launch()) {
                seconds = pause.leaving(seconds);
            }
            if (seconds < pause.start() + pause.blend()) {
                seconds = pause.travelTime(seconds);
                break;
            }
        }
        for (int first = 0; first < playback.travel().size();) {
            int last = first;
            while (last + 1 < playback.travel().size()
                  && playback.travel().get(last + 1).start() == playback.travel().get(last).end()
                  && playback.travel().get(last + 1).easing() == playback.travel().get(first).easing()) {
                last++;
            }
            double start = playback.travel().get(first).start(), end = playback.travel().get(last).end();
            if (seconds <= end) {
                Easing easing = playback.travel().get(first).easing();
                // Release the planted foot gradually as a pivot feeds the next stride.
                if (first > 0 && easing != null && playback.travel().get(first - 1).pivot() > 0
                      && playback.travel().get(first).distance() > 0 && seconds > start) {
                    double t = (seconds - start) / Math.min(BLEND_SECONDS, (end - start) * .5);
                    if (t < 1) { seconds = start + (seconds - start) * t * (2 - t); }
                }
                float fraction = end == start ? 1 : (float) Math.clamp((seconds - start) / (end - start), 0, 1);
                seconds = start + (easing == null ? fraction * fraction * (3 - 2 * fraction)
                      : easing.progress(seconds - start)) * (end - start);
                break;
            }
            first = last + 1;
        }
        for (int i = 0; i < playback.travel().size(); i++) {
            Travel leg = playback.travel().get(i);
            if (seconds <= leg.end()) {
                double fraction = leg.end() == leg.start() ? 1 : Math.clamp((seconds - leg.start()) / (leg.end() - leg.start()), 0, 1);
                return (i + distanceProgress(leg.distances(), fraction)) / playback.travel().size();
            }
        }
        return 1;
    }

    private static Boarding boarding(Playback playback, double seconds) {
        if (!playback.transport()) {
            return null;
        }
        Stage stage = seconds < BOARD_SECONDS ? Stage.BOARD
              : seconds < playback.duration() - UNLOAD_SECONDS ? Stage.DRIVE : Stage.UNLOAD;
        float fraction = switch (stage) {
            case BOARD -> (float) (seconds / BOARD_SECONDS);
            case DRIVE -> progress(playback, seconds);
            case UNLOAD -> (float) ((seconds - playback.duration() + UNLOAD_SECONDS) / UNLOAD_SECONDS);
        };
        return new Boarding(playback.sequence(), stage, Math.clamp(fraction, 0, 1),
              playback.path().getFirst().coords().hashCode(), playback.path().getLast().coords().hashCode(),
              arrivalHeading(playback.path()), playback.path());
    }

    private static float heading(BoardScene.Waypoint from, BoardScene.Waypoint to) {
        return MathUtils.atan2(BoardGeometry.centerX(to.coords()) - BoardGeometry.centerX(from.coords()),
              BoardGeometry.centerY(to.coords()) - BoardGeometry.centerY(from.coords())) * MathUtils.radiansToDegrees;
    }

    private static double turnAngle(List<BoardScene.Waypoint> path, int index) {
        if (index <= 0 || index >= path.size() - 1) {
            return 0;
        }
        var from = path.get(index - 1);
        var at = path.get(index);
        var to = path.get(index + 1);
        if (!canTurnThrough(from, at, to)) {
            return 0;
        }
        return Math.abs(UpperBodyTurn.shortestTurn(heading(at, to) - heading(from, at)));
    }

    private static double cornerSpeed(List<BoardScene.Waypoint> path, int index) {
        double angle = turnAngle(path, index);
        if (angle < .01) {
            return 1;
        }
        // Reversing along the same line needs a stop; ordinary corners retain forward travel.
        return angle > 179.99 ? 0 : Math.max(MIN_CORNER_SPEED, 1 - angle / 60 * TURN_SPEED_DROP_PER_FACING);
    }

    private static float cornerRadius(List<BoardScene.Waypoint> path, int index) {
        double angle = turnAngle(path, index);
        if (angle < .01 || angle > 179.99) {
            return 0;
        }
        return (float) (BoardGeometry.height() * Math.min(CORNER_RADIUS_HEXES,
              Math.min(horizontalDistance(path.get(index - 1), path.get(index)),
                    horizontalDistance(path.get(index), path.get(index + 1))) / 2));
    }

    /** Tangent quadratic corners stay inside the turning hex; every ground view and transport uses this route. */
    private static Vector3 curve(List<BoardScene.Waypoint> path, int index, float t, boolean tangent) {
        var b = point(path, index);
        var c = point(path, index + 1);
        float length = (float) Math.hypot(c.x - b.x, c.y - b.y);
        float entry = cornerRadius(path, index), exit = cornerRadius(path, index + 1);
        Vector3 result;
        if (entry > 0 && t * length < entry) {
            result = corner(path, index, .5f + t * length / (2 * entry), tangent);
            if (tangent) { result.scl(length / (2 * entry)); }
        } else if (exit > 0 && (1 - t) * length < exit) {
            result = corner(path, index + 1, .5f - (1 - t) * length / (2 * exit), tangent);
            if (tangent) { result.scl(length / (2 * exit)); }
        } else {
            result = tangent ? c.cpy().sub(b) : b.cpy().lerp(c, t);
        }
        result.z = tangent ? c.z - b.z : MathUtils.lerp(b.z, c.z, t);
        return result;
    }

    private static Vector3 corner(List<BoardScene.Waypoint> path, int index, float t, boolean tangent) {
        var center = point(path, index);
        var incoming = center.cpy().sub(point(path, index - 1));
        var outgoing = point(path, index + 1).sub(center);
        incoming.z = 0;
        outgoing.z = 0;
        float radius = cornerRadius(path, index);
        incoming.nor().scl(radius);
        outgoing.nor().scl(radius);
        if (tangent) {
            return incoming.scl(2 * (1 - t)).mulAdd(outgoing, 2 * t);
        }
        return center.mulAdd(incoming, -(1 - t) * (1 - t)).mulAdd(outgoing, t * t);
    }

    /** Arc length tables are immutable after construction, and drive both placement and gait distance. */
    private static double[] travelDistances(List<BoardScene.Waypoint> path, int index) {
        double distance = travelDistance(path.get(index), path.get(index + 1));
        if (cornerRadius(path, index) == 0 && cornerRadius(path, index + 1) == 0) {
            return new double[] { 0, distance };
        }
        int segments = Math.max(16, (int) Math.ceil(distance * 64));
        double[] distances = new double[segments + 1];
        var previous = curve(path, index, 0, false);
        for (int i = 1; i <= segments; i++) {
            var position = curve(path, index, i / (float) segments, false);
            distances[i] = distances[i - 1] + previous.dst(position) / BoardGeometry.height();
            previous = position;
        }
        return distances;
    }

    private static float distanceProgress(double[] distances, double fraction) {
        double length = distances[distances.length - 1];
        if (length == 0) {
            return (float) Math.clamp(fraction, 0, 1);
        }
        double target = Math.clamp(fraction, 0, 1) * length;
        int index = Arrays.binarySearch(distances, target);
        if (index >= 0) {
            return index / (float) (distances.length - 1);
        }
        int next = -index - 1;
        double progress = (target - distances[next - 1]) / (distances[next] - distances[next - 1]);
        return (float) ((next - 1 + progress) / (distances.length - 1));
    }

    private static float distanceAt(double[] distances, float progress) {
        float step = Math.clamp(progress, 0, 1) * (distances.length - 1);
        int index = Math.min((int) step, distances.length - 2);
        return (float) (distances[index] + (distances[index + 1] - distances[index]) * (step - index));
    }

    private static Vector3 point(List<BoardScene.Waypoint> path, int index) {
        var point = path.get(index);
        return BoardGeometry.center(point.coords(), point.elevation());
    }
}
