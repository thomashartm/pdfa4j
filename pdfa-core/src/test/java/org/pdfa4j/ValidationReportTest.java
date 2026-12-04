// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.pdfa4j.ValidationReport.Status;

class ValidationReportTest {

    @Test
    void copiesTheFailedRules() {
        var rules = new ArrayList<>(List.of("a"));
        var report = new ValidationReport(Status.NON_COMPLIANT, Conformance.PDFA_3U, rules);
        rules.add("b");
        assertEquals(List.of("a"), report.failedRules());
    }

    @Test
    void noneValidatorReportsNotChecked() {
        var report = PdfaValidator.none().validate(new byte[0], Conformance.PDFA_3U);
        assertEquals(Status.NOT_CHECKED, report.status());
        assertEquals(Conformance.PDFA_3U, report.conformance());
    }

    @Test
    void rejectsNulls() {
        assertThrows(NullPointerException.class, () -> new ValidationReport(null, Conformance.PDFA_3U, List.of()));
        assertThrows(NullPointerException.class, () -> new ValidationReport(Status.COMPLIANT, null, List.of()));
        assertThrows(NullPointerException.class, () -> new ValidationReport(Status.COMPLIANT, Conformance.PDFA_3U, null));
    }
}
