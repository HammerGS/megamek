/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.List;
import java.util.function.Consumer;

import com.badlogic.gdx.scenes.scene2d.actions.Actions;
import megamek.client.generator.RandomUnitGenerator;
import megamek.client.lobby.FactionChoice;
import megamek.client.lobby.ForceGeneratorForm;
import megamek.client.lobby.RandomArmyForm;
import megamek.client.lobby.RatBrowser;
import megamek.client.ratgenerator.RATGenerator;
import megamek.client.ui.Messages;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.client.ui.gdx.UiDialog;
import megamek.codeUtilities.MathUtility;
import megamek.common.icons.Camouflage;
import megamek.common.loaders.MekSummary;
import megamek.common.options.GameOptions;
import megamek.common.options.OptionsConstants;
import megamek.common.units.Entity;

/** The lobby's generators with standalone game defaults and Save List in place of adding units to a game. */
final class StartRandomArmy implements LobbyRandomArmyView.Host {
    private final GpuStartScreen screen;
    private final GameOptions options = new GameOptions();
    private final int year = options.intOption(OptionsConstants.ALLOWED_YEAR);
    private final GpuUnitSprites pictures = new GpuUnitSprites(GpuHost::post, this::arrived, key -> { });
    private volatile boolean closed;
    private LobbyRandomArmyView view;

    StartRandomArmy(GpuStartScreen screen) {
        this.screen = screen;
    }

    void open() {
        RandomUnitGenerator tables = RandomUnitGenerator.getInstance();
        if (tables.isInitialized()) {
            show(tables);
        } else {
            UiDialog loading = screen.dialogs.message(Messages.getString("Lobby.randomArmy.title"),
                  Messages.getString("RandomArmyDialog.ratStatusLoading"));
            waitForTables(tables, loading);
        }
    }

    /** Poll on the loading card itself so dismissing it also cancels opening the generator. */
    private void waitForTables(RandomUnitGenerator tables, UiDialog loading) {
        loading.card().addAction(Actions.delay(.25f, Actions.run(() -> {
            if (tables.isInitialized()) {
                show(tables);
            } else {
                waitForTables(tables, loading);
            }
        })));
    }

    private void show(RandomUnitGenerator tables) {
        RandomArmyForm hand = GpuLobbyTools.armyForm(tables, List.of());
        RatBrowser browser = new RatBrowser(RatBrowser.of(tables.getRatTree()));
        view = screen.dialogs.randomArmy(hand, browser, GpuLobbyTools.armyGenerators(year), pictures::get, this);
    }

    @Override
    public void closed() {
        closed = true;
        pictures.dispose();
    }

    @Override
    public void edt(Runnable work, Runnable then) {
        screen.window.run(() -> {
            if (!closed) {
                try {
                    work.run();
                } catch (RuntimeException failure) {
                    GpuStartScreen.LOGGER.error(failure, "The random army generator failed");
                    message(Messages.getString("Lobby.randomArmy.title"), String.valueOf(failure.getMessage()));
                } finally {
                    post(then);
                }
            }
        });
    }

    private void post(Runnable work) {
        GpuHost.post(() -> {
            if (!closed && !screen.disposed) {
                work.run();
            }
        });
    }

    @Override
    public boolean saveOnly() {
        return true;
    }

    @Override
    public void add(RandomArmyForm form) {
        screen.window.files().saveArmy(form.army());
    }

    @Override
    public void generate(ForceGeneratorForm force, Consumer<Boolean> done) {
        GpuLobbyTools.generateForce(this, force, List::of, () -> options, done);
    }

    @Override
    public void exportForce(ForceGeneratorForm force) {
        screen.window.run(() -> GpuLobbyTools.exportForce(force, screen.window.files(), options, this::message));
    }

    @Override
    public void confirm(String title, String text, Runnable yes) {
        screen.dialogs.confirm(title, text, yes);
    }

    @Override
    public void message(String title, String text) {
        post(() -> screen.dialogs.message(title, text));
    }

    @Override
    public void readout(Entity unit) {
        screen.window.run(() -> showReadout(unit));
    }

    @Override
    public void readout(MekSummary unit) {
        screen.window.run(() -> showReadout(unit.loadEntity()));
    }

    private void showReadout(Entity unit) {
        if (unit == null) {
            message(Messages.getString("Lobby.randomArmy.title"), Messages.getString("ClientGUI.errorLoadingFile"));
            return;
        }
        LobbyReadoutView.Dossier dossier = GpuLobbyTools.dossier(unit, new Camouflage());
        post(() -> screen.dialogs.readoutOver(List.of(dossier)));
    }

    @Override
    public void sprites(List<MekSummary> units) {
        pictures.request(units, new Camouflage(), null);
    }

    private void arrived(String key) {
        view.spriteArrived(key);
    }

    @Override
    public void factions(Consumer<LobbyRandomArmyView.Factions> ready) {
        if (closed) {
            return;
        }
        if (!RATGenerator.getInstance().isInitialized()) {
            screen.stage.addAction(Actions.delay(.25f, Actions.run(() -> factions(ready))));
            return;
        }
        screen.window.run(() -> {
            if (!closed) {
                LobbyRandomArmyView.Factions choices = GpuLobbyTools.factionGenerators(year);
                post(() -> ready.accept(choices));
            }
        });
    }

    @Override
    public void remember(FactionChoice factions, int unitType) {
        GpuLobbyTools.rememberFaction(factions, unitType);
    }

    @Override
    public int lastTab() {
        return MathUtility.parseInt(GUIPreferences.getInstance().getRandomArmySetting(
              GUIPreferences.RND_ARMY_LAST_TAB), -1);
    }

    @Override
    public void lastTab(int tab) {
        screen.window.run(() -> GUIPreferences.getInstance()
              .setRandomArmySetting(GUIPreferences.RND_ARMY_LAST_TAB, String.valueOf(tab)));
    }
}
