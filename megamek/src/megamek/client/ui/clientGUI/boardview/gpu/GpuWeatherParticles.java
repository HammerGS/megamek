/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** A bounded, GPU-animated particle pool. Blends linear light into the scene and shares its opaque depth. */
final class GpuWeatherParticles {
    private static final int BASE_PARTICLES = 768;
    private static final int PARTICLES = BASE_PARTICLES * 6;
    enum Kind {
        RAIN("weather-rain", 6), SNOW("weather-snow", 6), HAIL("weather-hail", 4);

        final String source;
        final int density;

        Kind(String source, int density) { this.source = source; this.density = density; }

        int count(BoardAtmosphere.Effects effects) {
            float strength = switch (this) {
                case RAIN -> effects.rain();
                case SNOW -> effects.snow();
                case HAIL -> effects.hail();
            };
            if (strength <= 0) { return 0; }
            float share = strength * (1 + (density - 1) * strength * strength);
            return Math.max(1, Math.round(BASE_PARTICLES * share));
        }
    }

    private GpuWeatherParticles() { }

    /** A stable prefix keeps each visible particle in place as the weather changes intensity. */
    static float[] seeds() {
        float[] seeds = new float[3 * PARTICLES];
        Random random = new Random(20260918);
        for (int i = 0; i < seeds.length; i++) { seeds[i] = random.nextFloat(); }
        return seeds;
    }

    /** Bound precipitation to the scene and to the view at both ends of the weather layer. */
    static final class Volume {
        final Vector3 origin = new Vector3(), extent = new Vector3();
        final Vector2 velocity = new Vector2(), travel = new Vector2();
        private final Vector3 prevailing = new Vector3(), breeze = new Vector3();
        private final BoardWind.Motion motion = new BoardWind.Motion();
        private WeakReference<List<BoardScene.Tile>> tiles = new WeakReference<>(null);
        private final BoundingBox visible = new BoundingBox();
        private final float[] pose = new float[16];
        private float level, bottom, top;

        // Particle coordinates use terrain levels, with five levels per second at full wind.
        void wind(BoardAtmosphere.Effects effects, float seconds) {
            motion.update(effects.windVector(prevailing), seconds, breeze);
            velocity.set(breeze.x, breeze.y).scl(5 * breeze.z);
            travel.set(motion.travel).scl(5);
        }

        boolean update(Camera camera, BoardScene scene, BoardAtmosphere.Effects effects, float seconds) {
            wind(effects, seconds);
            // A long-lived renderer may see multiple boards without any intervening precipitation.
            boolean changed = tiles.get() != scene.tiles() || level != BoardGeometry.level();
            if (changed) {
                tiles = new WeakReference<>(scene.tiles());
                level = BoardGeometry.level();
                bottom = BoardGeometry.weatherBase(scene);
                top = Float.NEGATIVE_INFINITY;
                for (BoardScene.Tile tile : scene.tiles()) {
                    float roof = tile.elevation();
                    for (BoardScene.Feature feature : tile.features()) {
                        roof = Math.max(roof, tile.elevation() + feature.elevation() + feature.height());
                    }
                    top = Math.max(top, (roof + 12) * level);
                }
            }
            if (changed || !Arrays.equals(pose, camera.invProjectionView.val)) {
                System.arraycopy(camera.invProjectionView.val, 0, pose, 0, pose.length);
                BoardCamera.viewportBounds(camera, scene, bottom, top, visible);
                origin.set(visible.min);
                visible.getDimensions(extent);
            }
            return extent.x > 0 && extent.y > 0 && extent.z > 0;
        }
    }
}
