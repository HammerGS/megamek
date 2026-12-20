/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.badlogic.gdx.graphics.g3d.model.data.ModelData;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMaterial;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMesh;
import com.badlogic.gdx.graphics.g3d.model.data.ModelMeshPart;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNode;
import com.badlogic.gdx.graphics.g3d.model.data.ModelNodePart;
import com.badlogic.gdx.math.Matrix3;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.Quaternion;
import com.badlogic.gdx.math.Vector3;
import com.badlogic.gdx.math.collision.BoundingBox;
import com.badlogic.gdx.utils.FloatArray;
import com.badlogic.gdx.utils.ShortArray;
import megamek.common.board.HexTile;

/**
 * Connected structure kits ({@code models/buildings/README.md}): one GLB whose module nodes may carry tags for the
 * hexsides the structure connects across. Every building kit is one: {@link #placements} chooses, turns and stacks the
 * pieces that hold for a hex's connections, the single source of drawing (merged into one model by {@link #model} for
 * walls, placed from the kit's shared meshes by {@link GpuBuilding}), picking and ground-cover clearance. A symmetric
 * kit authors only the north (and north-east) pieces; the others are those turned. A whole-hex piece, tagged in all six
 * directions, stands alone for exactly those connections, in place of its module's other pieces. A linkless corner
 * piece may have a {@code -bend} variant, which stands in for it behind a 60-degree bend (the hex connects across just
 * the two hexsides opposite it): a roof whose plating mitres along the bend's two arms. Kits with {@code -cap} pieces
 * retain their ground footprint above shorter neighbours, closing the exposed hexsides with those walls and roof rims.
 * A roof's {@code -closed-N} variant includes the exposed links in bitmask N in its deck and edge calculation. A piece's
 * {@code -notch-N} variant turns its walls ending at the hex corners in bitmask N on into a notch's inside corner
 * ({@link KitOutline#notched}). A roof corner's {@code -closed-N} variant may have {@code -valley} and {@code -wall}
 * twins, which carry its edge on round the inside corner at its hex corner ({@link #VALLEY}, {@link #WALL}).
 */
final class ConnectedKit {
    /** Tag directions in MegaMek's order, clockwise from north. */
    static final List<String> DIRECTIONS = List.of("n", "ne", "se", "s", "sw", "nw");
    private static final String DIRECTION = "(?:ne|nw|se|sw|n|s)";
    private static final Pattern NODE = Pattern.compile(
          ".*-(base|floor|top|single|roof)(0|[1-9][0-9]*)((?:-(?:link|end)-" + DIRECTION + ")*)(-bend|-cap|-closed-[1-9][0-9]*|-notch-[1-9][0-9]*)?");

    /** Whether a storey of {@code role} stands on the ground: a base, or a one-storey hex's single storey. */
    static boolean ground(String role) {
        return role.startsWith("base") || role.startsWith("single");
    }
    private static final Pattern TAG = Pattern.compile("-(link|end)-(" + DIRECTION + ")");
    private static final Pattern JUNCTION = Pattern.compile(".*-(junction-[0-9]+|fill|sill|crown|closed-[1-9][0-9]*-(?:valley|wall)|aol(-[0-5])?)");
    /**
     * In {@link #junctions}' roof row: the corner lies inside the building, where this hex and both hexes round it
     * stand to this roof's height and all connect. A roof corner piece linked both ways then draws as its
     * {@code -crown} twin where the kit holds one (BayKit's vault keeps its crown there, in place of a valley).
     */
    static final int CROWN = 1 << KitOutline.Junction.values().length;
    /**
     * In {@link #junctions}' roof row: at the corner this roof closes its link to one of the two hexes round it, the
     * shorter, and runs on into the other, whose roof stands level with it and closes its own link to the shorter hex
     * (VALLEY: the two edges meet in an inside corner) or which stands taller (WALL: the edge dies into its wall). The
     * roof corner piece's closed twin then draws as its {@code -valley} or {@code -wall} twin where the kit holds one
     * ({@link KitOutline#inward}).
     */
    static final int VALLEY = CROWN << 1, WALL = CROWN << 2;

    /** How many levels a hex stands, about 40 metres, before its roofs carry aviation lights ({@code aol} nodes). */
    static final int LIT_LEVELS = 7;
    /** How far a link arm's far end may lie from its edge line (authored seams overlap the neighbour's slightly). */
    private static final float REACH_TOLERANCE = 1;
    private static final Map<File, BoardKit<Kit>> KITS = new ConcurrentHashMap<>();

    private ConnectedKit() { }

    /**
     * One mesh node: its module role ({@code base0}, {@code floor1}, ...), the directions that must (not) connect, and
     * whether it is a linkless corner's {@code -bend} variant or a {@code -cap} closing a link above a shorter neighbour.
     * {@code closed} names a twin's exposed links in the same direction mask as {@code links}; {@code notch}, the hex
     * corners where a twin's walls turn a notch's corner (corner c between directions c and c + 1).
     */
    record Piece(String node, String role, int links, int ends, boolean bend, boolean cap, int closed, int notch) {
        boolean core() { return links == 0 && ends == 0; }

        boolean whole() { return (links | ends) == 63; }

        boolean holds(int connected) { return (connected & links) == links && (connected & ends) == 0; }

        Piece turned(int steps) {
            return new Piece(node, role, turn(links, steps), turn(ends, steps), bend, cap, turn(closed, steps), turn(notch, steps));
        }

        /** The same tags, as an identity shared by every module role; a bend shares its plain piece's. */
        long tags() { return (long) links << 6 | ends; }

        /** The tags and piece kind: what a kit holds once per role. */
        long identity() { return tags() | (bend ? 1L << 12 : 0) | (cap ? 1L << 13 : 0) | (long) closed << 14 | (long) notch << 20; }
    }

    /**
     * A kit file's levels of detail and pieces, read and checked once and shared by terrain workers. {@code pieces}: the
     * near level's; {@code parts}: each level of detail's ({@link #parts}). {@code grounds}: per level of detail, each
     * role's lowest point over its core and all its tagged pieces, the height it stands on (a generated bays kit's roofs
     * stand at their 0 instead: GeneratedKit#seated). {@code doors}: what a generated kit's large doors need of it
     * ({@link KitDoors}); null for a kit read from a GLB, which has none.
     */
    record Kit(List<RigidGlb.Data> lods, List<Piece> pieces, List<Parts> parts, Map<String, String> roles,
          boolean symmetric, List<Map<String, Float>> grounds, KitDoors.Frame doors) {
        Kit withDoors(KitDoors.Frame doors) { return new Kit(lods, pieces, parts, roles, symmetric, grounds, doors); }

        ModelNode node(int lod, String id) {
            var node = parts.get(lod).nodes.get(id);
            if (node == null) { throw new IllegalArgumentException("Missing kit node " + id); }
            return node;
        }
    }

