/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector2;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.client.ui.widgets.Keys;
import megamek.common.board.Coords;

/** Document gestures shared by the board windows. Only the current window owns the wheel accumulator. */
final class GpuEditorGestures {
    private static final float EDGE_PAN_MARGIN = 48;
    private Coords elevationHex;
    private float fraction;

    static boolean sampling(int modifiers) {
        return modifiers == 0 && Gdx.input.isKeyPressed(Keys.B);
    }

    static void sample(BoardSource source, Coords at, long generation) {
        if (at == null) { return; }
        source.editorCommand(new Command(Action.SELECT_AT, at.getX() + "," + at.getY(), ""), generation);
        source.editorCommand(new Command(Action.SAMPLE), generation);
    }

    void elevate(BoardSource source, Coords at, float notches, long generation) {
        if (at == null) { return; }
        if (!at.equals(elevationHex)) {
            fraction = 0;
            elevationHex = at;
        }
        fraction += notches;
        int levels = (int) fraction;
        fraction -= levels;
        if (levels != 0) { source.adjustEditorElevation(at, levels, generation); }
    }

    void finishElevation(BoardSource source) {
        if (elevationHex != null) {
            source.endEditorStroke();
            elevationHex = null;
        }
    }

    static float support(BoardScene scene, Coords at, BoardEditorGeometry.ObjectShape drawn) {
        var placement = drawn.placement();
        return placement.mode().equals("absolute") ? BoardTacticalGeometry.floatingZ(scene, at)
              : drawn.anchor().z - (float) (placement.offset() * BoardGeometry.level());
    }

    static boolean autoPan(BoardCamera camera, GpuBoardHud ui, int x, int y, float scale, float seconds) {
        if (ui.hit(x, y)) { return false; }
        var pan = edgePan(x, y, ui.framingLeft(), ui.framingTop(), ui.framingLeft() + ui.framingWidth(),
              camera.camera.viewportHeight - ui.framingBottom(), EDGE_PAN_MARGIN * scale,
              BoardCameraControls.PAN_PIXELS_PER_SECOND * seconds);
        if (pan.isZero()) { return false; }
        camera.pan(pan.x, pan.y);
        return true;
    }

    /** Pan toward the edge of the free board area, up to keyboard speed when the pointer passes it. */
    static Vector2 edgePan(float x, float y, float left, float top, float right, float bottom, float margin, float distance) {
        return new Vector2((depth(left + margin - x, margin) - depth(x - right + margin, margin)) * distance,
              (depth(top + margin - y, margin) - depth(y - bottom + margin, margin)) * distance);
    }

    private static float depth(float into, float margin) { return MathUtils.clamp(into / margin, 0, 1); }
}
