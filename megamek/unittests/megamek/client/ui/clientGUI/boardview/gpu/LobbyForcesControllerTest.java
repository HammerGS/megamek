/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import megamek.client.AbstractClient;
import megamek.client.Client;
import megamek.client.lobby.LobbyCommands;
import megamek.client.lobby.LobbyError;
import megamek.client.lobby.LobbyForces;
import megamek.client.lobby.LobbyForces.Row;
import megamek.client.lobby.LobbyPrompts;
import megamek.client.ui.clientGUI.boardview.gpu.LobbyForcesController.Target;
import megamek.common.Player;
import megamek.common.equipment.EquipmentType;
import megamek.common.force.Force;
import megamek.common.game.Game;
import megamek.common.units.BipedMek;
import megamek.common.units.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The native lobby's unit and formation actions, without rendering or Swing: what each drop sends, and what it refuses. */
class LobbyForcesControllerTest {
    private Game game;
    private Client client;
    private Player local;
    private Player enemy;
    private LobbyPrompts prompts;
    private LobbyForcesController controller;
    private final Map<String, AbstractClient> bots = new HashMap<>();

    @BeforeAll
    static void loadEquipment() {
        EquipmentType.initializeTypes();
    }

    @BeforeEach
    void setUp() {
        game = new Game();
        local = player(1, "Local", 1);
        enemy = player(2, "Enemy", 2);
        client = mock(Client.class);
        when(client.getGame()).thenReturn(game);
        when(client.getLocalPlayer()).thenReturn(local);
        when(client.getBots()).thenReturn(bots);
        prompts = mock(LobbyPrompts.class);
        controller = new LobbyForcesController(() -> client, new LobbyCommands(() -> client, prompts));
    }

    private Player player(int id, String name, int team) {
        Player player = new Player(id, name);
        player.setTeam(team);
        game.addPlayer(id, player);
        return player;
    }

    private Entity mek(Player owner) {
        BipedMek mek = new BipedMek();
        mek.setChassis("Mek");
        mek.setModel("X");
        mek.setWeight(50);
        mek.setOwner(owner);
        game.addEntity(mek);
        return mek;
    }

    private int formation(String name, Player owner) {
        return game.getForces().addTopLevelForce(Force.createToplevelForce(name, owner), owner);
    }

    @Test
    void acceptsEitherUnitsOrASingleFormation() {
        assertFalse(LobbyForcesController.accepts(List.of(), List.of(), Target.NONE));
        assertFalse(LobbyForcesController.accepts(List.of(1), List.of(2), Target.NONE));
        assertTrue(LobbyForcesController.accepts(List.of(1, 2), List.of(), Target.unit(3)));
        assertTrue(LobbyForcesController.accepts(List.of(), List.of(2), Target.formation(3)));
        assertFalse(LobbyForcesController.accepts(List.of(), List.of(2), Target.formation(2)));
        assertFalse(LobbyForcesController.accepts(List.of(), List.of(2, 3), Target.formation(4)));
        assertFalse(LobbyForcesController.accepts(List.of(), List.of(2), Target.unit(4)));
        assertTrue(LobbyForcesController.accepts(List.of(), List.of(2, 3), Target.NONE));
    }

    @Test
    void unitsDroppedOnAFormationJoinIt() {
        Entity unit = mek(local);
        int alpha = formation("Alpha", local);

        assertTrue(controller.drop(List.of(unit.getId()), List.of(), Target.formation(alpha)));

        verify(client).sendAddEntitiesToForce(argThat(units -> units.contains(unit)), eq(alpha));
    }

    @Test
    void unitsDroppedOnAUnitJoinItsFormation() {
        Entity unit = mek(local);
        Entity member = mek(local);
        int alpha = formation("Alpha", local);
        game.getForces().addEntity(member, alpha);

        assertTrue(controller.drop(List.of(unit.getId()), List.of(), Target.unit(member.getId())));

        verify(client).sendAddEntitiesToForce(argThat(units -> units.contains(unit)), eq(alpha));
    }

    @Test
    void unitsDroppedOnEmptySpaceLeaveTheirFormation() {
        Entity unit = mek(local);
        int alpha = formation("Alpha", local);
        game.getForces().addEntity(unit, alpha);

        assertTrue(controller.drop(List.of(unit.getId()), List.of(), Target.NONE));

        verify(client).sendAddEntitiesToForce(argThat(units -> units.contains(unit)), eq(Force.NO_FORCE));
    }