    /** Role variants and their sorted traversal order belong to a kit level, shared by every hex and every fall. */
    static final class Parts {
        private final Map<String, ModelNode> nodes;
        private final Map<String, Map<Long, Piece>> byRole = new HashMap<>();
        private final Map<String, Map<Long, Piece>> bends = new HashMap<>();
        private final Map<String, Map<Long, Piece>> closed = new HashMap<>();
        private final Map<String, Map<Long, Piece>> notched = new HashMap<>();
        private final Map<String, Map<Long, Integer>> notchable = new HashMap<>();
        private final List<Piece> representatives;

        private Parts(List<Piece> pieces, Map<String, ModelNode> nodes) {
            this.nodes = nodes;
            for (var piece : pieces) {
                var variants = piece.closed() != 0 ? closed : piece.notch() != 0 ? notched : piece.bend() ? bends : byRole;
                variants.computeIfAbsent(piece.role(), ignored -> new HashMap<>())
                      .put(piece.bend() ? piece.tags() : piece.identity(), piece);
                if (piece.notch() != 0) {
                    notchable.computeIfAbsent(piece.role(), ignored -> new HashMap<>())
                          .merge(piece.identity() & ~(63L << 20), piece.notch(), (a, b) -> a | b);
                }
            }
            var ordered = new TreeMap<Long, Piece>();
            byRole.values().forEach(variants -> variants.forEach(ordered::putIfAbsent));
            representatives = List.copyOf(ordered.values());
        }
    }

    /** Validate every node name before any assembly; a kit without tags has one core piece per role. */
    static List<Piece> parts(ModelData data) {
        List<Piece> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        // Terrain workers read kit metadata concurrently; libGDX's cached Array iterator is shared.
        for (int index = 0; index < data.nodes.size; index++) {
            var node = data.nodes.get(index);
            // A corner piece's junction twins and a piece's fill and sill are placed with what they belong to, not chosen as pieces.
            if (JUNCTION.matcher(node.id).matches()) { continue; }
            require(!node.id.matches(".*\\.[0-9]{3}"), "Rename Blender's duplicate suffix: " + node.id);
            var match = NODE.matcher(node.id);
            require(match.matches(), "Expected -baseN, -floorN, -topN or -roofN, then -link-<dir> or -end-<dir> tags: " + node.id);
            require(node.parts != null && (node.parts.length > 0 || "-cap".equals(match.group(4)))
                  && (node.children == null || node.children.length == 0),
                  "Building modules must be mesh nodes: " + node.id);
            int links = 0, ends = 0;
            var tags = TAG.matcher(match.group(3));
            while (tags.find()) {
                int bit = 1 << DIRECTIONS.indexOf(tags.group(2));
                require(((links | ends) & bit) == 0, "A direction appears twice: " + node.id);
                if (tags.group(1).equals("link")) { links |= bit; } else { ends |= bit; }
            }
            require(Integer.bitCount(links | ends) <= 2 || (links | ends) == 63,
                  "One or two tags, or all six for a whole hex: " + node.id);
            boolean bend = "-bend".equals(match.group(4)), cap = "-cap".equals(match.group(4));
            int closed = match.group(4) != null && match.group(4).startsWith("-closed-")
                  ? Integer.parseInt(match.group(4).substring(8)) : 0;
            int notch = match.group(4) != null && match.group(4).startsWith("-notch-")
                  ? Integer.parseInt(match.group(4).substring(7)) : 0;
            require(notch < 64, "A notch names hex corners: " + node.id);
            require(!bend || match.group(1).equals("roof") && links == 0 && Integer.bitCount(ends) == 2,
                  "A bend piece is a linkless corner's roof: " + node.id);
            require(!cap || Integer.bitCount(links) == 1 && ends == 0, "A cap closes one link: " + node.id);
            require(closed == 0 || (closed & ~links) == 0, "A closed piece closes only its own links: " + node.id);
            var piece = new Piece(node.id, match.group(1) + match.group(2), links, ends, bend, cap, closed, notch);
            require(seen.add(piece.role() + "/" + piece.identity()), "Duplicate building module: " + node.id);
            result.add(piece);
        }
        for (String role : List.of("base", "floor", "roof")) {
            require(result.stream().anyMatch(piece -> piece.role().startsWith(role)), "Building requires a " + role + " variant");
        }
        return List.copyOf(result);
    }

    /** A wall, fuel tank or building kit file, read once; a reload publishes a fresh one. */
    static Kit kit(File file, Path textureRoot) {
        return KITS.computeIfAbsent(file.getAbsoluteFile(),
              key -> new BoardKit<>(() -> load(RigidGlb.loadLods(key, textureRoot)))).get();
    }

    static void reload() {
        KITS.clear();
        GeneratedKit.reload();
        GpuBuilding.reload();
    }

