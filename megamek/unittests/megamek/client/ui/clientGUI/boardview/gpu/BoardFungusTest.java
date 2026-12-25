/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import megamek.common.Hex;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.units.Terrain;
import megamek.common.units.Terrains;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.BoundingBox;
import org.megamek.render.math.Intersector;
import org.megamek.render.math.Matrix4;
import org.megamek.render.math.Ray;
import org.megamek.render.math.Vector3;

class BoardFungusTest {
    @Test
    void everyAuthoredBowlHasItsOwnOutlet() {
        int[] counts = { 1, 2, 1, 2 };
        for (int i = 0; i < BoardFungus.CUPS.size(); i++) {
            assertEquals(counts[i], BoardFungus.vents(BoardFungus.CUPS.get(i)).size(), BoardFungus.CUPS.get(i));
        }
        var forked = BoardFungus.vents("fungus/cup-forked");
        // Independently inspected in Blender: separate rims centred near (-4.2,-.7) and (6,1.6).
        assertEquals(-4.2f, forked.get(0).origin().x, .05f);
        assertEquals(6f, forked.get(1).origin().x, .05f);
        // Origins lie deep in each cavity, below the lowest rim; smoke must emerge through the opening.
        assertTrue(forked.get(0).origin().z > 14.6f && forked.get(0).origin().z < 24);
        assertTrue(forked.get(1).origin().z > 10.8f && forked.get(1).origin().z < 18);
        var trumpet = BoardFungus.vents("fungus/cup-trumpet");
        assertTrue(Math.abs(trumpet.get(0).origin().z - trumpet.get(1).origin().z) > 13,
              "The small basal bowl must not emit from the main trumpet's height");
    }

    @Test
    void outletsFollowTheFinalPlantTransformWithoutChangingTheirSourceGeometry() {
        var before = BoardFungus.vents("fungus/cup-forked").stream().map(v -> v.origin().cpy()).toList();
        var transform = new Matrix4().setToTranslation(41, -23, 17).rotate(Vector3.Z, 137).scale(.7f, 1.3f, 1.9f);
        var emitters = GpuFungus.emitters("fungus/cup-forked", transform);
        for (int i = 0; i < emitters.size(); i++) {
            assertTrue(before.get(i).cpy().mul(transform).epsilonEquals(emitters.get(i).origin(), .0001f));
            assertEquals(before.get(i), BoardFungus.vents("fungus/cup-forked").get(i).origin());
            float radius = BoardFungus.vents("fungus/cup-forked").get(i).radius();
            assertEquals(radius * 1.9f * 6, emitters.get(i).rise(), .0001f,
                  "A narrow plant retains enough vertical travel to rise through its bowl");
            assertEquals(Math.max(.25f * BoardGeometry.hexScale(), radius * .7f), emitters.get(i).radius(), .0001f);
        }
        assertEquals(emitters, GpuFungus.emitters("fungus/cup-forked", transform), "Rebuilding a chunk preserves plume phase");
        for (String asset : BoardFungus.SCATTER) { assertTrue(GpuFungus.emitters(asset, transform).isEmpty()); }
        for (String asset : BoardFungus.CLIFF) { assertTrue(GpuFungus.emitters(asset, transform).isEmpty()); }
        assertTrue(GpuFungus.emitters("vegetation/tree", transform).isEmpty());
    }

    @Test
    void sporesRetainTheWindSinceBirthWhenTheAirGoesStill() {
        var camera = Camera.orthographic(200, 200);
        camera.position.set(0, 0, 50);
        camera.update();
        var mist = new GpuFungus();
        var breeze = new Vector3();
        for (boolean cloud : new boolean[] { false, true }) {
            mist.begin();
            mist.add(List.of(new GpuFungus.Emitter(new Vector3(), 10, 5, 0, cloud)), camera);
            var motion = new BoardWind.Motion();
            motion.update(new Vector3(1, 0, .8f), 3.5f, breeze);
            var moving = mist.collect(camera, 3.5f, motion.trail());
            assertTrue(moving.size() > 0);
            float[] before = moving.vertices().clone();
            motion.update(Vector3.Zero, 3.5f, breeze);
            assertArrayEquals(before, mist.collect(camera, 3.5f, motion.trail()).vertices(), .0001f);
            var calm = new BoardWind.Motion();
            calm.update(Vector3.Zero, 3.5f, breeze);
            var still = mist.collect(camera, 3.5f, calm.trail());
            // The first puff has lived half of its seven seconds, in both the cup and the broader cloud.
            assertTrue(before[0] > still.vertices()[0] + .05f);
            assertEquals(before[2], still.vertices()[2], "Wind must not alter the spore's rise");
        }
    }

