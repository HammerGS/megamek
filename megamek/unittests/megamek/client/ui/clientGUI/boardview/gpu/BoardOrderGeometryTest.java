/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.GdxNativesLoader;
import megamek.client.bot.princess.ArtilleryCommandAndControl.ArtilleryOrder;
import megamek.client.bot.princess.LanceRolePreview;
import megamek.client.ui.clientGUI.boardview.spriteHandler.BotRouteSpriteHandler;
import megamek.common.OffBoardDirection;
import megamek.common.board.Coords;
import megamek.common.enums.GamePhase;
import megamek.common.orders.LanceRole;
import megamek.common.units.Entity;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class BoardOrderGeometryTest {
    private static final Coords FROM = new Coords(2, 4);
    private static final Coords TO = new Coords(6, 4);
    private static final int BOT = 42;
    private static final int RGB = 0xFF6080;
    private static final GpuBotOrderMarks.Ground EMPTY = GpuBotOrderMarks.Ground.EMPTY;

    @BeforeAll
    static void loadMathNatives() { GdxNativesLoader.load(); }

    private static final class Mesh implements GpuBoardMarks.Triangle {
        int count;
        float opacity;

        @Override
        public void triangle(Vector3 a, Vector3 b, Vector3 c, Color color, float alpha) {
            assertTrue(Float.isFinite(a.len2() + b.len2() + c.len2()));
            assertTrue(alpha >= 0 && alpha <= 1);
            count++;
            opacity = Math.max(opacity, alpha);
        }
    }

    private static BoardProjectionCamera camera() {
        var camera = new BoardProjectionCamera();
        camera.viewportWidth = 1200;
        camera.viewportHeight = 800;
        camera.position.set(BoardGeometry.center(FROM, 0)).add(0, 0, 1000);
        camera.near = 1;
        camera.far = 2000;
        camera.update();
        return camera;
    }

    @Test
    void selectedRouteKeepsItsPulseAcrossCameraFramesAndClearsOnAnotherBoard() {
        var scene = BoardScenes.scene(point -> BoardScenes.tile(point, 0, 0));
        var surfaces = new BoardSurface.Cache();
        var orders = new BoardOrderGeometry(surfaces, new GpuBoardReach(surfaces));
        var route = new BotRouteSpriteHandler.RouteLine(scene.boardId(), 0, List.of(BOT), List.of(FROM, TO), true,
              List.of(TO));
        var lines = List.of(route);
        var selected = Set.of(BOT);
        assertTrue(orders.update(scene, false, lines, EMPTY, Set.of()));
        var muted = new Mesh();
        orders.draw(muted);
        assertTrue(muted.count > 16);
        assertTrue(muted.opacity < 1);
        assertEquals(0, orders.pulse.length());

        assertTrue(orders.update(scene, false, lines, EMPTY, selected));
        var shown = new Mesh();
        orders.draw(shown);
        assertEquals(1, shown.opacity);
        assertTrue(orders.pulse.length() > FROM.distance(TO));
        orders.advance(.1f);
        assertFalse(orders.update(scene, false, lines, EMPTY, selected));
        assertTrue(orders.pulse.head() > 0);
        var camera = camera();
        int count = orders.pulse.project(camera, 1200, 800);
        assertTrue(count > 0);
        assertEquals(0, count % 20);
        float[] vertices = orders.pulse.spriteVertices();
        boolean addsLight = false;
        Color ink = new Color();
        for (int i = 0; i < count; i += 5) {
            Color.abgr8888ToColor(ink, vertices[i + 2]);
            addsLight |= Math.max(ink.r, Math.max(ink.g, ink.b)) > ink.a;
            assertTrue(Float.isFinite(vertices[i]) && Float.isFinite(vertices[i + 1]));
            assertTrue(vertices[i + 3] >= 0 && vertices[i + 3] <= 1);
            assertTrue(vertices[i + 4] >= 0 && vertices[i + 4] <= 1);
        }
        assertTrue(addsLight, "A selected pulse should brighten its own route");
        camera.direction.scl(-1);
        camera.update();
        assertEquals(0, orders.pulse.project(camera, 1200, 800));

        assertTrue(orders.update(scene, true, lines, EMPTY, selected));
        orders.draw(new Mesh());
        assertTrue(orders.pulse.head() > 0);
        orders.invalidate();
        assertTrue(orders.update(scene, true, lines, EMPTY, selected));
        orders.draw(new Mesh());
        var other = new BoardScene(1, scene.width(), scene.height(), scene.tiles(), List.of(), List.of(), -1, "",
              List.of());
        assertTrue(orders.update(other, true, lines, EMPTY, selected));
        var hidden = new Mesh();
        orders.draw(hidden);
        assertEquals(0, hidden.count);
        assertEquals(0, orders.pulse.length());
    }

    @Test
    void aSecretBlastShowsItsRingsAndDamageOnlyWhileRevealed() {
        var scene = BoardScenes.scene(point -> BoardScenes.tile(point, 0, 0));
        var overlay = new GpuBoardReach(new BoardSurface.Cache());
        var blast = new GpuUnitConditions.Condition(GpuUnitConditions.Kind.SELF_DESTRUCT, true, 4, 5, 83,
              GpuUnitConditions.blast(300), false);
        var unit = GpuHudFixtures.with(GpuHudFixtures.unit(1, GpuBattleStatus.Side.OWN, false, false),
              Map.of("position", FROM, "conditions", List.of(blast)));
        var status = GpuHudFixtures.status(3, GamePhase.MOVEMENT, false, Entity.NONE, 0, unit);
        var state = new GpuHudState(new GpuPlaybackHistory(new UnitPlayback()));
        state.update(status, GpuUnitRecord.Snapshot.EMPTY, false);
        var frame = GpuHudFixtures.frame(status, GpuHudFixtures.panels(GpuUnitRecord.Snapshot.EMPTY), scene);
        overlay.update(frame, state, Entity.NONE);
        assertFalse(overlay.visible());
        assertTrue(overlay.update(frame, state, unit.id()));
        var mesh = new Mesh();
        overlay.draw(mesh);
        assertTrue(mesh.count > 0);
        assertEquals(Map.of(FROM.translated(3, 1), 30, FROM.translated(3, 2), 15, FROM.translated(3, 3), 7),
              overlay.damageNumbers());
        assertFalse(overlay.update(frame, state, unit.id()));
        assertTrue(overlay.update(frame, state, Entity.NONE));
        assertTrue(overlay.damageNumbers().isEmpty());
    }

    @Test
    void plannedLabelsWinWhileOnlyActiveMissionsGetChevrons() {
        var scene = BoardScenes.scene(point -> BoardScenes.tile(point, 0, 0));
        var surfaces = new BoardSurface.Cache();
        var reach = new GpuBoardReach(surfaces);
        var frame = new BoardSource.Frame(scene, List.of(), null, List.of(), "", null, 0, "", null);
        reach.update(frame, new GpuHudState(null), -1);
        var orders = new BoardOrderGeometry(surfaces, reach);
        var exit = new Coords(8, 4);
        var scoot = new Coords(3, 5);
        var team = List.of(BOT);
        var leave = new GpuBotOrderMarks.Leave(0, team, TO, exit, OffBoardDirection.EAST);
        var place = new GpuBotOrderMarks.Place(RGB,
              new LanceRolePreview.Place(BOT, FROM, LanceRole.Position.LEAD, TO, TO.translated(2)));
        var fired = new GpuBotOrderMarks.Aim(RGB, team, ArtilleryOrder.BARRAGE, List.of(TO), List.of(1), false);
        var plan = new GpuBotOrderMarks.Aim(RGB, team, ArtilleryOrder.BARRAGE, List.of(TO), List.of(7), true);
        var fallback = new GpuBotOrderMarks.Scoot(RGB, scoot, team, List.of(FROM));
        var ground = GpuBotOrderMarks.withPlanned(new GpuBotOrderMarks.Ground(List.of(leave), List.of(place),
              List.of(fired), List.of(fallback)), plan);
        assertTrue(orders.update(scene, false, List.of(), ground, Set.of(BOT)));
        var mesh = new Mesh();
        orders.draw(mesh);
        assertTrue(mesh.count > 0);
        assertEquals(List.of(exit, FROM, TO, scoot), orders.botTags().stream()
              .map(GpuBoardTagProjection.HexTag::hex).toList());
        assertEquals(7, orders.botTags().get(2).number());
        assertEquals(1, orders.strikes().size());
        var chevrons = new Mesh();
        orders.drawStrikes(camera(), chevrons);
        assertTrue(chevrons.count > 0);

        assertTrue(orders.update(scene, true, List.of(), ground, Set.of()));
        orders.draw(new Mesh());
        assertEquals(List.of(TO, scoot), orders.botTags().stream().map(GpuBoardTagProjection.HexTag::hex).toList());
        var tactical = new Mesh();
        orders.drawStrikes(camera(), tactical);
        assertEquals(0, tactical.count);
        assertTrue(orders.update(scene, true, List.of(), EMPTY, Set.of()));
        assertTrue(orders.empty());
        assertTrue(orders.botTags().isEmpty());
        assertTrue(orders.strikes().isEmpty());
    }
}
