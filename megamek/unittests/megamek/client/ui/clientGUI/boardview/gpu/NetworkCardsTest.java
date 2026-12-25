/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;

import megamek.client.Client;
import megamek.client.lobby.NetworkInformationForm;
import megamek.client.lobby.NetworkInformationForm.Kind;
import megamek.client.ui.clientGUI.ClientGUI;
import megamek.client.ui.toolkit.UiKit;
import megamek.client.ui.toolkit.UiTestStage;
import megamek.client.ui.widgets.Label;
import megamek.common.Player;
import megamek.common.game.Game;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;

/** The battle's Network information and Nova network cards. */
class NetworkCardsTest {

    @Test
    void networkInformationHidesAFoundAddressUntilItsEyeShowsIt() {
        UiTestStage.run(ui -> {
            NetworkInformationForm form = new NetworkInformationForm(() -> "192.168.1.5", () -> null, "localhost");
            LobbyNativeDialogs cards = new LobbyNativeDialogs(ui.kit, ui.stage, false);

            // The card opens while the addresses are still looked up
            LobbyNetworkInfoView view = cards.networkInformation(form.pending());
            ui.draw();
            UiKit.TokenPassword local = view.field(Kind.LOCAL);
            assertTrue(local.field.isDisabled() && local.shown(), "the looking-up text is plain, not hidden");
            assertFalse(view.field(Kind.HOST).shown(), "the host is known at once and hidden");

            view.addresses(form.read());
            ui.draw();
            assertFalse(local.field.isDisabled());
            assertFalse(local.shown(), "a found address is hidden");
            UiKit.TokenPassword publicAddress = view.field(Kind.PUBLIC);
            assertTrue(publicAddress.field.isDisabled() && publicAddress.shown(), "an address not found says so");

            ui.click(local.reveal);
            assertTrue(local.shown(), "the eye shows the address");
            view.addresses(form.read());
            assertTrue(local.shown(), "a second lookup keeps a shown address shown");

            ui.click(view.closeButton());
            assertFalse(cards.isOpen());
            assertNull(cards.networkInfoView());
            cards.dispose();
        });
    }

    @Test
    void theNovaNetworksToolOpensTheCardWithEachUnitsPartners() {
        UiTestStage.run(ui -> {
            Player me = new Player(1, "Me");
            me.setTeam(1);
            Player ally = new Player(2, "Ally");
            ally.setTeam(1);
            Game game = mock(Game.class);
            when(game.getPlayer(1)).thenReturn(me);
            List<Entity> units = List.of(nova(7, "Atlas", me, "Nova.7"), nova(8, "Locust", ally, "Nova.7"),
                  nova(9, "Hunchback", me, null));
            when(game.getEntitiesVector()).thenReturn(units);
            ClientGUI gui = mock(ClientGUI.class);
            Client client = mock(Client.class);
            when(gui.getClient()).thenReturn(client);
            when(client.getGame()).thenReturn(game);
            when(client.getLocalPlayer()).thenReturn(me);
            LobbyNativeDialogs cards = new LobbyNativeDialogs(ui.kit, ui.stage, false);
            Queue<Runnable> queued = new ArrayDeque<>();
            GpuBattleTools tools = new GpuBattleTools(gui, queued::add, () -> false, () -> cards);

            tools.novaNetworks();
            for (Runnable work = queued.poll(); work != null; work = queued.poll()) {
                work.run();
            }
            ui.draw();
            LobbyNovaNetworkView view = cards.novaNetworkView();
            assertNotNull(view, "the Nova networks show over the battle");
            assertTrue(text(ui, "nova-partners-yours-0").contains("Locust"), "the Atlas is linked with the Locust");
            assertFalse(text(ui, "nova-partners-yours-1").contains("Locust"), "the Hunchback is on no network");
            assertTrue(text(ui, "nova-partners-allied-0").contains("Atlas"), "the ally's Locust names the Atlas");

            ui.click(view.closeButton());
            assertFalse(cards.isOpen());
            cards.dispose();
        });
    }

    private static Entity nova(int id, String name, Player owner, String network) {
        Entity entity = mock(Entity.class);
        when(entity.getId()).thenReturn(id);
        when(entity.getShortName()).thenReturn(name);
        when(entity.getOwner()).thenReturn(owner);
        when(entity.getOwnerId()).thenReturn(owner.getId());
        when(entity.hasNovaCEWS()).thenReturn(true);
        when(entity.getC3NetId()).thenReturn(network);
        return entity;
    }

    private static String text(UiTestStage ui, String name) {
        Label label = ui.stage.getRoot().findActor(name);
        assertNotNull(label, name);
        return label.getText().toString();
    }
}
