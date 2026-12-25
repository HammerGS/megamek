/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Comparator;

import megamek.common.board.Coords;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/**
 * Closed-form collapse motion. Prepare the mesh bounds on the loader and sample the resulting throw
 * directly at the playback clock, including after a seek.
 */
final class FallForm {
    /** A site's motion record holds contact time, force, location, height, sink time and shock origin and speed. */
    static final int MOTION_FLOATS = 12;
    /** A slot's flag: a unit's weight brings it down, driving the pieces under it down and giving way sooner. */
    static final int LOADED = 1;
    /** A slot's flag: a blast's front brings it down, piece by piece as it passes. */
    static final int BLAST = 2;
    /** A slot's flag: it bursts, a fuel tank in its own explosion or trees an attack breaks. */
    static final int BURST = 4;
    /**
     * The collapse's physics, in playback seconds and world units: the crushed foot bursts out this fast, the storeys
     * above spill out and tumble up to these rates and topple outward; a hit at full strength pushes and topples them
     * away from it; a unit's weight drives them down.
     */
    static final float CRUSH = 30, SPILL = 16, TUMBLE = 4, TOPPLE_OUT = 2.5f, PUSH = 40, TOPPLE = 4, LOAD_DROP = 40;
    /** A burst's fastest launch, in world units per playback second. */
    static final float BURST_SPEED = 200;
    /**
     * As fast as a mek's death (MeepleCasualties): the top gives way at most this long after the foot, and every piece
     * comes down within FALL_SECONDS whatever the structure's height (gravity grows with the drop); a pile is at most
     * PILE_LEVELS high.
     */
    static final float RELEASE_SPAN = .25f, FALL_SECONDS = .55f, PILE_LEVELS = 1;
    /** Standard gravity on the table, and how fast a piece on the ground loses its speed and its spin, per second. */
    static final float GRAVITY = 450, GROUND_DRAG = 24, GROUND_SPIN_DRAG = 16;
    /** A pile rests this long once the terrain shows the rubble under it, then sinks into it over SINK_SECONDS. */
    static final float REST_SECONDS = .75f, SINK_SECONDS = .6f;
    /** Rubble rises as the falling pieces settle under the dust. */
    static final float RISE_DELAY = .6f, RISE_SECONDS = .3f;
    /** Includes the rebound of a trunk about its foot after the front reaches it. */
    static final float TREE_FALL_SECONDS = 1.3f;
    /** Contiguous failures share their dust plume. Leave capacity for other effects during a city collapse. */
    static final int MAX_CLOUDS = 96;
    static final float JOIN_SECONDS = 1;
    /**
     * A piece thrown past the board's edge shrinks to nothing this long after passing its floor's height: here, and the
     * cut pieces of MeepleDebris.
     */
    static final float EDGE_SECONDS = .6f;
    private static final float LONGEST_FALL = 6;
    static final float MAX_DURATION = LONGEST_FALL + .3f + REST_SECONDS + SINK_SECONDS + 1;

    /** Upper bound on a piece's flight plus the time it skids before coming to rest. */
    static float settleTime(float dropHeight, float gravity, boolean burst) {
        float height = Math.max(dropHeight, Math.max(1e-3f, BoardGeometry.level()));
        // The piece's gravity: at least what brings the top down within FALL_SECONDS.
        float pull = Math.max(gravity, 2 * height / (FALL_SECONDS * FALL_SECONDS));
        float drop = pull > 0 ? (float) Math.sqrt(2 * height / pull) : LONGEST_FALL;
        // A burst's pieces go at once, none faster than BURST_SPEED: bounded by the highest thrown straight up.
        float flight = burst
              ? (BURST_SPEED + (float) Math.sqrt(BURST_SPEED * BURST_SPEED + 2 * pull * height)) / pull
              : RELEASE_SPAN * 1.2f + drop;
        return Math.min(LONGEST_FALL, flight) + .3f;
    }

    /** A failure travels from the loaded hex or the strongest hit. Units follow the same playback clock. */
    static Coords first(BoardScene.TileTransition transition) {
        return transition.collapses().stream().max(Comparator.comparing(
              (BoardScene.TileTransition.Collapse collapse) -> !collapse.loads().isEmpty())
              .thenComparingDouble(BoardScene.TileTransition.Collapse::strength)).orElseThrow().coords();
    }

    static float delay(Coords origin, Coords at) {
        return Math.min(1.5f, .06f * origin.distance(at));
    }

