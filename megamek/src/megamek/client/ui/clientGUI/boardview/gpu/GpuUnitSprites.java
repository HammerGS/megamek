/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.awt.EventQueue;
import java.awt.image.BufferedImage;
import java.lang.reflect.InvocationTargetException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import jakarta.annotation.Nullable;
import megamek.client.lobby.LobbyRequisition;
import megamek.common.icons.Camouflage;
import megamek.common.loaders.MekSummary;
import megamek.common.units.Entity;
import megamek.logging.MMLogger;

/** One dialog's catalogue pictures, loaded off the render thread and released with the dialog. */
final class GpuUnitSprites {
    private static final MMLogger LOGGER = MMLogger.create(GpuUnitSprites.class);
    private static final int SPRITES = 200;

    private record Sprite(MekSummary unit, Camouflage camouflage, String key) { }

    private final Consumer<Runnable> gpu;
    private final Consumer<String> arrived;
    private final Consumer<String> forgotten;
    private final LinkedHashMap<String, TextureRegionDrawable> sprites = new LinkedHashMap<>();
    private final LobbySpriteWorker<Sprite> spriteWorker = new LobbySpriteWorker<>("Catalogue sprites",
          this::drawSprite);
    private volatile boolean closed;

    GpuUnitSprites(Consumer<Runnable> gpu, Consumer<String> arrived, Consumer<String> forgotten) {
        this.gpu = gpu;
        this.arrived = arrived;
        this.forgotten = forgotten;
    }

    @Nullable TextureRegionDrawable get(String key) {
        return sprites.get(key);
    }

    /** The random army identifies cards by unit name alone. Requisition also includes the player's colours. */
    void request(List<MekSummary> units, Camouflage camouflage, @Nullable String colours) {
        if (!units.isEmpty()) {
            spriteWorker.request(units.stream().map(unit -> {
                String name = LobbyRequisitionPanel.spriteKey(unit);
                return new Sprite(unit, camouflage, colours == null ? name : LobbyRequisition.spriteKey(name, colours));
            }).toList());
        }
    }

    void dispose() {
        closed = true;
        spriteWorker.stop();
        for (TextureRegionDrawable sprite : sprites.values()) {
            sprite.getRegion().getTexture().dispose();
        }
        sprites.clear();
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
        try {
            // The tileset and its images are Swing's
            EventQueue.invokeAndWait(() -> {
                BufferedImage image = closed ? null : GpuLobbyWindow.sprite(entity, request.camouflage());
                if (image != null) {
                    gpu.accept(() -> keepSprite(request.key(), image));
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
        if (closed) {
            return;
        }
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
            forgotten.accept(entry.getKey());
        }
        arrived.accept(key);
    }

}
