/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.Camera;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.math.Vector3;
import megamek.common.board.Coords;

/** Shared smoke sources, wind advection and visible volumes. The published board keeps its original hexes. */
final class BoardPlumes {
    static final float FLAME_LEVELS = 3;
    static final float SMOKE_LEVELS = 8;
    static final float SPREAD = 1.4f;
    private static final Comparator<Volume> BACK_TO_FRONT = Comparator.comparingDouble((Volume v) -> v.depth).reversed();
    private final Map<Coords, Volume> sources = new HashMap<>();
    final List<Volume> visible = new ArrayList<>();
    private final Vector3 center = new Vector3();
    final Motion motion = new Motion();
    private List<BoardScene.Tile> tiles;
    private int boardId = Integer.MIN_VALUE;
    private int revision = -1;
    private final int[] lodCounts = new int[3];

    static final class Volume {
        final Vector3 origin = new Vector3();
        BoardFireSmoke effect;
        float radius, height, depth, pixels;
        int lod = 2;
    }

    /** Integrated periodic advection avoids discontinuities when the scenario wind changes. */
    static final class Motion {
        final Vector3 offset = new Vector3();
        // The flame turns with the gust. Older, cooler smoke bends farther and takes longer to turn.
        final Vector2 wind = new Vector2();
        final Vector2 drift = new Vector2();
        private final Vector3 gust = new Vector3();
        private boolean initialized;

        void advance(BoardAtmosphere.Effects weather, float seconds) { advance(weather, seconds, 0); }

        void advance(BoardAtmosphere.Effects weather, float seconds, float windSeconds) {
            float dt = Float.isFinite(seconds) ? MathUtils.clamp(seconds, 0, .1f) : 0;
            if (initialized && dt == 0) { return; }
            BoardWind.sample(weather, windSeconds, gust);
            float hot = initialized ? 1 - (float) Math.exp(-dt * 6) : 1;
            float cool = initialized ? 1 - (float) Math.exp(-dt * 1.6f) : 1;
            float x = gust.x * gust.z, y = gust.y * gust.z;
            wind.x = MathUtils.lerp(wind.x, x, hot);
            wind.y = MathUtils.lerp(wind.y, y, hot);
            drift.x = MathUtils.lerp(drift.x, 1.7f * x, cool);
            drift.y = MathUtils.lerp(drift.y, 1.7f * y, cool);
            initialized = true;
            offset.set(wrap(offset.x + wind.x * dt * .8f), wrap(offset.y + wind.y * dt * .8f),
                  wrap(offset.z + dt * .75f));
        }

        private static float wrap(float value) { return value - (float) Math.floor(value / 256) * 256; }

        void clear() { offset.setZero(); wind.setZero(); drift.setZero(); initialized = false; }
    }

    void clear() {
        sources.clear();
        visible.clear();
        tiles = null;
        motion.clear();
    }

    /** Plumes can appear or clear with no change to terrain geometry. */
    static boolean sameSources(List<BoardScene.Tile> before, List<BoardScene.Tile> after) {
        if (before.size() != after.size()) { return false; }
        for (int i = 0; i < before.size(); i++) {
            var a = before.get(i);
            var b = after.get(i);
            if (a != b && !a.fireSmoke().equals(b.fireSmoke())) { return false; }
        }
        return true;
    }

    void install(BoardScene scene, BoardSurface.Cache surfaces) {
        if (boardId != scene.boardId()) {
            clear();
            boardId = scene.boardId();
        }
        if (tiles == scene.tiles() && revision == BoardGeometry.revision()) { return; }
        Map<Coords, Volume> previous = new HashMap<>(sources);
        sources.clear();
        tiles = scene.tiles();
        revision = BoardGeometry.revision();
        for (BoardScene.Tile tile : tiles) {
            if (!tile.fireSmoke().present()) { continue; }
            Volume volume = previous.get(tile.coords());
            if (volume == null) { volume = new Volume(); }
            float x = BoardGeometry.centerX(tile.coords()), y = BoardGeometry.centerY(tile.coords());
            volume.origin.set(x, y, tile.liquid().present() ? BoardGeometry.surfaceZ(tile) : surfaces.height(scene, tile, x, y));
            volume.effect = tile.fireSmoke();
            // Ground sources overlap at shared edges/corners; smoke spreads farther as it rises.
            volume.radius = BoardGeometry.width() * .6f;
            float fuelHeight = tile.fireSmoke().fire() == 0 ? 0 : tile.features().stream()
                  .filter(feature -> feature.kind() == BoardScene.FeatureKind.TREE || feature.kind() == BoardScene.FeatureKind.BUILDING)
                  .map(BoardScene.Feature::height).max(Float::compare).orElse(0f);
            volume.height = BoardGeometry.level() * (SMOKE_LEVELS + fuelHeight);
            sources.put(tile.coords(), volume);
        }
    }

    int size() { return sources.size(); }
    int visibleCount() { return visible.size(); }
    int lodCount(int level) { return lodCounts[level]; }

    /** Uses the existing three-level board-prop thresholds/hysteresis; geometry and gameplay do not change with LOD. */
    static int lod(float pixels, int previous) { return TreeLod.level(TreeLod.PROPS, pixels, previous); }

    void collect(Camera camera) {
        visible.clear();
        java.util.Arrays.fill(lodCounts, 0);
        var drift = motion.drift;
        float reach = .5f + drift.len() * .5f + drift.dst(motion.wind) * .25f;
        for (Volume volume : sources.values()) {
            center.set(volume.origin).add(drift.x * volume.height * .5f,
                  drift.y * volume.height * .5f, volume.height * .5f);
            float radius = volume.radius * (1 + SPREAD) + volume.height * reach;
            if (!camera.frustum.sphereInFrustum(center, radius)) { continue; }
            // Select LOD from the core diameter, excluding the soft joining margin.
            volume.pixels = BoardGeometry.width() * .86f * BoardCamera.pixelsPerUnit(camera, center);
            volume.lod = lod(volume.pixels, volume.lod);
            volume.depth = center.dot(camera.direction);
            visible.add(volume);
            lodCounts[volume.lod]++;
        }
        if (visible.size() > 1) { visible.sort(BACK_TO_FRONT); }
    }
}
