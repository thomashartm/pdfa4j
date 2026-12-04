// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.io.Serializable;
import java.util.List;
import java.util.Objects;

public record ValidationReport(Status status, Conformance conformance, List<String> failedRules)
        implements Serializable {

    public enum Status { COMPLIANT, NON_COMPLIANT, NOT_CHECKED }

    public ValidationReport {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(conformance, "conformance");
        failedRules = List.copyOf(failedRules);
    }

    public boolean compliant() {
        return status == Status.COMPLIANT;
    }
}