    @Test
    void aCrowdedColonyKeepsItsPlumesBeforeAddingDriftingSpores() {
        var camera = Camera.orthographic(200, 200);
        camera.position.set(0, 0, 100);
        camera.far = 300;
        camera.update();
        var sources = new ArrayList<GpuFungus.Emitter>();
        for (int i = 0; i < 400; i++) {
            var p = new Vector3(i % 20 * 8 - 76, i / 20 * 8 - 76, i * .1f);
            sources.add(new GpuFungus.Emitter(p, 13, 9, .04f, i % 2 == 0));
        }
        var mist = new GpuFungus();
        mist.begin();
        mist.add(sources, camera);
        var wind = new BoardWind.Motion().trail();
        var batch = mist.collect(camera, 2.7f, wind);
        int haze = 0, plumes = 0, motes = 0;
        for (int i = 0; i < batch.size(); i++) {
            int offset = i * 4 * 8;
            float kind = batch.vertices()[offset + 5], opacity = batch.vertices()[offset + 6];
            assertTrue(opacity > 0 && opacity <= 1);
            if (kind < 0) { haze++; }
            else if (kind >= 1) { plumes++; }
            else { motes++; }
        }
        assertEquals(200 * 8, haze);
        assertEquals(200 * 8, plumes);
        assertTrue(motes > 0);
        var paused = batch.vertices().clone();
        assertArrayEquals(paused, mist.collect(camera, 2.7f, wind).vertices());
    }

    @Test
    void colonyMistStaysAboveTheFloorFromTheHorizonToOverhead() {
        var cell = new Coords(1, 2);
        var floor = BoardGeometry.center(cell, -1);
        var bounds = new BoundingBox(floor.cpy().add(-3, -3, 0), floor.cpy().add(3, 3, 4));
        var source = GpuFungus.cloud(cell, bounds);
        var camera = Camera.orthographic(200, 200);
        camera.far = 300;
        var mist = new GpuFungus();
        var wind = new BoardWind.Motion();
        for (int angle = 0; angle <= 90; angle += 15) {
            camera.direction.set(Vector3.Y).rotate(Vector3.X, -angle);
            camera.up.set(Vector3.Z).rotate(Vector3.X, -angle);
            camera.position.set(source.origin()).mulAdd(camera.direction, -100);
            camera.update();
            mist.begin();
            mist.add(List.of(source), camera);
            for (float time : new float[] { 0, 3, 7, 17 }) {
                var cloud = mist.collect(camera, time, wind.trail());
                assertTrue(cloud.size() > 0);
                for (int i = 2; i < cloud.size() * 4 * 8; i += 8) {
                    float height = cloud.vertices()[i] - floor.z;
                    assertTrue(height >= 0 && height < source.radius(), "Cloud sliced the floor or rose above the colony");
                }
            }
        }
    }

    @Test
    void porousSporeBodiesHaveNoIndividualMistEmitters() {
        var transform = new Matrix4().setToTranslation(41, -23, 17).rotate(Vector3.Z, 137).scale(.7f, 1.3f, 1.9f);
        for (String asset : BoardFungus.SPORES) {
            assertTrue(BoardFungus.vents(asset).isEmpty(), asset);
            assertTrue(GpuFungus.emitters(asset, transform).isEmpty(), asset);
            assertTrue(RigidGlb.sporeVents(new File("data/models/board/" + asset + ".glb")).isEmpty(), asset);
        }
    }

