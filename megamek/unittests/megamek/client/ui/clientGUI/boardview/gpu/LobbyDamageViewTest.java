/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import megamek.client.lobby.GameMasterUnitTools;
import megamek.client.lobby.UnitDamageForm;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiDialog;
import megamek.client.ui.toolkit.UiHealthBar;
import megamek.client.ui.toolkit.UiLevelTiles;
import megamek.client.ui.toolkit.UiStepper;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Buttons;
import megamek.client.ui.widgets.Label;
import megamek.common.equipment.WeaponMounted;
import megamek.common.game.Game;
import megamek.common.loaders.MekFileParser;
import megamek.common.units.DamageEditSpec;
import megamek.common.units.Entity;
import megamek.common.units.Mek;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector2;

/**
 * The damage card through the stage: in the lobby a click on any of a Mek's dolls, a list or the chevrons picks the
 * location whose values the bars, hit boxes and switches edit, and OK writes them to the unit; a player who may not
 * edit the damage sets only the deployment; in a running game the Game Master's card sends the server's commands.
 */
class LobbyDamageViewTest {
    private static final LobbyPromptViews.Edt EDT = (work, then) -> {
        work.run();
        then.run();
    };

    @Test
    void theDollsPickALocationAndTheControlsEditTheUnit() throws Exception {
        Entity atlas = unit("Atlas AS7-D.mtf");
        int leftArm = atlas.getLocationFromAbbr("LA");
        int armor = atlas.getArmor(leftArm);
        UiTestStage.run(ui -> {
            UnitDamageForm form = UnitDamageForm.of(atlas);
            int[] applied = { 0 };
            boolean[] closed = { false };
            LobbyDamageView view = open(ui, form, () -> applied[0]++, () -> closed[0] = true);
            assertEquals("CT", view.chosen().abbr(), "the centre torso shows first");

            GpuPaperdoll doll = find(ui, "damage-doll");
            clickAt(ui, doll, spot(doll, "LA"));
            assertEquals("LA", view.chosen().abbr(), "a click on the doll picks its location");
            Label heading = find(ui, "damage-heading");
            assertEquals(view.chosen().name(), heading.getText().toString(), "the heading follows");

            List<UnitDamageForm.Value> values = view.chosen().values();
            UnitDamageForm.Value plates = form.place("LA").armor();
            String armorRow = "damage-value-" + values.indexOf(plates);
            click(ui, armorRow + "-down");
            click(ui, armorRow + "-down");
            assertEquals(armor - 2, plates.value(), "the stepper takes armour off");
            UiHealthBar armorBar = find(ui, armorRow);
            Actor bar = armorBar.bar();
            int quarter = armor / 4;
            clickAt(ui, bar, new Vector2(bar.getWidth() * quarter / armor, bar.getHeight() / 2));
            assertEquals(quarter, plates.value(), "a click on the bar sets it there");
            dragAcross(ui, bar, bar.getWidth() / 4, bar.getWidth() - 1);
            assertEquals(armor, plates.value(), "a drag to the end scrubs it full");
            UiTestStage.move(ui.stage, bar);
            ui.stage.scrolled(0, 1);
            ui.stage.scrolled(0, 1);
            assertEquals(armor - 2, plates.value(), "the wheel steps it down");
            assertEquals("\u22122", armorBar.delta().getText().toString(), "the change from the unit shows");
            ui.stage.setKeyboardFocus(armorBar.field());
            armorBar.field().selectAll();
            ui.stage.keyTyped('7');
            ui.draw();
            assertEquals(7, plates.value(), "a typed number sets it");

            click(ui, "damage-next");
            assertEquals(form.places().get(form.places().indexOf(form.place("LA")) + 1), view.chosen(),
                  "the chevron steps to the next location");
            click(ui, "damage-whole");
            assertNull(view.chosen(), "Whole unit shows the general values");
            click(ui, "damage-previous");
            assertEquals(form.places().getLast(), view.chosen(), "back from the whole unit");

            UiButton reroll = find(ui, "damage-reroll");
            assertTrue(reroll.isDisabled(), "nothing to roll again yet");
            UiLevelTiles.Tile heavy = find(ui, "damage-roll-heavy");
            ui.click(heavy);
            assertTrue(form.changed(), "a heavy roll damages the form");
            assertTrue(heavy.isChecked(), "the rolled level's tile lights up");
            assertFalse(reroll.isDisabled(), "a heavy roll can be rolled again");
            UiLevelTiles.Tile none = find(ui, "damage-roll-none");
            ui.click(none);
            assertTrue(none.isChecked(), "None lights in its place");
            assertFalse(heavy.isChecked(), "and Heavy goes dark");
            assertFalse(form.changed(), "None goes back to the unit as read");

            GpuPaperdoll rear = find(ui, "damage-doll-rear");
            clickAt(ui, rear, spot(rear, "LT"));
            assertEquals("LT", view.chosen().abbr(), "a click on the rear armor doll picks its location");
            GpuPaperdoll inside = find(ui, "damage-doll-structure");
            clickAt(ui, inside, spot(inside, "RL"));
            assertEquals("RL", view.chosen().abbr(), "a click on the structure doll picks its location");

            clickAt(ui, doll, spot(doll, "LA"));
            int boxes = row(values, value -> value.kind() == UnitDamageForm.Kind.BOXES && value.max() > 0);
            UnitDamageForm.Value hits = values.get(boxes);
            click(ui, "damage-value-" + boxes + "-0");
            assertEquals(1, hits.value(), "a click on the box hits the item");
            click(ui, "damage-value-" + boxes + "-0");
            assertEquals(0, hits.value(), "a click on the last hit clears it");
            // Hit again, for Restore Unit to clear
            click(ui, "damage-value-" + boxes + "-0");

            clickAt(ui, doll, spot(doll, atlas.getLocationAbbr(atlas.getAmmo().get(0).getLocation())));
            int bin = row(view.chosen().values(), value -> value.hits() != null);
            click(ui, "damage-value-" + bin + "-hits-0");
            assertEquals(0, view.chosen().values().get(bin).value(), "a hit empties the bin");
            assertTrue(LobbyDamageViewTest.<UiHealthBar>find(ui, "damage-value-" + bin).disabled(),
                  "and holds its bar");

            WeaponMounted gun = atlas.getWeaponList().stream().filter(WeaponMounted::canJam).findFirst()
                  .orElseThrow();
            clickAt(ui, doll, spot(doll, atlas.getLocationAbbr(gun.getLocation())));
            int jams = row(view.chosen().values(), value -> !value.flags().isEmpty());
            click(ui, "damage-value-" + jams + "-flag-0");
            assertTrue(view.chosen().values().get(jams).flags().get(0).on(), "the switch jams the weapon");

            clickAt(ui, doll, spot(doll, "LA"));
            click(ui, armorRow + "-down");
            click(ui, "damage-repair");
            assertEquals(armor, plates.value(), "Restore Unit fills the armour");
            assertEquals(0, hits.value(), "clears the hits");
            assertFalse(form.changed(), "and refills the bin and frees the weapon");

            click(ui, armorRow + "-down");
            assertEquals(armor, atlas.getArmor(leftArm), "the unit is untouched until OK");
            click(ui, "damage-ok");
            assertEquals(1, applied[0], "OK reports the edit");
            assertTrue(closed[0], "and closes");
            assertEquals(armor - 1, atlas.getArmor(leftArm), "OK writes the armour to the unit");
        });
    }