    /** A hit from above drives the roof down. A lateral hit throws debris away from the attacker. */
    static int push(BoardScene.TileTransition.Collapse change, Vector3 middle, float roof, float blast, Vector2 out) {
        int flags = change.loads().isEmpty() ? 0 : LOADED;
        out.setZero();
        if (change.from() != null && change.strength() > 0) {
            var from = BoardGeometry.center(change.from().coords(), change.from().elevation());
            if (from.z > roof) { flags |= LOADED; }
            else { out.set(middle.x - from.x, middle.y - from.y).nor().scl(blast > 0 ? blast : change.strength()); }
        }
        return flags;
    }

    private float gravityUniform, level, reach, columns, rows, hexWidth, hexHeight;
    /** Prepared mesh centre and the sampled position in board space. */
    final Vector3 centre = new Vector3(), position = new Vector3();
    private final Vector3 velocity = new Vector3(), spin = new Vector3(), extent = new Vector3();
    private int seed;
    final Quaternion turn = new Quaternion();
    /** Its size: 1, less as it shrinks away past the board's edge. */
    float scale;
    /** When it starts to move, and how long after that it touches down; never, where it flies past the board's edge. */
    float begins, landing;
    private float gravity, spinRate;
    /** The box's first side as the piece stood, level. */
    private float alongX, alongY;
    private float share, pile, height, siteX, siteY, siteZ, sinks, floored;
    private boolean beyond;
    private final Vector3 scratch = new Vector3();
    private final Quaternion lean = new Quaternion();

    /** The falls' gravity, in world units per second squared, and the board's size in hexes. */
    void board(float gravity, int columns, int rows) {
        gravityUniform = gravity;
        level = BoardGeometry.level();
        reach = BoardGeometry.height() * .5f;
        this.columns = columns;
        this.rows = rows;
        hexWidth = BoardGeometry.width();
        hexHeight = BoardGeometry.height();
    }

    private static int mix(int h) {
        h ^= h >>> 16;
        h *= 0x7feb352d;
        h ^= h >>> 15;
        h *= 0x846ca68b;
        return h ^ (h >>> 16);
    }

    private static float noise(int seed, int salt) {
        return (mix(seed + salt * 0x9e3779b9) & 0xffffff) / 16777216f;
    }

    /** Contact time relative to the hex centre, at a given distance from the shock origin. */
    static float arrival(float[] slot, float distance) { return slot[0] + distance * slot[11]; }

    /** A blast hinges living trees about the root. The whole crown shares one turn, even across mesh cuts. */
    void uproot(float[] slot, Matrix4 pose) {
        pose.getTranslation(centre);
        int seed = mix(Float.floatToRawIntBits(centre.x) ^ mix(Float.floatToRawIntBits(centre.y)));
        float x = centre.x - slot[9], y = centre.y - slot[10];
        float distance = (float) Math.hypot(x, y);
        begins = arrival(slot, distance);
        if (distance < .01f) { x = slot[2]; y = slot[3]; }
        lean.setFromAxisRad(Vector3.Z, (noise(seed, 1) - .5f) * .7f).transform(spin.set(-y, x, 0).nor());
        landing = .5f + .3f * noise(seed, 2);
        height = slot[7] - slot[6];
        sinks = slot[8];
        scale = 1;
    }

    boolean topple(float clock) {
        float t = clock - begins;
        if (t <= 0) { return false; }
        float share = Math.min(1, t / landing), after = Math.max(0, t - landing);
        float angle = 1.45f * share * share - .1f * (float) (Math.exp(-9 * after) * Math.sin(22 * after));
        turn.setFromAxisRad(spin, angle);
        float sink = Math.clamp((clock - sinks) / SINK_SECONDS, 0, 1);
        position.set(centre).z -= height * .7f * sink * sink * (3 - 2 * sink);
        return true;
    }

    private boolean offBoard(float x, float y) {
        if (columns < .5f) { return false; }
        float q = (x - .5f * hexWidth) / (.75f * hexWidth), r = (-y - .5f * hexHeight) / hexHeight - .5f * q;
        float cz = -q - r, hx = (float) Math.floor(q + .5f), hy = (float) Math.floor(r + .5f), hz = (float) Math.floor(cz + .5f);
        float ox = Math.abs(hx - q), oy = Math.abs(hy - r), oz = Math.abs(hz - cz);
        if (ox > oy && ox > oz) { hx = -hy - hz; } else if (oy > oz) { hy = -hx - hz; }
        float row = hy + (float) Math.floor(.5f * hx);
        return hx < 0 || hx >= columns || row < 0 || row >= rows;
    }

