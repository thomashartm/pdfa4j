// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import java.util.List;

public record ValidationReport(Status status, Conformance conformance, List<String> failedRules) {

    public enum Status { COMPLIANT, NON_COMPLIANT, NOT_CHECKED }

    public boolean compliant() {
        return status == Status.COMPLIANT;
    }
}
