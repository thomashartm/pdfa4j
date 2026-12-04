// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.time.Duration;
import java.util.Objects;

/**
 * Limits for one archive call. The timeout stops reading a page, including a page that is still being decoded, and
 * is checked between pages and before validation. It does not stop the writing of one page, a slow OCR call or the
 * validator. It also stops the copying of a data stream, but it cannot interrupt a call that blocks inside your stream,
 * such as a read or close.
 *
 * <p>{@code maxStreamBytes} is the largest allowed size of one data stream. Every parallel call can need this much
 * space in the temp directory. Local files have no such limit.
 *
 * <p>Memory: a page with the default 70 million pixels (A3 at 600 dpi) needs up to 1 GB of heap with 8 bits per
 * sample, and up to 1.6 GB with 16 bits or with transparency. Every parallel call needs this much, and on top of it the
 * memory for its finished PDF, the OCR engine and the validator.
 */
public record Limits(int maxPages, long maxPixelsPerPage, Duration timeout, long maxStreamBytes) {

    public Limits {
        Objects.requireNonNull(timeout, "timeout");
    }

    public static Limits defaults() {
        return new Limits(500, 70_000_000L, Duration.ofMinutes(10), 2_000_000_000L);
    }
}
