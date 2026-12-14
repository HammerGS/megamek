/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g3d.utils.MeshPartBuilder;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Vector3;

/**
 * Falls and the spray where they land. A fall starts on its pool's surface where the water was pulled back from its
 * crest, curves over the crest and follows the path of thrown water, level at first and ever steeper, to land a short
 * way out in the receiving pool, into which it spreads. Across the mouth the curtain bulges gently in streams. Falls
 * that run on round a corner share their crest's point and tangent there (see {@link BoardSurface.Crest}), so their
 * sheets, patterns and spray carry on round it without a gap or a seam.
 */
final class GpuWaterfall {
    /** How far out a fall lands per unit of drop, and the bounds of that throw at hex scale 1, in world units. */
    private static final float THROW = .16f;
    private static final float MIN_THROW = 1.5f;
    private static final float MAX_THROW = 7;
    /** Rows along the thrown path, and columns across the mouth per waterline segment. */
    private static final int ROWS = 8;
    private static final int COLUMNS = 2;
    /** Outward bulge of the streams at the landing, in world units at hex scale 1. */
    private static final float BULGE = .7f;
    /** Share of a mouth over which a fall's free side frays out. */
    private static final float FRAY = .12f;
    /**
     * World units of sheet per unit of U at hex scale 1. The fall shader's patterns repeat with every whole unit of U,
     * so a corner that fixes U's fraction joins them without a seam.
     */
    private static final float U_LENGTH = 8;
    /** Speed in metres per second at the lip of the lava sheet at standard gravity. */
    private static final float LAVA_INLET = 2.4f;
    // Both the torn edges and the splash below them sample the discharge at the time of release.
    private static final float STAGGER_X = .024f, STAGGER_Y = .033f;
    private static final float SURGE = .54f, FOLD = .22f, RIPPLE = .095f, WARP = .68f;
    private static final float SURGE_RATE = 2.13f, FOLD_RATE = -2.73f, RIPPLE_RATE = 4.47f, WARP_RATE = .77f;
    private static final float SPLIT = .255f;
    static final String LAVA_DISCHARGE = "const vec2 LAVA_STAGGER = vec2(" + STAGGER_X + ", " + STAGGER_Y + ");\n"
          + "const vec4 LAVA_WAVES = vec4(" + SURGE + ", " + FOLD + ", " + RIPPLE + ", " + WARP + ");\n"
          + "const vec4 LAVA_RATES = vec4(" + SURGE_RATE + ", " + FOLD_RATE + ", " + RIPPLE_RATE + ", " + WARP_RATE + ");\n"
          + "const float LAVA_SPLIT = " + SPLIT + ";";

    private GpuWaterfall() { }

    private static float thrown(float height) {
        return Math.clamp(THROW * height, MIN_THROW * BoardGeometry.hexScale(), MAX_THROW * BoardGeometry.hexScale());
    }

    /** Radius over which a fall spreads into the water it lands in. */
    private static float fillet(float top, float bottom) {
        return Math.min(.5f * BoardSurface.fallLip(top, bottom), .1f * (top - bottom));
    }

    /** Where the water pouring over the crest at {@code s} meets the pool below. */
    static Vector3 landing(BoardSurface surface, BoardSurface.Side drop, float s) {
        BoardSurface.Crest crest = surface.crest(drop);
        Vector3 point = crest.point(s);
        point.mulAdd(crest.normal(s), thrown(BoardGeometry.waterZ(surface.tile) - drop.lowA()));
        point.z = surface.receivingHeight(drop, point.x, point.y);
        return point;
    }