    @Test
    void unitsWithoutADollPickFromAListOrShowTheirValuesAlone() throws Exception {
        Entity squad = unit("Afreet Med BA (HH) (Sqd4).blk");
        Entity platoon = unit("Foot Platoon (AFFS) (Laser 3067+).blk");
        UiTestStage.run(ui -> {
            UnitDamageForm troops = UnitDamageForm.of(platoon);
            int men = troops.general().get(0).value();
            int[] applied = { 0 };
            open(ui, troops, () -> applied[0]++, () -> { });
            assertNull(ui.stage.getRoot().findActor("damage-next"), "a platoon has nothing to step through");
            click(ui, "damage-value-0-down");
            click(ui, "damage-ok");
            assertEquals(1, applied[0]);
            assertEquals(men - 1, UnitDamageForm.of(platoon).general().get(0).value(), "OK writes the troopers left");

            UnitDamageForm form = UnitDamageForm.of(squad);
            LobbyDamageView view = open(ui, form, () -> { }, () -> { });
            assertNull(ui.stage.getRoot().findActor("damage-doll"), "no doll for battle armour");
            UiButton second = find(ui, "damage-place-1");
            ui.click(second);
            assertEquals(form.places().get(1), view.chosen(), "the list picks a trooper");
            assertTrue(second.isChecked(), "and marks it");
            click(ui, "damage-next");
            assertEquals(form.places().get(2), view.chosen(), "the chevrons still step");
        });
    }

