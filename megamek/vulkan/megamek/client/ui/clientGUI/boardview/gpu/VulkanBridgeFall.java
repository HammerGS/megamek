/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.RigidGlb.STRIDE;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.IntArray;
import megamek.common.board.Coords;

/** The solid geometry lost when a span falls, in the installed board's world frame. */
final class VulkanBridgeFall {
    private final FloatArray vertices = new FloatArray();
    private final IntArray indices = new IntArray();
    private final GeneratedMesh.Welder weld = new GeneratedMesh.Welder(vertices, STRIDE);

    private VulkanBridgeFall() { }

    /** A rebuilt landing can reverse a triangle or shift its coordinates by a rounding error. */
    private record Corner(int x, int y, int z) {
        Corner(Vector3 p) { this(Math.round(p.x * 100), Math.round(p.y * 100), Math.round(p.z * 100)); }
    }

    private static Set<Corner> corners(BoardBridge.Facet f) {
        return Set.copyOf(List.of(new Corner(f.a()), new Corner(f.b()), new Corner(f.c())));
    }

    /** Use the old tile for its finishes and the replacement shape only to subtract surviving faces. */
    static VulkanModel span(BoardScene scene, Coords at, BoardBridge.Shape original, BoardBridge.Shape remaining,
          GpuAssets assets) {
        if (original == null || original == remaining) { return null; }
        var tile = scene.tile(at);
        boolean guideway = BoardBridge.guideway(tile);
        boolean natural = BoardBridge.family(tile) == BoardBridge.Family.NATURAL;
        int family = (natural ? original.surface() : BoardScene.Surface.CONCRETE).ordinal();
        Set<Set<Corner>> standing = new HashSet<>();
        if (remaining != null) {
            for (var face : remaining.facets()) { standing.add(corners(face)); }
        }
        Map<String, List<BoardBridge.Facet>> finishes = new LinkedHashMap<>();
        for (var face : original.facets()) {
            // As in VulkanGround.bridge, the maglev beam itself is a separate route model.
            if (guideway && face.part() != BoardBridge.Part.PIER) { continue; }
            if (!standing.isEmpty() && standing.contains(corners(face))) { continue; }
            String name = face.part() == BoardBridge.Part.STEEL ? TerrainPanels.BRIDGE_STEEL
                  : VulkanGround.material(family, face.part() != BoardBridge.Part.TOP).name();
            finishes.computeIfAbsent(name, ignored -> new ArrayList<>()).add(face);
        }
        if (finishes.isEmpty()) { return null; }
        var normals = natural ? BoardSurface.vertexNormals(original.facets().stream()
              .map(f -> new BoardSurface.Face(f.a(), f.b(), f.c(), BoardSurface.Finish.WALL)).toList())
              : Map.<Vector3, Vector3>of();
        var mesh = new VulkanBridgeFall();
        var ranges = new ArrayList<VulkanModel.Range>();
        for (var entry : finishes.entrySet()) {
            String name = entry.getKey();
            int first = mesh.vertices.size / STRIDE;
            mesh.weld.clear();
            if (name.equals(TerrainPanels.BRIDGE_STEEL)) {
                for (var face : entry.getValue()) { mesh.steel(face); }
            } else {
                float scale = 1 / BoardRelief.metres(assets.sculptTile(name.substring("terrain/surfaces/".length())));
                for (var face : entry.getValue()) {
                    mesh.point(face.a(), face.normal(), normals, scale);
                    mesh.point(face.b(), face.normal(), normals, scale);
                    mesh.point(face.c(), face.normal(), normals, scale);
                }
            }
            var material = VulkanScene.boardMaterial(name);
            ranges.add(new VulkanModel.Range(first, mesh.vertices.size / STRIDE, material, null));
        }
        return VulkanModel.indexed(mesh.vertices, mesh.indices, ranges);
    }

    private void steel(BoardBridge.Facet face) {
        for (var v : TerrainPanels.steelPanel(face)) {
            vertices.add(v.position.x, v.position.y, v.position.z);
            vertices.add(v.normal.x, v.normal.y, v.normal.z);
            vertices.add(v.color.r, v.color.g, v.color.b, v.color.a);
            vertices.add(v.uv.x, v.uv.y);
            indices.add(weld.weldLast());
        }
    }

    /** Bake the dominant groundPlane of mesh.frag into the cut so its texture moves with the fragment. */
    private void point(Vector3 p, Vector3 face, Map<Vector3, Vector3> normals, float scale) {
        var n = normals.getOrDefault(p, face);
        if (n.isZero()) { n = face; }
        vertices.add(p.x, p.y, p.z);
        vertices.add(n.x, n.y, n.z);
        vertices.add(1, 1, 1, 1);
        if (Math.abs(face.z) > .56f) {
            vertices.add(p.x * scale, -p.y * scale);
        } else if (Math.abs(face.x) >= Math.abs(face.y)) {
            vertices.add(p.y * Math.signum(face.x) * scale, -p.z * scale);
        } else {
            vertices.add(-p.x * Math.signum(face.y) * scale + .37f, -p.z * scale + .37f);
        }
        indices.add(weld.weldLast());
    }
}
