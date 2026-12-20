/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Quaternion;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

/**
 * Thrown unit fragments collide with a sampled height field and settle on their own support points.
 * The fixed-step simulation operates on flat arrays without allocating in the collision loop.
 */
final class MeepleDebris {
    /** World units per second squared under standard gravity: faster than life, as a miniature's fall reads on the table. */
    private static final float GRAVITY = 450;
    private static final float STEP = 1 / 120f;
    /** Steps one frame may take: after a hitch the pieces slow down instead of passing through the ground. */
    private static final int MAX_STEPS = 12;
    private static final float RESTITUTION = .2f, FRICTION = .8f;
    /**
     * How fast a piece touching the ground loses its speed and its spin, per second: rubble skids rather than rolls on,
     * but a slab on its edge still topples.
     */
    private static final float GROUND_DRAG = 12, GROUND_SPIN_DRAG = 7;
    /**
     * A piece touching the ground this slowly, in world units and radians per second, for this long settles; besides
     * the step of gravity the ground takes back from a resting piece, and the rocking of a piece on its corners.
     */
    private static final float SLEEP_SPEED = 4, SLEEP_SPIN = 2, SLEEP_SECONDS = .35f;
    /**
     * The explosion's push on a piece of average size, in world units per second: an internal blast low in the body,
     * outward from there, and the hits' momentum away from them, by each point of damage they dealt, at most
     * {@link #MAX_KICK}. Where the pieces land is the physics'.
     */
    private static final float BLAST = 85, KICK_PER_DAMAGE = 2.5f, MAX_KICK = 180;
    /** The height field's spacing, and how far above the meeple's ground its pieces look for what they land on. */
    static final float CELL = 2;
    /** The ground's height where the board gives none, past its edge: nothing to land on. */
    private static final float NOWHERE = -1e6f;
    /**
     * A rise across one cell steeper than this, 45 degrees, is a step, not a slope: interpolated, the crest of a steeper
     * slope would cut its corner, and pieces resting there would sink into it.
     */
    private static final float CLIFF = CELL;
    /** The spacing of the samples that place a step's line. */
    private static final float FINE = CELL / 4;
    /** How long a piece takes to shrink away after falling past the edge of the board. */
    private static final float EDGE_SECONDS = .6f;

    /**
     * The top of what pieces land on at a world position: ground, roof, deck or rock, foliage giving way; NaN off the
     * board. Pieces start at the height {@code from}, and look past a structure above it: a bridge deck, which they can
     * pass under, and over the meeple's own ground ({@code own}) the building roof that covered it.
     */
    interface Ground {
        float height(float x, float y, float from, boolean own);
    }

    /** Use the board picker for solid surfaces. An open liquid catches pieces on its bed. */
    static Ground surface(Supplier<BoardScene> scene, Function<Ray, BoardGeometry.Hit> picker) {
        var ray = new Ray(new Vector3(), new Vector3(0, 0, -1));
        return (x, y, from, own) -> {
            var tile = BoardGeometry.tile(scene.get(), x, y);
            if (tile == null) { return Float.NaN; }
            float top = (tile.elevation() + 40) * BoardGeometry.level();
            ray.origin.set(x, y, top);
            var hit = picker.apply(ray);
            float height = hit == null ? BoardGeometry.surfaceZ(tile) : top - (float) Math.sqrt(hit.distance());
            if (hit != null && height > from
                  && ("bridge".equals(hit.receiver()) || own && "building".equals(hit.receiver()))) {
                ray.origin.set(x, y, from);
                hit = picker.apply(ray);
                height = hit == null ? BoardGeometry.surfaceZ(tile) : from - (float) Math.sqrt(hit.distance());
            }
            boolean liquid = tile.liquid().present() && !tile.frozen() && height <= BoardGeometry.surfaceZ(tile) + 1;
            return (liquid ? BoardGeometry.groundZ(tile) : height) + .5f;
        };
    }

