/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import megamek.common.Configuration;
import megamek.common.board.BuildingInteriors;

/** The shared building designs, selection of storeys and placements for each connected hex. */
final class GpuBuilding {
    private GpuBuilding() { }

    static final float LEVEL_HEIGHT = BoardGeometry.MODEL_LEVEL_HEIGHT;

    /**
     * {@code junctions}: {@link ConnectedKit#junctions} where the kit holds them, else empty. {@code doors}: the hex's
     * large doors, bays blocked by terrain and damaged walls.
     */
    record Recipe(List<String> modules, List<Integer> reach, BuildingInteriors interiors, boolean stepped,
          List<Integer> junctions, KitDoors.Layout doors) {
        boolean brokenRoof() { return doors.damage() != null; }

        int floors() { return interiors == BuildingInteriors.NO_FLOORS ? 1 : modules.size() - 1; }
    }

    /**
     * A building asset's kit: its GLB, or generated from its JSON spec in the asset's footprint and variant
     * ({@link GeneratedKit}, {@link megamek.common.board.TilesetScenery#kitVariant}).
     */
    static ConnectedKit.Kit kit(String asset) {
        return kit(asset, 1);
    }

    static ConnectedKit.Kit kit(String asset, float footprintScale) {
        return kit(asset, megamek.common.board.TilesetScenery.customBuildingFile(asset), footprintScale, false);
    }

    /** Detached editor cards only draw the near mesh. Gameplay kits share all their levels for the session. */
    static ConnectedKit.Kit kit(String asset, File file, float footprintScale, boolean preview) {
        if (!file.getName().endsWith(".json")) {
            var root = new File(Configuration.dataDir(), "models").toPath();
            return preview ? ConnectedKit.load(RigidGlb.loadLods(new RigidGlb.Source(file, false), root, 1))
                  : ConnectedKit.kit(file, root);
        }
        int at = asset.indexOf('@');
        String design = at < 0 ? asset : asset.substring(0, at);
        return GeneratedKit.kit(file, design.endsWith("-square"), at < 0 ? null : asset.substring(at + 1),
              footprintScale, preview);
    }

    /**
     * A building asset's footprint on a hex whose kit links across {@code links} (GeneratedKit#footprint), in model
     * units; null where the asset has no generated kit.
     */
    static GeneratedKit.Footprint footprint(String asset, float footprintScale, int links) {
        if (!kitAsset(asset)) { return null; }
        File file = megamek.common.board.TilesetScenery.customBuildingFile(asset);
        if (!file.getName().endsWith(".json")) { return null; }
        int at = asset.indexOf('@');
        String design = at < 0 ? asset : asset.substring(0, at);
        return GeneratedKit.footprint(file, design.endsWith("-square"), at < 0 ? null : asset.substring(at + 1), footprintScale, links);
    }

    /** The walkway a building asset's kit lays round its ground storey (GeneratedKit#walkway), in model units; 0 for none. */
    static double walkway(String asset) {
        if (!kitAsset(asset)) { return 0; }
        File file = megamek.common.board.TilesetScenery.customBuildingFile(asset);
        if (!file.getName().endsWith(".json")) { return 0; }
        int at = asset.indexOf('@');
        return GeneratedKit.walkway(file, at < 0 ? null : asset.substring(at + 1));
    }

    /** Whether {@code asset} draws as a kit ({@link #kit(String, float)}) where it has a kit file: a building's, not a wall's. */
    static boolean kitAsset(String asset) {
        return asset.startsWith("buildings/") && !BoardWall.supports(asset);
    }

    /**
     * Reads the kits of {@code tile}'s buildings, on the worker preparing its chunk, so that the render thread drawing them
     * ({@link GpuAssets#building}) never waits for one: a generated kit's first build takes about a second. One that
     * cannot load is reported where it is drawn.
     */
    static void readKits(BoardScene.Tile tile) {
        for (var feature : tile.features()) {
            String read = feature.asset() + "@" + feature.footprintScale();
            if (!kitAsset(feature.asset()) || UNREAD.contains(read)
                  || !megamek.common.board.TilesetScenery.customBuildingFile(feature.asset()).isFile()) {
                continue;
            }
            try {
                kit(feature.asset(), feature.footprintScale());
            } catch (RuntimeException failure) {
                // Not again for every chunk: a failed kit is not kept (BoardKit). A worker interrupted by a closing board
                // failed for that alone.
                if (!Thread.currentThread().isInterrupted()) { UNREAD.add(read); }
            }
        }
    }