    static Kit load(List<ModelData> lods) {
        List<RigidGlb.Data> data = lods.stream().map(RigidGlb.Data.class::cast).toList();
        List<List<Piece>> parts = data.stream().map(ConnectedKit::parts).toList();
        List<Piece> pieces = parts.getFirst();
        Set<String> signature = signature(pieces);
        for (int lod = 0; lod < data.size(); lod++) {
            require(signature(parts.get(lod)).equals(signature), "Kit pieces must match across LODs: " + data.get(lod).id);
        }
        Map<String, String> roles = new LinkedHashMap<>();
        pieces.forEach(piece -> roles.putIfAbsent(piece.role(), piece.node()));
        boolean cores = pieces.stream().anyMatch(Piece::core);
        // A module type's variants are interchangeable, so they carry the same tagged pieces. A type may carry none:
        // a fuel tank's ground pipes run in its base only.
        Map<String, Set<Long>> typeTags = new HashMap<>();
        for (String role : roles.keySet()) {
            String type = role.replaceFirst("[0-9]+$", "");
            Set<Long> tags = pieces.stream().filter(piece -> piece.role().equals(role) && !piece.core())
                  .map(Piece::identity).collect(Collectors.toSet());
            require(typeTags.computeIfAbsent(type, ignored -> tags).equals(tags),
                  "Every " + type + " variant needs the same tagged pieces: " + role);
            require(!cores || pieces.stream().anyMatch(piece -> piece.role().equals(role) && piece.core()),
                  "Every module needs its core piece when any has one: " + role);
        }
        // Symmetric: one-tag pieces face north, two-tag pieces the north/north-east corner; turned for the others.
        boolean symmetric = pieces.stream().allMatch(piece -> piece.core() || piece.whole()
              || Integer.bitCount(piece.links() | piece.ends()) == 1 && (piece.links() | piece.ends()) == 1
              || (piece.links() | piece.ends()) == 3);
        Set<Long> wholes = pieces.stream().filter(Piece::whole).map(Piece::tags).collect(Collectors.toSet());
        // What the checks ask of the other pieces, looked up rather than searched for: a kit holds a thousand pieces.
        Set<String> tagged = new HashSet<>(), unbent = new HashSet<>(), plain = new HashSet<>(), caps = new HashSet<>(),
              kinds = new HashSet<>();
        for (var piece : pieces) {
            String key = piece.role() + "/" + piece.tags();
            tagged.add(key);
            if (!piece.bend()) { unbent.add(key); }
            if (piece.closed() == 0 && piece.notch() == 0 && !piece.cap()) { plain.add(key); }
            if (piece.cap()) { caps.add(piece.role() + "/" + piece.links()); }
            kinds.add(piece.role() + "/" + piece.identity());
        }
        for (var piece : pieces) {
            require(!piece.whole() || roles.keySet().stream().allMatch(role -> tagged.contains(role + "/" + piece.tags())),
                  "Every module needs the kit's whole-hex pieces: " + piece.node());
            require(!piece.bend() || unbent.contains(piece.role() + "/" + piece.tags()),
                  "A bend piece stands in for its plain corner piece: " + piece.node());
            require(piece.closed() == 0 && piece.notch() == 0 || plain.contains(piece.role() + "/" + piece.tags()),
                  "A closed or notched piece stands in for its plain piece: " + piece.node());
            require(!piece.cap() || roles.keySet().stream().filter(role -> !ground(role))
                  .allMatch(role -> caps.contains(role + "/" + piece.links())), "Every floor and roof needs the kit's link caps: " + piece.node());
            for (int steps = 1; steps < 6 && symmetric && piece.whole(); steps++) {
                long turned = piece.turned(steps).tags();
                require(turned == piece.tags() || !wholes.contains(turned),
                      "A symmetric kit authors each whole hex once, turned for the others: " + piece.node());
            }
        }
        if (!symmetric) {
            for (var piece : pieces) {
                for (int steps = 1; steps < 6 && !piece.core(); steps++) {
                    require(kinds.contains(piece.role() + "/" + piece.turned(steps).identity()),
                          "A kit tags north only, or every direction: " + piece.node());
                }
            }
        }
        for (var piece : pieces) {
            int both = piece.links() | piece.ends();
            if (Integer.bitCount(both) != 2) { continue; }
            for (int links = 0; links < 4; links++) {
                int state = (links & 1) * Integer.lowestOneBit(both) | (links >> 1) * Integer.highestOneBit(both);
                require(tagged.contains(piece.role() + "/" + ((long) state << 6 | both & ~state)),
                      "A corner piece needs all four link/end states: " + piece.node());
            }
        }
        List<Map<String, Float>> grounds = new ArrayList<>();
        List<Parts> indexed = new ArrayList<>();
        for (int level = 0; level < data.size(); level++) {
            var lod = data.get(level);
            Map<String, ModelNode> nodes = new HashMap<>();
            for (int index = 0; index < lod.nodes.size; index++) { nodes.putIfAbsent(lod.nodes.get(index).id, lod.nodes.get(index)); }
            indexed.add(new Parts(parts.get(level), nodes));
            var meshParts = lod.meshParts();
            Map<String, BoundingBox> bounds = new HashMap<>();
            for (var piece : parts.get(level)) {
                var node = nodes.get(piece.node());
                if (node.parts.length == 0) { continue; }
                bounds.computeIfAbsent(piece.role(), ignored -> new BoundingBox().inf()).ext(bounds(meshParts, node, new Matrix4()));
                if (!piece.cap() && Integer.bitCount(piece.links()) == 1 && piece.ends() == 0) { reach(meshParts, node, piece); }
            }
            Map<String, Float> ground = new HashMap<>();
            bounds.forEach((role, box) -> {
                require(role.startsWith("roof") || Math.abs(box.getDepth() - GpuBuilding.LEVEL_HEIGHT) < .001f,
                      role + " must be exactly one level (18 units) high, its tagged pieces included: " + lod.id);
                ground.put(role, box.min.z);
            });
            grounds.add(Map.copyOf(ground));
        }
        return new Kit(data, pieces, List.copyOf(indexed), Map.copyOf(roles), symmetric, List.copyOf(grounds), null);
    }

    private static Set<String> signature(List<Piece> pieces) {
        Set<String> result = new HashSet<>();
        pieces.forEach(piece -> result.add(piece.role() + "/" + piece.identity()));
        return result;
    }

    /** A link arm runs out to its edge: its far end lies on the edge line through the midpoint. */
    private static void reach(Map<String, List<RigidGlb.MeshPart>> meshParts, ModelNode node, Piece piece) {
        int direction = Integer.numberOfTrailingZeros(piece.links());
        float angle = (float) Math.toRadians(90 - 60 * direction);
        float turn = (float) Math.PI / 2 - angle;
        // Not Matrix4#rotateRad, whose quaternion libGDX shares between threads: kits load side by side.
        var axis = turn == 0 ? new Matrix4() : new Matrix4().rotate(new Quaternion().setFromAxisRad(Vector3.Z, turn));
        // Turned so that the arm points north, its far end is its highest y.
        float far = bounds(meshParts, node, axis).max.y;
        require(Math.abs(far - HexTile.HEIGHT / 2f) <= REACH_TOLERANCE,
              piece.node() + " must end on its edge, " + HexTile.HEIGHT / 2 + " units from the centre (ends at " + far + ")");
    }

    /** The box of {@code node}'s triangles as {@code view} places them ({@link #triangles(RigidGlb.Data, ModelNode, Matrix4)}). */
    static BoundingBox bounds(Map<String, List<RigidGlb.MeshPart>> meshParts, ModelNode node, Matrix4 view) {
        Matrix4 placement = nodeFrame(node, view);
        var result = new BoundingBox().inf();
        var point = new Vector3();
        for (var nodePart : node.parts) {
            for (var part : meshParts.getOrDefault(nodePart.meshPartId, List.of())) {
                for (short index : part.indices()) {
                    int at = Short.toUnsignedInt(index) * RigidGlb.STRIDE;
                    result.ext(point.set(part.vertices()[at], part.vertices()[at + 1], part.vertices()[at + 2]).mul(placement));
                }
            }
        }
        require(result.isValid(), "Empty building module: " + node.id);
        return result;
    }

