/* Copyright (C) 2026 The MegaMek Team. SPDX-License-Identifier: GPL-3.0-or-later */
package org.megamek.render.vulkan;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Each session holds one reference and releases it only after its last GPU submission retires. */
public final class VulkanShared<T> implements AutoCloseable {
    private final T value;
    private final Consumer<T> destroy;
    private final AtomicInteger references = new AtomicInteger(1);

    public VulkanShared(T value, Consumer<T> destroy) {
        this.value = value;
        this.destroy = destroy;
    }

    public T get() { return value; }

    public VulkanShared<T> retain() {
        references.incrementAndGet();
        return this;
    }

    public boolean shared() { return references.get() > 1; }

    /** Transfer the last reference to a new owner who will either publish it again or destroy it. */
    T take() {
        if (!references.compareAndSet(1, 0)) { throw new IllegalStateException("Resource still shared"); }
        return value;
    }

    @Override
    public void close() {
        if (references.decrementAndGet() == 0) { destroy.accept(value); }
    }
}
