/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.EventQueue;
import java.awt.image.BufferedImage;
import java.lang.reflect.InvocationTargetException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import jakarta.annotation.Nullable;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyRequisition;
import megamek.client.lobby.RequisitionCatalog;
import megamek.client.lobby.RequisitionFactions;
import megamek.client.lobby.RequisitionLoader;
import megamek.client.lobby.RequisitionRecord;
import megamek.client.lobby.RequisitionSearch;
import megamek.client.lobby.RequisitionSkills;
import megamek.client.ui.clientGUI.GUIPreferences;
import megamek.common.icons.Camouflage;
import megamek.common.loaders.MekSummary;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;

/** The standalone unit catalogue and the shared loaders for the Game Master's reinforcement chooser. */
class GpuUnitBrowser implements LobbyRequisitionPanel.Actions {
    private static final MMLogger LOGGER = MMLogger.create(GpuUnitBrowser.class);
    private static final int SPRITES = 200;

    private record Sprite(MekSummary unit, Camouflage camouflage, String key) { }

    final Consumer<Runnable> gpu;
    volatile boolean closed;
    @Nullable LobbyRequisitionPanel panel;
    private final LinkedHashMap<String, TextureRegionDrawable> sprites = new LinkedHashMap<>();
    private final ExecutorService searchThread = daemon("Unit browser search");
    private final ExecutorService recordThread = daemon("Unit browser record");
    private final ExecutorService factionThread = daemon("Unit browser factions");
    private final ExecutorService cardThread = daemon("Unit browser card");
    private final RequisitionSearch search = new RequisitionSearch(RequisitionSearch::fromCache, searchThread);
    private final RequisitionLoader records = new RequisitionLoader(recordThread);
    private final RequisitionLoader factions = new RequisitionLoader(factionThread);
    private final RequisitionLoader cards = new RequisitionLoader(cardThread);
    private final LobbySpriteWorker<Sprite> spriteWorker = new LobbySpriteWorker<>("Unit browser sprites",
          this::drawSprite);

    GpuUnitBrowser(Consumer<Runnable> gpu) {
        this.gpu = gpu;
    }

    /** Main menu, without a game or a recipient. The cache is read by the search worker. */
    void browse(LobbyNativeDialogs dialogs) {
        open(dialogs, new LobbyRequisition(RequisitionCatalog.Rules.OPEN, List.of(), false,
              LobbyRequisition.knownEras()), LobbyForces.EMPTY);
    }

    void open(LobbyNativeDialogs dialogs, LobbyRequisition requisition, LobbyForces forces) {
        panel = dialogs.requisition(this, sprites::get, requisition, forces, this::closed);
    }

    void closed() {
        closed = true;
        panel = null;
        spriteWorker.stop();
        searchThread.shutdownNow();
        recordThread.shutdownNow();
        factionThread.shutdownNow();
        cardThread.shutdownNow();
        for (TextureRegionDrawable sprite : sprites.values()) {
            sprite.getRegion().getTexture().dispose();
        }
        sprites.clear();
    }

    @Override
    public boolean browseOnly() {
        return true;
    }

    @Override
    public void add(MekSummary unit, int quantity, int ownerId, RequisitionSkills skills) { }

    @Override
    public void remove(int id) { }

    @Override
    public void source(LobbyForcesPanel.Command command) { }

    @Override
    public void sprites(List<MekSummary> units) {
        requestSprites(units, new Camouflage(), "");
    }

    void requestSprites(List<MekSummary> units, Camouflage camouflage, String key) {
        spriteWorker.request(units.stream().map(unit -> new Sprite(unit, camouflage, key)).toList());
    }

    @Override
    public void search(RequisitionSearch.Query query, Consumer<RequisitionSearch.Result> done) {
        search.search(query, result -> onGpu(() -> done.accept(result)));
    }

    @Override
    public void load(MekSummary unit, Consumer<RequisitionRecord> done) {
        records.load(() -> RequisitionRecord.read(unit, LobbyRequisitionController.FILES::read),
              record -> onGpu(() -> done.accept(record)));
    }

    @Override
    public void factions(MekSummary unit, Consumer<RequisitionFactions> done) {
        factions.load(() -> RequisitionFactions.of(unit), read -> onGpu(() -> done.accept(read)));
    }

    @Override
    public void asCardImage(MekSummary unit, int width, Consumer<BufferedImage> done) {
        cards.load(() -> GpuLobbyScreen.asCardPicture(unit, width), image -> onGpu(() -> done.accept(image)));
    }

    @Override
    public boolean readoutTro() {
        return GUIPreferences.getInstance().getRequisitionReadoutTro();
    }

    @Override
    public void readoutTro(boolean tro) {
        GUIPreferences.getInstance().setRequisitionReadoutTro(tro);
    }

    @Override
    public String keptFilters() {
        return GUIPreferences.getInstance().getRequisitionFilters();
    }

    @Override
    public void keptFilters(String kept) {
        GUIPreferences.getInstance().setRequisitionFilters(kept);
    }

    /** Any thread: runs {@code work} on the GPU thread while the card shows. */
    private void onGpu(Runnable work) {
        gpu.accept(() -> {
            if (panel != null) {
                work.run();
            }
        });
    }

    /** The sprites' thread: draws one catalogue sprite on the Swing thread and keeps it on the GPU thread. */
    private void drawSprite(Sprite request) {
        if (closed) {
            return;
        }
        MekSummary unit = request.unit();
        Entity entity = LobbyRequisitionController.FILES.read(unit);
        if (entity == null) {
            return;
        }
        String unitKey = LobbyRequisitionPanel.spriteKey(unit);
        try {
            // The tileset and its images are Swing's
            EventQueue.invokeAndWait(() -> {
                BufferedImage image = closed ? null : GpuLobbyWindow.sprite(entity, request.camouflage());
                if (image != null) {
                    onGpu(() -> keepSprite(LobbyRequisition.spriteKey(unitKey, request.key()), image));
                }
            });
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException failure) {
            LOGGER.warn(failure, "The unit browser could not draw the sprite of {}", unit.getName());
        }
    }

    /** GPU thread: keeps a drawn sprite, giving back the eldest beyond {@link #SPRITES}, and shows it. */
    private void keepSprite(String key, BufferedImage image) {
        Texture texture = GpuStartScreen.texture(image, true);
        texture.setFilter(Texture.TextureFilter.MipMapLinearLinear, Texture.TextureFilter.Linear);
        TextureRegionDrawable old = sprites.put(key, new TextureRegionDrawable(texture));
        if (old != null) {
            old.getRegion().getTexture().dispose();
        }
        Iterator<Map.Entry<String, TextureRegionDrawable>> eldest = sprites.entrySet().iterator();
        while (sprites.size() > SPRITES && eldest.hasNext()) {
            Map.Entry<String, TextureRegionDrawable> entry = eldest.next();
            eldest.remove();
            entry.getValue().getRegion().getTexture().dispose();
            if (panel != null) {
                panel.spriteForgotten(entry.getKey());
            }
        }
        if (panel != null) {
            panel.spriteArrived(key);
        }
    }

    private static ExecutorService daemon(String name) {
        return Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(work, name);
            thread.setDaemon(true);
            return thread;
        });
    }
}
