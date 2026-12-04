// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.pdfa4j.internal.ImageEncoder;
import org.pdfa4j.internal.ScanReader;

/** Turns scans into a PDF. Immutable and safe to share between threads. */
public final class PdfaArchiver {

    private static final float POINTS_PER_INCH = 72f;

    private final Conformance conformance;
    private final PdfaValidator validator;
    private final Limits limits;

    private PdfaArchiver(Builder builder) {
        this.conformance = builder.conformance;
        this.validator = builder.validator;
        this.limits = builder.limits;
    }

    public static Builder builder() {
        return new Builder();
    }

    public ArchiveResult archive(ArchiveRequest request) throws IOException {
        Objects.requireNonNull(request, "request");
        var reader = new ScanReader(limits);
        byte[] pdf;
        try (var document = new PDDocument(IOUtils.createTempFileOnlyStreamCache())) {
            for (var source : request.pages()) {
                reader.read(source, (image, dpi) -> addPage(document, image, dpi));
            }
            var out = new ByteArrayOutputStream();
            document.save(out);
            // shortcut: output PDF is held in memory, switch to a temp file when outputs exceed heap
            pdf = out.toByteArray();
        }
        return new ArchiveResult(pdf, validator.validate(pdf, conformance), List.of());
    }

    private static void addPage(PDDocument document, BufferedImage image, int dpi)
            throws IOException {
        float width = image.getWidth() * POINTS_PER_INCH / dpi;
        float height = image.getHeight() * POINTS_PER_INCH / dpi;
        var page = new PDPage(new PDRectangle(width, height));
        document.addPage(page);
        var xObject = ImageEncoder.encode(document, image);
        try (var content = new PDPageContentStream(document, page)) {
            content.drawImage(xObject, 0, 0, width, height);
        }
    }

    public static final class Builder {
        private Conformance conformance = Conformance.PDFA_3U;
        private PdfaValidator validator;
        private Limits limits = Limits.defaults();

        private Builder() {}

        public Builder conformance(Conformance conformance) {
            this.conformance = Objects.requireNonNull(conformance, "conformance");
            return this;
        }

        public Builder validator(PdfaValidator validator) {
            this.validator = Objects.requireNonNull(validator, "validator");
            return this;
        }

        public Builder limits(Limits limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
            return this;
        }

        public PdfaArchiver build() {
            if (validator == null) {
                throw new IllegalStateException(
                        "A validator is required: pass PdfaValidator.none() to skip checking");
            }
            return new PdfaArchiver(this);
        }
    }
}
