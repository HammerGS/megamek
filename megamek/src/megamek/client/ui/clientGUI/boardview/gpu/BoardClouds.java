/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.ref.WeakReference;
import java.util.List;

import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;

/** World-space cloud layer shared by both renderers. Each view owns its wind timeline across board edits. */
final class BoardClouds {
    static final int SIZE = 192;
    private static final float DENSITY = 0.25f;
    final Matrix4 projection = new Matrix4();
    /** Five shader vectors: atlas bounds, weather, layer and strength, wind displacement, direction to source. */
    final float[] parameters = new float[20];
    private final Motion motion = new Motion();
    private WeakReference<List<BoardScene.Tile>> tiles = new WeakReference<>(null);
    private float level;
    private float floor;
    private float highest;

    float cover() { return parameters[4]; }
    float strength() { return parameters[10]; }
    void strength(float strength) { parameters[10] = strength; }

    static float shadowStrength(float cover, float min, float max) {
        return cover <= 0 ? 0 : MathUtils.lerp(min, Math.max(min, max), MathUtils.clamp(cover, 0, 1));
    }

    void configure(BoardAtmosphere.Settings settings, BoardAtmosphere.Lighting lighting, BoardScene scene, float strength) {
        parameters[4] = settings.clouds();
        strength(strength);
        projection.idt();
        // A vacuum has no layer thickness to project. Keep the wind phase for a return to cloudy weather.
        if (settings.clouds() == 0) { return; }
        var profile = BoardAtmosphere.clouds(settings);
        // The immutable terrain snapshot owns these elevations. Camera and wind motion leave them unchanged.
        if (tiles.get() != scene.tiles() || level != BoardGeometry.level()) {
            tiles = new WeakReference<>(scene.tiles());
            level = BoardGeometry.level();
            floor = BoardGeometry.weatherBase(scene);
            highest = scene.tiles().stream().mapToInt(BoardScene.Tile::elevation).max().orElse(0) * level;
        }
        // With no direct light, a vertical column still supplies the layer reflected by water.
        boolean direct = lighting.hasDirectLight();
        var direction = lighting.direction();
        float sunX = direct ? -direction.x : 0;
        float sunY = direct ? -direction.y : 0;
        float sunZ = direct ? -direction.z : 1;
        float sx = sunX / sunZ;
        float sy = sunY / sunZ;
        float width = BoardGeometry.width();
        float base = highest + profile.altitude() * width;
        float thickness = profile.thickness() * width;
        // Include the whole air column as well as the board so shafts and elevated surfaces share the same atlas.
        float margin = width * 2;
        float minX = -margin + Math.min(sx * (base - floor), -sx * thickness);
        float minY = -(scene.height() + 1) * BoardGeometry.height() - margin
              + Math.min(sy * (base - floor), -sy * thickness);
        float spanX = (scene.width() + 1) * width * 0.75f + margin * 2 + Math.abs(sx) * (base + thickness - floor);
        float spanY = (scene.height() + 2) * BoardGeometry.height() + margin * 2
              + Math.abs(sy) * (base + thickness - floor);
        projection.val[Matrix4.M00] = 1 / spanX;
        projection.val[Matrix4.M02] = -sx / spanX;
        projection.val[Matrix4.M03] = (sx * base - minX) / spanX;
        projection.val[Matrix4.M11] = 1 / spanY;
        projection.val[Matrix4.M12] = -sy / spanY;
        projection.val[Matrix4.M13] = (sy * base - minY) / spanY;
        projection.val[Matrix4.M22] = 1 / thickness;
        projection.val[Matrix4.M23] = -base / thickness;
        parameters[0] = minX;
        parameters[1] = minY;
        parameters[2] = spanX;
        parameters[3] = spanY;
        parameters[5] = profile.stratus();
        parameters[6] = profile.density() * DENSITY / width;
        parameters[7] = 1 / (width * 1.6f);
        parameters[8] = base;
        parameters[9] = thickness;
        parameters[16] = sunX;
        parameters[17] = sunY;
        parameters[18] = sunZ;
    }

    /** Integrate displacement so changing wind direction/speed never teleports the cloud field. */
    static final class Motion {
        private static final float MIN_MOTION_STRENGTH = 0.3f;
        private static final float MAX_MOTION_STRENGTH = 1.0f;
        final Vector3 offset = new Vector3();
        private final Vector3 wind = new Vector3();

        void advance(BoardAtmosphere.Effects effects, float delta) {
            advance(effects, delta, 0);
        }

        void advance(BoardAtmosphere.Effects effects, float delta, float seconds) {
            float step = Float.isFinite(delta) ? MathUtils.clamp(delta, 0, 0.1f) : 0;
            if (step == 0) { return; }
            BoardWind.sample(effects, seconds, wind);
            float distance = MathUtils.lerp(MIN_MOTION_STRENGTH, MAX_MOTION_STRENGTH, wind.z) * step * 0.18f;
            offset.x = wrap(offset.x + wind.x * distance);
            offset.y = wrap(offset.y + wind.y * distance);
            offset.z = wrap(offset.z + step * 0.012f);
        }

        private static float wrap(float value) {
            float wrapped = value % 256;
            return wrapped < 0 ? wrapped + 256 : wrapped;
        }
    }

    void advance(BoardAtmosphere.Effects effects, float elapsed, float seconds) {
        motion.advance(effects, elapsed, seconds);
        parameters[12] = motion.offset.x;
        parameters[13] = motion.offset.y;
        parameters[14] = motion.offset.z;
    }
}
