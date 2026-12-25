/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;

import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.widgets.Image;
import megamek.client.ui.widgets.TextureRegionDrawable;
import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.BoardEditorBlueprint;
import megamek.common.board.Coords;
import megamek.common.board.HexAppearance;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import megamek.logging.MMLogger;

/** Small, private sample boards, rendered progressively with the same geometry, artwork and lighting as the board. */
final class GpuEditorTerrainPreviews {
    private static final MMLogger LOGGER = MMLogger.create(GpuEditorTerrainPreviews.class);
    static final int WIDTH = 256, HEIGHT = 160;
    private static final int CACHE_SIZE = 48;
    /** The cliff behind two adjacent level-zero hexes; each of these three hexes touches both of the others. */
    static final List<Coords> THEME_HEXES = List.of(new Coords(0, 0), new Coords(0, 1), new Coords(1, 0));
    record Sample(String theme, String component, String variant, BoardEditorSession.Brush stamp) {
        Sample(String theme, String component, String variant) {
            this(theme.isEmpty() ? "grass" : theme, component, variant, null);
        }

        Sample(BoardEditorSession.Brush stamp) { this(stamp.theme(), "ground", "", stamp); }

        static Sample category(BoardEditorBlueprint.Category category) {
            return category.themes() == null
                  ? new Sample(BoardEditorSession.hexStamp("icon/" + category.id(), category.icon()))
                  : new Sample(category.icon().getTheme(), "", "");
        }

        Future<byte[]> render(GpuEditorPreviews renderer) {
            return renderer.terrain(() -> capture(this), component.isEmpty());
        }
    }

    private record Cached(TextureRegionDrawable drawable, List<Image> targets) {
        void assign(Image target) {
            target.setDrawable(drawable);
            target.setUserObject("Ready");
        }

        void dispose() {
            drawable.getRegion().getTexture().dispose();
        }
    }
    private final Map<Sample, List<Image>> queue = new LinkedHashMap<>();
    private final Map<Sample, Cached> cache = new LinkedHashMap<>(16, .75f, true);
    private Future<byte[]> pixels;
    private Sample current;

    void add(String theme, String component, String variant, Image target) {
        add(new Sample(theme, component, variant), target);
    }

    /** The EDT's immutable brush snapshot, including its objects; never the currently inspected, mutable hex. */
    void add(BoardEditorSession.Brush stamp, Image target) {
        add(new Sample(stamp), target);
    }

    /** A category's tile: the Theme category shows its theme's sample, the others their icon hex as a hex stamp. */
    void add(BoardEditorBlueprint.Category category, Image target) {
        add(Sample.category(category), target);
    }

    private void add(Sample sample, Image target) {
        remove(target);
        Cached ready = cache.get(sample);
        if (ready != null) { ready.assign(target); ready.targets().add(target); }
        else { queue.computeIfAbsent(sample, ignored -> new ArrayList<>()).add(target); }
    }

    /** Forgets the sample {@code target} shows or waits for: it shows another picture now. */
    void remove(Image target) {
        cache.values().forEach(value -> value.targets().remove(target));
        queue.values().forEach(targets -> targets.remove(target));
    }

    /** The samples still to draw. */
    int pending() { return queue.size(); }

    /** Poll one in-flight Vulkan sample. Capturing and rendering it both happen off the UI thread. */
    void update(GpuEditorPreviews renderer, Map<Image, String> drawing) {
        cache.values().forEach(value -> value.targets().removeIf(image -> image.getStage() == null));
        trim();
        if (queue.isEmpty()) { return; }
        queue.values().forEach(targets -> targets.removeIf(image -> image.getStage() == null));
        queue.entrySet().removeIf(entry -> entry.getValue().isEmpty() && !entry.getKey().equals(current));
        try {
            if (pixels != null && (pixels.isDone() || queue.get(current).isEmpty())) {
                var targets = queue.get(current);
                if (targets.isEmpty()) { pixels.cancel(false); }
                else {
                    var texture = renderer.texture(drawing.get(targets.getFirst()), pixels.get(), WIDTH, HEIGHT);
                    keep(new Cached(new TextureRegionDrawable(texture), targets));
                }
                queue.remove(current);
                current = null;
                pixels = null;
            }
            if (current == null && !queue.isEmpty()) {
                current = queue.keySet().stream().filter(sample -> sample.stamp() != null).findFirst()
                      .orElseGet(() -> queue.keySet().stream().filter(sample -> sample.component().isEmpty()).findFirst()
                            .orElseGet(() -> queue.keySet().iterator().next()));
                pixels = current.render(renderer);
            }
        } catch (Exception failure) {
            LOGGER.warn(failure, "Editor sample preview failed: {}", current);
            List<Image> targets = queue.remove(current);
            if (targets != null) {
                String unavailable = megamek.client.ui.toolkit.UiKit.text("BoardEditor.previewUnavailable");
                targets.forEach(target -> target.setUserObject(unavailable));
            }
            current = null; pixels = null;
        }
    }

