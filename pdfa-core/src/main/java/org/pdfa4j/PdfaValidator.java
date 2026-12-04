// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.util.List;

public interface PdfaValidator {

    ValidationReport validate(byte[] pdf, Conformance conformance);

    static PdfaValidator none() {
        return (pdf, conformance) ->
                new ValidationReport(ValidationReport.Status.NOT_CHECKED, conformance, List.of());
    }
}
