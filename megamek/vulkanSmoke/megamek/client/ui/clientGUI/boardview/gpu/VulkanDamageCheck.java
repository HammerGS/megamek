/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.render;
import static megamek.client.ui.clientGUI.boardview.gpu.VulkanBoardPreview.save;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import megamek.client.ui.tileset.EquipmentModelPolicy;
import megamek.client.ui.tileset.UnitModelEquipment;
import megamek.common.battlefieldSupport.OverlayStyle;
import megamek.common.battlefieldSupport.StripeDirection;
import megamek.common.loaders.EntityLoadingException;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.Mek;
import org.megamek.render.math.Vector3;
import org.megamek.render.vulkan.VulkanBuffer;

/** Detach the near arm of just one Atlas while the other two share its meshes. */
final class VulkanDamageCheck {
    private VulkanDamageCheck() { }

    static void verify(VulkanBoardSession view, VulkanBuffer readback, VulkanUnitFixture fixture,
          BoardCamera camera, Path path, String name) throws IOException {
        var scene = view.board().scene();
        var roster = new ArrayList<>(scene.units());
        var unit = roster.stream().filter(candidate -> candidate.id() == fixture.id()).findFirst().orElseThrow();
        int index = roster.indexOf(unit);
        var right = new Vector3(Vector3.X).rotate(Vector3.Z, -60 * unit.location().facing());
        int arm = right.dot(camera.camera.direction) < 0 ? Mek.LOC_RIGHT_ARM : Mek.LOC_LEFT_ARM;
        var damage = detached(arm);

        var target = view.target();
        int w = target.width(), h = target.height();
        var pixels = render(view.board(), target, view.commands(), readback, 0);
        var intact = ByteBuffer.allocate(pixels.remaining()).order(pixels.order()).put(pixels.duplicate()).flip();
        var status = view.units().status();
        int sample;
        try {
            preview(view, readback, intact);
            tokenWalls(view, readback, scene, unit, index);
            tree(view, readback, scene, index, arm, intact, path.resolve(name + "-units-models-tree.png"));
            searchlight(view, readback, scene, unit, index, intact);
            var pattern = unit.model().state().appearance().camo();
            if (pattern == null || pattern.image() == null) { throw new AssertionError("Missing player camouflage"); }
            // Rotating or scaling a single resident image cannot change its mean. Both must change the surface.
            var rotated = new UnitModelState.Camo(pattern.category(), pattern.filename(), pattern.rotation() + 90,
                  pattern.scale(), pattern.rgb(), pattern.image(), null);
            repaint(view, readback, scene, unit, index, intact, rotated);
            casualtyPaint(view, readback, scene, unit, index, rotated, intact);
            repaint(view, readback, scene, unit, index, intact, new UnitModelState.Camo(pattern.category(),
                  pattern.filename(), pattern.rotation(), pattern.scale() * 2, pattern.rgb(), pattern.image(), null));
            repaint(view, readback, scene, unit, index, intact, new UnitModelState.Camo("", "", 0, 10, 0xff4b12, null, null));
            for (var stage : UnitDamageDisplay.Stage.values()) {
                var surface = dress(unit, UnitDamageDisplay.body(stage), unit.model().state());
                checkSurface(view, readback, scene, surface, index, intact);
            }
            checkTokenSize(view, readback, scene, unit, index);
            roster.set(index, dress(unit, damage, unit.model().state()));
            install(view, scene.withUnits(roster));
            view.board().status(status);
            var damaged = render(view.board(), target, view.commands(), readback, 0);
            save(damaged, path.resolve(name + "-units-models-damage.png"));
            if (view.units().modelsDrawn() != roster.size()) { throw new AssertionError("Damage lost an Atlas rig"); }
            sample = compare(intact, damaged, w, h, scene.tiles().size(), index);
            var hit = view.board().pickUnit(sample % w, sample / w, w, h);
            if (hit != null && hit.id() == unit.id()) { throw new AssertionError("Detached arm still picked"); }
        } finally {
            install(view, scene);
            view.board().status(status);
        }
        if (intact.mismatch(render(view.board(), target, view.commands(), readback, 0)) >= 0
              || !unit.equals(view.board().pickUnit(sample % w, sample / w, w, h))) {
            throw new AssertionError("Restoring the Atlas failed to restore color, ID, depth or arm pick");
        }
    }