    @Test
    void unitsWithoutAFormationDroppedOnEmptySpaceSendNothing() {
        Entity unit = mek(local);

        assertFalse(controller.drop(List.of(unit.getId()), List.of(), Target.NONE));

        verify(client, never()).sendAddEntitiesToForce(anyCollection(), anyInt());
    }

    @Test
    void aFormationDroppedOnAnotherBecomesPartOfIt() {
        int alpha = formation("Alpha", local);
        int bravo = formation("Bravo", local);

        assertTrue(controller.drop(List.of(), List.of(bravo), Target.formation(alpha)));

        verify(client).sendForceParent(argThat(list -> list.size() == 1
              && list.iterator().next().getId() == bravo), eq(alpha));
    }

    @Test
    void aFormationDroppedOnEmptySpaceBecomesTopLevel() {
        int alpha = formation("Alpha", local);
        Force bravo = new Force("Bravo", -1, new megamek.common.icons.Camouflage(), local);
        int bravoId = game.getForces().addSubForce(bravo, game.getForces().getForce(alpha));

        assertTrue(controller.drop(List.of(), List.of(bravoId), Target.NONE));

        verify(client).sendForceParent(anyCollection(), eq(Force.NO_FORCE));
    }

    @Test
    void anEnemyFormationCannotBeAttached() {
        int red = formation("Red", enemy);
        int alpha = formation("Alpha", local);

        controller.drop(List.of(), List.of(red), Target.formation(alpha));

        verify(client, never()).sendForceParent(anyCollection(), anyInt());
        verify(prompts).error(any(LobbyError.class));
    }

    @Test
    void anEnemyUnitIsNotConfigured() {
        Entity theirs = mek(enemy);

        assertFalse(controller.configure(theirs.getId()));
        assertFalse(controller.configure(999));
    }

    @Test
    void movesTheSingleUnitWithinItsFormation() {
        Entity first = mek(local);
        Entity second = mek(local);
        int alpha = formation("Alpha", local);
        game.getForces().addEntity(first, alpha);
        game.getForces().addEntity(second, alpha);

        controller.move(List.of(second.getId()), List.of(), true);

        verify(client).sendUpdateForce(anyCollection());
    }

    @Test
    void placeAfterMoveCountsTheItemItselfOnlyWhenMovingDown() {
        assertEquals(1, LobbyForcesController.placeAfterMove(2, 0), "A to the gap below B lands in place 1");
        assertEquals(0, LobbyForcesController.placeAfterMove(0, 2), "C to the gap above A lands in place 0");
        assertEquals(1, LobbyForcesController.placeAfterMove(1, 1), "right above itself is no move");
        assertEquals(1, LobbyForcesController.placeAfterMove(2, 1), "right below itself is no move");
    }

    /**
     * Alpha (units 1, 2, 3, then Sub A with unit 4, then Sub B) and Bravo for the local player, an ally's formation,
     * then a unit in no formation; row indices in the comments.
     */
    private static LobbyForces tree() {
        List<LobbyForces.Formation> formations = List.of(shownFormation(10, 1, Force.NO_FORCE, 0),
              shownFormation(11, 1, 10, 1), shownFormation(12, 1, 10, 1), shownFormation(20, 1, Force.NO_FORCE, 0),
              shownFormation(30, 2, Force.NO_FORCE, 0));
        List<Row> rows = List.of(
              new Row(0, 10, -1, Force.NO_FORCE), // 0 Alpha
              new Row(1, Force.NO_FORCE, 1, 10), // 1
              new Row(1, Force.NO_FORCE, 2, 10), // 2
              new Row(1, Force.NO_FORCE, 3, 10), // 3
              new Row(1, 11, -1, 10), // 4 Sub A
              new Row(2, Force.NO_FORCE, 4, 11), // 5
              new Row(1, 12, -1, 10), // 6 Sub B
              new Row(0, 20, -1, Force.NO_FORCE), // 7 Bravo
              new Row(0, 30, -1, Force.NO_FORCE), // 8 the ally's
              new Row(0, Force.NO_FORCE, 9, Force.NO_FORCE)); // 9 in no formation
        return new LobbyForces(List.of(), List.of(), formations, rows, List.of(), -1);
    }