    @Test
    void referenceBoardUsesFungalColoniesAndPreservesItsWoodsRules() {
        Board board = new Board();
        board.load(new File("data/boards/Alien Worlds/32x17 Fungal Crevasse.board"));
        assertEquals(32, board.getWidth());
        assertEquals(17, board.getHeight());
        Set<String> used = new HashSet<>();
        for (int x = 0; x < board.getWidth(); x++) {
            for (int y = 0; y < board.getHeight(); y++) {
                Coords at = new Coords(x, y);
                Hex hex = board.getHex(at);
                assertEquals(BoardScene.Surface.FUNGUS, BoardFeatures.surface(hex));
                assertEquals(1, BoardSurfaceBlend.capture(hex).fungus());
                var features = BoardFeatures.capture(hex, at, Map.of());
                int density = hex.terrainLevel(Terrains.WOODS);
                var cover = features.stream().filter(f -> f.kind() == BoardScene.FeatureKind.TREE).toList();
                assertEquals(density < 1, cover.isEmpty());
                assertTrue(cover.size() <= BoardTreeCoverage.colonyLimit(density));
                assertTrue(cover.stream().filter(f -> BoardFungus.SPORES.contains(f.asset())).count() <= Math.max(0, density));
                if (!cover.isEmpty()) {
                    assertEquals(hex.terrainLevel(Terrains.FOLIAGE_ELEV), cover.getFirst().height());
                    assertTrue(BoardFungus.CUPS.contains(cover.getFirst().asset()));
                }
                for (var feature : features) {
                    if (feature.kind() == BoardScene.FeatureKind.TREE) {
                        assertTrue(BoardFungus.COVER.contains(feature.asset()));
                        assertTrue(feature.height() <= hex.terrainLevel(Terrains.FOLIAGE_ELEV));
                        if (feature.asset().startsWith("fungus/spore-")) {
                            assertTrue(feature.height() <= .63f * hex.terrainLevel(Terrains.FOLIAGE_ELEV));
                        }
                    } else if (feature.kind() == BoardScene.FeatureKind.SCATTER) {
                        assertTrue(BoardFungus.SCATTER.contains(feature.asset()));
                        assertTrue(Math.hypot(feature.x(), feature.y()) > 15);
                        assertTrue(feature.height() < .24f);
                    }
                    used.add(feature.asset());
                }
                assertEquals(features, BoardFeatures.capture(hex, at, Map.of()));
                assertEquals(density, hex.terrainLevel(Terrains.WOODS));
            }
        }
        assertTrue(used.containsAll(BoardFungus.COVER));
        assertTrue(used.containsAll(BoardFungus.SCATTER));
    }

    @Test
    void shortSporeBodiesAppearWithinTheirOwnTierBudgets() {
        for (int height = 1; height <= 3; height++) {
            for (var at : List.of(new Coords(3, 3), new Coords(11, 7), new Coords(19, 14))) {
                for (int density = 1; density <= 3; density++) {
                    var hex = new Hex(0, "woods:" + density + ";foliage_elev:" + height, "fungus", at);
                    var trees = BoardTreeDistributionTest.capture(hex, at, true);
                    long spores = trees.stream().filter(tree -> BoardFungus.SPORES.contains(tree.asset())).count();
                    assertTrue(spores > 0 && spores <= density, "Spore budget at " + at + " h" + height + " d" + density);
                    assertTrue(BoardFungus.CUPS.contains(trees.getFirst().asset()), "Tall cups still lead the colony");
                    assertEquals(height, trees.getFirst().height(), "Short pods cannot replace the rules' cover height");
                }
            }
        }
    }

