/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.EventQueue;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import jakarta.annotation.Nullable;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyRequisition;
import megamek.client.lobby.RequisitionSkills;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.gdx.UiKit;
import megamek.common.Player;
import megamek.common.event.GameListener;
import megamek.common.event.GameListenerAdapter;
import megamek.common.event.GameSettingsChangeEvent;
import megamek.common.event.entity.GameEntityChangeEvent;
import megamek.common.event.entity.GameEntityNewEvent;
import megamek.common.event.entity.GameEntityRemoveEvent;
import megamek.common.event.player.GamePlayerChangeEvent;
import megamek.common.game.Game;
import megamek.common.icons.Camouflage;
import megamek.common.loaders.MekSummary;
import megamek.logging.MMLogger;

/**
 * The Requisition over the battle: the lobby's unit catalogue as a card, through which a Game Master hands a player
 * units from the catalogue, which arrive as reinforcements next round. While it shows it owns the threads that search
 * the catalogue and read its records, the sprites drawn for it, and a listener that shows the game's changes on it;
 * closing the card, however it closes, gives them all back. Added units cannot be taken back here, as they are already
 * on their way into the game.
 * <p>
 * Swing thread unless a method says otherwise.
 */
final class GpuBattleRequisition extends GpuUnitBrowser {
    private static final MMLogger LOGGER = MMLogger.create(GpuBattleRequisition.class);

    /** What the card shows of the game, read on the Swing thread. */
    record Snapshot(LobbyRequisition requisition, LobbyForces forces, Map<Integer, Integer> colours) { }

    private final ClientGUI gui;
    private final BooleanSupplier closing;
    private final GpuLobbyTools tools;
    /** Swing thread: the player last asked for, offered although they may be on no team yet. */
    private int requestedId;
    /** The player the card opens on. */
    private final int firstRequestedId;
    private final Consumer<GpuBattleRequisition> gone;
    private final AtomicBoolean refreshDue = new AtomicBoolean();
    private final GameListener listener = new GameListenerAdapter() {
        @Override
        public void gamePlayerChange(GamePlayerChangeEvent event) {
            refreshSoon();
        }

        @Override
        public void gameSettingsChange(GameSettingsChangeEvent event) {
            refreshSoon();
        }

        @Override
        public void gameEntityNew(GameEntityNewEvent event) {
            refreshSoon();
        }

        @Override
        public void gameEntityRemove(GameEntityRemoveEvent event) {
            refreshSoon();
        }

        @Override
        public void gameEntityChange(GameEntityChangeEvent event) {
            refreshSoon();
        }
    };
    /** Swing thread: the game the listener was added to, once it was. */
    private @Nullable Game listened;

    private @Nullable UiKit kit;
    private Map<Integer, Integer> colours = Map.of();

    /**
     * @param gpu       runs work on the GPU thread
     * @param closing   whether the battle window closes, read on any thread
     * @param tools     opens the random army, the card's other source of units
     * @param requested the player the units are for at first, or null for the first one offered
     * @param gone      runs on the Swing thread once the card has closed or could not open
     */
    GpuBattleRequisition(ClientGUI gui, Consumer<Runnable> gpu, BooleanSupplier closing, GpuLobbyTools tools,
          @Nullable Player requested, Consumer<GpuBattleRequisition> gone) {
        super(gpu);
        this.gui = gui;
        this.closing = closing;
        this.tools = tools;
        this.requestedId = requested == null ? Player.PLAYER_NONE : requested.getId();
        this.firstRequestedId = requestedId;
        this.gone = gone;
    }

    /** Reads what the card shows of the game, offering {@code requested} although they may be on no team yet. */
    static Snapshot snapshot(ClientGUI gui, @Nullable Player requested) {
        Game game = gui.getClient().getGame();
        LobbyRequisition requisition = LobbyRequisition.inGame(game, gui.getClient().getLocalPlayer(),
              gui.getLocalBots().keySet(), LobbyRequisition.knownEras(), requested);
        Map<Integer, Integer> colours = new HashMap<>();
        for (Player player : game.getPlayersList()) {
            var colour = player.getColour();
            colours.put(player.getId(), colour == null ? 0 : colour.getColour().getRGB() & 0xFFFFFF);
        }
        return new Snapshot(requisition, LobbyForces.of(gui::getClient, LobbyForces.Order.NONE), colours);
    }

