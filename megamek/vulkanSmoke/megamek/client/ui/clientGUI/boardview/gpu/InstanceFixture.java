/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import static org.megamek.render.InstancePass.INSTANCE_FLOATS;

import java.util.Arrays;
import java.util.function.Consumer;

import org.megamek.render.InstancePass;

/** Shared compact and cull fixtures. Check every word, including unused space. */
final class InstanceFixture {
    static final int SOURCE = 0, JOBS = 1, PARTS = 2, BOUNDS = 3, COMPACT = 4, VISIBLE = 5, GROUP_A = 6, GROUP_B = 7;
    static final float[] PLANES = { 1, 0, 0, 10, -1, 0, 0, 10, 0, 1, 0, 10, 0, -1, 0, 10 };
    static final float MIN_RADIUS = 0.75f;

    private InstanceFixture() { }

    static void verify(String device, Consumer<int[][]> dispatch) {
        int[][] data = input();
        dispatch.accept(data);
        verifyRecords(device, data);
        verifyScan(dispatch);
        System.out.println(device + " matched all words (82 compacted, 50 visible, counts [48, 0, 2, 0]) and scan boundaries");
    }

    /** Each length is a separate draw in A and part of a single draw in B. Check counts, order and unused slots. */
    private static void verifyScan(Consumer<int[][]> dispatch) {
        int[] lengths = { 1, 2, 3, 63, 64, 65, 129 };
        int records = Arrays.stream(lengths).sum();
        int[] source = new int[records * INSTANCE_FLOATS];
        int[][] data = {
              source, new int[lengths.length * InstancePass.JOB_WORDS],
              new int[(lengths.length + 1) * InstancePass.PART_WORDS], { 0, 0, 0, bits(1) },
              new int[source.length], new int[2 * source.length],
              new int[lengths.length * InstancePass.COMMAND_WORDS], new int[InstancePass.COMMAND_WORDS]
        };
        int[] expected = new int[data[VISIBLE].length];
        int[] counts = new int[lengths.length];
        int first = 0, joined = 0;
        for (int part = 0; part < lengths.length; part++) {
            InstancePass.writeJob(data[JOBS], part, first, first, lengths[part]);
            InstancePass.writePart(data[PARTS], part, part, 1, 0, first);
            InstancePass.writeCommand(data[GROUP_A], part, 3, 0, 0, 0, first);
            for (int i = 0; i < lengths[part]; i++) {
                // Index 64 is hidden and index 128 is visible. Tag each record so any reordering is visible.
                boolean inside = i % 3 != 1;
                int at = (first + i) * INSTANCE_FLOATS;
                place(source, first + i, inside ? 0 : 12, 0, 1, 1, false, false);
                if (inside) {
                    int separate = first + counts[part];
                    System.arraycopy(source, at, expected, separate * INSTANCE_FLOATS, INSTANCE_FLOATS);
                    System.arraycopy(source, at, expected, (records + joined) * INSTANCE_FLOATS, INSTANCE_FLOATS);
                    counts[part]++;
                    joined++;
                }
            }
            first += lengths[part];
        }
        InstancePass.writePart(data[PARTS], lengths.length, 0, lengths.length, 0, records);
        InstancePass.writeCommand(data[GROUP_B], 0, 3, 0, 0, 0, records);
        dispatch.accept(data);
        for (int part = 0; part < lengths.length; part++) {
            int actual = data[GROUP_A][part * InstancePass.COMMAND_WORDS + 1];
            if (actual != counts[part]) {
                throw new AssertionError("Run of " + lengths[part] + " kept " + actual + ", expected " + counts[part]);
            }
        }
        if (data[GROUP_B][1] != joined) { throw new AssertionError("Incorrect multi-run count"); }
        int diff = Arrays.mismatch(expected, data[VISIBLE]);
        if (diff >= 0) { throw new AssertionError("Incorrect scan output at word " + diff); }
    }