    /** Preview loss on rigs and meeples without editing the fixture or its geometry. */
    private static void preview(VulkanBoardSession view, VulkanBuffer readback, ByteBuffer intact) {
        var units = view.units();
        int shadows = units.shadowPasses();
        int count = view.target().width() * view.target().height();
        try {
            units.damage(.8f, UnitDamageDisplay.Location.ALL);
            var image = render(view.board(), view.target(), view.commands(), readback, 0);
            int changed = 0;
            for (int p = 0; p < count; p++) {
                if (image.getInt(4 * p) != intact.getInt(4 * p)) { changed++; }
            }
            if (changed < 64 || shadows != units.shadowPasses()
                  || image.slice(4 * count, 8 * count).mismatch(intact.slice(4 * count, 8 * count)) >= 0) {
                throw new AssertionError("Damage preview moved the unit or changed only " + changed + " pixels");
            }
            System.out.printf("Damage preview changed %d pixels with unchanged shadows, IDs and depth%n", changed);
        } finally {
            units.damage(-1, UnitDamageDisplay.Location.ALL);
        }
        if (intact.mismatch(render(view.board(), view.target(), view.commands(), readback, 0)) >= 0) {
            throw new AssertionError("Damage slider did not restore the original finish");
        }
    }

    private static void tokenWalls(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit unit, int index) {
        var status = view.units().status();
        view.display(UnitDisplayMode.ALL_MEEPLES);
        var pixels = render(view.board(), view.target(), view.commands(), readback, 0);
        var intact = ByteBuffer.allocate(pixels.remaining()).order(pixels.order()).put(pixels.duplicate()).flip();
        var state = unit.model().state();
        var original = state.appearance();
        var camo = original.camo();
        try {
            preview(view, readback, intact);
            repaint(view, readback, scene, unit, index, intact,
                  new UnitModelState.Camo("", "", 0, 10, 0xff4b12, null, null));
            var damage = new UnitModelState.Appearance(original.inoperableEquipment(), original.searchlightOn(), camo,
                  original.fighters(), UnitDamageDisplay.Stage.BODY_100);
            checkSurface(view, readback, scene, dress(unit, unit.model().damage(),
                  new UnitModelState(state.structure(), damage, state.pose())), index, intact);

            var band = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
            for (int x = 0; x < 48; x++) {
                for (int y = 12; y < 36; y++) { band.setRGB(x, y, 0xffffff00); }
            }
            var marker = new UnitModelState.Marker(0xffff00, StripeDirection.HORIZONTAL, OverlayStyle.BAND,
                  new BoardScene.Pixels(band));
            var striped = new UnitModelState.Camo(camo.category(), camo.filename(), camo.rotation(), camo.scale(),
                  camo.rgb(), camo.image(), marker);
            var painted = new UnitModelState.Appearance(original.inoperableEquipment(), original.searchlightOn(),
                  striped, original.fighters(), original.bodyStage());
            var roster = new ArrayList<>(scene.units());
            var markedState = new UnitModelState(state.structure(), painted, state.pose());
            roster.set(index, dress(unit, unit.model().damage(), markedState));
            var next = scene.withUnits(roster);
            view.replaceUnits(next);
            install(view, next);
            view.board().status(status);
            var marked = render(view.board(), view.target(), view.commands(), readback, 0);
            int count = view.target().width() * view.target().height();
            int changed = 0;
            for (int p = 0; p < count; p++) {
                if (marked.getInt(4 * p) == intact.getInt(4 * p)) { continue; }
                if (marked.getInt(4 * (count + p)) != scene.tiles().size() + 1 + index) {
                    throw new AssertionError("Support stripe escaped its token");
                }
                changed++;
            }
            if (changed < 16) { throw new AssertionError("Missing support stripe"); }
        } finally {
            view.replaceUnits(scene);
            install(view, scene);
            view.board().status(status);
            view.display(UnitDisplayMode.MODELS);
        }
    }