    record WaterEntry(Vector3 origin, float start, float radius) { }

    /**
     * Heights sampled from a {@link Ground}, by the column and row of a square grid ({@link MeepleDebris#key}): an
     * open-addressed table of primitives, which a lookup neither boxes nor allocates. A sample is never NaN, which marks
     * a free slot.
     */
    private static final class Samples {
        private long[] keys = new long[512];
        private float[] heights = new float[512];
        private int size;

        Samples() { Arrays.fill(heights, Float.NaN); }

        /** The sample's height, NaN when it was not taken yet. */
        float get(long key) {
            int mask = keys.length - 1;
            for (int slot = slot(key, mask);; slot = slot + 1 & mask) {
                float height = heights[slot];
                if (keys[slot] == key || Float.isNaN(height)) { return height; }
            }
        }

        /** Keeps a sample it does not hold yet. */
        void put(long key, float height) {
            if (2 * ++size > keys.length) {
                long[] oldKeys = keys;
                float[] oldHeights = heights;
                keys = new long[2 * oldKeys.length];
                heights = new float[2 * oldKeys.length];
                Arrays.fill(heights, Float.NaN);
                for (int slot = 0; slot < oldKeys.length; slot++) {
                    if (!Float.isNaN(oldHeights[slot])) { place(oldKeys[slot], oldHeights[slot]); }
                }
            }
            place(key, height);
        }

        private void place(long key, float height) {
            int mask = keys.length - 1;
            int slot = slot(key, mask);
            while (!Float.isNaN(heights[slot])) { slot = slot + 1 & mask; }
            keys[slot] = key;
            heights[slot] = height;
        }

        private static int slot(long key, int mask) {
            return (int) (key * 0x9E3779B97F4A7C15L >>> 40) & mask;
        }
    }

    /** One animated joint per fragment, in support point order. */
    private final Matrix4 frame, inverse;
    private final UnitPose.Joint[] nodes;

    /**
     * The bodies, each by its number: three floats a body for where its middle was before it broke ({@code rest}) and
     * is now, its velocity and its spin (radians per second about its axis), four for its turn from how it stood.
     */
    private final int count;
    private final float[] rest, position, velocity, spin, turn;
    /**
     * Its turn in one step of its spin (x, y, z, w), which holds while that spin does ({@code steady}): in the air,
     * where nothing changes it. On the ground it is worked out anew each step.
     */
    private final float[] twist;
    private final boolean[] steady;
    /** Its reach from its middle, and its inertia for a unit of mass. */
    private final float[] radius, inertia;
    /** Its bounds' volume, which stands for its mass when a model's pieces are thrown. */
    private final float[] volume;
    /** How long each piece has lain still or fallen below the ground past the board edge. */
    private final float[] still, gone;
    private final boolean[] asleep;
    /** Per-body support points relative to their centres, three floats each. */
    private final float[] points;
    private final int[] first, size;

    /** Everything as it stood: its bounds. */
    private final BoundingBox all = new BoundingBox().inf();
    /** The ground the pieces stood on: past the board's edge they shrink away below it. */
    private float floor;
    /**
     * The pieces' own ground, out to {@code reach} from their {@code middle}, and the height just above the ground they
     * stood on, from which they look for what they land on ({@link Ground}).
     */
    private final Vector3 middle = new Vector3();
    private float reach, from;
    /** The current surface and its coarse and fine height samples. */
    private Ground ground;
    private Samples heights, steps;
    private float pending, seconds;
    private float[] lastPosition;
    private float lastSample;
    /** A step's own numbers: a point turned with its body ({@link #turned}), and the deepest one's depth and arm ({@link #dip}). */
    private float turnedX, turnedY, turnedZ, deepest, armX, armY, armZ;
    private final float[] posed = new float[8];
    private final Matrix4 motion = new Matrix4();
    private final Quaternion orientation = new Quaternion();

