/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.megamek.render.math.Color;
import org.megamek.render.math.MathUtils;
import org.megamek.render.math.Vector3;

/**
 * Falls and the spray where they land. A fall starts on its pool's surface where the water was pulled back from its
 * crest, curves over the crest and follows the path of thrown water, level at first and ever steeper, to land a short
 * way out in the receiving pool, into which it spreads. Across the mouth the curtain bulges gently in streams. Falls
 * that run on round a corner share their crest's point and tangent there (see {@link BoardSurface.Crest}), so their
 * sheets, patterns and spray carry on round it without a gap or a seam.
 */
final class GpuWaterfall {
    /** Position, normal, UV and the four independent sheet channels, before a renderer packs them. */
    static final int SHEET_FLOATS = 12;
    /** How far out a fall lands per unit of drop, and the bounds of that throw at hex scale 1, in world units. */
    private static final float THROW = .16f;
    private static final float MIN_THROW = 1.5f;
    private static final float MAX_THROW = 7;
    /** Rows along the thrown path, and columns across the mouth per waterline segment. */
    private static final int ROWS = 8;
    private static final int COLUMNS = 2;
    /** Outward bulge of the streams at the landing, in world units at hex scale 1. */
    private static final float BULGE = .7f;
    /** Speed in metres per second at the lip of the lava sheet at standard gravity. */
    private static final float LAVA_INLET = 2.4f;
    /** Water falls six metres per board level, independent of the map's vertical exaggeration. */
    static final float METRES_PER_LEVEL = 6;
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
            // Sample the final, deflected footprint. On a graded pool even the small
            // bulge can put the visible tip and all of its spray above the water.
            float bulge = stream * BULGE * BoardGeometry.hexScale();
            float landing = offset(localLip, height, fillet, thrown, rows - 1) + bulge;
            float landingX = base.x + direction.x * landing, landingY = base.y + direction.y * landing;
            float landingZ = surface.receivingHeight(drop, landingX, landingY);
            for (int r = 0; r < rows; r++) {
                float offset = offset(localLip, height, fillet, thrown, r)
                      + bulge * (float) Math.pow(fall[r], .65f);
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
                lavaFlightTimes(columns[i], times);
                Vector3 foot = columns[i][times.length - 1];
                float stagger = (foot.x * STAGGER_X + foot.y * STAGGER_Y) / BoardRelief.metres(1);
                result[i] = new Landing(foot, across[first + i], times[times.length - 1] + stagger, thickness(i));
            }
            return result;
        }
    }

    record Landing(Vector3 point, float across, float delay, float thickness) {
        Landing lerp(Landing other, float t) {
            return new Landing(point.cpy().lerp(other.point, t), BoardRelief.lerp(across, other.across, t),
                  BoardRelief.lerp(delay, other.delay, t), BoardRelief.lerp(thickness, other.thickness, t));
        }

        static Landing at(Landing[] edge, float fraction) {
            float column = fraction * (edge.length - 1);
            int index = Math.min((int) column, edge.length - 2);
            return edge[index].lerp(edge[index + 1], column - index);
        }

        float load(float seconds) {
            return lavaLoad(across, delay - seconds, thickness);
        }

        /** Interpolate the same attributes as the last row of triangles, before the pool hides the split. */
        static float sample(Landing[] edge, float fraction, float seconds, Vector3 origin) {
            float column = fraction * (edge.length - 1);
            int index = Math.min((int) column, edge.length - 2);
            float t = column - index;
            Landing a = edge[index], b = edge[index + 1];
            origin.set(a.point).lerp(b.point, t);
            return lavaLoad(BoardRelief.lerp(a.across, b.across, t), BoardRelief.lerp(a.delay, b.delay, t) - seconds,
                  BoardRelief.lerp(a.thickness, b.thickness, t));
        }
    }

    private static float lavaLoad(float across, float time, float thickness) {
        return BoardRelief.smooth(lavaRim(across, time, thickness) / .80f);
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

    /** Viscous lava follows the rounded rock. Integrate ds/v along its path. */
    private static void lavaFlightTimes(Vector3[] path, float[] times) {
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

    static float verticalMetre() { return BoardGeometry.level() / METRES_PER_LEVEL; }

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

    /** One terrain build shares the same footprint and flight times between both faces, spray and pool foam. */
    record Sheet(List<Stream> streams, float[] across, float rate, float margin, float[][] times, Landing[] landings) {
        float start() { return streams.getFirst().freeA ? margin : 0; }
        float end() { return streams.getFirst().freeB ? 1 - margin : 1; }

        Landing at(float s) {
            return Landing.at(landings, s);
        }

        void draw(BoardMeshWriter mesh, BoardSurface surface, BoardSurface.Side drop, WaterField.Pools pools) {
            for (Stream stream : streams) {
                strip(mesh, surface, drop, pools, stream, this);
            }
        }
    }

    static Sheet sheet(BoardSurface surface, BoardSurface.Side drop, float rate) {
        var streams = streams(surface, drop);
        float[] across = across(surface, drop);
        if (surface.tile.liquid().molten()) { return new Sheet(streams, across, 0, 0, null, null); }
        var crest = surface.crest(drop);
        float shoulder = crest.spillMargin(surface.tile.waterDepth());
        float margin = Math.max(shoulder, .04f + .42f * (1 - rate) * (1 - rate));
        Stream stream = streams.getFirst();
        Vector3[][] columns = stream.columns;
        float[][] times = new float[columns.length][columns[0].length];
        Landing[] landings = new Landing[columns.length];
        // Low points on the rocky sill carry more of the flow. Sample in metres so long crests
        // don't repeat a comb of identical streams. Both neighbours see the same sill at a join.
        float metre = BoardRelief.metres(1);
        float scale = 1 / (5 * metre);
        float height = BoardGeometry.waterZ(surface.tile) - drop.lowA();
        float reach = thrown(height);
        float gravity = verticalMetre() * BoardAtmosphere.STANDARD_GRAVITY;
        for (int i = 0; i < columns.length; i++) {
            float s = i / (columns.length - 1f);
            float bank = Math.min(stream.freeA ? s : 1, stream.freeB ? 1 - s : 1);
            float join = Math.min(stream.freeA ? 1 : s, stream.freeB ? 1 : 1 - s);
            var lip = columns[i][1];
            float channel = BoardRelief.gradient(lip.x * scale, lip.y * scale);
            float local = BoardRelief.lerp(.55f, rate, BoardRelief.smooth(join / .18f));
            float core = Math.clamp(.50f + .48f * local + .38f * channel, .27f, 1);
            // Surges can spread across the wet margin, but never over the raised rock.
            float opening = Math.min((bank - margin + .10f) / .24f, (bank - shoulder) * BoardSurface.SHORE_SEGMENTS);
            float thickness = core * BoardRelief.smooth(opening);
            float inlet = (1.2f + 5.8f * local) * (1 + .25f * channel);
            // Water leaves horizontally. Only the vertical drop sets its time in the air.
            // Use the actual water elevations, including a graded receiving surface.
            int foot = columns[i].length - 1;
            // Where the stream runs out, the last bit of river must meet the rock. Ending at
            // pool height instead leaves a gap through which the opposite bank is visible.
            if (!surface.farHex() && thickness < .20f) {
                Vector3 rock = surface.sill(drop, s);
                if (rock.z < lip.z) {
                    float top = lip.z, bottom = columns[i][foot].z;
                    lip.lerp(rock, 1 - BoardRelief.smooth(thickness / .20f));
                    for (int r = 2; r < foot; r++) {
                        float part = (columns[i][r].z - bottom) / (top - bottom);
                        columns[i][r].z = BoardRelief.lerp(bottom, lip.z, part);
                    }
                }
            }
            times[i][0] = -columns[i][0].dst(lip) / (metre * inlet);
            for (int r = 2; r <= foot; r++) {
                times[i][r] = (float) Math.sqrt(2 * Math.max(0, lip.z - columns[i][r].z) / gravity);
            }
            // Keep the current's forward momentum over the lip, then let drag turn it down
            // into the pool. u(1-u)^2 preserves both position and tangent at the landing.
            // Its minimum derivative is -1/3, so limiting the correction keeps the path forward.
            float extra = Math.clamp(inlet * times[i][foot] * metre - reach, 0, 2.2f * reach);
            Vector3 outward = crest.normal(s);
            for (int r = 2; r <= ROWS; r++) {
                float u = (r - 1f) / ROWS;
                columns[i][r].mulAdd(outward, extra * u * (1 - u) * (1 - u));
            }
            landings[i] = new Landing(columns[i][foot], across[i], times[i][foot], thickness);
        }
        return new Sheet(streams, across, rate, margin, times, landings);
    }

    static float[] across(BoardSurface surface, BoardSurface.Side drop) {
        boolean water = !surface.tile.liquid().molten();
        boolean freeA = !surface.fallJoins(drop, true), freeB = !surface.fallJoins(drop, false);
        var crest = surface.crest(drop);
        float[] result = across(crest, freeA, freeB, BoardRelief.metres(water ? 14 : 11));
        if (water && freeA && freeB) {
            float start = fraction(crest.a());
            for (int i = 0; i < result.length; i++) { result[i] += start; }
        }
        return result;
    }

    // Red is distance down the fall, green local thickness, blue supply and alpha the pool's agitation.
    // U follows the crest and V measures flight in seconds at 1 g, without clipping tall falls to pool depth.
    private static void strip(BoardMeshWriter mesh, BoardSurface surface, BoardSurface.Side drop,
          WaterField.Pools pools, Stream stream, Sheet sheet) {
        float[] across = sheet.across;
        var crest = surface.crest(drop);
        Vector3[][] grid = stream.columns();
        int columns = grid.length - 1, rows = grid[0].length;
        float top = BoardGeometry.waterZ(surface.tile), height = Math.max(.001f, top - drop.lowA());
        boolean freeA = stream.freeA(), freeB = stream.freeB();
        boolean lava = surface.tile.liquid().molten();
        float[] times = lava ? new float[rows] : null;
        Color data = new Color(0, 0, lava ? Math.min(1, height / (WaterField.DEPTH_RANGE * BoardGeometry.level()))
              : sheet.rate, 0);
        int[][] index = new int[columns + 1][rows];
        Vector3 alongMouth = new Vector3(), alongPath = new Vector3(), normal = new Vector3();
        for (int i = 0; i <= columns; i++) {
            if (lava) { lavaFlightTimes(grid[i], times); }
            else { times = sheet.times[i]; }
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
                // A free bank tapers the lip to zero, so its first two vertices coincide. The limiting path
                // still leaves the crest horizontally outward; keep the mouth's slope when crossing it below.
                if (r == 0 && alongPath.isZero()) {
                    alongPath.set(crest.normal((stream.first() + i) / (float) (across.length - 1)));
                }
                // Down the path crossed with along the crest faces away from the wall and up over the crest.
                normal.set(alongPath).crs(alongMouth).nor();
                // The approach shares its agitation with the river. Beyond the lip keep that
                // sample until the sheet takes over, without querying the pool below the fall.
                if (r <= 1 && !lava && pools != null) { data.a = pools.agitation(p); }
                if (lava) {
                    data.r = Math.min(1, Math.min(p.dst(grid[i][0]), p.dst(foot)) / BoardRelief.metres(1.6f));
                    // Thickness rises from either seam to the stream's core. Keep the full width
                    // at the inlet and at a shared corner, and ease into the split during free fall.
                    data.g = 1 - (1 - stream.thickness(i)) * BoardRelief.smooth((r - 1) / 4.5f);
                } else {
                    data.r = Math.clamp((grid[i][1].z - p.z) / (grid[i][1].z - foot.z), 0, 1);
                    data.g = sheet.landings[i].thickness;
                }
                index[i][r] = point(mesh, p, normal, across[stream.first() + i], times[r], data);
            }
        }
        for (int i = 0; i < columns; i++) {
            // Keep the approach tied to the pool. Beyond the crest omit permanently dry
            // strips altogether, so they cannot write depth in front of the cliff.
            boolean dry = !lava && sheet.landings[i].thickness == 0 && sheet.landings[i + 1].thickness == 0;
            int last = dry ? 1 : rows - 1;
            for (int r = 0; r < last; r++) {
                mesh.quad(index[i][r], index[i][r + 1], index[i + 1][r + 1], index[i + 1][r]);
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
     * normal the launch direction, signed UV the landing coordinate and time, with signs selecting the quad's corner.
     * Colour red a phase, green local thickness, blue the launch speed as a
     * share of {@link #SPRAY_SPEED}, alpha the kind (0 a puff, a half a droplet, 1 mist). A taller fall throws its
     * spray higher and farther.
     */
    static void spray(BoardMeshWriter mesh, BoardSurface surface, BoardSurface.Side drop, Sheet sheet) {
        spray(surface, drop, sheet, (hit, direction, data) -> {
            float u = hit.across + 1, v = hit.delay + 1;
            mesh.quad(point(mesh, hit.point, direction, -u, -v, data), point(mesh, hit.point, direction, u, -v, data),
                  point(mesh, hit.point, direction, u, v, data), point(mesh, hit.point, direction, -u, v, data));
        });
    }

    /** The generator reuses its vectors and colour. Each renderer copies the launch into its own vertex format. */
    interface SpraySink {
        void launch(Landing hit, Vector3 direction, Color data);
    }

    private static Random sprayRandom(Vector3 origin) {
        return new Random(Float.floatToIntBits(origin.x) * 31L + Float.floatToIntBits(origin.y));
    }

    /** Project the incoming jet along the exposed rock face. A square hit turns up and fans
     * both ways, while a grazing hit carries most of its speed along the shoulder. */
    static void spray(BoardSurface surface, WaterField.Breaker rock, SpraySink sink) {
        var point = rock.point();
        var n = rock.outward();
        var flow = rock.flow();
        float incidence = -flow.dot(n);
        float metre = BoardRelief.metres(1);
        int bursts = Math.round(rock.span() / metre * incidence * 10);
        if (bursts == 0) { return; }
        var random = sprayRandom(point);
        float across = (point.y * flow.x - point.x * flow.y) / BoardGeometry.width();
        float thickness = .69f + .22f * incidence;
        var direction = new Vector3();
        var data = new Color();
        float rebound = 1.06f * incidence;
        for (int i = 0; i < 4 * bursts; i++) {
            boolean bead = i >= bursts;
            float fan = (random.nextFloat() - .5f) * 2.2f * incidence;
            float lift = .38f + incidence * (.42f + .71f * random.nextFloat());
            direction.set(flow.x + rebound * n.x - fan * n.y, flow.y + rebound * n.y + fan * n.x, lift).nor();
            float speed = (3.5f + (bead ? 3.6f : 1.9f) * random.nextFloat()) * (.7f + .3f * incidence);
            data.set(random.nextFloat(), thickness, speed / SPRAY_SPEED, bead ? .5f : 0);
            launch(surface, sink, point, across, direction, data);
        }
    }

    /** Measure the slope under this arc. The negative delay slot carries the downhill grade. */
    private static void launch(BoardSurface surface, SpraySink sink, Vector3 point, float across,
          Vector3 direction, Color data) {
        float speed = data.b * SPRAY_SPEED;
        float travel = 2 * speed * speed * direction.z / BoardAtmosphere.STANDARD_GRAVITY;
        float length = BoardRelief.metres(travel);
        float end = surface.waterHeight(point.x + length * direction.x, point.y + length * direction.y);
        float run = travel * (float) Math.hypot(direction.x, direction.y);
        float grade = Math.max(.01f, (point.z - end) / (Math.max(.1f, run) * verticalMetre()));
        sink.launch(new Landing(point, across, -grade, data.g), direction, data);
    }

    /** A shallow roller at the foot of each rock shelf. Only launch where the actual sheet
     * drops into exposed water. A block interrupting the sheet has its own impact spray. */
    static void cascadeSpray(BoardSurface surface, int edge, BoardSurface.StreamSlope slope, SpraySink sink) {
        var line = surface.waterBoundary(edge);
        var flow = slope.flow();
        float metre = BoardRelief.metres(1);
        int columns = Math.round(line.getFirst().dst(line.getLast()) / (.34f * metre));
        var random = sprayRandom(line.getFirst());
        var direction = new Vector3();
        var data = new Color();
        for (int i = 0; i < 2 * columns; i++) {
            float t = (i % columns + random.nextFloat()) / columns;
            var point = line.getFirst().cpy().lerp(line.getLast(), t);
            float station = slope.ledgeDistance(point, i >= columns, true) + (random.nextFloat() - .5f) * .4f * metre;
            point.add(flow.x * station, flow.y * station, 0);
            point.z = BoardSurface.sampleHeight(surface.waterFaces, point.x, point.y, Float.NaN);
            if (!Float.isFinite(point.z) || point.z <= surface.height(point.x, point.y)) { continue; }
            float top = surface.waterHeight(point.x - 1.6f * metre * flow.x, point.y - 1.6f * metre * flow.y);
            float fall = (top - point.z) / verticalMetre();
            if (fall < .65f) { continue; }
            float speed = (float) Math.sqrt(2 * BoardAtmosphere.STANDARD_GRAVITY * fall);
            for (int j = 0; j < 4; j++) {
                float fan = 1.2f * (random.nextFloat() - .5f);
                direction.set(flow.x - fan * flow.y, flow.y + fan * flow.x, .65f + random.nextFloat()).nor();
                float rebound = .38f + (j == 0 ? .21f : .43f) * random.nextFloat();
                data.set(random.nextFloat(), .78f, speed * rebound / SPRAY_SPEED, j == 0 ? 0 : .5f);
                launch(surface, sink, point, t, direction, data);
            }
        }
    }

    /** A hydraulic jump throws low arcs downstream. Tie the spray to the same moving discharge as the boil. */
    static void spray(BoardSurface surface, WaterField.Impact jump, SpraySink sink) {
        Vector3 along = jump.to().cpy().sub(jump.from());
        along.z = 0;
        float width = along.len() / BoardRelief.metres(1);
        along.nor();
        Vector3 downstream = new Vector3(along.y, -along.x, 0);
        int puffs = Math.round(width * jump.rate() * 3.5f);
        int mist = Math.round(width * jump.rate() * .43f);
        var random = sprayRandom(jump.from());
        var direction = new Vector3();
        var data = new Color();
        for (int i = 0; i < 3 * puffs + mist; i++) {
            boolean vapour = i >= 3 * puffs;
            boolean bead = i >= puffs && !vapour;
            int column = vapour ? i - 3 * puffs : i % puffs;
            float t = (column + random.nextFloat()) / (vapour ? mist : puffs);
            Landing hit = jump.start().lerp(jump.end(), t);
            hit.point.mulAdd(downstream, jump.advance(t));
            hit.point.z = surface.waterHeight(hit.point.x, hit.point.y);
            direction.set(downstream).scl(.46f + random.nextFloat())
                  .mulAdd(along, random.nextFloat() - .5f).add(0, 0, .72f + random.nextFloat()).nor();
            float rise = jump.rate() * (.18f + (bead ? 1.42f : .7f) * random.nextFloat());
            float speed = vapour ? .45f + .35f * random.nextFloat()
                  : (float) Math.sqrt(2 * BoardAtmosphere.STANDARD_GRAVITY * rise) / direction.z;
            data.set(random.nextFloat(), hit.thickness, speed / SPRAY_SPEED, vapour ? 1 : bead ? .5f : 0);
            sink.launch(hit, direction, data);
        }
        // Smaller bursts skim the fast reach above the jump. Measure the local fall over a short
        // flight, so a drop thrown off a crest can land farther down the same sloping surface.
        float metres = 3, run = BoardRelief.metres(metres);
        int flecks = Math.round(width * jump.rate() * 21);
        for (int i = 0; i < flecks; i++) {
            float t = random.nextFloat();
            var origin = jump.from().cpy().lerp(jump.to(), t);
            origin.mulAdd(downstream, jump.advance(t) - run * (.95f + 1.85f * random.nextFloat()));
            origin.z = surface.waterHeight(origin.x, origin.y);
            float end = surface.waterHeight(origin.x + run * downstream.x, origin.y + run * downstream.y);
            float grade = (origin.z - end) / (metres * verticalMetre());
            if (grade < .08f) { continue; }
            direction.set(downstream).mulAdd(along, (random.nextFloat() - .5f) * .33f)
                  .add(0, 0, .24f + .23f * random.nextFloat()).nor();
            float speed = (4 + 4 * random.nextFloat()) * (float) Math.sqrt(jump.rate());
            data.set(random.nextFloat(), jump.start().thickness, speed / SPRAY_SPEED, i % 4 == 0 ? 0 : .5f);
            // Unlike a free fall, this has no travel delay. Its negative slot carries the downhill grade.
            sink.launch(new Landing(origin, t, -grade, jump.start().thickness), direction, data);
        }
    }

    static void spray(BoardSurface surface, BoardSurface.Side drop, Sheet sheet, SpraySink sink) {
        BoardSurface.Crest crest = surface.crest(drop);
        float metre = BoardRelief.metres(1), height = BoardGeometry.waterZ(surface.tile) - drop.lowA();
        float fall = Math.max(1, height / verticalMetre());
        float length = 0;
        for (int i = 1; i < sheet.landings.length; i++) {
            length += sheet.landings[i - 1].point.dst(sheet.landings[i].point);
        }
        if (length <= .001f * metre) { return; }
        float energy = (float) Math.sqrt(sheet.rate);
        float width = length / metre * energy;
        int puffs = Math.clamp(Math.round(width / .21f), 4, 80);
        int droplets = Math.clamp(Math.round(width / .23f), 3, 64);
        int mists = Math.clamp(Math.round(width / 1.5f), 1, 12);
        float from = sheet.start(), to = sheet.end();
        var random = sprayRandom(crest.a());
        Color data = new Color();
        Vector3 direction = new Vector3();
        for (int i = 0; i < puffs + droplets + mists; i++) {
            float kind = i < puffs ? 0 : i < puffs + droplets ? .5f : 1;
            // Stratify each kind along the mouth so bursts follow a moving channel without static gaps.
            int index = i < puffs ? i : i < puffs + droplets ? i - puffs : i - puffs - droplets;
            int count = i < puffs ? puffs : i < puffs + droplets ? droplets : mists;
            float s = from + (to - from) * (index + random.nextFloat()) / count;
            Landing hit = sheet.at(s);
            Vector3 inward = crest.normal(s), along = crest.tangent(s);
            float speed;
            if (kind == 1) {
                // Buoyant mist rises slowly and spreads out over the pool.
                direction.set(inward).scl(.4f + .5f * random.nextFloat())
                      .mulAdd(along, (random.nextFloat() - .5f) * .6f).add(0, 0, 1).nor();
                speed = .6f + .8f * random.nextFloat();
            } else {
                // Puffs burst up close to the fall, some back against it; droplets fly farther out over the pool.
                boolean droplet = kind > 0;
                direction.set(inward).scl(droplet ? .35f + random.nextFloat() : random.nextFloat() * .9f + .15f)
                      .mulAdd(along, (random.nextFloat() - .5f) * (droplet ? .9f : .5f))
                      .add(0, 0, (droplet ? .9f : 1.3f) + .6f * random.nextFloat()).nor();
                float share = droplet ? .07f + .22f * random.nextFloat() : .025f + .10f * random.nextFloat();
                float rise = Math.clamp(fall * share, .65f, droplet ? 6 : 3.5f);
                // Encode at 1 g; the vertex shader scales launch speed with live gravity without rebuilding meshes.
                speed = (float) Math.sqrt(2 * BoardAtmosphere.STANDARD_GRAVITY * rise) / direction.z;
            }
            data.set(random.nextFloat(), hit.thickness, Math.min(1, speed * energy / SPRAY_SPEED), kind);
            sink.launch(hit, direction, data);
        }
    }

    /** Highest the spray over a landing reaches above it, its puffs included, for a fall of this height. */
    static float sprayHeight(float height) {
        float metre = BoardRelief.metres(1);
        return Math.min(height * .55f, 14 * verticalMetre()) + 5 * metre;
    }

    /** Farthest the spray flies out from where a fall lands, for the chunk's bounds. */
    static float sprayReach() {
        return 14 * BoardRelief.metres(1);
    }

    private static int point(BoardMeshWriter mesh, Vector3 p, Vector3 n, float u, float v, Color data) {
        return mesh.vertex(p.x, p.y, p.z, n.x, n.y, n.z, u, v, data.r, data.g, data.b, data.a);
    }
}
