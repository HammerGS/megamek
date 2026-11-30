/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;

import megamek.common.OffBoardDirection;
import megamek.common.board.Coords;
import megamek.common.game.BotStatus;
import megamek.common.orders.ContactRule;
import megamek.common.orders.EdgeOrder;
import megamek.common.orders.FightState;
import megamek.common.orders.FormationOrder;
import megamek.common.orders.FormationPace;
import megamek.common.orders.FormationShape;
import megamek.common.orders.LanceRole;
import megamek.common.orders.UnitOrders;
import megamek.common.orders.WaypointOrder;
import megamek.common.orders.WaypointOrder.RoutePlan;
import org.junit.jupiter.api.Test;

/** The one-line orders the HUD shows for allied bot units. */
class GpuOrderTextTest {
    private static final BotStatus FREE = BotStatus.NONE;
    private static final BotStatus HOLDING = new BotStatus(true, Set.of(), Set.of());

    @Test
    void aPrincessUnitShowsItsWaypointsInOrderUpToThree() {
        BotStatus status = new BotStatus(false, Set.of(), Set.of(), Map.of(
              7, List.of(new Coords(11, 5), new Coords(9, 9)),
              8, List.of(new Coords(0, 0), new Coords(1, 1), new Coords(2, 2), new Coords(3, 3))));
        assertEquals("Waypoints \u00b7 1206 \u2192 1010", GpuOrderText.princess(status, 7));
        assertEquals("Waypoints \u00b7 0101 \u2192 0202 \u2192 0303 \u2192 \u2026", GpuOrderText.princess(status, 8));
        assertEquals("No waypoints", GpuOrderText.princess(status, 9));
    }

    @Test
    void holdingAllUnitsSpeaksOverAnyUnitsOrders() {
        BotStatus status = new BotStatus(true, Set.of(), Set.of(), Map.of(7, List.of(new Coords(11, 5))));
        assertEquals("Holding position \u00b7 the whole bot", GpuOrderText.princess(status, 7));
        UnitOrders route = UnitOrders.NONE.withRoute(List.of(new Coords(11, 5)));
        assertEquals("Holding position \u00b7 the whole bot", GpuOrderText.caspar(HOLDING, route, null, null, 1));
    }

    @Test
    void aCasparUnitShowsWhatItDoesNowThenItsFormationAndRole() {
        assertEquals("No orders", GpuOrderText.caspar(FREE, UnitOrders.NONE, null, null, 1));

        UnitOrders route = UnitOrders.NONE.withRoute(List.of(new Coords(5, 5), new Coords(11, 5)))
              .withFormation(new FormationOrder(FormationShape.WEDGE, 1, 2, 0, FormationPace.WALK,
                    ContactRule.HOLD));
        assertEquals("Route to 1206 \u00b7 2 waypoints \u00b7 Wedge \u00b7 Walk",
              GpuOrderText.caspar(FREE, route, null, null, 1));
        assertEquals("Route to 1206 \u00b7 2 waypoints \u00b7 Wedge \u00b7 Walk \u00b7 Convoy \u00b7 leaves north",
              GpuOrderText.caspar(FREE, route, LanceRole.convoy(OffBoardDirection.NORTH), null, 1));
        assertEquals("Convoy",
              GpuOrderText.caspar(FREE, UnitOrders.NONE, LanceRole.convoy(OffBoardDirection.NORTH, true), null, 1));
        assertEquals("Escort of Fire lance",
              GpuOrderText.caspar(FREE, UnitOrders.NONE, LanceRole.defaultEscort(3), "Fire lance", 1));

        assertEquals("Fighting off its route",
              GpuOrderText.caspar(FREE, route.withFormation(null).withFightState(FightState.FIGHTING), null, null, 1));
        assertEquals("Holding where it is", GpuOrderText.caspar(FREE, route.withFormation(null).withPaused(true),
              null, null, 1));
        assertEquals("Leaving by the North edge", GpuOrderText.caspar(FREE,
              UnitOrders.NONE.withEdgeOrder(EdgeOrder.EXIT_BY, OffBoardDirection.NORTH), null, null, 1));
    }

    @Test
    void aRouteCountsThePlayersWaypointsAndSaysWhenItLeavesTheBoard() {
        WaypointOrder leg = WaypointOrder.PASS_THROUGH.withRoutePlan(RoutePlan.PLAN_LEG);
        UnitOrders planned = UnitOrders.NONE.withRoute(List.of(new Coords(1, 1), new Coords(3, 3), new Coords(5, 5)),
              List.of(leg, leg.withRoutePlan(RoutePlan.TURN_POINT), leg));
        assertEquals("Route to 0606 \u00b7 2 waypoints", GpuOrderText.caspar(FREE, planned, null, null, 1));
        UnitOrders exit = UnitOrders.NONE.withRoute(List.of(new Coords(11, 0)),
              List.of(WaypointOrder.PASS_THROUGH.withExitBoard(true)));
        assertEquals("Route off the board at 1201 \u00b7 1 waypoint", GpuOrderText.caspar(FREE, exit, null, null, 1));
    }
}