    /**
     * Throws the pieces under {@code pieces} from where they stand in {@code instance}.
     *
     * @param supports each piece's support points in the cut's frame (MeepleShatter.Cut#supports), in node order
     * @param hit horizontal, away from the hits, as long as the damage they dealt; null to burst out evenly
     */
    MeepleDebris(UnitPose instance, UnitPose.Joint pieces, List<List<Vector3>> supports, Vector3 hit, int seed) {
        frame = new Matrix4(instance.transform).mul(pieces.localTransform);
        inverse = new Matrix4(frame).inv();
        count = pieces.children.size();
        nodes = new UnitPose.Joint[count];
        rest = new float[3 * count];
        position = new float[3 * count];
        velocity = new float[3 * count];
        spin = new float[3 * count];
        turn = new float[4 * count];
        twist = new float[4 * count];
        steady = new boolean[count];
        radius = new float[count];
        inertia = new float[count];
        volume = new float[count];
        still = new float[count];
        gone = new float[count];
        asleep = new boolean[count];
        first = new int[count];
        size = new int[count];
        int pointFloats = 0, index = 0;
        points = new float[3 * supports.stream().mapToInt(List::size).sum()];
        var point = new Vector3();
        var center = new Vector3();
        for (UnitPose.Joint piece : pieces.children) {
            piece.animated = true;
            int body = index++;
            nodes[body] = piece;
            var box = new BoundingBox().inf();
            first[body] = pointFloats;
            size[body] = supports.get(body).size();
            for (Vector3 support : supports.get(body)) {
                box.ext(point.set(support).mul(frame));
                set(points, pointFloats, point);
                pointFloats += 3;
            }
            all.ext(box);
            box.getCenter(center);
            volume[body] = Math.max(1, box.getWidth() * box.getHeight() * box.getDepth());
            float farthest = 1;
            for (int at = first[body]; at < pointFloats; at += 3) {
                points[at] -= center.x;
                points[at + 1] -= center.y;
                points[at + 2] -= center.z;
                farthest = Math.max(farthest, Vector3.len(points[at], points[at + 1], points[at + 2]));
            }
            stand(body, center, farthest);
        }
        bound();
        // The blast goes off low in the body: it lifts what is above it and sweeps out what is beside it.
        var bounds = all;
        var blast = new Vector3(middle.x, middle.y, bounds.isValid() ? MathUtils.lerp(bounds.min.z, bounds.max.z, .25f) : 0);
        float average = averageVolume();
        var kick = hit == null ? new Vector3() : new Vector3(hit).scl(KICK_PER_DAMAGE).limit(MAX_KICK);
        var push = new Vector3();
        var tumble = new Vector3();
        for (int body = 0; body < count; body++) {
            int at = 3 * body;
            int noise = seed * 977 + body * 131;
            push.set(rest[at], rest[at + 1], rest[at + 2]).sub(blast);
            if (push.len2() < 1e-4f) { push.set(Vector3.X).rotate(Vector3.Z, UnitAttack.noise(noise) * 360); }
            push.nor().scl(BLAST).add(kick);
            // The push grows with a piece's face and its mass with its volume: a shard flies faster than a chunk. An
            // uneven break scatters both.
            float speed = Math.clamp((float) Math.cbrt(average / volume[body]), .5f, 2)
                  * (.7f + .6f * UnitAttack.noise(noise + 1));
            set(velocity, at, push.scl(speed));
            set(spin, at, tumble.set(UnitAttack.noise(noise + 2) - .5f, UnitAttack.noise(noise + 3) - .5f,
                  UnitAttack.noise(noise + 4) - .5f).nor().scl((3 + 9 * UnitAttack.noise(noise + 5)) * speed));
        }
    }

    /** A new body at rest where its middle stands, reaching {@code farthest} from it. */
    private void stand(int body, Vector3 center, float farthest) {
        set(rest, 3 * body, center);
        set(position, 3 * body, center);
        turn[4 * body + 3] = 1;
        radius[body] = farthest;
        inertia[body] = .4f * farthest * farthest;
    }

