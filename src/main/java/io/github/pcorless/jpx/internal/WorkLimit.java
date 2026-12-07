/*
 * Copyright 2026 Patrick Corless
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Provenance: ORIGINAL.
 */
package io.github.pcorless.jpx.internal;

import io.github.pcorless.jpx.JpxException;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The bookkeeping one decode may do, shared by its tiles (thread-safe): tile-component structures
 * built and packet-order steps taken. The sample limit bounds what a decode holds; this bounds the
 * work a small stream can ask for without holding anything, such as many tiles each declaring
 * thousands of empty components and layers.
 */
public final class WorkLimit {

    /** No limit, for callers that decode one known stream (tests, tools). */
    public static final WorkLimit NONE = new WorkLimit(Long.MAX_VALUE);

    private final long max;
    private final AtomicLong used = new AtomicLong();

    public WorkLimit(long max) {
        this.max = max;
    }

    public long max() {
        return max;
    }

    public long used() {
        return used.get();
    }

    /** What is left; a loop may count against this locally and {@link #charge} once at the end. */
    public long remaining() {
        return Math.max(0, max - used.get());
    }

    /** Records {@code n} units of work; throws once the decode has done more than its limit. */
    public void charge(long n) throws JpxException {
        if (max == Long.MAX_VALUE) return;
        if (used.addAndGet(n) > max) throw exceeded(max);
    }

    public static JpxException exceeded(long max) {
        return JpxException.unsupported("stream asks for more than " + max
                + " units of tile and packet bookkeeping (a decompression bomb?)");
    }
}