    @Test
    void aPlayerWhoMayNotEditTheDamageSetsOnlyTheDeployment() throws Exception {
        Entity atlas = unit("Atlas AS7-D.mtf");
        int torso = atlas.getArmor(Mek.LOC_CENTER_TORSO);
        UiTestStage.run(ui -> {
            UnitDamageForm form = UnitDamageForm.of(atlas, new UnitDamageForm.Options(false, false, false));
            LobbyDamageView view = open(ui, form, () -> { }, () -> { });
            assertNull(view.chosen(), "the card opens on the whole unit, where the deployment is");
            assertNull(ui.stage.getRoot().findActor("damage-roller"), "nothing to roll");
            assertTrue(LobbyDamageViewTest.<UiButton>find(ui, "damage-repair").isDisabled(), "nothing to restore");

            List<UnitDamageForm.Value> deployment = form.deployment();
            int round = row(deployment, value -> value.kind() == UnitDamageForm.Kind.CHOICE);
            UiStepper rounds = find(ui, "status-deploy-" + round);
            for (int step = 0; step < 3; step++) {
                ui.click(rounds.up());
            }
            assertEquals(3, deployment.get(round).value(), "each step moves the round on by one");

            GpuPaperdoll doll = find(ui, "damage-doll");
            clickAt(ui, doll, spot(doll, "CT"));
            assertEquals("CT", view.chosen().abbr(), "the doll still picks a location to look at");
            String armorRow = "damage-value-" + view.chosen().values().indexOf(view.chosen().armor());
            assertTrue(LobbyDamageViewTest.<UiHealthBar>find(ui, armorRow).disabled(), "but its armour is locked");
            click(ui, armorRow + "-down");
            assertEquals(torso, form.place("CT").armor().value(), "and does not step");

            click(ui, "damage-ok");
            assertEquals(3, atlas.getDeployRound(), "OK writes the round");
            assertEquals(torso, atlas.getArmor(Mek.LOC_CENTER_TORSO), "and leaves the damage alone");
        });
    }

    @Test
    void theGameMastersCardOpensALocationFromItsSummaryAndDestroysTheUnit() throws Exception {
        Entity atlas = unit("Atlas AS7-D.mtf");
        Game game = (Game) atlas.getGame();
        atlas.setId(game.getNextEntityId());
        game.addEntity(atlas);
        WeaponMounted autocannon = atlas.getWeaponList().stream().filter(WeaponMounted::canJam).findFirst()
              .orElseThrow();
        autocannon.setJammedImmediately(true);
        UiTestStage.run(ui -> {
            UnitDamageForm form = UnitDamageForm.of(atlas, UnitDamageForm.Options.inPlay(game));
            List<String> commands = new ArrayList<>();
            List<DamageEditSpec> edits = new ArrayList<>();
            boolean[] closed = { false };
            LobbyNativeDialogs dialogs = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            dialogs.gameMasterDamage(form, EDT, new GameMasterUnitTools.Host() {
                @Override
                public void sendDamageEdit(DamageEditSpec spec) {
                    edits.add(spec);
                }

                @Override
                public void sendChat(String command) {
                    commands.add(command);
                }
            }, () -> closed[0] = true);
            ui.draw();

            click(ui, "damage-whole");
            click(ui, "damage-summary-0");
            Label heading = find(ui, "damage-heading");
            assertEquals(form.placeOf(autocannon.getLocation()).name(), heading.getText().toString(),
                  "a summary chip opens the jammed gun's location");

            click(ui, "damage-destroy");
            assertTrue(commands.isEmpty(), "Destroy asks first");
            click(ui, "yes-no-yes");
            assertEquals(List.of("/kill " + atlas.getId() + " false"), commands, "then sends the kill command");
            assertTrue(edits.isEmpty(), "without the card's other edits");
            assertTrue(closed[0], "and closes the card");
            assertFalse(dialogs.isOpen());
            dialogs.dispose();
        });
    }

