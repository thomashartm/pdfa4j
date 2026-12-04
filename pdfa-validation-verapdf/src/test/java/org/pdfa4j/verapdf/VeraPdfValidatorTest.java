// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;
import org.junit.jupiter.api.Test;
import org.pdfa4j.Conformance;
import org.pdfa4j.PdfaValidator;
import org.pdfa4j.ValidationReport.Status;
import org.verapdf.io.TempFileHandler;

class VeraPdfValidatorTest {

    private final VeraPdfValidator validator = new VeraPdfValidator();

    @Test
    void reportsRulesBrokenByAPlainPdf() throws Exception {
        var report = validator.validate(barePdf(), Conformance.PDFA_3U);
        assertFalse(report.compliant());
        assertEquals(Status.NON_COMPLIANT, report.status());
        assertEquals(Conformance.PDFA_3U, report.conformance());
        // 6.6.2.1-1: the catalog has no XMP metadata, the only rule a bare page breaks
        assertEquals(List.of("6.6.2.1-1"), report.failedRules());
    }

    @Test
    void checksThe3uToUnicodeRuleOnlyForPdfa3u() throws Exception {
        var pdf = symbolFontPdf();
        // 6.2.11.7.2-1: the Symbol font has no ToUnicode map; rule applies to level U only
        assertTrue(validator.validate(pdf, Conformance.PDFA_3U).failedRules().contains("6.2.11.7.2-1"));
        var b = validator.validate(pdf, Conformance.PDFA_3B);
        assertEquals(Conformance.PDFA_3B, b.conformance());
        assertFalse(b.failedRules().contains("6.2.11.7.2-1"));
        assertFalse(b.failedRules().isEmpty());
    }

    @Test
    void noneReportsNotChecked() {
        var report = PdfaValidator.none().validate(new byte[0], Conformance.PDFA_3U);
        assertEquals(Status.NOT_CHECKED, report.status());
        assertFalse(report.compliant());
    }

    @Test
    void rejectsBytesThatAreNotAPdf() {
        var e = assertThrows(IllegalStateException.class,
                () -> validator.validate("not a pdf".getBytes(StandardCharsets.UTF_8), Conformance.PDFA_3U));
        assertNotNull(e.getCause());
    }

    @Test
    void rejectsNullConformance() throws Exception {
        var pdf = barePdf();
        var e = assertThrows(NullPointerException.class, () -> validator.validate(pdf, null));
        assertEquals(null, e.getCause());
    }

    /** veraPDF writes the PDF and its longer streams to files that everybody may read. */
    @Test
    void keepsTempFilesInAPrivateDirectoryAndDeletesThem() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            page.setResources(new PDResources());
            page.setContents(new PDStream(doc,
                    new ByteArrayInputStream("q Q ".repeat(10_000).getBytes(StandardCharsets.US_ASCII))));
            doc.addPage(page);
            doc.save(out, CompressParameters.NO_COMPRESSION);
        }
        var before = tempDirectories();
        // Every file outside the private directory of the check now fails.
        TempFileHandler.setDefaultTempDirectory(new File("missing"));
        try {
            assertFalse(validator.validate(out.toByteArray(), Conformance.PDFA_3U).compliant());
            assertThrows(IllegalStateException.class, () -> validator.validate(new byte[50_000], Conformance.PDFA_3U));
        } finally {
            TempFileHandler.setDefaultTempDirectory(null);
        }
        assertEquals(before, tempDirectories());
    }

    private static Set<Path> tempDirectories() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().startsWith("pdfa4j-check")).collect(Collectors.toSet());
        }
    }

    private static byte[] barePdf() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            page.setResources(new PDResources());
            doc.addPage(page);
            doc.save(out);
        }
        return out.toByteArray();
    }

    private static byte[] symbolFontPdf() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            try (var cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(FontName.SYMBOL), 12);
                cs.showText("α");
                cs.endText();
            }
            doc.save(out);
        }
        return out.toByteArray();
    }
}