    /**
     * The curtain's vertices, column by column along the crest from {@code a} to {@code b}, each row by row down the
     * thrown path. Row zero lies on the pool's pulled-back edge; the last row lies on the receiving surface.
     */
    static Vector3[][] grid(BoardSurface surface, BoardSurface.Side drop) {
        BoardSurface.Crest crest = surface.crest(drop);
        float top = surface.tile.frozen() ? BoardGeometry.surfaceZ(surface.tile) : BoardGeometry.waterZ(surface.tile);
        float bottom = drop.lowA(), height = Math.max(.001f, top - bottom);
        float lip = BoardSurface.fallLip(top, bottom), thrown = thrown(height);
        float fillet = fillet(top, bottom);
        // The path: level from the pool's edge to the crest, then z = top - height u², x growing with u, down to where
        // a quadratic fillet takes it tangentially onto the receiving surface.
        float end = (float) Math.sqrt((height - fillet) / height);
        int rows = ROWS + 5;
        float[] z = new float[rows], fall = new float[rows];
        z[0] = top;
        z[1] = top;
        for (int k = 1; k <= ROWS; k++) {
            float u = end * k / ROWS;
            z[k + 1] = top - height * u * u;
            fall[k + 1] = u * u;
        }
        float pz = z[ROWS + 1];
        for (int k = 1; k <= 3; k++) {
            float v = k / 3f, w = 1 - v;
            z[ROWS + 1 + k] = w * w * pz + v * v * bottom + 2 * w * v * bottom;
            fall[ROWS + 1 + k] = 1;
        }
        int columns = BoardSurface.SHORE_SEGMENTS * COLUMNS;
        // Streams bulge out as the water falls, easing to nothing at the ends, so shared corners stay exact and smooth.
        float phase = MathUtils.sin(crest.a().x * .173f + crest.a().y * .291f) * 43758.547f;
        phase -= (float) Math.floor(phase);
        Vector3[][] result = new Vector3[columns + 1][rows];
        for (int i = 0; i <= columns; i++) {
            float s = i / (float) columns, envelope = MathUtils.sin(MathUtils.PI * s);
            float stream = envelope * envelope * (.6f * MathUtils.sin(MathUtils.PI2 * (s * 1.7f + phase))
                  + .4f * MathUtils.sin(MathUtils.PI2 * (s * 3.9f + phase * 1.9f)));
            Vector3 base = crest.point(s), direction = crest.normal(s);
            if (surface.tile.frozen()) { base.z = top; }
            float localLip = surface.lipWidth(drop.edge(), s, lip);
            float landing = offset(localLip, height, fillet, thrown, rows - 1);
            float landingX = base.x + direction.x * landing, landingY = base.y + direction.y * landing;
            float landingZ = surface.receivingHeight(drop, landingX, landingY);
            for (int r = 0; r < rows; r++) {
                float offset = offset(localLip, height, fillet, thrown, r)
                      + stream * BULGE * BoardGeometry.hexScale() * (float) Math.pow(fall[r], .65f);
                float descent = (top - z[r]) / height;
                result[i][r] = new Vector3(base.x, base.y, base.z + (landingZ - base.z) * descent).mulAdd(direction, offset);
            }
        }
        // Where the water leaves the pool the sheet starts exactly on the pool's pulled-back edge, straight between the
        // edge's points like the surface itself.
        for (int i = 1; i < columns; i += 2) {
            result[i][0].set(result[i - 1][0]).lerp(result[i + 1][0], .5f);
        }
        return result;
    }

    /** A channel across the uninterrupted lip. Neighbours share their outer column even below the lip. */
    record Stream(int first, Vector3[][] columns, boolean freeA, boolean freeB) {
        float thickness(int column) {
            int last = columns.length - 1;
            float depth = Math.min(freeA ? column : last, freeB ? last - column : last);
            return Math.min(1, depth / (last / 2));
        }

        /** Only the foot of each column survives the terrain build. The sheet uses these same UVs. */
        Landing[] landings(float[] across) {
            Landing[] result = new Landing[columns.length];
            float[] times = new float[columns[0].length];
            for (int i = 0; i < columns.length; i++) {
                lavaTimes(columns[i], times);
                Vector3 foot = columns[i][times.length - 1];
                float stagger = (foot.x * STAGGER_X + foot.y * STAGGER_Y) / BoardRelief.metres(1);
                result[i] = new Landing(foot, across[first + i], times[times.length - 1] + stagger, thickness(i));
            }
            return result;
        }
    }