    /** GPU thread: opens the card with {@code dialogs} over the battle, or gives everything back when it has none. */
    void open(@Nullable LobbyNativeDialogs dialogs, Snapshot snapshot) {
        if (closed) {
            return;
        }
        if (dialogs == null) {
            closed();
            return;
        }
        kit = dialogs.kit();
        colours = snapshot.colours();
        open(dialogs, snapshot.requisition(), snapshot.forces());
        if (firstRequestedId != Player.PLAYER_NONE) {
            panel.recipient(firstRequestedId);
        }
        EventQueue.invokeLater(() -> {
            if (!closed) {
                listened = gui.getClient().getGame();
                listened.addGameListener(listener);
                // A change between the snapshot and the listener shows all the same
                refreshSoon();
            }
        });
    }

    /**
     * Swing thread: brings the open card to {@code player}, offering them although the team they were just given has
     * not come back from the server yet; null keeps the recipient.
     */
    void retarget(@Nullable Player player) {
        if (player == null || closed) {
            return;
        }
        int id = player.getId();
        requestedId = id;
        Snapshot snapshot = snapshot(gui, player);
        gpu.accept(() -> {
            if (panel != null) {
                colours = snapshot.colours();
                panel.show(snapshot.requisition(), snapshot.forces());
                panel.recipient(id);
            }
        });
    }

    /** Any thread: reads the game again on the Swing thread soon and shows it, once for a burst of changes. */
    private void refreshSoon() {
        if (closed || !refreshDue.compareAndSet(false, true)) {
            return;
        }
        EventQueue.invokeLater(() -> {
            refreshDue.set(false);
            if (closed || closing.getAsBoolean()) {
                return;
            }
            Snapshot snapshot = snapshot(gui, gui.getClient().getGame().getPlayer(requestedId));
            gpu.accept(() -> {
                if (panel != null) {
                    colours = snapshot.colours();
                    panel.show(snapshot.requisition(), snapshot.forces());
                }
            });
        });
    }

    /** GPU thread: the card has closed; stops the threads, gives the sprites back and lets the battle forget it. */
    @Override
    void closed() {
        super.closed();
        EventQueue.invokeLater(() -> {
            if (listened != null) {
                listened.removeGameListener(listener);
                listened = null;
            }
            gone.accept(this);
        });
    }

    @Override
    public boolean browseOnly() {
        return false;
    }

    @Override
    public void add(MekSummary unit, int quantity, int ownerId, RequisitionSkills skills) {
        EventQueue.invokeLater(() -> {
            if (!closed && !closing.getAsBoolean()) {
                new LobbyRequisitionController(gui::getClient, gui.lobbyCommands(),
                      LobbyRequisitionController.FILES).add(unit, quantity, ownerId, skills);
            }
        });
    }

    @Override
    public void remove(int id) {
        LOGGER.warn("Units added during the battle cannot be taken back; unit {} stays", id);
    }

    @Override
    public boolean undoable() {
        return false;
    }

    @Override
    public void sprites(List<MekSummary> units) {
        int ownerId = (panel == null) ? Player.PLAYER_NONE : panel.recipient();
        EventQueue.invokeLater(() -> {
            if (closed) {
                return;
            }
            Player owner = gui.getClient().getGame().getPlayer(ownerId);
            if (owner == null) {
                owner = gui.getClient().getLocalPlayer();
            }
            if (owner != null) {
                Camouflage camouflage = owner.getCamouflage().clone();
                requestSprites(units, camouflage, LobbyRequisition.camouflageKey(camouflage));
            }
        });
    }

    @Override
    public void source(LobbyForcesPanel.Command command) {
        int ownerId = (panel == null) ? Player.PLAYER_NONE : panel.recipient();
        EventQueue.invokeLater(() -> {
            if (closed || closing.getAsBoolean()) {
                return;
            }
            Player owner = gui.getClient().getGame().getPlayer(ownerId);
            if (owner == null) {
                owner = gui.getClient().getLocalPlayer();
            }
            switch (command) {
                case LOAD_LIST -> gui.reinforceFromFile(owner);
                case RANDOM_ARMY -> tools.randomArmy(owner);
                default -> LOGGER.warn("The battle's Requisition has no source {}", command);
            }
        });
    }

    @Override
    public @Nullable Drawable swatch(int id) {
        Integer colour = colours.get(id);
        return (kit == null || colour == null) ? null
              : kit.skin.newDrawable("white", new Color(colour << 8 | 0xFF));
    }
}