    /** Compute the pivot, box and repeatable throw seed once, before the shock front reaches this piece. */
    void place(Matrix4 pose, BoundingBox box) {
        float[] m = pose.val;
        float horizontal = (float) Math.hypot(m[Matrix4.M00], m[Matrix4.M10]);
        alongX = m[Matrix4.M00] / horizontal;
        alongY = m[Matrix4.M10] / horizontal;
        box.getDimensions(extent).scl(.5f * horizontal, .5f * horizontal, .5f * Math.abs(m[Matrix4.M22]));
        box.getCenter(centre);
        seed = mix(Float.floatToRawIntBits(m[Matrix4.M03]) ^ mix(Float.floatToRawIntBits(m[Matrix4.M13])
              ^ mix(Float.floatToRawIntBits(m[Matrix4.M23]) ^ mix(Float.floatToRawIntBits(alongX)
              ^ mix(Float.floatToRawIntBits(centre.x) ^ mix(Float.floatToRawIntBits(centre.y)
              ^ Float.floatToRawIntBits(centre.z)))))));
        centre.mul(pose);
    }

    /** Resolve the throw when the contact is known. */
    void start(float[] slot) {
        siteX = slot[4];
        siteY = slot[5];
        siteZ = slot[6];
        sinks = slot[8];
        height = Math.max(slot[7] - siteZ, level);
        share = Math.clamp((centre.z - siteZ) / height, 0, 1);
        float foot = (1 - share) * (1 - share);
        float outX = centre.x - siteX, outY = centre.y - siteY, offset = (float) Math.hypot(outX, outY);
        float bearing = 6.2831853f * noise(seed, 0);
        float awayX = offset > 1e-3f ? outX / offset : (float) Math.cos(bearing);
        float awayY = offset > 1e-3f ? outY / offset : (float) Math.sin(bearing);
        float strength = (float) Math.hypot(slot[2], slot[3]);
        float pushX = strength > 1e-4f ? slot[2] / strength : 0, pushY = strength > 1e-4f ? slot[3] / strength : 0;
        int flags = (int) (slot[1] + .5f);
        boolean loaded = (flags & LOADED) != 0, burst = (flags & BURST) != 0;
        pile = burst ? 0 : 1;
        begins = slot[0];
        if ((flags & BLAST) != 0) {
            float fromX = centre.x - slot[9], fromY = centre.y - slot[10], far = (float) Math.hypot(fromX, fromY);
            begins = arrival(slot, far);
            if (far * far > 1e-4f) {
                pushX = fromX / far;
                pushY = fromY / far;
            }
        }
        begins += burst ? 0 : RELEASE_SPAN * share * (.8f + .4f * noise(seed, 7))
              * (1 - .5f * Math.min(strength, 1)) * (loaded ? .3f : 1);
        float out = (CRUSH * foot + SPILL * share) * (.6f + .8f * noise(seed, 1));
        velocity.set(awayX * out, awayY * out, CRUSH * .3f * foot * noise(seed, 9));
        float facing = Math.clamp(.5f - (outX * pushX + outY * pushY) / reach, 0, 1);
        float push = PUSH * strength * (.5f + .3f * facing + .4f * share);
        velocity.add(pushX * push, pushY * push, PUSH * .35f * Math.max(0, strength - 1));
        if (loaded) { velocity.z = Math.min(velocity.z, -LOAD_DROP); }
        scratch.set(noise(seed, 2) - .5f, noise(seed, 3) - .5f, noise(seed, 4) - .5f);
        if (scratch.len2() > 1e-6f) { scratch.nor(); } else { scratch.set(0, 0, 1); }
        float tumble = TUMBLE * share * (.3f + .7f * noise(seed, 5));
        float topple = TOPPLE_OUT * (.5f + foot) * (.5f + noise(seed, 8));
        float pushed = TOPPLE * strength * (.5f + share);
        spin.set(scratch).scl(tumble).add(-awayY * topple, awayX * topple, 0).add(-pushY * pushed, pushX * pushed, 0);
        if (burst) {
            float thrownX = awayX, thrownY = awayY;
            if (strength > 1e-4f) {
                float length = (float) Math.hypot(pushX * 1.5f + awayX, pushY * 1.5f + awayY);
                thrownX = (pushX * 1.5f + awayX) / length;
                thrownY = (pushY * 1.5f + awayY) / length;
            }
            velocity.set(thrownX, thrownY, .6f + .9f * noise(seed, 9)).nor()
                  .scl(BURST_SPEED * (.5f + .5f * noise(seed, 1)));
            spin.set(scratch).scl(TUMBLE * (.3f + .7f * noise(seed, 5)));
        }
        spinRate = spin.len();
        gravity = Math.max(gravityUniform, 2 * height / (FALL_SECONDS * FALL_SECONDS));
        landing = reaches(siteZ + mound(offset * offset));
        floored = landing;
        float skid = landing + 1 / GROUND_DRAG;
        beyond = offBoard(centre.x + velocity.x * skid, centre.y + velocity.y * skid);
        if (beyond) { landing = 1e9f; }
    }