    private static LobbyForces.Formation shownFormation(int id, int owner, int parent, int depth) {
        return new LobbyForces.Formation(id, "F" + id, owner, "Owner " + owner, parent, depth, true, false, false, 0, 0,
              0, 0);
    }

    private static int place(LobbyForces shown, List<Integer> unitIds, List<Integer> formationIds, int gap) {
        return LobbyForcesController.place(shown, shown.tree(), unitIds, formationIds, gap);
    }

    @Test
    void aUnitMovesOnlyAmongItsFormationsUnits() {
        LobbyForces shown = tree();
        assertEquals(0, place(shown, List.of(3), List.of(), 1), "above unit 1");
        assertEquals(1, place(shown, List.of(1), List.of(), 3), "unit 1 above unit 3 lands second");
        assertEquals(2, place(shown, List.of(1), List.of(), 4), "below the last unit, before Sub A");
        assertEquals(-1, place(shown, List.of(1), List.of(), 0), "above Alpha is not among its units");
        assertEquals(-1, place(shown, List.of(1), List.of(), 5), "inside Sub A is not either");
        assertEquals(-1, place(shown, List.of(9), List.of(), 9), "a unit in no formation has no order");
        assertEquals(-1, place(shown, List.of(1, 2), List.of(), 1), "only one unit moves at a time");
    }

    @Test
    void aSubFormationMovesOnlyAmongItsParentsSubFormations() {
        LobbyForces shown = tree();
        assertEquals(0, place(shown, List.of(), List.of(12), 4), "above Sub A");
        assertEquals(1, place(shown, List.of(), List.of(11), 7), "below Sub B, which ends Alpha");
        assertEquals(-1, place(shown, List.of(), List.of(12), 5), "between Sub A and its unit");
        assertEquals(-1, place(shown, List.of(), List.of(12), 2), "among Alpha's units");
    }

    @Test
    void aTopLevelFormationMovesOnlyAmongItsOwnersTopLevelFormations() {
        LobbyForces shown = tree();
        assertEquals(0, place(shown, List.of(), List.of(20), 0), "above Alpha");
        assertEquals(1, place(shown, List.of(), List.of(10), 8), "below Bravo, past Alpha's own rows");
        assertEquals(-1, place(shown, List.of(), List.of(10), 1), "under Alpha's row, among its units");
        assertEquals(-1, place(shown, List.of(), List.of(20), 9), "below the ally's formation");
    }

    @Test
    void aUnitDroppedOnAPlaceMovesThereInItsFormation() {
        Entity first = mek(local);
        Entity second = mek(local);
        Entity third = mek(local);
        int alpha = formation("Alpha", local);
        game.getForces().addEntity(first, alpha);
        game.getForces().addEntity(second, alpha);
        game.getForces().addEntity(third, alpha);

        assertTrue(controller.drop(List.of(third.getId()), List.of(), Target.place(0)));

        assertEquals(List.of(third.getId(), first.getId(), second.getId()),
              game.getForces().getForce(alpha).getEntities());
        verify(client).sendUpdateForce(anyCollection());
    }

    @Test
    void aTopLevelFormationDroppedOnAPlaceMovesAmongItsOwnersFormations() {
        int alpha = formation("Alpha", local);
        int bravo = formation("Bravo", local);
        int charlie = formation("Charlie", local);

        assertTrue(controller.drop(List.of(), List.of(charlie), Target.place(0)));

        assertEquals(List.of(charlie, alpha, bravo), game.getForces().getTopLevelForces().stream()
              .filter(force -> force.getOwnerId() == local.getId())
              .sorted(Comparator.comparingInt(Force::getPosition)).map(Force::getId).toList());
        verify(client).sendUpdateForce(anyCollection());
    }

    @Test
    void anEnemyFormationIsNotMoved() {
        formation("Red", enemy);
        int blue = formation("Blue", enemy);

        controller.drop(List.of(), List.of(blue), Target.place(0));

        verify(client, never()).sendUpdateForce(anyCollection());
        verify(prompts).error(any(LobbyError.class));
    }

    @Test
    void aPlaceTakesOnlyOneUnitOrFormation() {
        assertTrue(LobbyForcesController.accepts(List.of(1), List.of(), Target.place(0)));
        assertFalse(LobbyForcesController.accepts(List.of(1, 2), List.of(), Target.place(0)));
        assertFalse(LobbyForcesController.accepts(List.of(), List.of(3, 4), Target.place(0)));
    }
}
