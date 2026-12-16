/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanUnitFixture.deploy;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

import com.badlogic.gdx.math.Matrix4;
import megamek.client.ui.util.PlayerColour;
import megamek.common.Player;
import megamek.common.board.Coords;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.GunEmplacement;
import megamek.common.exceptions.LocationFullException;
import megamek.common.game.Game;
import megamek.common.icons.Camouflage;
import megamek.common.units.AeroSpaceFighter;
import megamek.common.units.ConvInfantry;
import megamek.common.units.EntityMovementMode;
import megamek.common.units.EntityMovementType;
import megamek.common.units.FighterSquadron;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanShapes;

/** Capture real display selections for an armed installation, tracked infantry and a two-colour flight. */
record VulkanFamilyCheck(BoardScene.Unit turret, BoardScene.Unit unlit, BoardScene.Unit platoon,
      BoardScene.Unit flight) {
    static VulkanFamilyCheck capture(Game game, Player owner, Coords at, Coords spot, GpuBoardSource source)
          throws IOException {
        var turret = new GunEmplacement();
        try {
            turret.addEquipment(EquipmentType.get("ISFlamer"), GunEmplacement.LOC_GUNS);
        } catch (LocationFullException failure) {
            throw new IOException(failure);
        }
        deploy(game, turret, 11, owner, at, 0);
        var infantry = new ConvInfantry();
        infantry.setMovementMode(EntityMovementMode.TRACKED);
        infantry.initializeInternal(28, ConvInfantry.LOC_INFANTRY);
        deploy(game, infantry, 12, owner, spot, spot.direction(at));

        var flight = new FighterSquadron("Flight");
        deploy(game, flight, 13, owner, spot, 0);
        int id = 14;
        for (var color : List.of(PlayerColour.RED, PlayerColour.GREEN)) {
            var fighter = new AeroSpaceFighter();
            fighter.setChassis("Fighter " + id);
            fighter.setWeight(60);
            fighter.setCamouflage(Camouflage.of(color));
            deploy(game, fighter, id++, owner, spot, 0);
            flight.load(fighter, false);
            fighter.setPosition(null);
        }
        flight.setAltitude(1);
        source.refresh();
        var scene = source.takeFrame().scene();
        turret.getWeaponList().getFirst().setDestroyed(true);
        source.refresh();
        return new VulkanFamilyCheck(captured(scene, 11), captured(source.takeFrame().scene(), 11), captured(scene, 12),
              captured(scene, 13));
    }

    private static BoardScene.Unit captured(BoardScene scene, int id) {
        return scene.units().stream().filter(unit -> unit.id() == id).findFirst()
              .orElseThrow(() -> new AssertionError("Missing captured unit " + id));
    }

    void verify(VulkanBoardSession view, VulkanBuffer readback, BoardCamera camera, BoardScene parked)
          throws IOException {
        var scene = parked.withUnits(List.of(turret, platoon));
        var units = view.units();
        view.replaceUnits(scene);
        for (var mode : UnitDisplayMode.values()) {
            view.display(mode);
            frame(view, readback, scene, new UnitPlayback(), 0);
            var installation = (GpuUnitInstance) units.posed(turret.id());
            if (installation == null || installation.visual().meeple() || installation.visual().equipment().isEmpty()) {
                throw new AssertionError("Lost turret in " + mode);
            }
        }
        var jets = new GpuJumpJets();
        var pilots = new GpuPilotFlames();
        try {
            units.effects(jets, pilots, null, .1f);
            if (pilots.pilotCount() != 1 || pilots.collect(camera.camera) == 0) {
                throw new AssertionError("Missing pilot flame on the posed turret");
            }
            frame(view, readback, scene.withUnits(List.of(unlit, platoon)), new UnitPlayback(), 0);
            units.effects(jets, pilots, null, .1f);
            if (pilots.pilotCount() != 0) { throw new AssertionError("Broken flamer kept its pilot"); }
        } finally {
            pilots.dispose();
            jets.dispose();
        }
        var start = platoon.location();
        var end = turret.location();
        var move = new BoardScene.Movement(platoon.id(), scene.boardId(), List.of(start, end),
              EntityMovementType.MOVE_WALK, 0, 4, platoon.at(end));
        var arrived = scene.withUnits(List.of(turret, platoon.at(end)));
        var playback = new UnitPlayback();
        playback.accept(List.of(move), arrived, units::hasTransports);
        var speed = UnitMotion.Speed.NORMAL;
        for (var stage : UnitMotion.Stage.values()) {
            double step = switch (stage) {
                case BOARD -> UnitMotion.BOARD_SECONDS * .5;
                case DRIVE -> UnitMotion.BOARD_SECONDS * .5 + .01;
                case UNLOAD -> playback.motions.get(platoon.id()).remainingSeconds() - UnitMotion.UNLOAD_SECONDS * .5;
            };
            playback.advance(step / speed.rate, speed);
            var boarding = playback.motions.get(platoon.id()).sample().boarding();
            if (boarding == null || boarding.stage() != stage) { throw new AssertionError("Expected " + stage); }
            frame(view, readback, playback.present(arrived), playback, (float) step);
        }

        var sky = parked.withUnits(List.of(flight));
        ByteBuffer pixels;
        try (var lines = new VulkanShapes(view.gpu(), view.filters().cache(), view.target())) {
            units.stems(lines);
            if (lines.lineCount() != 0) { throw new AssertionError("Tethered grounded troops"); }
            view.replaceUnits(sky);
            pixels = frame(view, readback, sky, new UnitPlayback(), 0);
            units.stems(lines);
            if (lines.lineCount() != 1) { throw new AssertionError("Expected a single stem under the flight"); }
        }
        int size = view.target().width() * view.target().height(), red = 0, green = 0;
        for (int p = 0; p < size; p++) {
            if (pixels.getInt(4 * (size + p)) != sky.tiles().size() + 1) { continue; }
            int r = pixels.get(p * 4) & 255, g = pixels.get(p * 4 + 1) & 255;
            if (r > g + 30) { red++; }
            if (g > r + 30) { green++; }
        }
        if (red < 16 || green < 16) { throw new AssertionError("Missing fighter colours " + red + "/" + green); }
        var instance = units.posed(flight.id());
        float z = instance.transform.val[Matrix4.M23];
        units.advance(.6f, false, null);
        render(view.board(), view.target(), view.commands(), readback, 0);
        if (Math.abs(instance.transform.val[Matrix4.M23] - z) < .001f) { throw new AssertionError("Frozen flight"); }
        System.out.printf("Verified turret pilot, transported infantry and two airborne liveries (%d red, %d green)%n",
              red, green);
    }

    private static ByteBuffer frame(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          UnitPlayback playback, float step) {
        if (!view.board().units(scene, playback)) { throw new AssertionError("Unexpected family artwork change"); }
        view.units().advance(step, false, null);
        return render(view.board(), view.target(), view.commands(), readback, 0);
    }
}
