/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.toolkit.UiKit.text;

import java.io.File;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Supplier;

import jakarta.annotation.Nullable;
import megamek.client.Client;
import megamek.client.lobby.AutoResolveRun;
import megamek.client.ui.toolkit.UiButton;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTheme;
import megamek.client.ui.toolkit.UiTip;
import megamek.client.ui.widgets.Actions;
import megamek.client.ui.widgets.Actor;
import megamek.client.ui.widgets.Align;
import megamek.client.ui.widgets.Cell;
import megamek.client.ui.widgets.Table;
import megamek.client.ui.widgets.Touchable;
import megamek.common.Player;
import megamek.common.game.Game;
import megamek.logging.MMLogger;
import megamek.server.victory.VictoryResult;
import org.megamek.render.math.Color;

/** The victory dock's result and exports. The phase's own Done command still belongs to the dock. */
final class GpuBattleResults {
    private static final MMLogger LOGGER = MMLogger.create(GpuBattleResults.class);

    /** Each save completes with the chosen file, {@code null} on cancellation, or an exception on failure. */
    record Model(@Nullable AutoResolveRun.Outcome outcome, String winner, Supplier<CompletableFuture<File>> units,
          @Nullable Supplier<CompletableFuture<File>> gif, boolean always) { }

    /** Read END_OF_GAME before VICTORY makes observers count as players for readiness. */
    static Model capture(Client client, Supplier<CompletableFuture<File>> units,
          @Nullable Supplier<CompletableFuture<File>> gif, boolean always) {
        Game game = client.getGame();
        Player local = client.getLocalPlayer();
        VictoryResult result = new VictoryResult(true, game.getVictoryPlayerId(), game.getVictoryTeam());
        // A player who lost every unit may now be observing, but still fought in the battle.
        boolean spectator = local.isObserver() && local.getInitialEntityCount() == 0;
        AutoResolveRun.Outcome outcome = spectator && !result.isDraw() ? null
              : AutoResolveRun.outcome(result, local.getTeam(), local.getId());
        String winner = AutoResolveRun.winner(result, id -> {
            Player player = game.getPlayer(id);
            return player == null ? Integer.toString(id) : player.getName();
        });
        return new Model(outcome, winner, units, gif, always);
    }

    final Table heading = new Table();
    final Table announcement = new Table();
    final Table exports = new Table();
    private final Export gif;
    private final Export units;
    private final float rowWidth;
    private boolean stacked;

    GpuBattleResults(UiKit ui, Model model) {
        String headline = model.outcome() == null ? text("ClientGUI.results.complete")
              : AutoResolveRun.headline(model.outcome());
        Color color = model.outcome() == null ? UiTheme.TEXT
              : UiTheme.tokenColor(LobbyAutoResolveView.outcomeRole(model.outcome()));
        var title = ui.label(UiTheme.upper(headline), "hud-phase", 21, color);
        title.setName("results-outcome");
        heading.add(title).row();
        var winner = ui.label(model.winner(), "hud-body", 13, UiTheme.TEXT);
        winner.setAlignment(Align.center);
        winner.setEllipsis(true);
        ui.tip(winner).setText(model.winner());
        heading.add(winner).growX().minWidth(0).padTop(2);

        announcement.setName("results-announcement");
        announcement.setTouchable(Touchable.disabled);
        announcement.setBackground(ui.skin.getDrawable("subtitle"));
        announcement.add(ui.label(UiTheme.upper(headline), "hud-phase", 28, color)).pad(6, 22, 6, 22);
        announcement.addAction(Actions.delay(2, Actions.fadeOut(.6f)));

        gif = new Export(ui, "results-gif", model.gif(), "ClientGUI.results.gif", "ClientGUI.results.exporting",
              "ClientGUI.results.gifSaved", "ClientGUI.results.retryGif");
        units = new Export(ui, "results-units", model.units(), "GpuBoard.hud.menu.saveUnits", "ClientGUI.results.saving",
              "ClientGUI.results.mulSaved", "ClientGUI.results.retryMul");
        rowWidth = 2 * Math.max(gif.button.getPrefWidth(), units.button.getPrefWidth()) + 6;
        if (model.always() && model.gif() != null) {
            gif.start();
        }
    }

    void update(float width) {
        boolean narrow = width > 0 && width < rowWidth;
        if (exports.getCells().isEmpty() || narrow != stacked) {
            stacked = narrow;
            exports.clearChildren();
            exports.add(gif.button).growX().minWidth(0).uniformX().height(36);
            if (stacked) {
                exports.row();
            }
            exports.add(units.button).growX().minWidth(0).uniformX().height(36)
                  .padLeft(stacked ? 0 : 6).padTop(stacked ? 6 : 0);
        }
        gif.update();
        units.update();
    }

    boolean saving() {
        return gif.pending != null || units.pending != null;
    }

    private static final class Export {
        final UiButton button;
        private final Actor check;
        private final Cell<Actor> checkSlot;
        private final UiTip tip;
        private final Supplier<CompletableFuture<File>> save;
        private final String label, busy, saved, retry;
        private CompletableFuture<File> pending;

        Export(UiKit ui, String name, @Nullable Supplier<CompletableFuture<File>> save, String label, String busy,
              String saved, String retry) {
            this.save = save;
            this.label = label;
            this.busy = busy;
            this.saved = saved;
            this.retry = retry;
            button = ui.button("hud", "check", text(label), null);
            button.setName(name);
            check = button.icons.getFirst();
            checkSlot = button.getCell(check);
            button.getLabel().setEllipsis(true);
            button.getCell(button.getLabel()).minWidth(0);
            restore();
            tip = ui.tip(button);
            if (save == null) {
                button.setDisabled(true);
                tip.setText(text("ClientGUI.results.unavailable"));
            } else {
                UiKit.onChange(button, this::start);
            }
        }

        void start() {
            if (button.isDisabled()) { return; }
            button.clearActions();
            restore();
            button.setDisabled(true);
            button.setText(UiTheme.upper(text(busy)));
            pending = save.get();
        }

        /** Only the render thread touches the controls, even if the save finishes after the board closes. */
        void update() {
            if (pending == null || !pending.isDone()) { return; }
            button.setDisabled(false);
            try {
                File file = pending.join();
                if (file == null) {
                    restore();
                } else {
                    tip.setText(file.getAbsolutePath());
                    checkSlot.setActor(check);
                    button.getCell(button.getLabel()).padLeft(6);
                    button.setText(UiTheme.upper(text(saved)));
                    button.addAction(Actions.delay(3, Actions.run(this::restore)));
                }
            } catch (CompletionException failure) {
                LOGGER.error(failure, "Could not save battle results");
                tip.setText(failure.getCause().getMessage());
                button.setText(UiTheme.upper(text(retry)));
            } finally {
                pending = null;
            }
        }

        private void restore() {
            checkSlot.setActor(null);
            button.getCell(button.getLabel()).padLeft(0);
            button.setText(UiTheme.upper(text(label)));
        }
    }
}
