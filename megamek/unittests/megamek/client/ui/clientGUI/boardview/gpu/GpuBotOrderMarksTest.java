/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.ArtilleryCommandAndControl.SpecialAmmo;
import megamek.client.ui.clientGUI.boardview.TacticalMark;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.OffBoardDirection;
import megamek.common.Player;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import megamek.common.equipment.AmmoMounted;
import megamek.common.equipment.EquipmentType;
import megamek.common.equipment.WeaponMounted;
import megamek.common.equipment.WeaponType;
import megamek.common.game.BotStatus;
import megamek.common.orders.LanceRole;
import megamek.common.orders.UnitOrders;
import megamek.common.units.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The bot orders overlay's Princess marks: which bots' waypoints and strategic hexes show, and how they group. */
class GpuBotOrderMarksTest {
    private final Board board = new Board(16, 17);
    private final Player viewer = player(1, 1, false);
    private final Player ally = player(2, 1, true);
    private final Player enemy = player(3, 2, true);

    @BeforeAll
    static void initializeEquipment() {
        EquipmentType.initializeTypes();
    }

    @Test
    void unitsSentAlongTheSameWaypointsShareOneFlagPerWaypointAndALine() {
        Entity warhammer = unit(21, ally, new Coords(2, 2), "WHM-6R");
        Entity panther = unit(22, ally, new Coords(2, 3), "PNT-9R");
        List<Coords> route = List.of(new Coords(2, 5), new Coords(4, 6));
        BotStatus status = new BotStatus(false, Set.of(), Set.of(), Map.of(21, route, 22, route));

        GpuBotOrderMarks.Marks marks = capture(List.of(panther, warhammer), id -> status);

        assertEquals(List.of(new Coords(2, 5), new Coords(4, 6)),
              marks.flags().stream().map(TacticalMark.Flag::coords).toList());
        assertEquals("WHM-6R +1", marks.flags().get(0).label(), "the lowest id leads; the others are counted");
        assertEquals("2", marks.flags().get(1).progress());
        assertEquals(BotRouteSpriteHandler.routeColor(0), marks.flags().get(0).color());
        BotRouteSpriteHandler.RouteLine line = marks.routes().get(0);
        assertEquals(1, marks.routes().size());
        assertEquals(List.of(new Coords(2, 2), new Coords(2, 5), new Coords(4, 6)), line.points(),
              "the line runs from the lead unit through the waypoints");
        assertEquals(List.of(21, 22), line.unitIds());
        assertTrue(line.fromUnit());
        assertEquals(0, line.colorIndex());
    }

    @Test
    void strategicHexesShowInTheBotsColourAndEnemyBotsShowNothing() {
        Entity enemyUnit = unit(31, enemy, new Coords(8, 8), "AS7-D");
        BotStatus allied = new BotStatus(false, Set.of(), Set.of(new Coords(9, 9), new Coords(40, 40)));
        BotStatus hostile = new BotStatus(false, Set.of(), Set.of(new Coords(1, 1)),
              Map.of(31, List.of(new Coords(8, 10))));

        GpuBotOrderMarks.Marks marks = capture(List.of(enemyUnit), id -> id == ally.getId() ? allied : hostile);

        assertEquals(1, marks.flags().size(), "off the board, and the enemy's, are left out");
        assertEquals(new Coords(9, 9), marks.flags().get(0).coords());
        assertEquals(ally.getColour().getColour(), marks.flags().get(0).color());
        assertEquals(List.of(), marks.routes());
    }

    @Test
    void noViewerOrNoReportsMarkNothing() {
        assertSame(GpuBotOrderMarks.Marks.EMPTY, GpuBotOrderMarks.capture(List.of(), List.of(viewer, ally), null, board,
              id -> new BotStatus(false, Set.of(), Set.of(new Coords(1, 1)))));
        assertSame(GpuBotOrderMarks.Marks.EMPTY, capture(List.of(), id -> BotStatus.NONE));
    }

    @Test
    void aLeavingConvoyGoesOnToItsEdgeAndEachEscortShowsItsPlace() {
        Entity convoy = unit(41, ally, new Coords(8, 12), "HTR-2");
        when(convoy.getForceId()).thenReturn(7);
        when(convoy.getLanceRole()).thenReturn(LanceRole.convoy(OffBoardDirection.NORTH));
        when(convoy.getUnitOrders()).thenReturn(UnitOrders.NONE.withRoute(List.of(new Coords(8, 6))));
        LanceRole guard = LanceRole.defaultEscort(7);
        Entity escort = unit(42, ally, new Coords(4, 12), "WVR-6R");
        when(escort.getForceId()).thenReturn(8);
        when(escort.getLanceRole()).thenReturn(guard);
        Entity second = unit(43, ally, new Coords(12, 12), "JVN-10N");
        when(second.getForceId()).thenReturn(8);
        when(second.getLanceRole()).thenReturn(guard);

        GpuBotOrderMarks.Ground roles = GpuBotOrderMarks.roles(List.of(convoy, escort, second), viewer, board);

        GpuBotOrderMarks.Leave leave = roles.leaves().get(0);
        assertEquals(1, roles.leaves().size());
        assertEquals(new Coords(8, 6), leave.from(), "it goes on from its last waypoint");
        assertEquals(0, leave.exit().getY(), "to its edge");
        assertEquals(6, leave.from().distance(leave.exit()), "by its nearest hex");
        assertEquals(OffBoardDirection.NORTH, leave.edge());
        assertEquals(List.of(41), leave.unitIds());
        assertTrue(guard.getPositions().size() > 2, "more places than escorts");
        assertEquals(List.of(42, 43), roles.places().stream().map(place -> place.place().unitId()).sorted().toList(),
              "only the places an escort is given");
        assertEquals(2, roles.places().stream().map(place -> place.place().position()).distinct().count());
        assertTrue(roles.places().stream().allMatch(place -> place.place().from().equals(
              place.place().unitId() == 42 ? new Coords(4, 12) : new Coords(12, 12))
              && place.rgb() == ally.getColour().getColour().getRGB()));
    }

