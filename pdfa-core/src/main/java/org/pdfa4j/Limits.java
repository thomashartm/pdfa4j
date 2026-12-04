// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.time.Duration;
import java.util.Objects;

/**
 * Limits for one archive call. The timeout stops reading a page, including a page that is still being decoded, and
 * is checked between pages and before validation. It does not stop the writing of one page or the validator.
 */
public record Limits(int maxPages, long maxPixelsPerPage, Duration timeout) {

    public Limits {
        Objects.requireNonNull(timeout, "timeout");
    }

    public static Limits defaults() {
        return new Limits(500, 100_000_000L, Duration.ofMinutes(10));
    }
}