    /** A placed piece's triangles in assembly space (model units): the clearance geometry of every building kit. */
    static List<Vector3> triangles(Kit kit, int lod, Placement piece) {
        return triangles(kit.lods().get(lod), kit.node(lod, piece.node()), piece.matrix());
    }

    static List<Vector3> triangles(RigidGlb.Data data, ModelNode node, Matrix4 view) {
        return triangles(data, node, view, material -> true);
    }

    static List<Vector3> triangles(RigidGlb.Data data, ModelNode node, Matrix4 view, Predicate<String> include) {
        Matrix4 placement = nodeFrame(node, view);
        var corners = clearanceCorners(data, node, include);
        for (var point : corners) { point.mul(placement); }
        return corners;
    }

    static Matrix4 nodeFrame(ModelNode node, Matrix4 view) {
        return new Matrix4(view).mul(new Matrix4(node.translation, node.rotation, node.scale));
    }

    /** Before the node transform. Visit each part once in file order even if the node repeats or reorders IDs. */
    static List<Vector3> clearanceCorners(RigidGlb.Data data, ModelNode node, Predicate<String> include) {
        var index = data.meshParts();
        var parts = new ArrayList<RigidGlb.MeshPart>(node.parts.length);
        for (var part : node.parts) {
            if (include.test(part.materialId)) { parts.addAll(index.getOrDefault(part.meshPartId, List.of())); }
        }
        parts.sort(Comparator.comparingInt(RigidGlb.MeshPart::order));
        var result = new ArrayList<Vector3>();
        int previous = -1;
        for (var part : parts) {
            if (part.order() == previous) { continue; }
            previous = part.order();
            result.ensureCapacity(result.size() + part.indices().length);
            var vertices = part.vertices();
            for (short vertex : part.indices()) {
                int at = Short.toUnsignedInt(vertex) * RigidGlb.STRIDE;
                result.add(new Vector3(vertices[at], vertices[at + 1], vertices[at + 2]));
            }
        }
        return result;
    }

    static ModelNode node(ModelData data, String id) {
        for (int index = 0; index < data.nodes.size; index++) {
            if (data.nodes.get(index).id.equals(id)) { return data.nodes.get(index); }
        }
        throw new IllegalArgumentException("Missing kit node " + id);
    }

    /** {@code mask} turned clockwise by {@code steps} sixths. */
    static int turn(int mask, int steps) {
        int s = Math.floorMod(steps, 6);
        return (mask << s | mask >>> (6 - s)) & 63;
    }

    /**
     * How many levels from its foot ({@link #foot}) the structure of {@code tile}, {@code height} levels high, connects
     * towards each board direction. The original adjoining height defines the end of a shared wall. Collapsing
     * storeys must not add an exterior wall that never existed. Only the surviving cover supplies gameplay heights.
     */
    static int[] reach(BoardScene scene, BoardScene.Tile tile, int height) {
        int[] result = new int[6];
        for (int direction = 0; direction < 6; direction++) {
            if (!opens(scene, tile, direction)) { continue; }
            var neighbor = scene.neighbor(tile, direction);
            var lost = tile.cover().structure() == BoardScene.Cover.FUEL_TANK ? null : lostStoreys(neighbor, direction);
            if (lost != null) {
                result[direction] = arm(tile, height, neighbor, Math.round(lost.elevation() + lost.height()));
            } else {
                result[direction] = back(scene, tile, direction)
                      ? arm(tile, height, neighbor, Math.max(1, neighbor.cover().height())) : height;
            }
        }
        return result;
    }

    /**
     * What {@link #junctions} needs of the hexes around {@code tile}'s corners: each neighbour's top in this hex's levels
     * (board direction d), then how many of them the two neighbours at each corner (board directions d and d + 1)
     * connect across their own hexside ({@link #reach}), at 6 + d. A neighbour of other structure terrain, or on other
     * ground, counts as none: its levels do not line up with this hex's.
     */
    static int[] corners(BoardScene scene, BoardScene.Tile tile) {
        int[] result = new int[12];
        BoardScene.Tile[] around = new BoardScene.Tile[6];
        for (int direction = 0; direction < 6; direction++) {
            var neighbor = scene.neighbor(tile, direction);
            if (neighbor == null || neighbor.elevation() != tile.elevation() || !alike(tile.cover(), neighbor.cover())) { continue; }
            around[direction] = neighbor;
            result[direction] = Math.max(1, neighbor.cover().height()) - foot(tile);
        }
        for (int direction = 0; direction < 6; direction++) {
            var a = around[direction];
            if (a != null && around[(direction + 1) % 6] != null) {
                // From the first neighbour, the second lies two directions on clockwise.
                result[6 + direction] = reach(scene, a, result[direction])[(direction + 2) % 6];
            }
        }
        return result;
    }

    /**
     * Per level from the ground (storeys, then the roof) and board corner d (between directions d and d + 1), at level *
     * 6 + d: a mask of the {@link KitOutline.Junction}s where this hex's walls end at that corner on another wall, from
     * {@code reach} and {@link #corners}. {@code capped}: pieces stand by the ground's connections, caps closing the
     * links exposed above (as {@link #placements} chooses them); the hexes around are taken to be capped alike. A roof's
     * walls go on round a notch where both neighbours' roofs stand level with its own.
     */
    static int[] junctions(int height, int[] reach, int[] corners, boolean capped) {
        int[] result = new int[(height + 1) * 6];
        for (int level = 0; level < height; level++) {
            for (int corner = 0; corner < 6; corner++) {
                result[level * 6 + corner] = junction(level, corner, reach, corners, capped);
            }
        }
        for (int corner = 0; height > 0 && corner < 6; corner++) {
            if (corners[corner] == height && corners[(corner + 1) % 6] == height) {
                result[height * 6 + corner] = result[(height - 1) * 6 + corner] & NOTCHES;
            }
            if (reach[corner] >= height && reach[(corner + 1) % 6] >= height && corners[6 + corner] >= height) {
                result[height * 6 + corner] |= CROWN;
            }
            int next = (corner + 1) % 6, on = reach[corner] >= height ? corner : next, closed = on == corner ? next : corner;
            if (capped && reach[on] >= height && reach[closed] > 0 && reach[closed] < height) {
                if (corners[on] > height) {
                    result[height * 6 + corner] |= WALL;
                } else if (corners[6 + corner] > 0 && corners[6 + corner] < height) {
                    result[height * 6 + corner] |= VALLEY;
                }
            }
        }
        return result;
    }