    /** A unit of the test resources in a new game. */
    private static Entity unit(String file) throws Exception {
        Entity unit = new MekFileParser(new File("testresources/megamek/common/units/" + file)).getEntity();
        unit.setGame(new Game());
        return unit;
    }

    /** Shows the lobby's damage card of {@code form}; OK has it {@code applied}, closes it and runs {@code closed}. */
    private static LobbyDamageView open(UiTestStage ui, UnitDamageForm form, Runnable applied, Runnable closed) {
        UiDialog dialog = new UiDialog(ui.kit, "Damage", () -> { }).width("dialog.xl");
        LobbyDamageView view = new LobbyDamageView(ui.kit, dialog, form, new GpuPaperdolls(), EDT, applied, () -> {
            dialog.close();
            closed.run();
        });
        dialog.show(ui.stage, false);
        ui.draw();
        return view;
    }

    /** The index of the first of {@code values} that {@code wanted} accepts. */
    private static int row(List<UnitDamageForm.Value> values, Predicate<UnitDamageForm.Value> wanted) {
        for (int index = 0; index < values.size(); index++) {
            if (wanted.test(values.get(index))) {
                return index;
            }
        }
        throw new AssertionError("no such value");
    }

    /** A point of the doll, in its own coordinates, that picks the region {@code code}. */
    private static Vector2 spot(GpuPaperdoll doll, String code) {
        for (float y = 1; y < doll.getHeight(); y += 2) {
            for (float x = 1; x < doll.getWidth(); x += 2) {
                if (code.equals(doll.pick(x, y))) {
                    return new Vector2(x, y);
                }
            }
        }
        throw new AssertionError("the doll has no " + code);
    }

    private static <T extends Actor> T find(UiTestStage ui, String name) {
        T actor = ui.stage.getRoot().findActor(name);
        assertNotNull(actor, name + " shows");
        return actor;
    }

    private static void click(UiTestStage ui, String name) {
        Actor actor = find(ui, name);
        ui.click(actor);
    }

    private static void clickAt(UiTestStage ui, Actor actor, Vector2 local) {
        Vector2 point = ui.stage.stageToScreenCoordinates(actor.localToStageCoordinates(new Vector2(local)));
        ui.stage.mouseMoved(Math.round(point.x), Math.round(point.y));
        ui.stage.touchDown(Math.round(point.x), Math.round(point.y), 0, Buttons.LEFT);
        ui.stage.touchUp(Math.round(point.x), Math.round(point.y), 0, Buttons.LEFT);
        ui.draw();
    }

    private static void dragAcross(UiTestStage ui, Actor actor, float from, float to) {
        float y = actor.getHeight() / 2;
        Vector2 start = ui.stage.stageToScreenCoordinates(actor.localToStageCoordinates(new Vector2(from, y)));
        Vector2 end = ui.stage.stageToScreenCoordinates(actor.localToStageCoordinates(new Vector2(to, y)));
        ui.stage.touchDown(Math.round(start.x), Math.round(start.y), 0, Buttons.LEFT);
        ui.stage.touchDragged(Math.round(end.x), Math.round(end.y), 0);
        ui.stage.touchUp(Math.round(end.x), Math.round(end.y), 0, Buttons.LEFT);
        ui.draw();
    }
}
