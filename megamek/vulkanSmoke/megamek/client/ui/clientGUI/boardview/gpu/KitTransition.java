/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;

/** At a fixed camera, each pixel must switch from one LOD to the other at most once. */
final class KitTransition {
    private final int width, count;
    private long[] from, to;
    private final boolean[] switched;
    private int step;

    KitTransition(int width, int height) {
        this.width = width;
        count = Math.multiplyExact(width, height);
        from = new long[count];
        to = new long[count];
        switched = new boolean[count];
    }

    // Both renders use the same pipeline and projection. Compare the ID and raw D32 bits together, even at clear.
    private long sample(IntBuffer data, int p) {
        return ((long) data.get(count + p) << 32) | Integer.toUnsignedLong(data.get(2 * count + p));
    }

    void endpoint(ByteBuffer pixels) {
        step = 0;
        Arrays.fill(switched, false);
        long[] buffer = from;
        from = to;
        to = buffer;
        IntBuffer data = pixels.asIntBuffer();
        for (int p = 0; p < count; p++) { to[p] = sample(data, p); }
    }

    int check(ByteBuffer pixels, float progress) {
        if (step > 4 || progress != step * .25f) {
            throw new IllegalArgumentException("Unexpected LOD progress " + progress + " at step " + step);
        }
        IntBuffer data = pixels.asIntBuffer();
        int distinct = 0, moved = 0;
        for (int p = 0; p < count; p++) {
            long value = sample(data, p);
            boolean outgoing = value == from[p], incoming = value == to[p];
            if ((!outgoing && !incoming) || (progress == 0 && !outgoing)
                  || ((progress == 1 || switched[p]) && !incoming)) {
                throw new AssertionError("Invalid LOD transition at " + (p % width) + "," + (p / width)
                      + " progress " + progress + ", ID/depth bits " + Long.toHexString(value) + " between "
                      + Long.toHexString(from[p]) + " and " + Long.toHexString(to[p]) + ", switched " + switched[p]);
            }
            if (from[p] != to[p]) {
                distinct++;
                if (incoming) {
                    switched[p] = true;
                    moved++;
                }
            }
        }
        // Allow half a quarter-step of spatial dither variation. Nearly identical LODs lack enough samples.
        if (distinct >= 256 && Math.abs(moved - progress * distinct) >= .125f * distinct) {
            throw new AssertionError("LOD progress " + progress + " switched " + moved + " of " + distinct + " pixels");
        }
        if (step == 2) { System.out.printf("LOD midpoint switched %d of %d distinct pixels%n", moved, distinct); }
        step++;
        return distinct;
    }
}