    private static final int NOTCHES = bit(KitOutline.Junction.S0_NOTCH) | bit(KitOutline.Junction.S1_NOTCH);

    private static int junction(int level, int corner, int[] reach, int[] corners, boolean capped) {
        int a = corner, b = (corner + 1) % 6;
        // This hex's links towards A (across side a) and B, and theirs to each other: at the ground and at this level.
        boolean g0 = reach[a] > 0, g1 = reach[b] > 0, gab = corners[6 + corner] > 0;
        boolean l0 = reach[a] > level, l1 = reach[b] > level, lab = corners[6 + corner] > level;
        // Its ends at the corner: a wall square to its one side linked there, walls closing the links exposed above. Two
        // of its own meet within its piece.
        boolean p0 = capped ? g0 : l0, p1 = capped ? g1 : l1;
        boolean s0 = p0 && !p1, s1 = p1 && !p0, c0 = capped && g0 && !l0, c1 = capped && g1 && !l1;
        if (count(s0, s1, c0, c1) != 1) { return 0; }
        // The one other wall ending here, in A or B where they stand at this level and join this hex's building.
        boolean pab = capped ? gab : lab, capAB = capped && gab && !lab;
        boolean aIn = corners[a] > level && (l0 || lab && l1), bIn = corners[b] > level && (l1 || lab && l0);
        // A's ends: square to its side with this hex (straight on from S0) or with B, or its cap along AB. (Standing here, it
        // has no cap along its side with this hex.)
        boolean aSquareX = p0 && !pab, aSquareAB = pab && !p0;
        boolean bSquareX = p1 && !pab, bSquareAB = pab && !p1;
        int aEnds = aIn ? count(aSquareX, aSquareAB, capAB) : 0, bEnds = bIn ? count(bSquareX, bSquareAB, capAB) : 0;
        // A hex with two ends here meets itself; only one wall may be left for this one's end.
        boolean aOne = aEnds == 1, bOne = bEnds == 1;
        if (aOne == bOne) { return 0; }
        KitOutline.Junction junction = null;
        if (s0) { junction = bOne && bSquareAB ? KitOutline.Junction.S0_NOTCH : aOne && capAB ? KitOutline.Junction.S0_CAP : null; }
        if (s1) { junction = aOne && aSquareAB ? KitOutline.Junction.S1_NOTCH : bOne && capAB ? KitOutline.Junction.S1_CAP : null; }
        if (c0) { junction = !bOne ? null : capAB ? KitOutline.Junction.C0_CAP : bSquareX ? KitOutline.Junction.C0_SQUARE : null; }
        if (c1) { junction = !aOne ? null : capAB ? KitOutline.Junction.C1_CAP : aSquareX ? KitOutline.Junction.C1_SQUARE : null; }
        return junction == null ? 0 : bit(junction);
    }

    private static int bit(KitOutline.Junction junction) { return 1 << junction.ordinal(); }

    private static int count(boolean... ends) {
        int count = 0;
        for (boolean end : ends) { count += end ? 1 : 0; }
        return count;
    }

    /** A ruin keeps the original return link, the height still standing and the number of storeys lost. */
    static BoardScene.Feature lostStoreys(BoardScene.Tile neighbor, int direction) {
        if (neighbor != null) {
            int back = 1 << ((direction + 3) % 6);
            for (var feature : neighbor.features()) {
                if (feature.buildingRubble() && (feature.connections() & back) != 0) { return feature; }
            }
        }
        return null;
    }

    /** Sides torn open to the ground. An empty lot or a pile from a different building has no return link. */
    static int brokenLinks(BoardScene scene, BoardScene.Tile tile) {
        int broken = 0;
        for (int d = 0; d < 6; d++) {
            if ((tile.cover().exits() & 1 << d) == 0) { continue; }
            var other = scene.neighbor(tile, d);
            if (other != null && other.cover().structure() == 0 && lostStoreys(other, d) != null) { broken |= 1 << d; }
        }
        return broken;
    }

    /** Follow the same two-way links as the facade. A damaged wing cuts power even beyond the edited chunk. */
    static void blackout(BoardScene scene, BoardScene.Tile start, BitSet dark) {
        int first = scene.index(start.coords());
        if (dark.get(first)) { return; }
        dark.set(first);
        if (start.cover().exits() == 0) { return; }
        var queue = new ArrayDeque<BoardScene.Tile>();
        queue.add(start);
        while (!queue.isEmpty()) {
            var tile = queue.remove();
            for (int direction = 0; direction < 6; direction++) {
                if ((tile.cover().exits() & 1 << direction) == 0 || !back(scene, tile, direction)) { continue; }
                var neighbor = scene.neighbor(tile, direction);
                int index = scene.index(neighbor.coords());
                if (dark.get(index) || !neighbor.building()) { continue; }
                dark.set(index);
                queue.add(neighbor);
            }
        }
    }

    /** Same structure terrain: both buildings, or both fuel tanks. */
    private static boolean alike(BoardScene.Cover cover, BoardScene.Cover other) {
        return other.structure() != 0 && (other.structure() == BoardScene.Cover.FUEL_TANK) == (cover.structure() == BoardScene.Cover.FUEL_TANK);
    }

    /**
     * Whether the neighbour towards {@code direction} is the same structure terrain (building or fuel tank) and connects
     * back across the shared hexside.
     */
    static boolean back(BoardScene scene, BoardScene.Tile tile, int direction) {
        var neighbor = scene.neighbor(tile, direction);
        var other = neighbor == null ? BoardScene.Cover.NONE : neighbor.cover();
        return alike(tile.cover(), other) && (other.exits() & 1 << (direction + 3) % 6) != 0;
    }

    /**
     * A connection's height in levels towards a neighbour that connects back, {@code neighborHeight} levels high: up to
     * the lower top where their vertical spans overlap, else the whole {@code height}.
     */
    static int arm(BoardScene.Tile tile, int height, BoardScene.Tile neighbor, int neighborHeight) {
        // No overlapping vertical span means a terrain step separates the structures; do not invent a bridge.
        return overlaps(tile, height, neighbor, neighborHeight)
              ? Math.min(height, neighbor.elevation() + neighborHeight - tile.elevation() - foot(tile)) : height;
    }