    /** Takes the pieces' floor, middle and reach from the bounds of everything as it stands. */
    private void bound() {
        floor = all.isValid() ? all.min.z : 0;
        if (all.isValid()) { all.getCenter(middle); }
        reach = all.isValid() ? Math.max(all.getWidth(), all.getHeight()) * .5f + CELL : 0;
        from = floor + CELL;
    }

    private static void set(float[] values, int at, Vector3 vector) {
        values[at] = vector.x;
        values[at + 1] = vector.y;
        values[at + 2] = vector.z;
    }

    private float averageVolume() {
        double total = 0;
        for (float value : volume) { total += value; }
        return count == 0 ? 1 : (float) (total / count);
    }

    /** Runs the pieces on by {@code delta} seconds, in fixed steps, under {@code gravity} standard gravities. */
    void advance(float delta, Ground ground, float gravity) {
        if (heights == null) {
            heights = new Samples();
            steps = new Samples();
        }
        this.ground = ground;
        pending = Math.min(pending + Math.max(0, delta), STEP * MAX_STEPS);
        while (pending >= STEP) {
            pending -= STEP;
            seconds += STEP;
            step(gravity);
        }
    }

    private void step(float gravity) {
        float fall = GRAVITY * gravity * STEP;
        for (int body = 0; body < count; body++) {
            if (asleep[body]) { continue; }
            int at = 3 * body;
            velocity[at + 2] -= fall;
            position[at] += velocity[at] * STEP;
            position[at + 1] += velocity[at + 1] * STEP;
            position[at + 2] += velocity[at + 2] * STEP;
            rotate(body);
            // Past the board's edge nothing holds a piece: below its floor it shrinks to nothing, and is down.
            if (position[at + 2] < floor && height(position[at], position[at + 1]) <= NOWHERE) {
                gone[body] += STEP;
                asleep[body] = gone[body] >= EDGE_SECONDS;
                continue;
            }
            boolean contact = collide(body);
            if (contact) {
                float drag = 1 - GROUND_DRAG * STEP;
                float spinDrag = 1 - GROUND_SPIN_DRAG * STEP;
                velocity[at] *= drag;
                velocity[at + 1] *= drag;
                velocity[at + 2] *= drag;
                spin[at] *= spinDrag;
                spin[at + 1] *= spinDrag;
                spin[at + 2] *= spinDrag;
                steady[body] = false;
            } else if (still[body] == 0) {
                // In the air, and not counting: a piece settles only as it touches the ground.
                continue;
            }
            // A slow piece rocking on its corners leaves the ground for a step now and then: that keeps its count.
            boolean slow = Vector3.len(velocity[at], velocity[at + 1], velocity[at + 2]) < SLEEP_SPEED + fall
                  && Vector3.len(spin[at], spin[at + 1], spin[at + 2]) < SLEEP_SPIN;
            still[body] = !slow ? 0 : contact ? still[body] + STEP : still[body];
            asleep[body] = still[body] >= SLEEP_SECONDS;
        }
    }

