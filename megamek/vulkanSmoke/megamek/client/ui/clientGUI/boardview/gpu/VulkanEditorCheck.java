/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.lwjgl.vulkan.VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT;

import java.awt.event.InputEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.FutureTask;
import javax.swing.SwingUtilities;

import com.badlogic.gdx.math.Vector3;
import megamek.client.ui.boardeditor.BoardEditorSession;
import megamek.client.ui.boardeditor.BoardEditorSession.Action;
import megamek.client.ui.boardeditor.BoardEditorSession.Command;
import megamek.common.board.Board;
import megamek.common.board.Coords;
import org.megamek.render.vulkan.VulkanBuffer;
import org.megamek.render.vulkan.VulkanTarget;

/** Apply real editor commands on the EDT and compare each installed revision with its depth and picking attachments. */
final class VulkanEditorCheck {
    private static final Coords CENTER = new Coords(2, 2);
    private static final int WIDTH = 320, HEIGHT = 240;
    private final BoardCamera camera = new BoardCamera();
    private final VulkanPlayback timeline = new VulkanPlayback();
    private final GpuMapSource source;
    private final float[] depths = new float[2];
    private int step;

    private VulkanEditorCheck(GpuMapSource source) {
        this.source = source;
        camera.resize(WIDTH, HEIGHT);
        camera.setPerspective(false);
        camera.setIsometric(false);
        camera.camera.zoom = BoardGeometry.width() / 96;
        camera.center(BoardGeometry.center(CENTER, 0));
    }

    static void verify(String device, boolean offsets) throws Exception {
        var setup = new FutureTask<>(() -> {
            var editor = new BoardEditorSession();
            editor.open(Board.createEmptyBoard(5, 5), null);
            editor.command(new Command(Action.TOOL, BoardEditorSession.Tool.SCULPT.name()), null);
            return new GpuMapSource(editor.game(), null, editor);
        });
        SwingUtilities.invokeAndWait(setup);
        var source = setup.get();
        try {
            var check = new VulkanEditorCheck(source);
            VulkanBoardSession.run(device, null, VulkanTarget.Mode.READBACK, check.camera,
                  ignored -> check.revision(), false, offsets, null, check::sample);
            System.out.println("Verified Vulkan editor sculpt, undo, redo and Ctrl-click against depth and ground picks");
        } finally {
            SwingUtilities.invokeAndWait(source::close);
        }
    }

    private VulkanScene.Revision revision() throws IOException {
        // Wait for the queued pointer and its release to finish before taking the next publication.
        try {
            SwingUtilities.invokeAndWait(source::refresh);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        } catch (InvocationTargetException failure) {
            throw new IOException(failure.getCause());
        }
        timeline.take(source, 0);
        return new VulkanScene.Load(timeline.scene(), camera, timeline.atmosphere()).build();
    }

    private boolean sample(VulkanBoardSession view) {
        var board = view.board();
        var scene = board.scene();
        int level = step % 2;
        if (scene.tile(CENTER).elevation() != level) {
            throw new AssertionError("Wrong editor level at step " + step + ": " + scene.tile(CENTER).elevation());
        }
        board.setGrass(false, 1);
        var ray = VulkanCamera.ray(camera, WIDTH / 2, HEIGHT / 2, WIDTH, HEIGHT);
        var hit = board.picking().hit(ray);
        if (hit == null || !CENTER.equals(hit.coords()) || hit.face() == null) {
            throw new AssertionError("Missing editor ground at step " + step + ": " + hit);
        }
        var point = ray.getEndPoint(new Vector3(), (float) Math.sqrt(hit.distance()));
        float expected = (1 - point.prj(camera.camera.combined).z) * .5f;
        try (var readback = new VulkanBuffer(view.gpu(), view.target().readbackBytes(), VK_BUFFER_USAGE_TRANSFER_DST_BIT, true)) {
            var pixels = VulkanBoardPreview.render(board, view.target(), view.commands(), readback, 0);
            int count = WIDTH * HEIGHT, pixel = count / 2 + WIDTH / 2;
            int id = pixels.getInt(Integer.BYTES * (count + pixel));
            float depth = pixels.getFloat(Float.BYTES * (2 * count + pixel));
            if (id != VulkanScene.id(scene, CENTER) || !(Math.abs(depth - expected) <= 4 * Math.ulp(1f))) {
                throw new AssertionError("Editor pick disagrees with ID " + id + " or depth " + depth + " at step " + step);
            }
            if (step < 2) { depths[level] = depth; }
            if (depths[level] != depth || step > 0 && depths[1] <= depths[0]) {
                throw new AssertionError("Editor depth did not follow the document at step " + step);
            }
        }
        var frame = timeline.frame();
        switch (step++) {
            case 0 -> VulkanInput.editGround(source, frame, board, ray, 0);
            case 1 -> source.editorCommand(new Command(Action.UNDO), frame.boardGeneration());
            case 2 -> source.editorCommand(new Command(Action.REDO), frame.boardGeneration());
            case 3 -> VulkanInput.editGround(source, frame, board, ray, InputEvent.CTRL_DOWN_MASK);
            default -> { return false; }
        }
        return true;
    }
}