    record Landing(Vector3 point, float across, float delay, float thickness) {
        /** Interpolate the same attributes as the last row of triangles, before the pool hides the split. */
        static float sample(Landing[] edge, float fraction, float seconds, Vector3 origin) {
            float column = fraction * (edge.length - 1);
            int index = Math.min((int) column, edge.length - 2);
            float t = column - index;
            Landing a = edge[index], b = edge[index + 1];
            origin.set(a.point).lerp(b.point, t);
            return lavaRim(BoardRelief.lerp(a.across, b.across, t), BoardRelief.lerp(a.delay, b.delay, t) - seconds,
                  BoardRelief.lerp(a.thickness, b.thickness, t));
        }
    }

    /** Signed thickness inside the moving rim in magmaFall. The fine texture tears only affect its skin. */
    static float lavaRim(float across, float time, float thickness) {
        float u = across * MathUtils.PI2;
        float surge = SURGE * MathUtils.sin(u + SURGE_RATE * time + WARP * MathUtils.sin(u + WARP_RATE * time))
              + FOLD * MathUtils.cos(2 * u + FOLD_RATE * time) + RIPPLE * MathUtils.sin(3 * u + RIPPLE_RATE * time);
        return thickness - Math.clamp(SPLIT + surge, -.32f, .86f);
    }

    static List<Stream> streams(BoardSurface surface, BoardSurface.Side drop) {
        Vector3[][] base = grid(surface, drop);
        if (!surface.tile.liquid().molten() || surface.tile.frozen()) {
            return List.of(new Stream(0, base, !surface.fallJoins(drop, true), !surface.fallJoins(drop, false)));
        }
        // Pick stable channels on the board, independent of detail level, camera and hex scale.
        var at = surface.tile.coords();
        Random random = new Random(at.getX() * 73856093L ^ at.getY() * 19349663L ^ drop.edge() * 83492791L);
        // Most of the discharge follows one broad channel. A shallow shoulder can peel off again.
        int width = base.length - 1;
        int left = 4 + random.nextInt(6), right = width - 4 - random.nextInt(6);
        List<Stream> result = new ArrayList<>(4);
        int first = 0;
        for (int last : new int[] { left, right, width }) {
            if (last - first >= 7 && (first == 0 || last == width) && random.nextBoolean()) {
                int fork = first + 3 + random.nextInt(last - first - 5);
                result.add(lavaStream(surface, drop, base, first, fork, random));
                first = fork;
            }
            result.add(lavaStream(surface, drop, base, first, last, random));
            first = last;
        }
        return result;
    }

    /** The envelope of a stream at full discharge. The centre carries farther than its edges. Interior
     * boundaries coincide so melt can flow across them, while the outside contracts towards the pool. */
    private static Stream lavaStream(BoardSurface surface, BoardSurface.Side drop, Vector3[][] base,
          int first, int last, Random random) {
        int end = base[0].length - 1;
        Vector3[][] stream = new Vector3[last - first + 1][end + 1];
        int core = Math.round(first + (.35f + .30f * random.nextFloat()) * (last - first));
        float mass = BoardRelief.smooth((last - first - 3) / 7f);
        float delay = .06f + .34f * random.nextFloat() + .18f * mass;
        float pinch = .35f + .27f * random.nextFloat() - .22f * mass;
        float reach = BoardRelief.metres(.22f + 1.2f * random.nextFloat() + .65f * mass);
        float phase = random.nextFloat() * MathUtils.PI2;
        var crest = surface.crest(drop);
        boolean joinA = surface.fallJoins(drop, true), joinB = surface.fallJoins(drop, false);
        for (int i = first; i <= last; i++) {
            Vector3[] column = stream[i - first];
            column[0] = base[i][0];
            column[1] = base[i][1];
            Vector3 outward = crest.normal(i / (float) (base.length - 1));
            float edge = (i - core) / (float) (i < core ? core - first : last - core);
            float bulge = 1 - edge * edge;
            boolean bank = i < core ? first == 0 && !joinA : last == base.length - 1 && !joinB;
            // A shared corner must keep the position and flight time of the neighbouring mouth.
            float free = 1;
            if (joinA) { free *= BoardRelief.smooth(i / 3f); }
            if (joinB) { free *= BoardRelief.smooth((base.length - 1 - i) / 3f); }
            float gather = (i < base.length / 2 ? joinA : joinB) ? 0 : .22f;
            for (int r = 2; r <= end; r++) {
                float t = Math.min(1, (r - 1f) / ROWS);
                float split = free * BoardRelief.smooth((t - delay) / .49f);
                float spread = Math.max(0, r - ROWS - 1) / 3f;
                float ripple = MathUtils.sin(phase + t * 11 + edge * 1.5f);
                float narrow = Math.clamp(pinch + .17f * ripple - .24f * spread, .06f, .85f);
                Vector3 p = new Vector3(base[i][r]).lerp(base[core][r], split * narrow * (bank ? 1 : bulge));
                p.lerp(base[base.length / 2][r], gather * t);
                p.mulAdd(outward, split * bulge * (reach + BoardRelief.metres(.19f * ripple)));
                column[r] = p;
            }
            Vector3 foot = column[end];
            float height = column[1].z - foot.z;
            float dz = surface.receivingHeight(drop, foot.x, foot.y) - foot.z;
            for (int r = 2; r <= end; r++) {
                column[r].z += dz * (column[1].z - column[r].z) / height;
            }
        }
        return new Stream(first, stream, first > 0 || !joinA, last < base.length - 1 || !joinB);
    }

