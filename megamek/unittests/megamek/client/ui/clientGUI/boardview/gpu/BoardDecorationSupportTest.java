/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;

import megamek.common.Hex;
import megamek.common.board.BoardDecoration;
import megamek.common.board.BoardDecoration.Placement;
import megamek.common.board.BoardFlag;
import org.junit.jupiter.api.Test;
import org.megamek.render.math.Vector3;

class BoardDecorationSupportTest {
    private static final BoardDecorationSupport.ModelHeight NO_MODELS = (receiver, x, y) -> {
        throw new AssertionError("Unexpected model lookup for " + receiver);
    };
    private final BoardScene scene = BridgeScenes.lowerBank(BridgeScenes.START, 3, false);
    private final BoardScene.Tile owner = scene.tile(BridgeScenes.START);
    private final float level = BoardGeometry.level();
    private final float cx = BoardGeometry.centerX(owner.coords()), cy = BoardGeometry.centerY(owner.coords());
    private final float x = cx + .2f * BoardGeometry.width(), y = cy - .1f * BoardGeometry.height();

    private static BoardDecoration flag(String id, Placement placement) {
        return new BoardDecoration(id, "prop", BoardFlag.ASSET, null, .2, -.1, 0, false, 1, placement, 0);
    }

    private BoardScene.Feature feature(Placement placement) {
        var hex = new Hex();
        hex.setDecorations(List.of(flag("flag", placement)));
        return BoardFeatures.decorations(hex, owner.coords()).getFirst();
    }

    @Test
    void roofAtTheAnchorWinsWithoutSamplingTheCentre() {
        float z = BoardDecorationSupport.height(scene, feature(Placement.on("building", .25)), -level,
              List.of(), null, (receiver, px, py) -> {
                  assertEquals("building", receiver);
                  assertEquals(x, px);
                  assertEquals(y, py);
                  return 3 * level;
              }, x, y, owner);
        assertEquals(3.25f * level, z, .001f);
    }

    @Test
    void aMissingSurfaceRetriesTheReceivingHexCentreBeforeUsingGround() {
        var probes = new ArrayList<Vector3>();
        float z = BoardDecorationSupport.height(scene, feature(Placement.on("industrial", -.5)), -level,
              List.of(), null, (receiver, px, py) -> {
                  assertEquals("industrial", receiver);
                  probes.add(new Vector3(px, py, 0));
                  return px == cx && py == cy ? 2 * level : Float.NEGATIVE_INFINITY;
              }, x, y, owner);
        assertEquals(List.of(new Vector3(x, y, 0), new Vector3(cx, cy, 0)), probes);
        assertEquals(1.5f * level, z, .001f);
    }

    @Test
    void theDrawnDeckPrecedesTheStandingPlaneAndAPlainBankHasNeither() {
        var rider = feature(Placement.on("bridge", .25));
        float top = BoardBridge.deckZ(owner) + .6f * level;
        var face = face(x, y, top, BoardSurface.Finish.TOP);
        var deck = BoardBridge.shape(owner.surface(), 1,
              List.of(new BoardBridge.Facet(face.a(), face.b(), face.c(), Vector3.Z, BoardBridge.Part.TOP)));
        assertEquals(top + .25f * level, BoardDecorationSupport.height(scene, rider, -level,
              List.of(), deck, NO_MODELS, x, y, owner), .001f);
        assertEquals(BoardBridge.deckZ(owner) + .25f * level, BoardDecorationSupport.height(scene, rider, -level,
              List.of(), null, NO_MODELS, x, y, owner), .001f);
        var bank = scene.tile(owner.coords().translated(3));
        assertEquals(.25f * level, BoardDecorationSupport.height(scene, rider, 0, List.of(), null, NO_MODELS,
              BoardGeometry.centerX(bank.coords()), BoardGeometry.centerY(bank.coords()), bank), .001f);
    }

    @Test
    void onlyIceFacesSupportAnIcePlacement() {
        var ground = List.of(face(x, y, 2 * level, BoardSurface.Finish.ICE),
              face(x, y, 3 * level, BoardSurface.Finish.TOP), face(x, y, level, BoardSurface.Finish.ICE));
        assertEquals(2 * level, BoardDecorationSupport.height(scene, feature(Placement.on("ice", 0)), -level,
              ground, null, NO_MODELS, x, y, owner), .001f);
    }

    private static BoardSurface.Face face(float x, float y, float z, BoardSurface.Finish finish) {
        return new BoardSurface.Face(new Vector3(x - 1, y - 1, z), new Vector3(x + 1, y - 1, z),
              new Vector3(x, y + 1, z), finish);
    }

    @Test
    void anAbsentTankFallsBackToSampledGroundAndOnlyAbsolutePlacementCanFloatOverAVoid() {
        var tank = feature(Placement.on("fuelTank", .5));
        BoardDecorationSupport.ModelHeight missing = (receiver, px, py) -> Float.NEGATIVE_INFINITY;
        assertEquals(-.75f * level, BoardDecorationSupport.height(scene, tank, -1.25f * level,
              List.of(), null, missing, x, y, owner), .001f);
        assertEquals(Float.NEGATIVE_INFINITY, BoardDecorationSupport.height(scene, tank, Float.NEGATIVE_INFINITY,
              List.of(), null, missing, x, y, owner));
        assertEquals(4 * level, BoardDecorationSupport.height(scene, feature(Placement.absolute(4)),
              Float.NEGATIVE_INFINITY, List.of(), null, NO_MODELS, x, y, owner), .001f);
    }

    @Test
    void dragsFollowTheFootprintExceptForTerrainOwnedDeckOverhangs() {
        var bank = scene.tile(owner.coords().translated(3));
        float px = BoardGeometry.centerX(bank.coords()), py = BoardGeometry.centerY(bank.coords());
        var deck = Placement.on("bridge", 0);
        var held = flag("held", deck);
        assertSame(bank, BoardDecorationSupport.receiving(scene, owner, held, px, py));
        assertSame(owner, BoardDecorationSupport.receiving(scene, owner, held, -BoardGeometry.width(), py));
        assertSame(owner, BoardDecorationSupport.receiving(scene, owner, flag("terrain:stop", deck), px, py));
        assertSame(bank, BoardDecorationSupport.receiving(scene, owner, flag("terrain:sign", Placement.ground()), px, py));
    }
}