    /** Introduce the first fixed surface maps on an already camouflaged roster, then remove them again. */
    private static void tree(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene, int index, int arm,
          ByteBuffer intact, Path output) throws IOException {
        var roster = new ArrayList<>(scene.units());
        var unit = roster.get(index);
        var state = unit.model().state();
        var equipment = new ArrayList<>(state.structure().equipment());
        int next = equipment.stream().mapToInt(UnitModelEquipment.Mount::index).max().orElse(-1) + 1;
        equipment.add(new UnitModelEquipment.Mount(next, "Tree Club", arm == Mek.LOC_LEFT_ARM ? "LA" : "RA", "",
              false, false, 0, EquipmentModelPolicy.PHYSICAL_WEAPON, "club", List.of()));
        var equipped = new UnitModelState(state.structure().withEquipment(equipment), state.appearance(), state.pose());
        roster.set(index, dress(unit, unit.model().damage(), equipped));
        var changed = scene.withUnits(roster);
        var status = view.units().status();
        try {
            view.replaceUnits(changed);
            install(view, changed);
            view.board().status(status);
            var pixels = render(view.board(), view.target(), view.commands(), readback, 0);
            if (view.units().modelsDrawn() != roster.size() || intact.mismatch(pixels) < 0) {
                throw new AssertionError("Adding the tree lost a model or left the near arm unchanged");
            }
            save(pixels, output);

            // The equipped Atlas has different rest bounds, but shares body meshes with its neighbors.
            // Reordering changes the picking IDs. Compare just the color plane, including the paint.
            int bytes = view.target().width() * view.target().height() * Integer.BYTES;
            var reference = ByteBuffer.allocate(bytes).put(pixels.slice(0, bytes)).flip();
            var reversed = changed.withUnits(roster.reversed());
            view.replaceUnits(reversed);
            install(view, reversed);
            view.board().status(status);
            var reordered = render(view.board(), view.target(), view.commands(), readback, 0);
            if (reference.mismatch(reordered.slice(0, bytes)) >= 0) {
                throw new AssertionError("Changing the first shared mesh changed the rendered paint");
            }
        } finally {
            view.replaceUnits(scene);
            install(view, scene);
            view.board().status(status);
        }
        if (intact.mismatch(render(view.board(), view.target(), view.commands(), readback, 0)) >= 0) {
            throw new AssertionError("Removing the tree changed the original roster");
        }
    }