    /** Integrate ds/v along the rounded path. Adjacent mouths share time zero at the crest. */
    private static void lavaTimes(Vector3[] path, float[] times) {
        float metre = BoardRelief.metres(1), speed = LAVA_INLET;
        times[0] = -path[0].dst(path[1]) / (metre * LAVA_INLET);
        times[1] = 0;
        for (int r = 2; r < path.length; r++) {
            float distance = path[r].dst(path[r - 1]) / metre;
            float fallen = Math.max(0, path[1].z - path[r].z) / metre;
            float next = (float) Math.sqrt(LAVA_INLET * LAVA_INLET + 2 * BoardAtmosphere.STANDARD_GRAVITY * fallen);
            times[r] = times[r - 1] + 2 * distance / (speed + next);
            speed = next;
        }
    }

    /** Horizontal distance down the same thrown path, with a lip that can taper into a free bank. */
    private static float offset(float lip, float height, float fillet, float thrown, int row) {
        if (row == 0) { return -lip; }
        // Stay level through the rock's shared crest. Descending behind it cuts the sheet through the ledge.
        float end = (float) Math.sqrt((height - fillet) / height);
        if (row <= ROWS + 1) { return thrown * end * (row - 1) / ROWS; }
        float px = thrown * end;
        float control = px + fillet * thrown / (2 * height * end);
        float v = (row - ROWS - 1) / 3f, w = 1 - v;
        return w * w * px + 2 * w * v * control + v * v * (control + .8f * fillet);
    }

    /**
     * One fall. Vertex colour: red how far down the drop a vertex lies, green how far inside its frayed sides (0 at a
     * free end, 1 from a little inside it and all the way to an end shared with the next fall), blue the drop in four
     * levels and alpha the pool's agitation there, so the crest starts out exactly like the water it leaves. U runs
     * along the crest and on round corners shared with other falls, V with world height, as the authored animation
     * expects. Molten falls use V for travel time along the thrown path, and red for the transition to the pools.
     */
    static void sheet(MeshPartBuilder mesh, BoardSurface surface, BoardSurface.Side drop, GpuWaterShader.Field field,
          List<Stream> streams) {
        float[] across = across(surface, drop);
        for (Stream stream : streams) {
            strip(mesh, surface, drop, field, stream, across);
        }
    }

    static float[] across(BoardSurface surface, BoardSurface.Side drop) {
        float unit = surface.tile.liquid().molten() ? BoardRelief.metres(11) : U_LENGTH * BoardGeometry.hexScale();
        return across(surface.crest(drop), !surface.fallJoins(drop, true), !surface.fallJoins(drop, false), unit);
    }