    private static boolean overlaps(BoardScene.Tile tile, int height, BoardScene.Tile neighbor, int neighborHeight) {
        int bottom = tile.elevation() + foot(tile);
        return neighbor.elevation() + neighborHeight > bottom && neighbor.elevation() + foot(neighbor) < bottom + height;
    }

    /**
     * The levels from {@code tile}'s ground up to the foot of the structure on it, whose levels its kit counts from: a
     * mobile structure's body stands on what it moves on, in the air or in the water ({@link BoardFeatures#structure}),
     * the cover's height still its roof; every other structure stands on the ground.
     */
    static int foot(BoardScene.Tile tile) {
        for (var feature : tile.features()) {
            if (feature.asset().equals(BoardFeatures.MOBILE_STRUCTURE) || feature.asset().startsWith(BoardFeatures.MOBILE_STRUCTURE + "@")) {
                return Math.max(1, tile.cover().height()) - Math.round(feature.height());
            }
        }
        return 0;
    }

    /**
     * Whether the inside of the structure of {@code tile}, {@code height} levels high, shows from outside: it, or a
     * neighbour it connects with, connects across a hexside where nothing connects back over its span ({@link #reach}),
     * such as a missing or collapsed neighbour, and stands open there.
     */
    static boolean open(BoardScene scene, BoardScene.Tile tile, int height) {
        if (openEnd(scene, tile, height)) { return true; }
        for (int direction = 0; direction < 6; direction++) {
            if ((tile.cover().exits() & 1 << direction) == 0 || !back(scene, tile, direction)) { continue; }
            var neighbor = scene.neighbor(tile, direction);
            if (openEnd(scene, neighbor, Math.max(1, neighbor.cover().height()))) { return true; }
        }
        return false;
    }

    /**
     * Whether the structure of {@code tile} opens towards {@code direction}: it has an exit there ({@link
     * BoardScene.Cover#exits}) and no other structure stands beyond without connecting back, which closes it. Where
     * nothing stands, as after a neighbour's collapse, it stays open.
     */
    private static boolean opens(BoardScene scene, BoardScene.Tile tile, int direction) {
        if ((tile.cover().exits() & 1 << direction) == 0) { return false; }
        var neighbor = scene.neighbor(tile, direction);
        return neighbor == null || neighbor.cover().structure() == 0 || back(scene, tile, direction);
    }

    private static boolean openEnd(BoardScene scene, BoardScene.Tile tile, int height) {
        for (int direction = 0; direction < 6; direction++) {
            if (!opens(scene, tile, direction)) { continue; }
            var neighbor = scene.neighbor(tile, direction);
            if (!back(scene, tile, direction) || !overlaps(tile, height, neighbor, Math.max(1, neighbor.cover().height()))) {
                return true;
            }
            if (neighbor.elevation() + neighbor.cover().height() < tile.elevation() + foot(tile) + height
                  && lostStoreys(neighbor, direction) != null) { return true; }
        }
        return false;
    }

    /**
     * The kit assembled for one hex: {@code reach[d]} is how many levels from the ground the hex connects towards board
     * direction {@code d} (0 where it does not), and the whole assembly turns clockwise by {@code steps} sixths. Each
     * piece stacks through the levels where its tags hold: a base on the ground or a floor where it starts higher, and
     * its own roof where it stops. Module variants are chosen as for a plain building ({@link GpuBuilding#select}).
     * UVs, images and material factors remain authored. No GL resource belongs here.
     */
    static RigidGlb.Data model(Kit kit, int lod, int height, int[] reach, int steps, long seed, String id) {
        var source = kit.lods().get(lod);
        var result = new RigidGlb.Data();
        result.id = id;
        materials(result, source);
        for (var placement : placements(kit, lod, height, reach, steps, seed)) {
            append(result, source, kit.node(lod, placement.node()), placement.matrix(), placement.prefix());
        }
        return result;
    }

    /** Adds {@code source}'s materials, with their images and finishes, to {@code result} for its placed nodes. */
    static void materials(RigidGlb.Data result, RigidGlb.Data source) {
        result.inheritMaterials(source);
        // libGDX Array reuses its iterator: immutable kit data is read concurrently by terrain workers.
        for (int index = 0; index < source.materials.size; index++) {
            var material = source.materials.get(index);
            var copy = new ModelMaterial();
            copy.id = material.id;
            copy.ambient = material.ambient; copy.diffuse = material.diffuse; copy.specular = material.specular;
            copy.emissive = material.emissive; copy.reflection = material.reflection;
            copy.shininess = material.shininess; copy.opacity = material.opacity; copy.textures = material.textures;
            result.materials.add(copy);
        }
    }

    /**
     * Shared assembly result for runtime geometry and authoring previews: a piece of module {@code role} standing on
     * {@code level}; matrix precedes the authored node frame.
     */
    record Placement(String node, String role, int level, Matrix4 matrix, String prefix) { }

    static List<Placement> placements(Kit kit, int lod, int height, int[] reach, int steps, long seed) {
        return placements(kit, lod, height, reach, steps, seed, false);
    }

    static List<Placement> placements(Kit kit, int lod, int height, int[] reach, int steps, long seed, boolean stepped) {
        return placements(kit, lod, GpuBuilding.select(kit.roles(), height, seed), reach, steps, stepped);
    }

    /** {@code selected}: the base, the floors and the roof chosen for the levels ({@link GpuBuilding#select}). */
    static List<Placement> placements(Kit kit, int lod, List<String> selected, int[] reach, int steps) {
        return placements(kit, lod, selected, reach, steps, false);
    }

    static List<Placement> placements(Kit kit, int lod, List<String> selected, int[] reach, int steps, boolean stepped) {
        return placements(kit, lod, selected, reach, steps, stepped, null);
    }

    /**
     * Whether pieces stand by the ground's connections, the kit's caps closing the links exposed above; else (no caps, or
     * a stepped building) by each level's.
     */
    static boolean capped(Kit kit, boolean stepped) { return !stepped && kit.pieces().stream().anyMatch(Piece::cap); }