    /** How high the wreck of the storeys below lies under a piece resting {@code distance2} (squared) from its hex's middle. */
    private float mound(float distance2) {
        return Math.min(.12f * height, PILE_LEVELS * level) * share * pile
              * Math.max(0, 1 - distance2 / (reach * reach));
    }

    /**
     * How long after it starts to move the piece's underside, as it stood, comes down to the height {@code floor}: at
     * once where it stands below it, never without gravity while it does not move down.
     */
    private float reaches(float floor) {
        float drop = Math.max(0, centre.z - extent.z - floor);
        return gravity > 1e-4f ? (velocity.z + (float) Math.sqrt(velocity.z * velocity.z + 2 * gravity * drop)) / gravity
              : velocity.z < -1e-4f ? drop / -velocity.z : 1e9f;
    }

    /** Sample the pose at the playback clock. Return false while the piece is still standing. */
    boolean at(float clock) {
        float t = clock - begins;
        if (t <= 0) { return false; }
        float flight = Math.min(t, landing), slide = Math.max(0, t - landing);
        position.set(centre).mulAdd(velocity, flight);
        position.z -= .5f * gravity * flight * flight;
        float drag = slide > 0 ? 1 - (float) Math.exp(-GROUND_DRAG * slide) : 0;
        float skid = drag / GROUND_DRAG;
        position.x += velocity.x * skid;
        position.y += velocity.y * skid;
        float settle = slide > 0 ? 1 - (float) Math.exp(-GROUND_SPIN_DRAG * slide) : 0;
        if (spinRate > 1e-4f) { turn.setFromAxisRad(spin, spinRate * (flight + settle / GROUND_SPIN_DRAG)); }
        else { turn.idt(); }
        if (slide > 0) {
            // Landed, it topples onto its flattest side as it skids to rest.
            if (extent.z <= Math.min(extent.x, extent.y)) { scratch.set(0, 0, 1); }
            else if (extent.x < extent.y) { scratch.set(alongX, alongY, 0); }
            else { scratch.set(-alongY, alongX, 0); }
            float thinZ = turn.transform(scratch).z;
            float leaning = scratch.crs(0, 0, thinZ < 0 ? -1 : 1).len();
            if (leaning > 1e-4f) {
                lean.setFromAxisRad(scratch, MathUtils.atan2(leaning, Math.abs(thinZ)) * settle);
                turn.mulLeft(lean);
            }
        }
        // The board's up in the piece's standing frame: the turned box's reach below its middle.
        scratch.set(0, 0, 1);
        lean.set(turn).conjugate().transform(scratch);
        float below = Math.abs(scratch.x * alongX + scratch.y * alongY) * extent.x
              + Math.abs(-scratch.x * alongY + scratch.y * alongX) * extent.y + Math.abs(scratch.z) * extent.z;
        float liesX = position.x - siteX, liesY = position.y - siteY;
        float rest = siteZ + below + mound(liesX * liesX + liesY * liesY);
        scale = 1;
        if (beyond) {
            float gone = Math.clamp((t - floored) / EDGE_SECONDS, 0, 1);
            scale = 1 - gone * gone * (3 - 2 * gone);
        } else {
            position.z = Math.max(MathUtils.lerp(position.z, rest, drag), rest);
        }
        if (clock > sinks) {
            float sinking = Math.min((clock - sinks) / SINK_SECONDS, 1);
            sinking = sinking * sinking * (3 - 2 * sinking);
            position.z -= 2 * extent.len() * sinking;
            // It shrinks as it sinks. At the board's edge nothing pokes out through the board's side.
            scale *= Math.max(1e-3f, 1 - sinking);
        }
        return true;
    }
}