    private static void strip(MeshPartBuilder mesh, BoardSurface surface, BoardSurface.Side drop,
          GpuWaterShader.Field field, Stream stream, float[] across) {
        var crest = surface.crest(drop);
        Vector3[][] grid = stream.columns();
        int columns = grid.length - 1, rows = grid[0].length;
        float top = BoardGeometry.waterZ(surface.tile), height = Math.max(.001f, top - drop.lowA());
        float repeat = 48 * BoardGeometry.hexScale();
        boolean freeA = stream.freeA(), freeB = stream.freeB();
        boolean lava = surface.tile.liquid().molten();
        float[] times = lava ? new float[rows] : null;
        Color data = new Color(0, 0, Math.min(1, height / (GpuWaterShader.DEPTH_RANGE * BoardGeometry.level())), 0);
        short[][] index = new short[columns + 1][rows];
        Vector3 alongMouth = new Vector3(), alongPath = new Vector3(), normal = new Vector3();
        for (int i = 0; i <= columns; i++) {
            if (lava) { lavaTimes(grid[i], times); }
            Vector3 foot = grid[i][rows - 1];
            for (int r = 0; r < rows; r++) {
                Vector3 p = grid[i][r];
                // At a corner shared with the next fall both sheets turn their normal on the crest's own tangent there,
                // so the shading runs on.
                if (i == 0 && !freeA) {
                    alongMouth.set(crest.startTangent());
                } else if (i == columns && !freeB) {
                    alongMouth.set(crest.endTangent());
                } else {
                    alongMouth.set(grid[Math.min(i + 1, columns)][r]).sub(grid[Math.max(i - 1, 0)][r]);
                }
                alongPath.set(grid[i][Math.min(r + 1, rows - 1)]).sub(grid[i][Math.max(r - 1, 0)]);
                float s = i / (float) columns;
                // A free bank tapers the lip to zero, so its first two vertices coincide. The limiting path
                // still leaves the crest horizontally outward; keep the mouth's slope when crossing it below.
                if (r == 0 && alongPath.isZero()) {
                    alongPath.set(crest.normal((stream.first() + i) / (float) (across.length - 1)));
                }
                // Down the path crossed with along the crest faces away from the wall and up over the crest.
                normal.set(alongPath).crs(alongMouth).nor();
                data.r = Math.clamp((top - p.z) / height, 0, 1);
                data.g = Math.min(freeA ? Math.min(1, s / FRAY) : 1, freeB ? Math.min(1, (1 - s) / FRAY) : 1);
                data.a = field == null ? 0 : field.agitation(p);
                float v = p.z / repeat;
                if (lava) {
                    v = times[r];
                    data.r = Math.min(1, Math.min(p.dst(grid[i][0]), p.dst(foot)) / BoardRelief.metres(1.6f));
                    // Thickness rises from either seam to the stream's core. Keep the full width
                    // at the inlet and at a shared corner, and ease into the split during free fall.
                    data.g = 1 - (1 - stream.thickness(i)) * BoardRelief.smooth((r - 1) / 4.5f);
                }
                index[i][r] = mesh.vertex(new MeshPartBuilder.VertexInfo().setPos(p).setNor(normal)
                      .setUV(across[stream.first() + i], v).setCol(data));
            }
        }
        for (int i = 0; i < columns; i++) {
            for (int r = 0; r + 1 < rows; r++) {
                mesh.rect(index[i][r], index[i][r + 1], index[i + 1][r + 1], index[i + 1][r]);
            }
        }
    }

    /**
     * U at each column, growing with the length of the crest. Where the next fall carries on, U's fraction there is
     * the corner's own, which the sheet on the other side shares whichever hex draws it; between two such corners the
     * sheet stretches by at most half a unit to meet both.
     */
    static float[] across(BoardSurface.Crest crest, boolean freeA, boolean freeB, float unit) {
        int columns = BoardSurface.SHORE_SEGMENTS * COLUMNS;
        Vector3[] line = new Vector3[columns + 1];
        for (int i = 0; i <= columns; i++) { line[i] = crest.point(i / (float) columns); }
        return across(line, crest, freeA, freeB, unit);
    }

