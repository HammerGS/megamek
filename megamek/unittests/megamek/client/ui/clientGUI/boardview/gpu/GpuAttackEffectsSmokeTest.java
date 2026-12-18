/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.g3d.ModelBatch;
import com.badlogic.gdx.graphics.g3d.ModelInstance;
import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.tileset.MekTileset;
import megamek.common.Configuration;
import megamek.common.ResolvedAttack;
import megamek.common.board.Coords;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Mek;
import megamek.common.units.Targetable;
import megamek.common.units.UnitLocation;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Fixed camera, poses, IDs and 36 Hz attack clock for repeatable before/after captures. */
@Tag("on-demand")
class GpuAttackEffectsSmokeTest {
    private static final int WIDTH = 960, HEIGHT = 540;
    private static final float STEP = 1f / 36;
    private static final Coords FROM = new Coords(5, 6), TO = new Coords(9, 4);

    @Test
    void renderAttackFamilies() {
        var failure = new AtomicReference<Throwable>();
        var configuration = GpuBoardWindow.configuration(false);
        configuration.setWindowSizeLimits(WIDTH, HEIGHT, -1, -1);
        configuration.setWindowedMode(WIDTH, HEIGHT);
        configuration.setInitialVisible(false);
        new Lwjgl3Application(new ApplicationAdapter() {
            @Override
            public void create() {
                var library = new GpuUnitModels();
                var terrain = new GpuTerrain();
                var frame = new GpuReviewFrame(new BoardAtmosphere.Settings(18.6f, 0, 0,
                      BoardAtmosphere.STANDARD_GROUND_LAYER_HEIGHT, 0, 0));
                var batch = new ModelBatch(GpuUnitShader.provider());
                var effects = new GpuAttackEffects();
                var depth = new GpuEffectDepth();
                try {
                    review(library, terrain, frame, batch, effects, depth);
                } catch (Throwable error) {
                    failure.set(error);
                } finally {
                    depth.dispose();
                    effects.dispose();
                    batch.dispose();
                    frame.dispose();
                    terrain.dispose();
                    library.dispose();
                    Gdx.app.exit();
                }
            }
        }, configuration);
        if (failure.get() != null) { throw new AssertionError("Attack review", failure.get()); }
    }

    private record Sample(String name, String weapon, String effect, int damage, int rack) { }