    /** {@code junctions}: {@link #junctions} for the hex, or null for none. */
    static List<Placement> placements(Kit kit, int lod, List<String> selected, int[] reach, int steps, boolean stepped,
          int[] junctions) {
        var source = kit.lods().get(lod);
        var ground = kit.grounds().get(lod);
        int height = selected.size() - 1;
        var parts = kit.parts().get(lod);
        var byRole = parts.byRole;
        boolean capped = capped(kit, stepped);
        int[] connected = new int[height];
        for (int level = 0; level < height; level++) {
            for (int direction = 0; direction < 6; direction++) {
                // Kit direction k lies along board direction k + steps.
                if (level < reach[(direction + steps) % 6]) { connected[level] |= 1 << direction; }
            }
        }
        List<Placement> result = new ArrayList<>();
        Set<String> ids = parts.nodes.keySet();
        // The ground connections choose the footprint. With caps it continues to the roof, while each exposed link
        // gets a wall above its neighbour. Authored kits without caps retain their existing stepped assembly.
        long whole = -1;
        int wholeTurn = 0;
        for (var any : parts.representatives) {
            for (int turn = 0; turn < (kit.symmetric() ? 6 : 1) && any.whole() && whole < 0; turn++) {
                if (any.turned(turn).holds(connected[0])) { whole = any.identity(); wholeTurn = turn; }
            }
            if (whole >= 0) { break; }
        }
        for (var any : parts.representatives) {
            long tags = any.identity();
            for (int turn = 0; turn < (kit.symmetric() && !any.core() ? 6 : 1); turn++) {
                Piece turned = any.turned(turn);
                boolean before = false;
                for (int level = 0; level <= height; level++) {
                    boolean wholeLevel = whole >= 0 && level < height && (capped || connected[level] == connected[0]);
                    boolean holds = level < height && (any.cap()
                          ? capped && (connected[0] & turned.links()) != 0 && (connected[level] & turned.links()) == 0
                          : any.whole() ? tags == whole && turn == wholeTurn && wholeLevel
                                : !wholeLevel && turned.holds(capped ? connected[0] : connected[level]));
                    // A run's modules, then its own roof where it stops: below the top, or at the top.
                    String role = holds ? selected.get(level) : before ? selected.getLast() : null;
                    Piece piece = role == null ? null : byRole.get(role).get(tags);
                    // Where it stops behind a 60-degree bend (connected across just the two hexsides opposite it).
                    Piece bend = holds || role == null ? null : parts.bends.getOrDefault(role, Map.of()).get(tags);
                    if (bend != null && connected[capped ? 0 : level - 1] == turn(turned.ends(), 3)) { piece = bend; }
                    // Its links exposed beside shorter neighbours: a roof's below it, a storey's at its own level; the
                    // twin closing them stands in where the kit holds one.
                    if (capped && piece != null && !piece.cap() && (holds || role.startsWith("roof"))) {
                        int closed = piece.links() & ~turn(connected[role.startsWith("roof") ? level - 1 : level], -turn);
                        piece = parts.closed.getOrDefault(role, Map.of()).getOrDefault(piece.identity() | (long) closed << 14, piece);
                    }
                    // Its walls ending at a notch turn the corner there with the next hex's: a storey's, or the roof's on
                    // the top storey's notches (board corner b at this piece's own corner b - steps - turn).
                    Piece plain = piece;
                    int notch = junctions == null || piece == null || piece.closed() != 0 || role.startsWith("roof") && level != height
                          ? 0 : turn(notches(junctions, level), -turn - steps)
                          & parts.notchable.getOrDefault(role, Map.of()).getOrDefault(piece.identity(), 0);
                    if (notch != 0) { piece = parts.notched.get(role).getOrDefault(piece.identity() | (long) notch << 20, piece); }
                    // The top roof's corner inside the building: its crown twin (board corner b at its own b - steps - turn).
                    String drawn = piece == null ? null : piece.node();
                    if (junctions != null && piece != null && level == height && role.startsWith("roof") && piece.closed() == 0
                          && piece.ends() == 0 && Integer.bitCount(piece.links()) == 2 && ids.contains(drawn + "-crown")) {
                        for (int corner = 0; corner < 6; corner++) {
                            if (piece.links() == (1 << corner | 1 << (corner + 1) % 6)
                                  && (junctions[height * 6 + (corner + turn + steps) % 6] & CROWN) != 0) { drawn += "-crown"; }
                        }
                    }
                    // The top roof's corner closed one way, its edge turning an inside corner there: that twin.
                    if (junctions != null && piece != null && level == height && role.startsWith("roof")
                          && Integer.bitCount(piece.closed()) == 1 && Integer.bitCount(piece.links()) == 2) {
                        for (int corner = 0; corner < 6; corner++) {
                            int at = junctions[height * 6 + (corner + turn + steps) % 6];
                            String twin = drawn + ((at & VALLEY) != 0 ? "-valley" : "-wall");
                            if (piece.links() == (1 << corner | 1 << (corner + 1) % 6) && (at & (VALLEY | WALL)) != 0
                                  && ids.contains(twin)) { drawn = twin; }
                        }
                    }
                    if (piece != null && kit.node(lod, drawn).parts.length > 0) {
                        result.add(placed(drawn, role, level, ground.get(role), turn, steps));
                    }
                    // A tall enough hex's roof takes its aviation lights there (GeneratedKit#lights).
                    String lights = piece == null ? null : piece.node() + "-aol";
                    if (lights != null && height >= LIT_LEVELS && role.startsWith("roof") && ids.contains(lights)) {
                        result.add(placed(lights, role, level, ground.get(role), turn, steps));
                    }
                    // A storey another stands on takes its fill there (BayKit#fill).
                    String fill = piece == null ? null : piece.node() + "-fill";
                    if (holds && level < height - 1 && ids.contains(fill)) {
                        result.add(placed(fill, role, level, ground.get(role), turn, steps));
                    }
                    // A storey takes its sills where the one standing on it closes links it keeps itself (BayKit#sill).
                    // Its piece before any notch twin stood in for it: those carry none of their own.
                    String sill = plain == null ? null : plain.node() + "-sill";
                    if (holds && level < height - 1 && ids.contains(sill)
                          && (plain.links() & turn(connected[level] & ~connected[level + 1], -turn)) != 0) {
                        result.add(placed(sill, role, level, ground.get(role), turn, steps));
                    }
                    before = holds;
                }
            }
        }
        if (junctions != null) { placeJunctions(result, kit, ids, byRole, selected, ground, junctions, steps); }
        // Aviation lights on a tall enough Angled roof's outer elbows (GeneratedKit#lods): its corner pieces turn outwards
        // at a side's nose where that side and both beside it are unlinked. A whole-hex roof's piece holds its own corners.
        String roof = selected.getLast();
        int top = capped ? connected[0] : connected[height - 1];
        boolean wholeTop = whole >= 0 && (capped || connected[height - 1] == connected[0]);
        for (int side = 0; side < 6 && !wholeTop && height >= LIT_LEVELS; side++) {
            String node = source.id + "-aol-" + side;
            if ((top & (1 << side | 1 << (side + 1) % 6 | 1 << (side + 5) % 6)) == 0 && ids.contains(node)) {
                var matrix = placement(height * GpuBuilding.LEVEL_HEIGHT - ground.get(roof), steps);
                result.add(new Placement(node, roof, height, matrix, node + "@0/" + roof + "-at-" + height + "/"));
            }
        }
        return List.copyOf(result);
    }