    private static float[] across(Vector3[] line, BoardSurface.Crest crest, boolean freeA, boolean freeB, float unit) {
        int columns = line.length - 1;
        float[] result = new float[columns + 1];
        for (int i = 1; i <= columns; i++) {
            Vector3 a = line[i - 1], b = line[i];
            result[i] = result[i - 1] + (float) Math.hypot(b.x - a.x, b.y - a.y) / unit;
        }
        float span = Math.max(result[columns], 1e-4f), start = 0, stretched = span;
        if (!freeA) {
            start = fraction(crest.a());
            if (!freeB) {
                float miss = fraction(crest.b()) - (start + span);
                stretched = span + miss - Math.round(miss);
                if (stretched < .5f) { stretched += 1; }
            }
        } else if (!freeB) {
            start = fraction(crest.b()) + (float) Math.ceil(span) - span;
        }
        for (int i = 0; i <= columns; i++) { result[i] = start + result[i] * stretched / span; }
        return result;
    }

    /** A corner's own fraction of U: any sheet that ends there computes the same one. */
    private static float fraction(Vector3 corner) {
        int hash = Float.floatToIntBits(corner.x) * 73856093 ^ Float.floatToIntBits(corner.y) * 19349663;
        hash ^= hash >>> 15;
        hash *= 0x2c1b3c6d;
        return (hash >>> 8) / (float) (1 << 24);
    }

    /** Fastest launch at 1 g that the spray's vertex colour encodes, in metres per second. */
    static final float SPRAY_SPEED = 20;

    /**
     * Spray where a fall lands: white water bursting up in dense puffs, bright droplets flung out in arcs, both falling
     * back into the pool, and mist that billows up and drifts away, all along the landing and on to the corners it
     * shares with the next fall, whose spray carries on from there. Each particle is one camera-facing quad that the
     * vertex shader launches on a loop, so nothing runs on the CPU per frame. Vertex data: position the launch point,
     * normal the launch direction, UV the quad's corner; colour red a phase, green a size, blue the launch speed as a
     * share of {@link #SPRAY_SPEED}, alpha the kind (0 a puff, a half a droplet, 1 mist). A taller fall throws its
     * spray higher and farther.
     */
    static void spray(MeshPartBuilder mesh, BoardSurface surface, BoardSurface.Side drop) {
        spray(surface, drop, (origin, direction, data) -> {
            short first = mesh.vertex(corner(origin, direction, 0, 0, data));
            short second = mesh.vertex(corner(origin, direction, 1, 0, data));
            mesh.rect(first, second, mesh.vertex(corner(origin, direction, 1, 1, data)),
                  mesh.vertex(corner(origin, direction, 0, 1, data)));
        });
    }

    /** The generator reuses its vectors and colour. Each renderer copies the launch into its own vertex format. */
    interface SpraySink {
        void launch(Vector3 origin, Vector3 direction, Color data);
    }