    private static void checkTokenSize(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit unit, int index) {
        var roster = new ArrayList<>(scene.units());
        var damaged = dress(unit, UnitDamageDisplay.body(UnitDamageDisplay.Stage.ARMOR_STRIPPED), unit.model().state());
        roster.set(index, damaged);
        var status = view.units().status();
        install(view, scene.withUnits(roster));
        var target = view.target();
        var pixels = render(view.board(), target, view.commands(), readback, 0);
        var reference = ByteBuffer.allocate(pixels.remaining()).put(pixels.duplicate()).flip();
        var large = new BoardScene.Pixels(new BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB));
        roster.set(index, new BoardScene.Unit(unit.id(), unit.part(), unit.name(), unit.location(), large,
              unit.sensorContact(), unit.annotations(), unit.height(), unit.airborne(), damaged.model(), unit.outlineRgb(),
              unit.footprint(), unit.attachment(), unit.heat()));
        var resized = scene.withUnits(roster);
        try {
            view.replaceUnits(resized);
            install(view, resized);
            view.board().status(status);
            if (reference.mismatch(render(view.board(), target, view.commands(), readback, 0)) >= 0) {
                throw new AssertionError("Token resolution changed model paint or damage");
            }
        } finally {
            view.replaceUnits(scene);
            install(view, scene);
            view.board().status(status);
        }
    }

    private static BoardScene.Unit dress(BoardScene.Unit unit, BoardScene.LocationDamage damage, UnitModelState state) {
        var model = unit.model();
        var changed = new BoardScene.UnitModel(model.asset(), model.fallback(), model.variant(), model.figures(),
              model.twist(), damage, state);
        return new BoardScene.Unit(unit.id(), unit.part(), unit.name(), unit.location(), unit.image(),
              unit.sensorContact(), unit.annotations(), unit.height(), unit.airborne(), changed, unit.outlineRgb(),
              unit.footprint(), unit.attachment(), unit.heat());
    }

    /** A glowing lens alone cannot change a terrain pixel. Switching off must clear the whole beam. */
    private static void searchlight(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit unit, int index, ByteBuffer intact) {
        var state = unit.model().state();
        var original = state.appearance();
        var on = new UnitModelState.Appearance(original.inoperableEquipment(), true, original.camo(),
              original.fighters(), original.bodyStage());
        var roster = new ArrayList<>(scene.units());
        roster.set(index, dress(unit, unit.model().damage(), new UnitModelState(state.structure(), on, state.pose())));
        install(view, scene.withUnits(roster));
        var image = render(view.board(), view.target(), view.commands(), readback, 0);
        int count = view.target().width() * view.target().height(), lit = 0;
        for (int p = 0; p < count; p++) {
            int id = image.getInt(4 * (count + p));
            if (id > 0 && id <= scene.tiles().size() && image.getInt(4 * p) != intact.getInt(4 * p)) { lit++; }
        }
        if (lit < 64) { throw new AssertionError("Searchlight reached only " + lit + " terrain pixels"); }
        install(view, scene);
        if (intact.mismatch(render(view.board(), view.target(), view.commands(), readback, 0)) >= 0) {
            throw new AssertionError("Switching off the searchlight left the board changed");
        }
    }

    /** Only this unit changes color. Everything else, including the shadow map, must survive untouched. */
    private static void repaint(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit unit, int index, ByteBuffer intact, UnitModelState.Camo camo) {
        checkSurface(view, readback, scene, painted(unit, camo), index, intact);
    }

    private static BoardScene.Unit painted(BoardScene.Unit unit, UnitModelState.Camo camo) {
        var state = unit.model().state();
        var original = state.appearance();
        var paint = new UnitModelState.Appearance(original.inoperableEquipment(), original.searchlightOn(), camo,
              original.fighters(), original.bodyStage());
        return dress(unit, unit.model().damage(), new UnitModelState(state.structure(), paint, state.pose()));
    }

    /** A falling rig must still sample the original pattern. Rotating it cannot change its average pigment. */
    private static void casualtyPaint(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit unit, int index, UnitModelState.Camo rotated, ByteBuffer intact) {
        var roster = new ArrayList<>(scene.units());
        int size = view.target().width() * view.target().height();
        var first = ByteBuffer.allocate(12 * size).order(intact.order());
        int changed = 0;
        for (var actor : List.of(unit, painted(unit, rotated))) {
            roster.set(index, actor);
            install(view, scene.withUnits(roster));
            render(view.board(), view.target(), view.commands(), readback, 0);
            roster.set(index, VulkanLossCheck.destroyed(actor));
            install(view, scene.withUnits(roster));
            var image = render(view.board(), view.target(), view.commands(), readback, 0);
            if (view.units().casualties().size() != 1) { throw new AssertionError("Missing fallen Atlas"); }
            if (actor == unit) {
                first.put(image.slice(0, 12 * size)).flip();
            } else {
                if (!first.slice(4 * size, 8 * size).equals(image.slice(4 * size, 8 * size))) {
                    throw new AssertionError("Rotating casualty paint changed depth or picking");
                }
                for (int p = 0; p < size; p++) {
                    if (intact.getInt(4 * (size + p)) == scene.tiles().size() + index + 1
                          && first.getInt(4 * p) != image.getInt(4 * p)) { changed++; }
                }
            }
        }
        if (changed < 64) { throw new AssertionError("Casualty lost its camouflage pattern"); }
        System.out.printf("Verified %d patterned casualty pixels%n", changed);
        install(view, scene);
        render(view.board(), view.target(), view.commands(), readback, 0);
    }

    private static void checkSurface(VulkanBoardSession view, VulkanBuffer readback, BoardScene scene,
          BoardScene.Unit surface, int index, ByteBuffer intact) {
        var roster = new ArrayList<>(scene.units());
        roster.set(index, surface);
        int shadows = view.units().shadowPasses(), draws = view.units().modelDraws();
        install(view, scene.withUnits(roster));
        var image = render(view.board(), view.target(), view.commands(), readback, 0);
        int count = view.target().width() * view.target().height(), changed = 0;
        for (int p = 0; p < count; p++) {
            int id = 4 * (count + p), depth = 4 * (2 * count + p);
            if (image.getInt(id) != intact.getInt(id) || image.getInt(depth) != intact.getInt(depth)) {
                throw new AssertionError("Repaint moved geometry");
            }
            if (image.getInt(4 * p) != intact.getInt(4 * p)) {
                if (image.getInt(id) != scene.tiles().size() + 1 + index) {
                    throw new AssertionError("Repaint spread outside the unit");
                }
                changed++;
            }
        }
        if (changed < 64 || shadows != view.units().shadowPasses() || draws != view.units().modelDraws()) {
            throw new AssertionError("Expected one repaint without extra draws or shadows, got " + changed + " pixels");
        }
        System.out.printf("Repainted %d pixels with shared geometry and no shadow pass%n", changed);
    }

    /** Capture real damage on an independent fixture entity, leaving the game used by later checks unchanged. */
    private static BoardScene.LocationDamage detached(int arm) throws IOException {
        var result = new AtomicReference<BoardScene.LocationDamage>();
        VulkanUiCheck.onSwing(() -> {
            try {
                var atlas = new MekFileParser(new File(System.getProperty("megamek.vulkan.unitFixture"))).getEntity();
                atlas.setLocationBlownOff(arm, true);
                var damage = UnitModelSelection.damage(atlas);
                if (!damage.removed().contains(atlas.getLocationAbbr(arm))) {
                    throw new AssertionError("Missing arm detachment in Atlas snapshot");
                }
                result.set(damage);
            } catch (EntityLoadingException failure) {
                throw new IllegalStateException(failure);
            }
        });
        return result.get();
    }

    private static void install(VulkanBoardSession view, BoardScene scene) {
        var playback = new UnitPlayback();
        if (!view.board().units(scene, playback)) { throw new AssertionError("Damage requested new artwork"); }
    }

    /** A lost arm exposes a deeper surface. Reject changes to the other two instances of the same model. */
    private static int compare(ByteBuffer intact, ByteBuffer damaged, int w, int h, int tiles, int index) {
        int size = w * h, id = tiles + 1 + index;
        int lost = 0, kept = 0, sample = -1;
        for (int p = 0; p < size; p++) {
            int at = 4 * (size + p), z = 4 * (2 * size + p);
            int before = intact.getInt(at), after = damaged.getInt(at);
            if (before != id) {
                if (before > tiles && (before != after || intact.getInt(z) != damaged.getInt(z))) {
                    throw new AssertionError("Damage altered another Atlas at pixel " + p);
                }
            } else if (after == id) {
                kept++;
            } else if (intact.getFloat(z) > damaged.getFloat(z) && intact.getInt(4 * p) != damaged.getInt(4 * p)) {
                lost++;
                if (sample < 0 && p % w > 0 && p % w < w - 1 && p >= w && p < size - w
                      && exposed(intact, damaged, at, w, id)) { sample = p; }
            }
        }
        if (sample < 0 || lost < 16 || kept < 64) {
            throw new AssertionError("Expected a missing Atlas arm, lost " + lost + " pixels and kept " + kept);
        }
        System.out.printf("Atlas arm exposed %d deeper pixels and retained %d model pixels%n", lost, kept);
        return sample;
    }

    private static boolean exposed(ByteBuffer intact, ByteBuffer damaged, int at, int w, int id) {
        for (int y = -1; y <= 1; y++) {
            for (int x = -1; x <= 1; x++) {
                int offset = at + 4 * (y * w + x);
                if (intact.getInt(offset) != id || damaged.getInt(offset) == id) { return false; }
            }
        }
        return true;
    }
}
