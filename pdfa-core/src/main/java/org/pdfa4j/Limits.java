// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.time.Duration;
import java.util.Objects;

public record Limits(int maxPages, long maxPixelsPerPage, Duration timeout) {

    public Limits {
        Objects.requireNonNull(timeout, "timeout");
    }

    public static Limits defaults() {
        return new Limits(500, 100_000_000L, Duration.ofMinutes(10));
    }
}