    static void spray(BoardSurface surface, BoardSurface.Side drop, SpraySink sink) {
        BoardSurface.Crest crest = surface.crest(drop);
        float metre = BoardRelief.metres(1), height = BoardGeometry.waterZ(surface.tile) - drop.lowA();
        float fall = Math.max(height, metre) / metre;
        float length = 0;
        Vector3 previous = landing(surface, drop, 0);
        for (int i = 1; i <= 8; i++) {
            Vector3 next = landing(surface, drop, i / 8f);
            length += previous.dst(next);
            previous = next;
        }
        if (length <= .001f * metre) { return; }
        // The releasing pool supplies the spray. A shallow stream over a wide ledge only carries a
        // rivulet's volume, regardless of how deep the receiving pool is. Keep the same crest joins.
        float pouring = BoardSurface.pouring(surface.tile.waterDepth(), length);
        float width = pouring / metre;
        float energy = (float) Math.sqrt(pouring / Math.max(length, metre));
        int puffs = Math.clamp(Math.round(width / .3f), 4, 80);
        int droplets = Math.clamp(Math.round(width / .35f), 3, 64);
        int mists = Math.clamp(Math.round(width / 2.5f), 1, 12);
        // A free side's spray thins out like the side itself; where the next fall carries on it reaches the corner.
        float from = surface.fallJoins(drop, true) ? 0 : FRAY / 2;
        float to = surface.fallJoins(drop, false) ? 1 : 1 - FRAY / 2;
        Random random = new Random(Float.floatToIntBits(crest.a().x) * 31L + Float.floatToIntBits(crest.a().y));
        Color data = new Color();
        Vector3 direction = new Vector3(), origin = new Vector3();
        for (int i = 0; i < puffs + droplets + mists; i++) {
            float kind = i < puffs ? 0 : i < puffs + droplets ? .5f : 1;
            float s = from + (to - from) * random.nextFloat();
            Vector3 inward = crest.normal(s), along = crest.tangent(s);
            origin.set(landing(surface, drop, s))
                  .mulAdd(inward, (random.nextFloat() - .3f) * (kind == 1 ? 2.5f : 1.2f) * metre);
            float speed;
            if (kind == 1) {
                // Buoyant mist rises slowly and spreads out over the pool.
                direction.set(inward).scl(.4f + .5f * random.nextFloat())
                      .mulAdd(along, (random.nextFloat() - .5f) * .6f).add(0, 0, 1).nor();
                speed = .6f + .8f * random.nextFloat();
            } else {
                // Puffs burst up close to the fall, some back against it; droplets fly farther out over the pool.
                boolean droplet = kind > 0;
                direction.set(inward).scl(droplet ? .2f + random.nextFloat() : random.nextFloat() * .9f - .35f)
                      .mulAdd(along, (random.nextFloat() - .5f) * (droplet ? .9f : .5f))
                      .add(0, 0, (droplet ? .9f : 1.3f) + .6f * random.nextFloat()).nor();
                float share = droplet ? .2f + .35f * random.nextFloat() : .12f + .28f * random.nextFloat();
                float rise = Math.clamp(fall * share, 1.2f, 14);
                // Encode at 1 g; the vertex shader scales launch speed with live gravity without rebuilding meshes.
                speed = (float) Math.sqrt(2 * BoardAtmosphere.STANDARD_GRAVITY * rise) / direction.z;
            }
            data.set(random.nextFloat(), random.nextFloat() * energy, Math.min(1, speed * energy / SPRAY_SPEED), kind);
            sink.launch(origin, direction, data);
        }
    }

    /** Highest the spray over a landing reaches above it, its puffs included, for a fall of this height. */
    static float sprayHeight(float height) {
        float metre = BoardRelief.metres(1);
        return Math.min(height * .55f, 14 * metre) + 5 * metre;
    }

    /** Farthest the spray flies out from where a fall lands, for the chunk's bounds. */
    static float sprayReach() {
        return 14 * BoardRelief.metres(1);
    }

    private static MeshPartBuilder.VertexInfo corner(Vector3 origin, Vector3 direction, float u, float v, Color data) {
        return new MeshPartBuilder.VertexInfo().setPos(origin).setNor(direction).setUV(u, v).setCol(data);
    }

    /**
     * The spray's dedicated vertex shader: each vertex flies its particle along its arc and opens the camera-facing
     * quad around it. The particle's age replaces its vertex colour on the way to the fragment shader.
     */
    static String vertex(String source) {
        String spray = GpuShaderSource.read("water-spray.glsl").replace("@SPRAY_SPEED@", Float.toString(SPRAY_SPEED))
              .replace("@STANDARD_GRAVITY@", Float.toString(BoardAtmosphere.STANDARD_GRAVITY));
        String main = "void main() {", anchor = "gl_Position = u_projViewTrans * pos;";
        return insertOnce(insertOnce(source, main, spray + "\n" + main), anchor, "waterSpray(pos);\n" + anchor);
    }

    private static String insertOnce(String source, String anchor, String replacement) {
        return GpuShaderSource.replaceOnce(source, anchor, replacement, "water vertex");
    }
}
