/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import com.badlogic.gdx.scenes.scene2d.Actor;
import megamek.client.bot.AIType;
import megamek.common.OffBoardDirection;
import megamek.common.game.BotStatus;
import megamek.common.orders.ContactRule;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.LanceRole;
import megamek.common.orders.LanceRoles;
import megamek.common.units.Entity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** The dock's actions for an allied bot's lance or unit: which show, which can be used, and what they send. */
class GpuBotDockTest {
    private static final int BOT = 9;

    @Test
    void aCasparLanceHoldsUntilEveryUnitHoldsThenResumes() {
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "");
        GpuBots.BotRow bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 1, true),
              2, order(true, false, 1, false)));
        GpuBotDock.Target target = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);
        assertEquals(List.of(GpuBotDock.HOLD, GpuBotDock.RETREAT), ids(target));

        bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 1, true), 2, order(true, false, 1, true)));
        target = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);
        GpuBotOrders orders = mock(GpuBotOrders.class);
        GpuBotDock.Action resume = GpuBotDock.action(target, orders, GpuBotDock.RESUME);
        assertTrue(resume.enabled());
        resume.run().run();
        verify(orders).resume(BOT, List.of(1, 2));
    }

    @Test
    void aCasparUnitRejoinsOnlyOnceOutOfItsLancesFormation() {
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "");
        GpuBots.BotRow follower = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 1, false),
              2, order(true, false, 1, false)));
        GpuBotDock.Target target = new GpuBotDock.Target(follower, lance, List.of(2), 2);
        assertEquals(List.of(GpuBotDock.HOLD, GpuBotDock.RETREAT, GpuBotDock.REJOIN), ids(target));
        assertFalse(GpuBotDock.action(target, null, GpuBotDock.REJOIN).enabled(), "it still follows");

        GpuBots.BotRow alone = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 1, false),
              2, order(false, false, 1, false)));
        target = new GpuBotDock.Target(alone, lance, List.of(2), 2);
        GpuBotOrders orders = mock(GpuBotOrders.class);
        GpuBotDock.Action rejoin = GpuBotDock.action(target, orders, GpuBotDock.REJOIN);
        assertTrue(rejoin.enabled());
        rejoin.run().run();
        verify(orders).rejoin(BOT, 2, 1);

        target = new GpuBotDock.Target(alone, lance, List.of(1), 1);
        assertFalse(GpuBotDock.action(target, null, GpuBotDock.REJOIN).enabled(), "the leader has no one to rejoin");
    }

    @Test
    void aPrincessUnitTakesWaypointsAndNoMore() {
        GpuBots.BotRow none = bot(AIType.PRINCESS, null, Map.of(3, new GpuBots.Order(-1, "No waypoints", false,
              false, 0, false, false)));
        GpuBotDock.Target target = new GpuBotDock.Target(none, null, List.of(3), 3);
        assertEquals(List.of(GpuBotDock.REMOVE_LAST, GpuBotDock.CLEAR), ids(target));
        assertFalse(GpuBotDock.action(target, null, GpuBotDock.REMOVE_LAST).enabled());
        assertFalse(GpuBotDock.action(target, null, GpuBotDock.CLEAR).enabled());
        assertTrue(GpuBotDock.more(target, null).isEmpty());

        GpuBots.BotRow two = bot(AIType.PRINCESS, null, Map.of(3, new GpuBots.Order(-1, "Waypoints", false,
              false, 2, false, true)));
        target = new GpuBotDock.Target(two, null, List.of(3), 3);
        GpuBotOrders orders = mock(GpuBotOrders.class);
        GpuBotDock.Action removeLast = GpuBotDock.action(target, orders, GpuBotDock.REMOVE_LAST);
        assertTrue(removeLast.enabled());
        removeLast.run().run();
        verify(orders).removeLastWaypoint(BOT, List.of(3));
    }

    @Test
    void onlyALanceTakesAFormationAndItsSettingsWaitOnIt() {
        GpuBots.Travel none = new GpuBots.Travel(null, 1, 2, FormationPace.WALK, ContactRule.TURN_AND_FIRE,
              GpuBotOrders.Path.TURN_BY_TURN);
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "", none);
        GpuBots.BotRow bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 0, false),
              2, new GpuBots.Order(5, "Route", true, false, 0, false, false, GpuBotOrders.Path.COVERED)));
        GpuHudState state = mock(GpuHudState.class);
        GpuBotDock.Target whole = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);
        List<String> travel = List.of(GpuBotDock.FORMATION, GpuBotDock.SPACING, GpuBotDock.PACE,
              GpuBotDock.UNDER_FIRE, GpuBotDock.PATH);
        assertEquals(travel, travelIds(whole, state));
        assertEquals(List.of(false, true, true, true, false),
              GpuBotDock.travel(whole, state).stream().map(GpuDeploySetup.Tile::isLocked).toList(),
              "spacing, pace and under fire wait on a formation");

        GpuBots.Lance wedge = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "",
              none.withShape(FormationShape.WEDGE));
        whole = new GpuBotDock.Target(bot(AIType.CASPAR, wedge, bot.orders()), wedge, wedge.units(), Entity.NONE);
        assertEquals(travel, travelIds(whole, state));
        assertTrue(GpuBotDock.travel(whole, state).stream().noneMatch(GpuDeploySetup.Tile::isLocked));
        GpuDeploySetup.Tile spacing = GpuBotDock.travel(whole, state).get(1);
        assertEquals(6, spacing.values().size());
        assertEquals(1, spacing.selected());

        // A unit alone keeps only its path; Princess has none of it.
        List<GpuDeploySetup.Tile> unit = GpuBotDock.travel(new GpuBotDock.Target(bot, lance, List.of(2), 2), state);
        assertEquals(List.of(GpuBotDock.PATH), unit.stream().map(GpuDeploySetup.Tile::id).toList());
        assertEquals(GpuBotOrders.Path.COVERED.ordinal(), unit.get(0).selected());
        GpuBots.BotRow princess = bot(AIType.PRINCESS, lance, bot.orders());
        assertTrue(travelIds(new GpuBotDock.Target(princess, lance, lance.units(), Entity.NONE), state).isEmpty());

        List<String> lanceItems = GpuBotDock.more(whole, null).stream().map(BoardScene.Command::id).toList();
        assertFalse(lanceItems.contains("dock.bot.formation.WEDGE"), "the formation left More for the travel row");
        assertTrue(lanceItems.contains("dock.bot.exit.NORTH"));
        assertTrue(lanceItems.contains("dock.bot.priority.IMPERATIVE"));
    }

    @Test
    void aConvoyLeavesByAnEdgeAndItsUnitsShowTheLancesRoleLocked() {
        GpuBots.Travel travel = new GpuBots.Travel(null, 1, 2, FormationPace.WALK, ContactRule.TURN_AND_FIRE,
              GpuBotOrders.Path.FASTEST);
        GpuBots.Role role = new GpuBots.Role(LanceRole.convoy(OffBoardDirection.EAST), List.of(),
              OffBoardDirection.NORTH);
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "", travel, role);
        GpuBots.BotRow bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 0, false),
              2, new GpuBots.Order(5, "Route", true, false, 0, false, false, GpuBotOrders.Path.FASTEST)));
        GpuHudState state = mock(GpuHudState.class);
        GpuBotDock.Target whole = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);

        assertEquals(List.of(GpuBotDock.FORMATION, GpuBotDock.SPACING, GpuBotDock.PACE, GpuBotDock.UNDER_FIRE,
              GpuBotDock.END), travelIds(whole, state), "a convoy takes the fastest way, so it has no path");
        GpuDeploySetup.Tile end = GpuBotDock.travel(whole, state).get(4);
        assertEquals(5, end.values().size());
        assertEquals(1, end.selected());
        assertEquals(List.of(false, true, false), GpuBotDock.roles(whole).stream()
              .map(GpuBotDock.RoleOption::pressed).toList());
        assertFalse(GpuBotDock.roles(whole).get(2).enabled(), "nothing to escort");
        assertTrue(GpuBotDock.routeLocked(whole).isEmpty());

        GpuBotDock.Target unit = new GpuBotDock.Target(bot, lance, List.of(2), 2);
        assertEquals(List.of(GpuBotDock.PATH, GpuBotDock.END), travelIds(unit, state));
        assertTrue(GpuBotDock.travel(unit, state).stream().allMatch(GpuDeploySetup.Tile::isLocked));
        assertTrue(GpuBotDock.roles(unit).stream().noneMatch(GpuBotDock.RoleOption::enabled));

        GpuBotOrders orders = mock(GpuBotOrders.class);
        GpuContextMenu menu = mock(GpuContextMenu.class);
        GpuBotDock.chooseRole(unit, 0, orders, null, menu);
        GpuBotDock.chooseRole(whole, 1, orders, null, menu);
        GpuBotDock.chooseRole(whole, 2, orders, null, menu);
        verifyNoInteractions(orders, menu);
        GpuBotDock.chooseRole(whole, 0, orders, null, menu);
        verify(orders).role(BOT, List.of(1, 2), null, Optional.empty());
    }

    @Test
    void anEscortKeepsItsPlaceSoOnlyItsLanceSetsHowItGuards() {
        LanceRoles.ConvoyChoice convoy = new LanceRoles.ConvoyChoice(7, "Supply column", 3, true, null);
        LanceRoles.ConvoyChoice other = new LanceRoles.ConvoyChoice(8, "Battle lance", 4, false,
              OffBoardDirection.SOUTH);
        GpuBots.Role role = new GpuBots.Role(LanceRole.defaultEscort(7), List.of(convoy, other),
              OffBoardDirection.NORTH);
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "", null, role);
        GpuBots.BotRow bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 0, false),
              2, order(true, false, 0, false)));
        GpuHudState state = mock(GpuHudState.class);
        GpuBotDock.Target whole = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);

        assertEquals(List.of(List.of(GpuBotDock.ESCORTING, GpuBotDock.PLACES),
              List.of(GpuBotDock.DISTANCE, GpuBotDock.ON_CONTACT, GpuBotDock.GONE)),
              GpuBotDock.travelRows(whole, state).stream()
                    .map(row -> row.stream().map(GpuDeploySetup.Tile::id).toList()).toList());
        assertEquals(List.of("Supply column", "Battle lance"), GpuBotDock.travel(whole, state).get(0).values());
        assertFalse(GpuBotDock.routeLocked(whole).isEmpty(), "an escort lance shows no Move to");

        GpuBotDock.Target unit = new GpuBotDock.Target(bot, lance, List.of(2), 2);
        assertEquals(List.of(GpuBotDock.ESCORTING, GpuBotDock.PLACES), travelIds(unit, state));
        assertTrue(GpuBotDock.travel(unit, state).stream().allMatch(GpuDeploySetup.Tile::isLocked));
        assertFalse(GpuBotDock.routeLocked(unit).isEmpty());

        // Its convoy gone, only a new one can be picked.
        GpuBots.Role orphan = new GpuBots.Role(LanceRole.defaultEscort(99), List.of(convoy), OffBoardDirection.NORTH);
        GpuBots.Lance alone = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "", null, orphan);
        GpuBotDock.Target lost = new GpuBotDock.Target(bot(AIType.CASPAR, alone, bot.orders()), alone,
              alone.units(), Entity.NONE);
        List<GpuDeploySetup.Tile> tiles = GpuBotDock.travel(lost, state);
        assertEquals(1, tiles.get(0).selected());
        assertFalse(tiles.get(0).isLocked());
        assertTrue(tiles.stream().skip(1).allMatch(GpuDeploySetup.Tile::isLocked));
    }

    @Test
    void escortAsksWhichLanceToGuardAndSendsNothingUntilOneIsPicked() {
        LanceRoles.ConvoyChoice convoy = new LanceRoles.ConvoyChoice(7, "Supply column", 3, true, null);
        LanceRoles.ConvoyChoice other = new LanceRoles.ConvoyChoice(8, "Battle lance", 4, false,
              OffBoardDirection.SOUTH);
        GpuBots.Role role = new GpuBots.Role(null, List.of(convoy, other), OffBoardDirection.NORTH);
        GpuBots.Lance lance = new GpuBots.Lance(5, "Fire lance", List.of(1, 2), 1, "", null, role);
        GpuBots.BotRow bot = bot(AIType.CASPAR, lance, Map.of(1, order(false, true, 0, false),
              2, order(true, false, 0, false)));
        GpuBotDock.Target whole = new GpuBotDock.Target(bot, lance, lance.units(), Entity.NONE);
        GpuBotOrders orders = mock(GpuBotOrders.class);
        GpuContextMenu menu = mock(GpuContextMenu.class);
        Actor face = new Actor();

        GpuBotDock.chooseRole(whole, 2, orders, face, menu);
        ArgumentCaptor<IntConsumer> pick = ArgumentCaptor.forClass(IntConsumer.class);
        verify(menu).choices(eq(face), anyString(), isNull(), eq(List.of("Supply column", "Battle lance")),
              any(IntFunction.class), eq(-1), pick.capture());
        verifyNoInteractions(orders);

        pick.getValue().accept(1);
        verify(orders).role(BOT, List.of(1, 2), LanceRole.defaultEscort(8), Optional.of(other));
    }

    private static List<String> travelIds(GpuBotDock.Target target, GpuHudState state) {
        return GpuBotDock.travel(target, state).stream().map(GpuDeploySetup.Tile::id).toList();
    }

    private static List<String> ids(GpuBotDock.Target target) {
        return GpuBotDock.row(target, null).stream().map(GpuBotDock.Action::id).toList();
    }

    private static GpuBots.Order order(boolean follows, boolean leader, int waypoints, boolean held) {
        return new GpuBots.Order(5, "Route", follows, leader, waypoints, held, waypoints > 0 || held);
    }

    private static GpuBots.BotRow bot(AIType type, GpuBots.Lance lance, Map<Integer, GpuBots.Order> orders) {
        return new GpuBots.BotRow(BOT, "Kurita Regulars", type, 0xFF82E2CE, true, orders.size(), false, null,
              BotStatus.NONE, List.of(), List.of(), Set.of(), false, lance == null ? List.of() : List.of(lance),
              orders);
    }
}