    /** The per-step angular increment stays constant in flight. */
    private void rotate(int body) {
        int at = 3 * body, to = 4 * body;
        if (!steady[body]) {
            float x = spin[at], y = spin[at + 1], z = spin[at + 2];
            float length2 = x * x + y * y + z * z;
            float root = (float) Math.sqrt(length2);
            float angle = root * STEP;
            if (!(angle > 0)) { return; }
            if (length2 != 1) {
                float scale = 1 / root;
                x *= scale;
                y *= scale;
                z *= scale;
            }
            float length = Vector3.len(x, y, z);
            if (length == 0) {
                twist[to] = twist[to + 1] = twist[to + 2] = 0;
                twist[to + 3] = 1;
            } else {
                length = 1 / length;
                // There the angle goes to degrees and back, and wraps at a full turn, which a step's never is.
                float radians = angle * MathUtils.radiansToDegrees * MathUtils.degreesToRadians;
                float wrapped = radians < MathUtils.PI2 ? radians : radians % MathUtils.PI2;
                float sin = (float) Math.sin(wrapped / 2), cos = (float) Math.cos(wrapped / 2);
                twist[to] = length * x * sin;
                twist[to + 1] = length * y * sin;
                twist[to + 2] = length * z * sin;
                twist[to + 3] = cos;
                unit(twist, to);
            }
            steady[body] = true;
        }
        float rx = twist[to], ry = twist[to + 1], rz = twist[to + 2], rw = twist[to + 3];
        float qx = turn[to], qy = turn[to + 1], qz = turn[to + 2], qw = turn[to + 3];
        turn[to] = rw * qx + rx * qw + ry * qz - rz * qy;
        turn[to + 1] = rw * qy + ry * qw + rz * qx - rx * qz;
        turn[to + 2] = rw * qz + rz * qw + rx * qy - ry * qx;
        turn[to + 3] = rw * qw - rx * qx - ry * qy - rz * qz;
        unit(turn, to);
    }

    /** Makes the quaternion at {@code at} (x, y, z, w) of unit length, as Quaternion#nor does. */
    private static void unit(float[] values, int at) {
        float x = values[at], y = values[at + 1], z = values[at + 2], w = values[at + 3];
        float length = x * x + y * y + z * z + w * w;
        if (length != 0 && !MathUtils.isEqual(length, 1)) {
            length = (float) Math.sqrt(length);
            values[at + 3] = w / length;
            values[at] = x / length;
            values[at + 1] = y / length;
            values[at + 2] = z / length;
        }
    }

    /**
     * Turns the point (x, y, z) by the quaternion q, into {@link #turnedX}, Y and Z: Quaternion#transform, operation for
     * operation (the point times the conjugate, then the quaternion times that), without its objects.
     */
    private void turned(float qx, float qy, float qz, float qw, float x, float y, float z) {
        float cx = -qx, cy = -qy, cz = -qz;
        float px = 0 * cx + x * qw + y * cz - z * cy;
        float py = 0 * cy + y * qw + z * cx - x * cz;
        float pz = 0 * cz + z * qw + x * cy - y * cx;
        float pw = 0 * qw - x * cx - y * cy - z * cz;
        turnedX = qw * px + qx * pw + qy * pz - qz * py;
        turnedY = qw * py + qy * pw + qz * px - qx * pz;
        turnedZ = qw * pz + qz * pw + qx * py - qy * px;
    }