    /**
     * {@code node} (a piece or one of its twins) standing at {@code level} as {@code role}, {@code turn} sixths round on
     * a hex turned {@code steps}.
     */
    private static Placement placed(String node, String role, int level, float ground, int turn, int steps) {
        return new Placement(node, role, level, placement(level * GpuBuilding.LEVEL_HEIGHT - ground, turn + steps),
              node + "@" + turn + "/" + role + "-at-" + level + "/");
    }

    /** The board corners where {@code junctions}' level (storeys, then the roof) meets a notch. */
    private static int notches(int[] junctions, int level) {
        int result = 0;
        for (int corner = 0; corner < 6; corner++) {
            if ((junctions[level * 6 + corner] & NOTCHES) != 0) { result |= 1 << corner; }
        }
        return result;
    }

    /**
     * Each storey's junctions at its corners but notches ({@link #junctions}): twins of the corner piece linked both
     * ways, turned to the corner in a kit that holds north only.
     */
    private static void placeJunctions(List<Placement> result, Kit kit, Set<String> ids, Map<String, Map<Long, Piece>> byRole,
          List<String> selected, Map<String, Float> ground, int[] junctions, int steps) {
        for (int level = 0; level < selected.size() - 1; level++) {
            String role = selected.get(level);
            for (int corner = 0; corner < 6; corner++) {
                // Kit corner k lies at board corner k + steps.
                int mask = junctions[level * 6 + (corner + steps) % 6], local = kit.symmetric() ? 0 : corner;
                Piece both = mask == 0 ? null : byRole.getOrDefault(role, Map.of()).get((long) (1 << local | 1 << (local + 1) % 6) << 6);
                if (both == null) { continue; }
                int turn = kit.symmetric() ? corner : 0;
                for (var junction : KitOutline.Junction.values()) {
                    String node = both.node() + "-junction-" + junction.ordinal();
                    if (junction.notch() || (mask & bit(junction)) == 0 || !ids.contains(node)) { continue; }
                    result.add(placed(node, role, level, ground.get(role), turn, steps));
                }
            }
        }
    }

    private static final float[] COS = { 1, .5f, -.5f, -1, -.5f, .5f };
    private static final float[] SIN = { 0, (float) -Math.sqrt(.75), (float) -Math.sqrt(.75), 0, (float) Math.sqrt(.75),
          (float) Math.sqrt(.75) };

    static Matrix4 placement(float lift, int steps) {
        // Clockwise sixths of a turn about the up axis: exact, so every turned copy meets its edge like the north one.
        int turn = Math.floorMod(steps, 6);
        Matrix4 placement = new Matrix4();
        placement.val[Matrix4.M00] = COS[turn]; placement.val[Matrix4.M01] = -SIN[turn];
        placement.val[Matrix4.M10] = SIN[turn]; placement.val[Matrix4.M11] = COS[turn];
        placement.val[Matrix4.M23] = lift;
        return placement;
    }

    /** Adds {@code node}'s parts, placed by {@code frame}, to {@code result} as a mesh of their own. */
    static void append(RigidGlb.Data result, RigidGlb.Data source, ModelNode node, Matrix4 frame, String prefix) {
        for (int index = 0; index < source.meshes.size; index++) {
            append(result, source.meshes.get(index), node, frame, prefix + index + "/");
        }
    }

    private static void append(RigidGlb.Data result, ModelMesh mesh, ModelNode node, Matrix4 frame, String prefix) {
        Matrix4 placement = nodeFrame(node, frame);
        Matrix3 normals = new Matrix3().set(placement).inv().transpose();
        var point = new Vector3();
        var included = new HashSet<String>();
        for (var part : node.parts) { included.add(part.meshPartId); }
        var copy = new ModelMesh();
        copy.id = prefix + mesh.id;
        copy.attributes = mesh.attributes;
        var vertices = new FloatArray();
        int[] remap = new int[mesh.vertices.length / RigidGlb.STRIDE];
        Arrays.fill(remap, -1);
        List<ModelMeshPart> parts = new ArrayList<>();
        for (var original : mesh.parts) {
            if (!included.contains(original.id)) { continue; }
            var indices = new ShortArray();
            for (short originalIndex : original.indices) {
                int old = Short.toUnsignedInt(originalIndex);
                if (remap[old] < 0) {
                    remap[old] = vertices.size / RigidGlb.STRIDE;
                    int at = vertices.size;
                    vertices.addAll(mesh.vertices, old * RigidGlb.STRIDE, RigidGlb.STRIDE);
                    point.set(vertices.get(at), vertices.get(at + 1), vertices.get(at + 2)).mul(placement);
                    vertices.set(at, point.x); vertices.set(at + 1, point.y); vertices.set(at + 2, point.z);
                    point.set(vertices.get(at + 3), vertices.get(at + 4), vertices.get(at + 5)).mul(normals).nor();
                    vertices.set(at + 3, point.x); vertices.set(at + 4, point.y); vertices.set(at + 5, point.z);
                }
                indices.add((short) remap[old]);
            }
            var part = new ModelMeshPart();
            part.id = prefix + original.id;
            part.primitiveType = original.primitiveType;
            part.indices = indices.toArray();
            parts.add(part);
        }
        if (parts.isEmpty()) { return; }
        copy.vertices = vertices.toArray();
        copy.parts = parts.toArray(ModelMeshPart[]::new);
        result.meshes.add(copy);
        var copiedNode = new ModelNode();
        copiedNode.id = prefix + node.id; copiedNode.meshId = copy.id;
        copiedNode.children = new ModelNode[0];
        List<ModelNodePart> nodeParts = new ArrayList<>();
        for (var original : node.parts) {
            if (parts.stream().noneMatch(part -> part.id.equals(prefix + original.meshPartId))) { continue; }
            var part = new ModelNodePart();
            part.meshPartId = prefix + original.meshPartId;
            part.materialId = original.materialId;
            nodeParts.add(part);
        }
        copiedNode.parts = nodeParts.toArray(ModelNodePart[]::new);
        result.nodes.add(copiedNode);
    }

    private static void require(boolean condition, String message) {
        if (!condition) { throw new IllegalArgumentException(message); }
    }
}
