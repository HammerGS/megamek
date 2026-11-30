/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package megamek.client.ui.clientGUI.boardview.gpu;

import java.lang.reflect.Field;
import java.util.Comparator;

import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Sort;
import megamek.logging.MMLogger;

/**
 * libGDX's shared sorter (Sort.instance()) with one sorter a thread. libGDX keeps a single static Sort, whose TimSort
 * holds its merge state in fields; every Array.sort goes through it, and so does every Attributes.set, which sorts the
 * material's attributes. A worker building materials while the render thread sorted a batch reset that sort's merge
 * stack: the batch drew that frame in another order. Installed (#install), every caller on every thread sorts with a
 * TimSort of its own, by the same algorithm, so an order depends only on its input and comparator again.
 */
final class GpuThreadSort extends Sort {
    private static final MMLogger LOGGER = MMLogger.create(GpuThreadSort.class);
    private static final ThreadLocal<Sort> SORTS = ThreadLocal.withInitial(Sort::new);

    private GpuThreadSort() { }

    /** Makes this the sorter Sort.instance() returns, once; where libGDX does not allow it, sorts stay shared. */
    static synchronized void install() {
        try {
            Field instance = Sort.class.getDeclaredField("instance");
            instance.setAccessible(true);
            if (!(instance.get(null) instanceof GpuThreadSort)) { instance.set(null, new GpuThreadSort()); }
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.warn("libGDX's shared sorter stays shared: {}", failure.toString());
        }
    }

    @Override
    public <T extends Comparable> void sort(Array<T> a) { SORTS.get().sort(a); }

    @Override
    public void sort(Object[] a) { SORTS.get().sort(a); }

    @Override
    public void sort(Object[] a, int fromIndex, int toIndex) { SORTS.get().sort(a, fromIndex, toIndex); }

    @Override
    public <T> void sort(Array<T> a, Comparator<? super T> c) { SORTS.get().sort(a, c); }

    @Override
    public <T> void sort(T[] a, Comparator<? super T> c) { SORTS.get().sort(a, c); }

    @Override
    public <T> void sort(T[] a, Comparator<? super T> c, int fromIndex, int toIndex) {
        SORTS.get().sort(a, c, fromIndex, toIndex);
    }
}
