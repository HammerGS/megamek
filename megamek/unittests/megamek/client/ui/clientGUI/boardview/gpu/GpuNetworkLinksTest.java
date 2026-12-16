/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.common.enums.GamePhase;
import megamek.common.units.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * C3 links over the board: a network whose members all link to one another draws one relay over it with one arc to
 * each member, however many pairs list it; a C3 unit arcs to its master; a unit without a shown model draws nothing.
 */
class GpuNetworkLinksTest {
    private static final float WIDTH = BoardGeometry.width();

    @BeforeAll
    static void natives() { GdxNativesLoader.load(); }

    @Test
    void meshedPairsDrawOneRelayWithASpokePerMemberAndASlaveArcsToItsMaster() {
        Map<Integer, Vector3> shown = Map.of(1, at(0, 0), 2, at(3, 0), 3, at(0, 3), 4, at(8, 0), 5, at(8, 3),
              6, at(12, 0), 7, at(15, 0));
        List<GpuBattleStatus.Link> links = List.of(network(1, 2), network(2, 3), network(1, 3), network(4, 5),
              new GpuBattleStatus.Link(6, 7, GpuBattleStatus.Link.Kind.C3),
              // The master of this one is not shown, and the TAG is the HUD's.
              new GpuBattleStatus.Link(6, 9, GpuBattleStatus.Link.Kind.C3),
              new GpuBattleStatus.Link(1, 7, GpuBattleStatus.Link.Kind.TAG));
        var status = new GpuBattleStatus.Snapshot(1, GamePhase.MOVEMENT, false, 0, Entity.NONE, List.of(), -1, List.of(),
              List.of(), false, links, GpuBattleStatus.Arc.NONE, List.of());
        var camera = new OrthographicCamera(1000, 800);
        camera.zoom = WIDTH / 120;
        camera.position.set(WIDTH * 8, 0, 1000);
        camera.direction.set(0, 0, -1);
        camera.up.set(0, 1, 0);
        var batch = new GpuEffectBatch(GpuNetworkLinks.CAPACITY, "beams");

        int quads = new GpuNetworkLinks().collect(batch, camera, status,
              (id, result) -> shown.containsKey(id) && result.set(shown.get(id)) != null, 0);

        int[] kinds = new int[9];
        float relayHeight = -Float.MAX_VALUE;
        float[] vertices = batch.vertices();
        for (int quad = 0; quad < quads; quad++) {
            int kind = (int) vertices[quad * 32 + 5];
            kinds[kind]++;
            if (kind == GpuNetworkLinks.RELAY) {
                // A billboard's corners straddle its centre.
                relayHeight = Math.max(relayHeight, (vertices[quad * 32 + 2] + vertices[quad * 32 + 18]) / 2);
            }
        }
        assertEquals((3 + 2 + 1) * GpuNetworkLinks.SEGMENTS, kinds[GpuNetworkLinks.LINK],
              "Three spokes, two spokes and the slave's arc");
        assertEquals(2, kinds[GpuNetworkLinks.RELAY], "One relay a network");
        assertEquals(7, kinds[GpuNetworkLinks.NODE], "One node a linked, shown unit");
        assertEquals(quads, kinds[GpuNetworkLinks.LINK] + kinds[GpuNetworkLinks.RELAY] + kinds[GpuNetworkLinks.NODE]);
        assertTrue(relayHeight > BoardGeometry.level(), "The relays float above their networks");
    }

    private static GpuBattleStatus.Link network(int from, int to) {
        return new GpuBattleStatus.Link(from, to, GpuBattleStatus.Link.Kind.C3_NETWORK);
    }

    private static Vector3 at(float hexesX, float hexesY) {
        return new Vector3(hexesX * WIDTH, hexesY * WIDTH, 0);
    }
}