    @Test
    void aConvoyThatWaitsOrAlreadyExitsAddsNoWayOff() {
        Entity convoy = unit(41, ally, new Coords(8, 12), "HTR-2");
        when(convoy.getForceId()).thenReturn(7);
        when(convoy.getLanceRole()).thenReturn(LanceRole.convoy(OffBoardDirection.NORTH, true));
        when(convoy.getUnitOrders()).thenReturn(UnitOrders.NONE.withRoute(List.of(new Coords(8, 6))));

        assertSame(GpuBotOrderMarks.Ground.EMPTY, GpuBotOrderMarks.roles(List.of(convoy), viewer, board));
    }

    @Test
    void aFireMissionMarksItsHexesOnTheBoardWithTheGunsThatFireIt() {
        Entity gun = gun(51, ally, new Coords(3, 3));
        Entity offBoardGun = gun(52, ally, new Coords(3, 3));
        when(offBoardGun.isOffBoard()).thenReturn(true);
        Entity scout = unit(53, ally, new Coords(6, 6), "LCT-1V");
        Entity enemyGun = gun(54, enemy, new Coords(9, 9));
        BotStatus.Artillery orders = BotStatus.Artillery.NONE.withOrder(ArtilleryOrder.VOLLEY, SpecialAmmo.SMOKE,
              List.of(new Coords(7, 7), new Coords(40, 40), new Coords(8, 8))).withScoot(true)
              .withScootHex(new Coords(1, 1));
        BotStatus status = BotStatus.NONE.withArtillery(orders);

        GpuBotOrderMarks.Ground ground = capture(List.of(scout, offBoardGun, gun, enemyGun), id -> status).ground();

        GpuBotOrderMarks.Aim aim = ground.aims().get(0);
        assertEquals(1, ground.aims().size(), "the enemy bot's guns show nothing");
        assertEquals(List.of(new Coords(7, 7), new Coords(8, 8)), aim.hexes(), "hexes off the board are left out");
        assertEquals(List.of(1, 3), aim.numbers(), "each hex keeps its place in the whole mission");
        assertEquals(List.of(51, 52), aim.unitIds(), "every ready gun fires, on the board or off it");
        assertEquals(ArtilleryOrder.VOLLEY, aim.order());
        assertEquals(ally.getColour().getColour().getRGB(), aim.rgb());
        GpuBotOrderMarks.Scoot scoot = ground.scoots().get(0);
        assertEquals(new Coords(1, 1), scoot.hex());
        assertEquals(List.of(51), scoot.unitIds(), "only the guns on the board pull back");
        assertEquals(List.of(new Coords(3, 3)), scoot.from());
    }

    @Test
    void gunsLeftToThemselvesOrPullingBackOnTheirOwnMarkNothing() {
        Entity gun = gun(51, ally, new Coords(3, 3));
        BotStatus.Artillery auto = new BotStatus.Artillery(ArtilleryOrder.AUTO, SpecialAmmo.STANDARD,
              List.of(new Coords(7, 7)), true, null);
        BotStatus.Artillery offBoard = BotStatus.Artillery.NONE.withScoot(true).withScootHex(new Coords(40, 40));
        BotStatus.Artillery scootOff = BotStatus.Artillery.NONE.withScootHex(new Coords(1, 1));

        for (BotStatus.Artillery orders : List.of(auto, offBoard, scootOff)) {
            BotStatus status = BotStatus.NONE.withArtillery(orders);
            assertSame(GpuBotOrderMarks.Marks.EMPTY, capture(List.of(gun), id -> status), orders.toString());
        }
    }

    private GpuBotOrderMarks.Marks capture(List<Entity> units, IntFunction<BotStatus> status) {
        return GpuBotOrderMarks.capture(units, List.of(viewer, ally, enemy), viewer, board, status);
    }

    private static Player player(int id, int team, boolean bot) {
        Player player = new Player(id, "Player " + id);
        player.setTeam(team);
        player.setBot(bot);
        return player;
    }

    private static Entity gun(int id, Player owner, Coords position) {
        Entity gun = unit(id, owner, position, "Long Tom " + id);
        WeaponMounted longTom = mock(WeaponMounted.class);
        when(longTom.getType()).thenReturn((WeaponType) EquipmentType.get("ISLongTom"));
        AmmoMounted ammo = mock(AmmoMounted.class);
        when(ammo.getUsableShotsLeft()).thenReturn(5);
        when(gun.getWeaponList()).thenReturn(List.of(longTom));
        when(gun.getAmmo(longTom)).thenReturn(List.of(ammo));
        return gun;
    }

    private static Entity unit(int id, Player owner, Coords position, String shortName) {
        Entity unit = mock(Entity.class);
        when(unit.getId()).thenReturn(id);
        when(unit.getOwner()).thenReturn(owner);
        when(unit.getOwnerId()).thenReturn(owner.getId());
        when(unit.getBoardId()).thenReturn(0);
        when(unit.getPosition()).thenReturn(position);
        when(unit.isDeployed()).thenReturn(true);
        when(unit.getShortName()).thenReturn(shortName);
        when(unit.getModel()).thenReturn(shortName);
        when(unit.getUnitOrders()).thenReturn(UnitOrders.NONE);
        return unit;
    }
}