    static void frame(BoardCamera camera, BoardScene scene, boolean theme) {
        camera.setIsometric(true);
        if (theme) {
            camera.orbit(-15, 0);
            camera.fit(scene, THEME_HEXES.stream().map(scene::tile).toList());
        } else {
            var tile = scene.tiles().getFirst();
            float headroom = tile.fireSmoke().present() ? BoardPlumes.SMOKE_LEVELS
                  : BoardBiome.kind(tile) == BoardScene.Biome.FIELD ? GpuBiomeVegetation.CROP_HEIGHT : 0;
            camera.fit(scene, scene.tiles(), headroom);
        }
    }

    private static BoardScene capture(Sample sample) {
        BoardEditorBlueprint blueprint = BoardEditorBlueprint.get();
        boolean theme = sample.component().isEmpty();
        Board board = Board.createEmptyBoard(theme ? 2 : 1, theme ? 2 : 1);
        // Samples show editor choices, so road level 2 is the native Alley finish, as in the edited board.
        board.setNativeFormat(true);
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                if (sample.stamp() != null) {
                    // Reconstruct only the worker's private preview. Keep captured exits, including derived ones,
                    // rather than recalculating them against the preview's missing neighbours.
                    var stamp = sample.stamp();
                    Hex hex = board.getHex(x, y);
                    hex.setLevel(stamp.elevation()); hex.setTheme(stamp.theme());
                    stamp.properties().forEach(property -> hex.addTerrain(new Terrain(Terrains.getType(property.terrain()),
                          property.value(), property.explicit(), property.exits())));
                    hex.setAppearance(stamp.appearance()); hex.setDecorations(stamp.objects());
                    continue;
                }
                var coords = new Coords(x, y);
                // A hidden ground tile would stop the two exposed walls above the board floor.
                if (theme && !THEME_HEXES.contains(coords)) {
                    var sky = new Hex();
                    sky.addTerrain(new Terrain(Terrains.SKY, 1));
                    board.setHex(coords, sky);
                    continue;
                }
                String componentId = theme ? x == 0 ? y == 0 ? "cliff" : "vegetation" : "ground" : sample.component();
                Hex hex = hex(blueprint, componentId, sample.variant(), sample.theme());
                if (theme) { hex.addTerrain(new Terrain(Terrains.CLIFF_TOP, 1, true, 63)); }
                board.setHex(coords, hex);
            }
        }
        return scene(board);
    }

    /** A sample board as the 3D board draws it, without units or a game. */
    static BoardScene scene(Board board) {
        return new BoardScene(0, board.getWidth(), board.getHeight(), BoardTiles.captureAll(board), List.of(), List.of(), -1,
              "", List.of());
    }

    /** A component's sample hex: its preview, a preset ("preset:id") or a look (a variant id) in a theme. */
    static Hex hex(BoardEditorBlueprint blueprint, String componentId, String variantId, String theme) {
        var component = blueprint.component(componentId);
        Hex hex = new Hex(component.previewLevel(), component.preview(), theme);
        if (variantId.startsWith("preset:")) {
            var preset = component.presets().stream().filter(p -> p.id().equals(variantId.substring(7))).findFirst().orElseThrow();
            hex = new Hex(component.previewLevel(), preset.terrain(), theme);
            for (int type : new int[] { Terrains.ROAD, Terrains.BRIDGE }) {
                Terrain terrain = hex.getTerrain(type);
                if (terrain != null && !terrain.hasExitsSpecified()) { hex.addTerrain(new Terrain(type, terrain.getLevel(), true, 9)); }
            }
        } else if (!variantId.isEmpty()) {
            var variant = blueprint.variant(variantId);
            // A skin shows the cover its card paints (BoardEditorSession's brush).
            if (variant.skin() != null) { hex = new Hex(component.previewLevel(), variant.skin().terrain(), theme); }
            hex.setAppearance(Map.of(variant.owner(), variant.material().isEmpty()
                  ? new HexAppearance(variant.id(), null, null, variant.blend() ? .5 : null)
                  : new HexAppearance(null, null, variant.material(), null)));
        }
        return hex;
    }

    private void keep(Cached entry) {
        entry.targets().forEach(entry::assign);
        cache.put(current, entry);
        trim();
    }

    private void trim() {
        if (cache.size() <= CACHE_SIZE) { return; }
        var entries = cache.entrySet().iterator();
        while (cache.size() > CACHE_SIZE && entries.hasNext()) {
            var entry = entries.next();
            // Never dispose a texture still displayed by a card or the selected theme's face.
            if (entry.getValue().targets().isEmpty()) { entry.getValue().dispose(); entries.remove(); }
        }
    }

    void clear() {
        queue.clear();
        if (pixels != null) { pixels.cancel(false); pixels = null; }
        current = null;
        cache.values().forEach(value -> {
            value.targets().forEach(image -> image.setDrawable(null));
            value.dispose();
        });
        cache.clear();
    }
}