    @Test
    void lightHeavyAndUltraUseDistinctSmallerColonies() {
        for (int density = 1; density <= 3; density++) {
            for (int height : new int[] { 1, 2 }) {
                Hex hex = new Hex(0);
                hex.setTheme("fungus");
                hex.addTerrain(new Terrain(Terrains.WOODS, density));
                hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, height));
                var cover = BoardFeatures.capture(hex, new Coords(5, 8), Map.of()).stream()
                      .filter(f -> f.kind() == BoardScene.FeatureKind.TREE).toList();
                assertTrue(!cover.isEmpty() && cover.size() <= BoardTreeCoverage.colonyLimit(density));
                assertEquals(height, cover.getFirst().height());
                // Fungal stands retain small fruiting bodies; ordinary trees retain their full cover height.
                long shorter = cover.stream().filter(f -> f.height() < height).count();
                assertTrue(shorter > 0 && shorter < cover.size());
                assertEquals(cover.size() - shorter, cover.stream().filter(f -> f.height() == height).count());
                assertEquals(density, hex.terrainLevel(Terrains.WOODS));
                // Ordinary forests keep their existing representation.
                hex.setTheme("grass");
                assertTrue(BoardFeatures.capture(hex, new Coords(5, 8), Map.of()).stream()
                      .filter(f -> f.kind() == BoardScene.FeatureKind.TREE).allMatch(f -> f.height() >= height));
            }
        }
    }

    @Test
    void explicitSurfaceOverridesAndOtherThemesKeepTheirAssets() {
        Hex hex = new Hex(0);
        hex.setTheme("FuNgUs");
        for (var terrain : Map.of(Terrains.SNOW, BoardScene.Surface.SNOW,
              Terrains.PAVEMENT, BoardScene.Surface.CONCRETE, Terrains.MAGMA, BoardScene.Surface.ROCK).entrySet()) {
            hex.addTerrain(new Terrain(terrain.getKey(), 1));
            assertEquals(terrain.getValue(), BoardFeatures.surface(hex));
            hex.removeTerrain(terrain.getKey());
        }
        hex.setTheme("grass");
        hex.addTerrain(new Terrain(Terrains.WOODS, 2));
        hex.addTerrain(new Terrain(Terrains.FOLIAGE_ELEV, 2));
        assertTrue(BoardFeatures.capture(hex, new Coords(3, 2), Map.of()).stream()
              .noneMatch(f -> BoardFungus.asset(f.asset())));
    }

    @Test
    void everyFungalGlbLoadsThroughTheRuntimeLoaderWithItsExternalAtlas() {
        var root = new File("data/models/board").toPath().toAbsolutePath();
        Stream.of(BoardFungus.COVER, BoardFungus.CLIFF, BoardFungus.SCATTER).flatMap(List::stream).forEach(name -> {
            var levels = RigidGlb.loadLods(root.resolve(name + ".glb").toFile(), root);
            assertEquals(4, levels.size());
            assertFalse(levels.getFirst().meshes.isEmpty(), name);
            boolean textured = false;
            for (var material : levels.getFirst().materials) {
                textured |= !material.textures.isEmpty();
            }
            assertTrue(textured, name);
        });
    }

    @Test
    void cupsHaveContinuousSkinAcrossTheStalkAndEmitLightFromTheBowl() {
        var root = new File("data/models/board").toPath().toAbsolutePath();
        var bounds = new BoundingBox(new Vector3(-5, -5, 20), new Vector3(5, 5, 40));
        for (String asset : BoardFungus.CUPS) {
            var light = GpuFungus.light(17, new Coords(13, 3), asset, bounds);
            assertTrue(light.position().z > 35 && light.position().z < 40, asset);
            var levels = RigidGlb.loadLods(root.resolve(asset + ".glb").toFile(), root);
            for (var level : levels.subList(0, 3)) {
                Map<Vector3, Vector3> skin = new HashMap<>();
                for (var mesh : level.meshes) {
                    var v = mesh.vertices;
                    for (int i = 0; i < v.length; i += RigidGlb.STRIDE) {
                        // The other atlas regions carry the distinct gill and rim colours.
                        if (v[i + 10] >= .5f || v[i + 11] >= .5f) { continue; }
                        var p = new Vector3(v[i], v[i + 1], v[i + 2]);
                        var rgb = new Vector3(v[i + 6], v[i + 7], v[i + 8]);
                        var prior = skin.putIfAbsent(p, rgb);
                        if (prior != null) { assertEquals(prior, rgb, asset + " skin seam at " + p); }
                    }
                }
                assertFalse(skin.isEmpty(), asset);
            }
        }
    }

    @Test
    void hangingMyceliumEmitsCyanLightFromItsOriginalSurfaceMap() {
        var root = new File("data/models/board").toPath().toAbsolutePath();
        var near = RigidGlb.loadLods(root.resolve("fungus/cliff-mycelium.glb").toFile(), root).getFirst();
        List<String> emission = new ArrayList<>();
        for (var material : near.materials) {
            if (!material.id.equals("mycelium")) { continue; }
            for (var texture : material.textures) {
                if (texture.usage == ModelTexture.USAGE_EMISSIVE) {
                    emission.add(texture.fileName);
                }
            }
        }
        assertEquals(1, emission.size());
        var plant = (RigidGlb.Data) near;
        var surface = plant.surfaces.get("mycelium");
        var map = GpuMaterialMaps.board(surface.board());
        assertEquals(map.albedo(), map.emission());
        assertEquals(map.emission().toPath().toAbsolutePath().normalize().toString(),
              plant.images.get(emission.getFirst()).file());
        float[] light = surface.tint();
        assertTrue(light[2] > light[1] && light[1] > light[0] && light[0] > 0);
        assertEquals(0f, surface.glow()[2], "Dark areas use the same pigment mask as daylight");
    }

    @Test
    void cliffColoniesMountOnTheFinishedWallAndFaceOutwards() {
        Coords center = new Coords(4, 4);
        BoardScene scene = BoardScenes.scene(at -> BoardScenes.tile(at,
              BoardScene.Surface.FUNGUS, at.equals(center) ? 4 : 0, -1, 0));
        var tile = scene.tile(center);
        var surface = new BoardSurface(scene, tile);
        List<BoardSurface.Face> walls = new ArrayList<>(surface.faces);
        walls.addAll(surface.walls(scene, BoardGeometry.floor(scene)));
        var placements = BoardFungus.cliffs(scene, tile, walls);
        assertFalse(placements.isEmpty(), "Exposed cliffs receive the requested side-growing colonies");
        var repeated = BoardFungus.cliffs(scene, tile, walls);
        assertEquals(placements.size(), repeated.size());
        for (int index = 0; index < placements.size(); index++) {
            assertEquals(placements.get(index).asset(), repeated.get(index).asset());
            assertArrayEquals(placements.get(index).transform().val, repeated.get(index).transform().val);
        }
        Map<String, BoardShape> shapes = new HashMap<>();
        int contacts = 0;
        for (var placement : placements) {
            Vector3 anchor = placement.transform().getTranslation(new Vector3());
            Vector3 outward = new Vector3(0, -1, 0).rot(placement.transform()).nor();
            assertTrue(outward.dot(anchor.cpy().sub(BoardGeometry.center(center, 4))) > 0);
            // Reproduce the floating-tier failure using the actual GLB, not a point at its origin. Every
            // rear vertex must see rock when looking out of its mounting side, including the lower shelves.
            var shape = shapes.computeIfAbsent(placement.asset(), BoardShape::loadModel);
            var roots = shape.polygons().stream().flatMap(p -> Stream.of(p.points())).distinct()
                  .filter(p -> p.y >= 0).toList();
            assertFalse(roots.isEmpty());
            for (Vector3 root : roots) {
                Vector3 mounted = root.cpy().mul(placement.transform()), hit = new Vector3();
                Ray ray = new Ray(mounted, outward);
                assertTrue(walls.stream().anyMatch(face -> face.finish() == BoardSurface.Finish.WALL
                      && Intersector.intersectRayTriangle(ray, face.a(), face.b(), face.c(), hit)
                      && hit.dst(mounted) < 8 * BoardGeometry.hexScale()),
                      () -> placement.asset() + " has an unsupported root at " + mounted);
                contacts++;
            }
        }
        assertTrue(contacts > 100, "Check the broad attachment area, not just a few origins");
        var flat = BoardScenes.scene(at -> BoardScenes.tile(at, BoardScene.Surface.FUNGUS, 0, -1, 0));
        assertTrue(BoardFungus.cliffs(flat, flat.tile(center), walls).isEmpty());
        var grass = BoardScenes.scene(at -> BoardScenes.tile(at,
              BoardScene.Surface.GRASS, at.equals(center) ? 4 : 0, -1, 0));
        assertTrue(BoardFungus.cliffs(grass, grass.tile(center), walls).isEmpty());
    }
}