    /** The deepest point below the ground pushes the piece out along the ground's normal there, and bounces it. */
    private boolean collide(int body) {
        int at = 3 * body, to = 4 * body;
        float x = position[at], y = position[at + 1], z = position[at + 2];
        float qx = turn[to], qy = turn[to + 1], qz = turn[to + 2], qw = turn[to + 3];
        deepest = 0;
        int point = first[body];
        for (int end = point + 3 * size[body]; point < end; point += 3) {
            turned(qx, qy, qz, qw, points[point], points[point + 1], points[point + 2]);
            dip(x, y, z, turnedX, turnedY, turnedZ);
        }
        if (deepest <= 0) { return false; }
        // The ground's normal from its heights half a cell to each side.
        float half = CELL * .5f, underX = x + armX, underY = y + armY;
        float nx = height(underX - half, underY) - height(underX + half, underY);
        float ny = height(underX, underY - half) - height(underX, underY + half);
        float nz = CELL;
        float length2 = nx * nx + ny * ny + nz * nz;
        if (length2 != 0 && length2 != 1) {
            float scale = 1 / (float) Math.sqrt(length2);
            nx *= scale;
            ny *= scale;
            nz *= scale;
        }
        // A wall's top is far above the point: leave it a cell at a time, sideways.
        float out = Math.min(deepest, CELL);
        position[at] = x + nx * out;
        position[at + 1] = y + ny * out;
        position[at + 2] = z + nz * out;
        // How fast the point moves: the spin about its arm, and the body's velocity.
        float vx = velocity[at], vy = velocity[at + 1], vz = velocity[at + 2];
        float sx = spin[at], sy = spin[at + 1], sz = spin[at + 2];
        float contactX = sy * armZ - sz * armY + vx, contactY = sz * armX - sx * armZ + vy, contactZ = sx * armY - sy * armX + vz;
        float into = contactX * nx + contactY * ny + contactZ * nz;
        if (into >= 0) { return true; }
        float leverX = armY * nz - armZ * ny, leverY = armZ * nx - armX * nz, leverZ = armX * ny - armY * nx;
        float mass = inertia[body];
        float push = -(1 + RESTITUTION) * into / (1 + (leverX * leverX + leverY * leverY + leverZ * leverZ) / mass);
        vx += nx * push;
        vy += ny * push;
        vz += nz * push;
        float turning = push / mass;
        sx += leverX * turning;
        sy += leverY * turning;
        sz += leverZ * turning;
        // What is left of the point's motion along the ground, which friction holds back through the arm.
        contactX += nx * -into;
        contactY += ny * -into;
        contactZ += nz * -into;
        float speed = Vector3.len(contactX, contactY, contactZ);
        if (speed > 1e-4f) {
            float inverse = 1 / speed;
            contactX *= inverse;
            contactY *= inverse;
            contactZ *= inverse;
            float twistX = armY * contactZ - armZ * contactY, twistY = armZ * contactX - armX * contactZ;
            float twistZ = armX * contactY - armY * contactX;
            float drag = Math.min(FRICTION * push, speed / (1 + (twistX * twistX + twistY * twistY + twistZ * twistZ) / mass));
            vx += contactX * -drag;
            vy += contactY * -drag;
            vz += contactZ * -drag;
            float twisting = -drag / mass;
            sx += twistX * twisting;
            sy += twistY * twisting;
            sz += twistZ * twisting;
        }
        velocity[at] = vx;
        velocity[at + 1] = vy;
        velocity[at + 2] = vz;
        spin[at] = sx;
        spin[at + 1] = sy;
        spin[at + 2] = sz;
        return true;
    }

    /**
     * A support point, (tx, ty, tz) from its body's middle at (x, y, z): how far below the ground it lies; the deepest
     * so far is kept, with its arm.
     */
    private void dip(float x, float y, float z, float tx, float ty, float tz) {
        float below = height(x + tx, y + ty) - z - tz;
        if (below > deepest) {
            deepest = below;
            armX = tx;
            armY = ty;
            armZ = tz;
        }
    }

    /**
     * The board's height at a world position, sampled from a {@link Ground}:
     * bilinear between samples taken the first time a piece comes near; across a step (a cliff, a wall, a deck's edge)
     * the nearest of samples four times as fine, which keep the step sharp and its line in place instead of a ramp or a
     * band a piece would sink into.
     */
    private float height(float x, float y) {
        float column = x / CELL, row = y / CELL;
        // Not MathUtils.floor: it is exact only above -16384, and a tall board's y runs far below.
        int left = (int) Math.floor(column), bottom = (int) Math.floor(row);
        float across = column - left, up = row - bottom;
        float lowLeft = sample(heights, CELL, left, bottom), lowRight = sample(heights, CELL, left + 1, bottom);
        float highLeft = sample(heights, CELL, left, bottom + 1);
        float highRight = sample(heights, CELL, left + 1, bottom + 1);
        float rise = Math.max(Math.max(lowLeft, lowRight), Math.max(highLeft, highRight))
              - Math.min(Math.min(lowLeft, lowRight), Math.min(highLeft, highRight));
        if (rise > CLIFF) {
            return sample(steps, FINE, Math.round(x / FINE), Math.round(y / FINE));
        }
        return MathUtils.lerp(MathUtils.lerp(lowLeft, lowRight, across), MathUtils.lerp(highLeft, highRight, across), up);
    }

