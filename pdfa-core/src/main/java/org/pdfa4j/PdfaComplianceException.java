// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import java.util.Objects;

/** The PDF failed the PDF/A check, so it was not returned. */
public class PdfaComplianceException extends RuntimeException {

    private final transient ValidationReport report;

    public PdfaComplianceException(ValidationReport report) {
        super("Result is not " + report.conformance() + " compliant, failed rules: " + report.failedRules());
        this.report = report;
    }

    public ValidationReport report() {
        return report;
    }
}
