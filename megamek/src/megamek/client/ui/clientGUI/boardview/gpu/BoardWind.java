/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Vector2;
import org.megamek.render.math.Vector3;

/** Visual wind about the scenario's prevailing direction. All views sample the same board clock. */
final class BoardWind {
    private BoardWind() { }

    /** Only live, flexible crowns use ambient sway. Rocks, bare trunks and rigid plants keep their pose. */
    static boolean sways(String asset) {
        if (asset.startsWith("scatter/bush-") && asset.endsWith("-levels")) { return true; }
        return asset.startsWith("vegetation/") && !BoardFeatures.rigid(asset) && !BoardTreeCoverage.bare(asset);
    }

    // Whole cycles per hour let repeatable captures revisit a gust without resetting particle travel.
    // A stronger wind has less room to accelerate. At full strength only the lulls remain.
    private record Wave(double rate, double gust, double lull, double turn) { }

    private static final double HOUR = 2 * Math.PI / 3600;
    private static final Wave[] WAVES = {
          new Wave(211 * HOUR, .19, .055, .148),
          new Wave(457 * HOUR, .12, .042, -.075),
          new Wave(997 * HOUR, .05, .019, .036)
    };

    /** Bound the whole gust cycle from the forward and lateral wave amplitudes. */
    static float peak(float strength) {
        return Math.min(1, 1.4f * strength);
    }

    /** The broad front in terrain-vegetation-wind.glsl reaches downwind flagpoles later. */
    static float flagPhase(Matrix4 pole, Vector3 prevailing, float phase) {
        float along = pole.val[Matrix4.M03] * prevailing.x + pole.val[Matrix4.M13] * prevailing.y;
        return phase - .13f * along / BoardRelief.metres(1);
    }

    static Vector3 sample(BoardAtmosphere.Effects effects, float seconds, Vector3 out) {
        return sample(effects.windVector(out), seconds, out);
    }

    /** Unit travel direction in XY, normalized strength in Z. The output may alias the input. */
    static Vector3 sample(Vector3 prevailing, float seconds, Vector3 out) {
        return resolve(prevailing, seconds, out, null);
    }

    /**
     * Integrated travel along the prevailing bearing and its gusts, in full-strength wind seconds.
     * Keep the current position through a live change of direction or strength, even late in a game.
     */
    static final class Motion {
        private final Vector3 previous = new Vector3();
        private final Vector2 shift = new Vector2();
        final Vector2 travel = new Vector2();
        private boolean started;
        private float time;
        private Trail trail;

        /** Only particle emitters need the recent path, and all emitters on this clock can share it. */
        Trail trail() {
            if (trail == null) {
                trail = new Trail();
                trail.sample(previous, shift, time, travel);
            }
            return trail;
        }

        void update(Vector3 prevailing, float seconds, Vector3 breeze) {
            boolean turn = started && !previous.equals(prevailing);
            time = seconds;
            if (turn) {
                resolve(previous, seconds, breeze, travel);
                travel.add(shift);
                if (trail != null) { trail.sample(previous, shift, seconds, travel); }
                shift.set(travel);
            }
            previous.set(prevailing);
            started = true;
            resolve(prevailing, seconds, breeze, travel);
            if (turn) { shift.sub(travel); }
            travel.add(shift);
            if (!turn && trail != null) { trail.sample(prevailing, shift, seconds, travel); }
        }
    }

    /**
     * Wind displacement since a particle was born. Anchor samples on half-second ticks so a slow frame or
     * a camera change cannot alter the path. Keep 14 seconds for the longest low-gravity geyser flights.
     */
    static final class Trail {
        private static final int TICKS = 28;
        private final float[] history = new float[(TICKS + 1) * 2];
        private final Vector2 position = new Vector2();
        private final Vector3 velocity = new Vector3();
        private int tick = -TICKS - 1;
        // XY pairs starting at age zero. Spray uses the first ten pairs, up to age 4.5 s.
        final float[] offsets = new float[history.length];

        private void sample(Vector3 wind, Vector2 shift, float seconds, Vector2 now) {
            int end = (int) Math.floor(seconds * 2);
            int count = end < tick ? TICKS + 1 : Math.min(TICKS + 1, end - tick);
            if (count > 0) {
                System.arraycopy(history, 0, history, count * 2, history.length - count * 2);
                for (int i = 0; i < count; i++) {
                    resolve(wind, (end - i) * .5f, velocity, position);
                    history[2 * i] = position.x + shift.x;
                    history[2 * i + 1] = position.y + shift.y;
                }
                tick = end;
            }
            float fraction = seconds * 2 - end;
            for (int i = 2; i < history.length; i += 2) {
                offsets[i] = now.x - (history[i] + fraction * (history[i - 2] - history[i]));
                offsets[i + 1] = now.y - (history[i + 1] + fraction * (history[i - 1] - history[i + 1]));
            }
        }

        Vector2 travel(float age, Vector2 out) {
            float at = Math.min(TICKS, Math.max(0, age * 2));
            int first = Math.min(TICKS - 1, (int) at);
            float fraction = at - first;
            int i = first * 2;
            return out.set(offsets[i] + fraction * (offsets[i + 2] - offsets[i]),
                  offsets[i + 1] + fraction * (offsets[i + 3] - offsets[i + 1]));
        }
    }

    private static Vector3 resolve(Vector3 prevailing, float seconds, Vector3 out, Vector2 distance) {
        double strength = prevailing.z;
        if (strength == 0 || seconds == 0) {
            if (distance != null) { distance.setZero(); }
            return out.set(prevailing);
        }
        // Work along and across the bearing, including when it crosses north. Integrating these
        // components avoids multiplying the current gust by the age of the entire scene.
        double forward = 1, across = 0, alongPath = seconds, acrossPath = 0;
        for (var wave : WAVES) {
            double angle = wave.rate * seconds;
            double sine = Math.sin(angle), cosine = Math.cos(angle);
            double rise = wave.gust * (1 - strength);
            double lull = wave.lull * strength;
            forward += rise * sine - lull * (1 - cosine);
            across += wave.turn * sine;
            if (distance != null) {
                double integral = (1 - cosine) / wave.rate;
                alongPath += rise * integral - lull * (seconds - sine / wave.rate);
                acrossPath += wave.turn * integral;
            }
        }
        double x = prevailing.x, y = prevailing.y;
        if (distance != null) {
            distance.set((float) (strength * (x * alongPath + y * acrossPath)),
                  (float) (strength * (y * alongPath - x * acrossPath)));
        }
        double speed = Math.sqrt(forward * forward + across * across);
        return out.set((float) ((x * forward + y * across) / speed),
              (float) ((y * forward - x * across) / speed), (float) (strength * speed));
    }
}