    private float sample(Samples cache, float spacing, int column, int row) {
        long key = key(column, row);
        float height = cache.get(key);
        if (!Float.isNaN(height)) { return height; }
        float x = column * spacing, y = row * spacing;
        height = ground.height(x, y, from, Vector3.dst2(x, y, 0, middle.x, middle.y, 0) < reach * reach);
        height = Float.isFinite(height) ? height : NOWHERE;
        cache.put(key, height);
        return height;
    }

    private static long key(int column, int row) {
        return ((long) column << 32) ^ (row & 0xffffffffL);
    }

    /** Whether every piece has come to rest. */
    boolean settled() { return awake() == 0; }

    /** How many pieces have not come to rest. */
    int awake() {
        int awake = 0;
        for (int body = 0; body < count; body++) {
            if (!asleep[body]) { awake++; }
        }
        return awake;
    }

    /** The seconds its pieces have run, in whole steps: what {@link #advance} was given, less under a step still owed. */
    float seconds() { return seconds; }

    /** Sample only shattering figures. A fragment crosses the waterline before it lands on the bed. */
    WaterEntry waterEntry(BoardScene scene, float clock) {
        if (seconds == lastSample) { return null; }
        float[] before = lastPosition == null ? rest : lastPosition;
        WaterEntry entry = null;
        for (int body = 0; body < count; body++) {
            int at = body * 3;
            float z = position[at + 2], drop = before[at + 2] - z;
            if (drop <= 0 || gone[body] > 0) { continue; }
            var tile = BoardGeometry.tile(scene, position[at], position[at + 1]);
            if (tile == null || tile.waterDepth() <= 0 || tile.frozen() || tile.liquid().molten()) { continue; }
            float line = BoardGeometry.waterZ(tile);
            if (z > line || before[at + 2] <= line) { continue; }
            float fraction = (line - z) / drop;
            float start = clock - fraction * (seconds - lastSample);
            if (entry != null && start >= entry.start()) { continue; }
            float x = MathUtils.lerp(position[at], before[at], fraction);
            float y = MathUtils.lerp(position[at + 1], before[at + 1], fraction);
            if (BoardGeometry.tile(scene, x, y) != tile) { continue; }
            entry = new WaterEntry(new Vector3(x, y, line), start, radius[body]);
        }
        if (lastPosition == null) { lastPosition = new float[3 * count]; }
        System.arraycopy(position, 0, lastPosition, 0, lastPosition.length);
        lastSample = seconds;
        return entry;
    }

    /**
     * A body's pose, eight floats from {@code at}: where its middle is, its size (1, less as it shrinks away past the
     * board's edge), and its turn from how it stood, a quaternion (x, y, z, w).
     */
    void pose(int body, float[] pose, int at) {
        pose[at] = position[3 * body];
        pose[at + 1] = position[3 * body + 1];
        pose[at + 2] = position[3 * body + 2];
        // A scale of exactly zero would make the normal matrix singular.
        pose[at + 3] = Math.max(1e-3f, 1 - UnitAttack.smooth(gone[body] / EDGE_SECONDS));
        System.arraycopy(turn, 4 * body, pose, at + 4, 4);
    }

    /** Draws a model's pieces where they are. */
    void pose() {
        for (int body = 0; body < count; body++) {
            pose(body, posed, 0);
            motion.setToTranslation(posed[0], posed[1], posed[2]).rotate(orientation.set(posed[4], posed[5], posed[6], posed[7]))
                  .scale(posed[3], posed[3], posed[3]).translate(-rest[3 * body], -rest[3 * body + 1], -rest[3 * body + 2]);
            nodes[body].localTransform.set(inverse).mul(motion).mul(frame);
        }
    }
}