    private static void review(GpuUnitModels library, GpuTerrain terrain, GpuReviewFrame frame, ModelBatch batch,
          GpuAttackEffects effects, GpuEffectDepth depth) throws Exception {
        var output = new File(System.getProperty("megamek.gpu.screenshots", "build/gpu-board-review"), "attacks");
        Files.createDirectories(output.toPath());
        var tileset = new MekTileset(Configuration.unitImagesDir());
        tileset.loadFromFile("mekset.txt");
        var mek = new MekFileParser(new File("testresources/megamek/common/units/Atlas AS7-D.mtf")).getEntity();
        mek.setId(1);
        var selection = UnitModelSelection.capture(mek, -1, false, tileset);
        var model = library.get(selection, 1);
        var shooter = new GpuUnitInstance(model.instance.model);
        var target = new ModelInstance(model.instance.model);
        var instances = Map.of("1:-1", shooter, "2:-1", target);
        var victim = new BoardScene.Unit(2, -1, "Target", new BoardScene.Waypoint(TO, 0, 4),
              null, false, null, 3, false, selection, 0);
        var board = GpuBeamLightSmokeTest.board(false);
        var camera = new BoardCamera();
        camera.resize(WIDTH, HEIGHT);
        camera.setIsometric(true);
        camera.orbit(-32, -4);
        terrain.update(board);
        terrain.animate(.5f, List.of());
        frame.prepare(terrain, camera, board);
        GpuReviewFrame.settle(terrain, null, board, camera);
        for (var sample : List.of(new Sample("laser", "ISMediumLaser", "laser", 5, 0),
              new Sample("ppc", "ISPPC", "ppc", 10, 0),
              new Sample("plasma", "ISPlasmaRifle", "energy", 10, 0),
              new Sample("cannon", "ISAC20", "bullet", 20, 20),
              new Sample("gauss", "ISHeavyGaussRifle", "bullet", 25, 25),
              new Sample("burst", "ISMachineGun", "bullet", 2, 2),
              new Sample("missiles", "ISSRM6", "missile", 2, 6),
              new Sample("artillery", "ISLongTom", "bullet", 25, 25),
              new Sample("flame", "ISFlamer", "flame", 2, 0),
              new Sample("tag", "ISTAG", "designator", 0, 0),
              new Sample("spray", "Fire Extinguisher", "spray", 0, 0),
              new Sample("screen", "Screen Launcher", "screen", 0, 0),
              new Sample("melee", "", "", 0, 0),
              new Sample("destruction", "", "", 0, 0),
              new Sample("core", "", "", 0, 0),
              new Sample("ammo", "ISMediumLaser", "laser", 5, 0))) {
            boolean core = sample.name.equals("core"), ammo = sample.name.equals("ammo");
            boolean melee = sample.name.equals("melee"), death = sample.name.equals("destruction") || core;
            boolean artillery = sample.name.equals("artillery"), missiles = sample.name.equals("missiles");
            var from = melee ? TO.translated(4) : FROM;
            var unit = new BoardScene.Unit(1, -1, "Shooter", new BoardScene.Waypoint(from, 0, 1),
                  null, false, null, 3, false, selection, 0);
            var origin = BoardGeometry.center(from, 0);
            var finish = BoardGeometry.center(TO, 0);
            camera.camera.zoom = melee || death ? .165f : .40f;
            camera.center(origin.cpy().lerp(finish, death ? 1 : melee ? .77f : .5f).add(0, 0, 16));
            camera.update();
            var animator = new UnitAnimator();
            var victimPose = GpuUnitInstance.pose(target);
            model.place(victimPose, camera.camera.up, finish, 240, victim);
            var source = new UnitLocation(1, from, 1, 0, 0);
            var destination = new UnitLocation(2, TO, 4, 0, 0);
            var shot = new ResolvedAttack.Shot("", Set.of(), artillery, false, 1, missiles ? 6 : 0, artillery,
                  missiles ? 6 : null, artillery ? source : null, artillery ? destination : null,
                  sample.effect.equals("bullet"), sample.rack, sample.effect.equals("ppc"), sample.name.equals("burst"),
                  false, null, sample.damage);
            var kind = melee ? ResolvedAttack.Kind.PUNCH : death ? ResolvedAttack.Kind.DEATH : ResolvedAttack.Kind.SHOT;
            // Use the Atlas's own emitters where present and the board's fallback for unmodelled mounts.
            int mount = switch (sample.name) {
                case "laser", "ammo", "cannon", "missiles" -> model.equipment().stream()
                      .filter(binding -> binding.emitters().stream().anyMatch(e -> sample.effect.equals(e.effect())))
                      .findFirst().orElseThrow().index();
                default -> 999;
            };
            var result = new ResolvedAttack(new UUID(7, 821), kind, death ? destination : source, destination,
                  Targetable.TYPE_ENTITY, mount, sample.weapon, Mek.LOC_LEFT_ARM, true, null, melee || death ? null : shot);
            if (core) { result = result.withInternalBlast(ResolvedAttack.InternalBlast.CORE); }
            if (ammo) { result = result.withInternalBlast(new ResolvedAttack.InternalBlast(false, 80)); }
            var attack = new UnitAttack(new BoardScene.Combat(result, death ? victim : unit, victim, victim.location()));
            if (attack.shot()) { assertEquals(sample.effect, attack.effect(1, mount), sample.name); }
            effects.clearArtilleryBlasts();
            var aim = melee ? attack.contact(victimPose, origin, new Vector3())
                  : UnitAttack.center(victimPose, victim.location(), new Vector3());
            boolean sawShake = false;
            for (int i = 0; i <= (sample.name.equals("burst") ? 42 : 30); i++) {
                float time = death ? i * STEP : (melee ? attack.contactSeconds - .4f : .08f) + i * STEP;
                attack.seconds = time;
                animator.apply(model, shooter.pose(), unit, UnitMotion.Sample.STILL, time, STEP, false, 0);
                animator.attack(model, unit, attack);
                model.place(shooter.pose(), camera.camera.up, origin, 60, unit);
                animator.aim(model, unit, attack, aim, victimPose);
                effects.update(attack, library, instances);
                effects.advance(STEP * GpuArtilleryBlast.SECONDS_PER_PLAYBACK);
                boolean shifted = effects.shake(camera.camera);
                sawShake |= shifted;
                var atmosphere = frame.atmosphere();
                frame.prepare(terrain, camera, board);
                var units = death ? List.of(target) : List.of(shooter, target);
                terrain.renderShadows(camera.camera, units);
                atmosphere.prepareClouds(terrain, board, 0);
                atmosphere.begin(WIDTH, HEIGHT, 1, 0);
                terrain.setEffectLights(i == 0 ? List.of() : effects.lights());
                terrain.render(camera.camera);
                batch.begin(GdxCamera.of(camera.camera));
                batch.render(units, terrain.environment());
                batch.end();
                terrain.renderTransparent(camera.camera);
                effects.setSmokeLight(atmosphere.sceneParticleLight());
                effects.setLightDirection(atmosphere.lighting().direction());
                depth.begin();
                effects.render(camera.camera, depth);
                atmosphere.end(camera.camera, terrain, board, 0);
                if (shifted) { camera.camera.update(); }
                assertEquals(GL20.GL_NO_ERROR, Gdx.gl.glGetError(), sample.name);
                if (Boolean.getBoolean("megamek.gpu.attackSequence") || i == 9 || i == 15) {
                    GpuReviewFrame.save(new File(output, "%s-%02d.png".formatted(sample.name, i)));
                }
            }
            assertEquals(sample.damage >= 10 || core || ammo, sawShake, sample.name);
        }
    }
}
