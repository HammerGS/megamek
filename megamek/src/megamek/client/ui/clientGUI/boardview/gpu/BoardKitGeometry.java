/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static megamek.client.ui.clientGUI.boardview.gpu.GpuBuilding.LEVEL_HEIGHT;

import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;

/** A kit's occupied volume and bare shell, evaluated only for the pieces an open storey or a pick needs. */
final class BoardKitGeometry {
    private final ConnectedKit.Kit kit;
    private final RigidGlb.Data nearModel;
    private final RigidGlb.Data farModel;
    private final Matrix4 identity = new Matrix4();
    // Per piece in its authored frame: near for picking and roof outlines, far for wall sections.
    private final Map<String, List<Vector3>> triangles = new HashMap<>();
    private final Map<String, List<Vector3>> farTriangles = new HashMap<>();
    private final Map<String, BoundingBox> bounds = new HashMap<>();
    // Per piece and slab height in its authored frame: its wall faces beside a floor slab there (faces).
    private final Map<String, Faces> faces = new HashMap<>();
    // Per piece in its authored frame: its floor cap (cap).
    private final Map<String, List<Vector3>> caps = new HashMap<>();
    // Per placement of the pieces that shape a storey: its floor (storey).
    private final Map<String, GpuBuildingInterior.Storey> storeys = new HashMap<>();
    // Per roof piece's placement on the plan: the outline it covers (roof).
    private final Map<String, Area> roofs = new HashMap<>();

    BoardKitGeometry(ConnectedKit.Kit kit) {
        this.kit = kit;
        nearModel = kit.lods().getFirst();
        farModel = kit.lods().getLast();
    }

    /**
     * The occupied volume: the roof projection within each storey's generated floor cap. Authored kits without caps
     * use their closed mid-storey wall outlines from the simplest LOD. A storey whose walls close nothing (open towards
     * connected neighbours) leaves the roof projection as it is.
     */
    List<GpuBuildingInterior.Storey> volumes(GpuBuilding.Recipe recipe, List<ConnectedKit.Placement> pieces) {
        // A broken roof still describes the plan of the intact floors below its collapsed slab.
        if (recipe.brokenRoof()) { pieces = GpuBuilding.modules(kit, recipe, 0); }
        // These caps fit behind the facade, including open connection ends. Closed panel boxes describe wall strips,
        // not rooms, so only kits without floor caps need the wall-section fallback.
        boolean floorCaps = pieces.stream().anyMatch(piece -> !piece.role().startsWith("roof") && !cap(piece).isEmpty());
        var far = floorCaps ? null : GpuBuilding.modules(kit, recipe, kit.lods().size() - 1);
        List<GpuBuildingInterior.Storey> result = new ArrayList<>();
        for (int level = 0; level < recipe.modules().size() - 1; level++) { result.add(storey(pieces, far, level)); }
        return List.copyOf(result);
    }

    /**
     * Storey {@code level}'s floor outline ({@link #volumes}), its edge kept clear of the walls beside its slab
     * ({@link #clear}). Worked out once per placement of the pieces that shape it (its storey's, the roofs above and
     * those beside its slab), for every storey and assembly of the kit alike; {@code far}: the wall-section fallback's
     * pieces, or null with caps.
     */
    private GpuBuildingInterior.Storey storey(List<ConnectedKit.Placement> pieces, List<ConnectedKit.Placement> far,
          int level) {
        float top = level * LEVEL_HEIGHT;
        StringBuilder key = new StringBuilder(far == null ? "caps|" : "walls|");
        for (var piece : pieces) {
            boolean roof = piece.role().startsWith("roof");
            // A roof shapes the floor by its plan alone.
            if (roof ? piece.level() > level : piece.level() == level || level > 0 && faces(piece, top) != null) {
                key.append(placement(piece, roof ? null : top)).append('|');
            }
        }
        return storeys.computeIfAbsent(key.toString(), ignored -> {
            Area storey = new Area();
            for (var piece : far == null ? pieces : far) {
                if (piece.role().startsWith("roof") || piece.level() != level) { continue; }
                if (far == null) {
                    storey.add(GpuBuildingInterior.area(placed(piece, cap(piece))));
                    continue;
                }
                var shape = farTriangles.computeIfAbsent(piece.node(),
                      node -> ConnectedKit.triangles(farModel, ConnectedKit.node(farModel, node), identity,
                            id -> !id.equals(GeneratedMesh.BUILDING_BODY)));
                storey.add(GpuBuildingInterior.walls(placed(piece, shape), (level + .5f) * LEVEL_HEIGHT));
            }
            Area roof = new Area();
            for (var piece : pieces) {
                if (piece.role().startsWith("roof") && piece.level() > level) {
                    roof.add(roofs.computeIfAbsent(placement(piece, null),
                          plan -> GpuBuildingInterior.area(placed(piece, triangles(piece.node())))));
                }
            }
            if (roof.isEmpty()) {
                throw new IllegalArgumentException(nearModel.id + " requires a roof above storey " + level);
            }
            // Each floor follows its own shell. A lower terrace must not enlarge the floors above it.
            if (!storey.isEmpty()) { roof.intersect(storey); }
            // The ground floor's slab lies under the terrain.
            return GpuBuildingInterior.Storey.of(GpuBuildingInterior.triangles(
                  level == 0 ? roof : clear(roof, top, pieces)));
        });
    }

