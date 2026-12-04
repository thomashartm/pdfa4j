// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.verapdf;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.pdfa4j.Conformance;
import org.pdfa4j.PdfaValidator;
import org.pdfa4j.ValidationReport;
import org.pdfa4j.ValidationReport.Status;
import org.verapdf.gf.foundry.VeraGreenfieldFoundryProvider;
import org.verapdf.io.TempFileHandler;
import org.verapdf.pdfa.Foundries;
import org.verapdf.pdfa.flavours.PDFAFlavour;

public final class VeraPdfValidator implements PdfaValidator {

    static {
        // veraPDF needs one process-wide initialisation before the first parser is created.
        VeraGreenfieldFoundryProvider.initialise();
    }

    @Override
    public ValidationReport validate(byte[] pdf, Conformance conformance) {
        var flavour = switch (conformance) {
            case PDFA_3U -> PDFAFlavour.PDFA_3_U;
            case PDFA_3B -> PDFAFlavour.PDFA_3_B;
        };
        try {
            // veraPDF lets everybody read its temp files, but only the owner can open this directory.
            var directory = Files.createTempDirectory("pdfa4j-check");
            var previous = TempFileHandler.getTempDirectory();
            TempFileHandler.setTempDirectory(directory.toFile()); // for this thread only
            try {
                return validate(pdf, conformance, flavour);
            } finally {
                TempFileHandler.setTempDirectory(previous);
                delete(directory);
            }
        } catch (Exception e) {
            throw new IllegalStateException("veraPDF validation failed", e);
        }
    }

    private static ValidationReport validate(byte[] pdf, Conformance conformance, PDFAFlavour flavour) throws Exception {
        try (var parser = Foundries.defaultInstance().createParser(new ByteArrayInputStream(pdf), flavour);
                var validator = Foundries.defaultInstance().createValidator(flavour, false)) {
            var result = validator.validate(parser);
            List<String> failed = result.getFailedChecks().keySet().stream()
                    .map(rule -> rule.getClause() + "-" + rule.getTestNumber())
                    .sorted()
                    .toList();
            return new ValidationReport(
                    result.isCompliant() ? Status.COMPLIANT : Status.NON_COMPLIANT, conformance, failed);
        }
    }

    /** veraPDF leaves files behind when it fails. */
    private static void delete(Path directory) throws IOException {
        try (var files = Files.newDirectoryStream(directory)) {
            for (var file : files) {
                Files.deleteIfExists(file);
            }
        }
        Files.delete(directory);
    }
}