    /** The kits {@link #readKits} could not read, until assets reload: left to the render thread, which reports them. */
    private static final Set<String> UNREAD = ConcurrentHashMap.newKeySet();

    static void reload() { UNREAD.clear(); }

    /** Trim trailing fallbacks, retaining authored level numbers and any gaps filled by the generic reader. */
    static <T extends ModelData> List<T> lods(List<T> loaded) {
        require(MeshLod.level(loaded.getFirst().id) == 0, "Building requires -lod0");
        int last = loaded.size() - 1;
        while (last > 0 && loaded.get(last) == loaded.get(last - 1)) { last--; }
        return List.copyOf(loaded.subList(0, last + 1));
    }

    /** A stable per-placement seed, independent of camera, height, LOD, frame order and JVM hash randomization. */
    static long seed(BoardScene.Tile tile, BoardScene.Feature feature) {
        return seed(tile.coords(), feature.asset());
    }

    static long seed(megamek.common.board.Coords coords, String asset) {
        return coords.getX() * 73_856_093L ^ coords.getY() * 19_349_663L ^ asset.hashCode();
    }

    /** Choose the same stack for all detail levels and cameras. */
    static List<String> select(Map<String, String> parts, int levels, long seed) {
        require(levels >= 1, "A building needs at least one level");
        return megamek.common.board.BuildingVolumes.select(parts.keySet(), levels, seed);
    }

    static boolean hasJunctions(ConnectedKit.Kit kit) {
        var nodes = kit.lods().getFirst().nodes;
        for (int i = 0; i < nodes.size; i++) {
            String id = nodes.get(i).id;
            if (id.contains("-junction-") || id.contains("-notch-") || id.endsWith("-crown")) { return true; }
        }
        return false;
    }

    /** Choose the modules and connected corners before either renderer places the kit. */
    static Recipe recipe(ConnectedKit.Kit kit, boolean hasJunctions, int levels, int[] reach, long seed,
          BuildingInteriors policy, boolean stepped, int[] corners, KitDoors.Layout doors, BoardScene.Ruin ruin) {
        // Pieces stand by the ground's connections where the kit caps the links above.
        boolean capped = ConnectedKit.capped(kit, stepped);
        List<Integer> junctions = corners == null || !hasJunctions ? List.of()
              : Arrays.stream(ConnectedKit.junctions(levels, reach, corners, capped)).boxed().toList();
        if (kit.doors() == null) {
            doors = KitDoors.Layout.NONE;
        } else if (ruin != BoardScene.Ruin.NONE) {
            doors = new KitDoors.Layout(doors.doors(), doors.blocks(), BuildingDamage.of(levels, reach, capped, seed, ruin));
        }
        return new Recipe(select(kit.roles(), levels, seed), Arrays.stream(reach).boxed().toList(), policy, stepped,
              junctions, doors);
    }

    static List<ConnectedKit.Placement> placements(ConnectedKit.Kit kit, Recipe recipe, int lod) {
        var parts = modules(kit, recipe, lod);
        // The broken slab replaces only the top roof. Keep any roofs over the lower, stepped wings.
        return recipe.brokenRoof() ? parts.stream().filter(p -> p.level() < recipe.modules().size() - 1).toList() : parts;
    }

    static List<ConnectedKit.Placement> modules(ConnectedKit.Kit kit, Recipe recipe, int lod) {
        return ConnectedKit.placements(kit, lod, recipe.modules(), recipe.reach().stream().mapToInt(Integer::intValue).toArray(),
              0, recipe.stepped(), recipe.junctions().isEmpty() ? null : recipe.junctions().stream().mapToInt(Integer::intValue).toArray());
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalArgumentException(message); }
    }
}
