// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.junit.jupiter.api.Test;
import org.pdfa4j.Conformance;

class VeraPdfValidatorTest {

    @Test
    void reportsRulesBrokenByAPlainPdf() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            page.setResources(new PDResources());
            doc.addPage(page);
            doc.save(out);
        }
        var report = new VeraPdfValidator().validate(out.toByteArray(), Conformance.PDFA_3U);
        assertFalse(report.compliant());
        assertFalse(report.failedRules().isEmpty());
    }
}
