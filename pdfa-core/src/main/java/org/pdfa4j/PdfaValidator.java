// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.util.List;

/**
 * Checks a finished PDF.
 *
 * <p>A {@link PdfaArchiver} may be used from several threads, so one validator may be called from several threads at
 * the same time. Implementations must be thread-safe.
 */
public interface PdfaValidator {

    ValidationReport validate(byte[] pdf, Conformance conformance);

    /** Skips the check: the report has the status {@link ValidationReport.Status#NOT_CHECKED}. */
    static PdfaValidator none() {
        return (pdf, conformance) ->
                new ValidationReport(ValidationReport.Status.NOT_CHECKED, conformance, List.of());
    }
}