    private static int[][] input() {
        int[] source = new int[96 * INSTANCE_FLOATS];
        for (int i = 1; i <= 67; i++) {
            place(source, i, i % 3 == 0 ? 12 : 0, 0, 1, 1, false, false);
        }
        for (int i = 72; i <= 77; i++) {
            place(source, i, 0, 16, 1, 1, false, false);
        }
        // Tangency, sway padding, below the radius cutoff, then vertical scale at the edge.
        place(source, 80, -11, 0, 1, 1, false, false);
        place(source, 81, 11.25f, 0, 1, 1, false, false);
        place(source, 82, 11.25f, 0, 1, 1, false, true);
        place(source, 83, 0, 0, .5f, .5f, false, false);
        place(source, 84, 0, 12, .5f, 2, false, false);
        // The second sphere is offset two units along local Y. Mirroring reverses this offset before rotation.
        place(source, 88, 12, 0, 1, 1, true, false);
        place(source, 89, 12, 0, -1, 1, true, false);
        place(source, 90, 0, -12, -1, 1, false, false);
        place(source, 91, 0, -12, 1, 1, false, false);
        return new int[][] {
              source,
              { 1, 0, 67, 0, 80, 67, 5, 0, 72, 72, 6, 0, 88, 78, 4, 0 },
              { 0, 2, 0, 0, 2, 1, 0, 72, 3, 1, 1, 78, 4, 0, 0, 82 },
              { 0, 0, 0, bits(1), 0, bits(2), 0, bits(1) },
              new int[83 * INSTANCE_FLOATS], new int[83 * INSTANCE_FLOATS],
              { 36, 72, 2, -4, 0, 12, 6, 38, 7, 72 },
              { 42, 4, 3, 2, 78, 24, 3, 45, 12, 82 }
        };
    }

    private static void place(int[] source, int id, float x, float y, float scale, float height, boolean turn,
          boolean sway) {
        int at = id * INSTANCE_FLOATS;
        source[at] = bits(x);
        source[at + 1] = bits(y);
        source[at + 3] = bits(scale);
        source[at + (turn ? 5 : 4)] = bits(1);
        source[at + 6] = bits(height);
        for (int i = 8; i < INSTANCE_FLOATS; i++) {
            source[at + i] = bits(id * 16 + i);
        }
        source[at + 12] = bits(sway ? 1 : 0);
    }

    private static int bits(float f) { return Float.floatToRawIntBits(f); }

    private static void verifyRecords(String device, int[][] actual) {
        int[][] expected = input();
        int[] source = expected[SOURCE];
        int[] compact = expected[COMPACT];
        System.arraycopy(source, INSTANCE_FLOATS, compact, 0, 67 * INSTANCE_FLOATS);
        System.arraycopy(source, 80 * INSTANCE_FLOATS, compact, 67 * INSTANCE_FLOATS, 5 * INSTANCE_FLOATS);
        System.arraycopy(source, 72 * INSTANCE_FLOATS, compact, 72 * INSTANCE_FLOATS, 6 * INSTANCE_FLOATS);
        System.arraycopy(source, 88 * INSTANCE_FLOATS, compact, 78 * INSTANCE_FLOATS, 4 * INSTANCE_FLOATS);

        int out = 0;
        for (int id = 1; id <= 67; id++) {
            if (id % 3 != 0) { copy(expected, id, out++); }
        }
        for (int id : new int[] { 80, 82, 84 }) { copy(expected, id, out++); }
        copy(expected, 88, 78);
        copy(expected, 91, 79);
        expected[GROUP_A][1] = out;
        expected[GROUP_A][6] = 0;
        expected[GROUP_B][1] = 2;
        expected[GROUP_B][6] = 0;

        for (int i = 0; i < expected.length; i++) {
            int diff = Arrays.mismatch(expected[i], actual[i]);
            if (diff >= 0) {
                throw new AssertionError(device + " buffer " + i + " word " + diff
                      + " expected " + expected[i][diff] + " got " + actual[i][diff]);
            }
        }
    }

    private static void copy(int[][] expected, int id, int dest) {
        System.arraycopy(expected[SOURCE], id * INSTANCE_FLOATS, expected[VISIBLE], dest * INSTANCE_FLOATS,
              INSTANCE_FLOATS);
    }
}
