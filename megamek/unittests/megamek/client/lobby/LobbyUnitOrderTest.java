/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.lobby;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;

import megamek.client.Client;
import megamek.client.ui.Messages;
import megamek.common.Player;
import megamek.common.equipment.EquipmentType;
import megamek.common.force.Force;
import megamek.common.force.Forces;
import megamek.common.game.Game;
import megamek.common.options.OptionsConstants;
import megamek.common.preference.ClientPreferences;
import megamek.common.preference.PreferenceManager;
import megamek.common.units.BipedMek;
import megamek.common.units.Entity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LobbyUnitOrderTest {

    private Game game;
    private Client client;
    private LobbyUnitOrder order;
    private boolean groupedBefore;

    @BeforeAll
    static void loadEquipment() {
        EquipmentType.initializeTypes();
    }

    @BeforeEach
    void setUp() {
        game = new Game();
        Player local = new Player(1, "Local");
        game.addPlayer(1, local);
        client = mock(Client.class);
        when(client.getGame()).thenReturn(game);
        when(client.getLocalPlayer()).thenReturn(local);
        when(client.getBots()).thenReturn(new HashMap<>());
        when(client.getEntitiesVector()).thenAnswer(call -> game.getEntitiesVector());
        order = new LobbyUnitOrder(client);
        groupedBefore = preferences().getLobbyGroupByFormation();
        preferences().setLobbyGroupByFormation(true);
    }

    @AfterEach
    void restorePreference() {
        preferences().setLobbyGroupByFormation(groupedBefore);
    }

    @Test
    void ordersThatComeBothWaysCarryArrows() {
        List<String> names = order.names();

        assertEquals(24, names.size());
        assertEquals(0, order.index());
        assertTrue(names.stream().anyMatch(name -> name.endsWith(" \u2191")));
        assertTrue(names.stream().anyMatch(name -> name.endsWith(" \u2193")));
        assertFalse(names.getFirst().endsWith(" \u2191"), names.getFirst());
    }

    @Test
    void selectIgnoresIndicesOutOfRange() {
        order.select(5);
        assertEquals(5, order.index());

        order.select(-1);
        order.select(99);
        assertEquals(5, order.index());
    }

    @Test
    void aBlindDropHidesOrdersByBvAndTonnage() {
        blindDrop(true);

        assertEquals(14, order.names().size());
    }

    @Test
    void aBlindDropMovesAnOrderByTonnageToTheNextAllowedOne() {
        List<String> names = order.names();
        order.select(11);
        String c3 = names.get(13);

        blindDrop(true);
        order.settingsChanged();

        assertEquals(c3, order.names().get(order.index()));
    }

    @Test
    void sortedFollowsTheSelectedOrder() {
        Entity light = mek(20, "Locust");
        Entity heavy = mek(80, "Atlas");
        List<String> names = order.names();

        order.select(11);
        assertEquals(List.of(light, heavy), order.sorted(), names.get(11));
        order.select(12);
        assertEquals(List.of(heavy, light), order.sorted(), names.get(12));
    }

    @Test
    void groupingKeepsEachFormationTogetherWhateverTheOrder() {
        Force alpha = formation("Alpha");
        Force bravo = formation("Bravo");
        Entity locust = mek(20, "Locust", alpha);
        Entity commando = mek(25, "Commando", bravo);
        Entity atlas = mek(80, "Atlas", alpha);
        order.select(11);

        assertTrue(order.grouped());
        assertEquals(List.of(locust, atlas, commando), order.sorted(), "Alpha holds the lightest unit, so it leads");

        order.group(false);
        assertFalse(order.grouped());
        assertEquals(List.of(locust, commando, atlas), order.sorted(), "one list ignores the formations");
    }

    @Test
    void aFormationOrderOrdersWholeFormationsAndAlwaysGroups() {
        Force alpha = formation("Alpha");
        Force bravo = formation("Bravo");
        Entity locust = mek(20, "Locust", alpha);
        Entity commando = mek(25, "Commando", bravo);
        Entity wasp = mek(20, "Wasp", bravo);
        order.group(false);
        List<String> names = order.names();
        String heaviestFirst = Messages.getString("Lobby.forces.sort.formationTonnage") + " \u2193";
        order.select(names.indexOf(heaviestFirst));

        assertTrue(order.groupingForced());
        assertTrue(order.grouped(), "a formation order keeps formations together even when grouping is off");
        assertEquals(List.of(commando, wasp, locust), order.sorted(), "Bravo's 45 t lead Alpha's 20 t");
        LobbyForces.Grouping grouping = order.order().grouping();
        assertTrue(grouping.on());
        assertTrue(grouping.forced());
    }

    @Test
    void aBlindDropHidesTheFormationOrdersByBvTonnageAndSpeed() {
        blindDrop(true);

        assertTrue(order.names().stream().noneMatch(name -> name.startsWith(
              Messages.getString("Lobby.forces.sort.formationBv"))));
    }

    private Force formation(String name) {
        Forces forces = game.getForces();
        Player player = game.getPlayer(1);
        return forces.getForce(forces.addTopLevelForce(Force.createToplevelForce(name, player), player));
    }

    private Entity mek(int weight, String chassis, Force force) {
        Entity mek = mek(weight, chassis);
        game.getForces().addEntity(mek, force.getId());
        return mek;
    }

    private static ClientPreferences preferences() {
        return PreferenceManager.getClientPreferences();
    }

    private Entity mek(int weight, String chassis) {
        BipedMek mek = new BipedMek();
        mek.setChassis(chassis);
        mek.setModel("X");
        mek.setWeight(weight);
        mek.setOwner(game.getPlayer(1));
        game.addEntity(mek);
        return mek;
    }

    private void blindDrop(boolean on) {
        game.getOptions().getOption(OptionsConstants.BASE_BLIND_DROP).setValue(on);
    }
}