    /** A piece's floor cap in its authored frame, cached. */
    private List<Vector3> cap(ConnectedKit.Placement piece) {
        return caps.computeIfAbsent(piece.node(), node -> ConnectedKit.triangles(nearModel,
              ConnectedKit.node(nearModel, node), identity, id -> id.endsWith(GeneratedMesh.BUILDING_FLOOR)));
    }

    /** A piece's near triangles but its floors' in its authored frame, for picking and roof outlines, cached. */
    List<Vector3> triangles(String node) {
        return triangles.computeIfAbsent(node, id -> ConnectedKit.triangles(nearModel,
              ConnectedKit.node(nearModel, id), identity, material -> !material.endsWith(GeneratedMesh.BUILDING_FLOOR)));
    }

    /** A piece's near box in its authored frame, cached. */
    BoundingBox bounds(String node) {
        return bounds.computeIfAbsent(node, id -> ConnectedKit.bounds(nearModel.meshParts(),
              ConnectedKit.node(nearModel, id), identity));
    }

    /**
     * {@code floor}, topped at {@code top}, kept clear of the faces of the pieces beside its slab
     * ({@link GpuBuildingInterior#keepClear}): its edge never lies on a wall's outside, at an open end either.
     */
    private Area clear(Area floor, float top, List<ConnectedKit.Placement> pieces) {
        var bounds = floor.getBounds2D();
        List<float[]> placed = new ArrayList<>();
        for (var piece : pieces) {
            Faces faces = piece.role().startsWith("roof") ? null : faces(piece, top);
            if (faces == null || !transform(piece).createTransformedShape(faces.bounds())
                  .getBounds2D().intersects(bounds)) { continue; }
            float[] m = piece.matrix().val;
            for (float[] face : faces.segments()) {
                placed.add(new float[] { m[Matrix4.M00] * face[0] + m[Matrix4.M01] * face[1] + m[Matrix4.M03],
                      m[Matrix4.M10] * face[0] + m[Matrix4.M11] * face[1] + m[Matrix4.M13],
                      m[Matrix4.M00] * face[2] + m[Matrix4.M01] * face[3] + m[Matrix4.M03],
                      m[Matrix4.M10] * face[2] + m[Matrix4.M11] * face[3] + m[Matrix4.M13] });
            }
        }
        return placed.isEmpty() ? floor : GpuBuildingInterior.keepClear(floor, placed);
    }

    /** A piece's wall faces in its authored frame, and their bounds widened by the clearance a floor keeps from them. */
    private record Faces(List<float[]> segments, java.awt.geom.Rectangle2D bounds) { }

    /** A piece's faces beside a slab topped at {@code top} ({@link GpuBuildingInterior#faces}), cached; null without any. */
    private Faces faces(ConnectedKit.Placement piece, float top) {
        float local = top - piece.matrix().val[Matrix4.M23];
        BoundingBox box = bounds(piece.node());
        if (box.min.z > local || box.max.z < local - GpuBuildingInterior.SLAB) { return null; }
        var faces = this.faces.computeIfAbsent(piece.node() + "@" + local, ignored -> {
            var segments = GpuBuildingInterior.faces(triangles(piece.node()), local);
            var path = new java.awt.geom.Path2D.Float();
            for (float[] face : segments) { path.moveTo(face[0], face[1]); path.lineTo(face[2], face[3]); }
            var bounds = path.getBounds2D();
            float reach = GpuBuildingInterior.CLEARANCE;
            bounds.setRect(bounds.getX() - reach, bounds.getY() - reach,
                  bounds.getWidth() + 2 * reach, bounds.getHeight() + 2 * reach);
            return new Faces(segments, bounds);
        });
        return faces.segments().isEmpty() ? null : faces;
    }

    /**
     * A placement's identity for {@link #storeys}: its piece, how it stands on the plan and its height against the
     * slab topped at {@code top} (null: its plan alone), so every storey alike shares one entry.
     */
    private static String placement(ConnectedKit.Placement piece, Float top) {
        float[] m = piece.matrix().val;
        return piece.node() + ' ' + m[Matrix4.M00] + ' ' + m[Matrix4.M01] + ' ' + m[Matrix4.M03] + ' ' + m[Matrix4.M10]
              + ' ' + m[Matrix4.M11] + ' ' + m[Matrix4.M13] + (top == null ? "" : " " + (m[Matrix4.M23] - top));
    }

    /** The plan transform of a placement: its turn, squash and offset. */
    private static AffineTransform transform(ConnectedKit.Placement piece) {
        float[] m = piece.matrix().val;
        return new AffineTransform(m[Matrix4.M00], m[Matrix4.M10], m[Matrix4.M01], m[Matrix4.M11],
              m[Matrix4.M03], m[Matrix4.M13]);
    }

    private static List<Vector3> placed(ConnectedKit.Placement piece, List<Vector3> triangles) {
        return triangles.stream().map(point -> new Vector3(point).mul(piece.matrix())).toList();
    }

    void clear() {
        triangles.clear();
        farTriangles.clear();
        bounds.clear();
        caps.clear();
        faces.clear();
        storeys.clear();
        roofs.clear();
    }
}
