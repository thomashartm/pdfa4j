// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.pdfa4j.internal.ColorManager;
import org.pdfa4j.internal.ImageEncoder;
import org.pdfa4j.internal.MetadataWriter;
import org.pdfa4j.internal.ScanReader;
import org.pdfa4j.internal.TextLayer;

/** Turns scans into a PDF. Immutable and safe to share between threads. */
public final class PdfaArchiver {

    private static final float POINTS_PER_INCH = 72f;
    private static final Duration MAX_TIMEOUT = Duration.ofNanos(Long.MAX_VALUE);

    private final Conformance conformance;
    private final PdfaValidator validator;
    private final Limits limits;
    private final OcrEngine ocrEngine;
    private final SecureRandom random = new SecureRandom();

    private PdfaArchiver(Builder builder) {
        this.conformance = builder.conformance;
        this.validator = builder.validator;
        this.limits = builder.limits;
        this.ocrEngine = builder.ocrEngine;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Reads the pages one after another. Each page is corrected, stored and then given to the OCR engine, if there is
     * one. After the last page, the PDF gets its metadata and the validator checks it.
     *
     * @throws UnsupportedInputException if a file is not a readable TIFF, JPEG or PNG, or has a page that cannot be
     *         stored, for example with CMYK colours
     * @throws LimitExceededException if the request exceeds the {@link Limits}
     * @throws PdfaComplianceException if the validator finds the PDF not compliant
     * @throws IOException if a file or data stream cannot be read or a temp file cannot be written, or the OCR engine
     *         throws it
     */
    public ArchiveResult archive(ArchiveRequest request) throws IOException {
        Objects.requireNonNull(request, "request");
        long start = System.nanoTime();
        // A timeout beyond 292 years saturates, which means "never".
        long allowed = limits.timeout().isNegative() ? 0
                : limits.timeout().compareTo(MAX_TIMEOUT) > 0 ? Long.MAX_VALUE : limits.timeout().toNanos();
        var pages = new int[1]; // finished pages
        var actions = new ArrayList<String>();
        Consumer<String> changes = change -> actions.add("Page " + (pages[0] + 1) + ": " + change);
        var reader = new ScanReader(limits, () -> checkTime(start, allowed), changes);
        byte[] pdf;
        try (var document = new PDDocument(IOUtils.createTempFileOnlyStreamCache())) {
            var textLayer = new TextLayer(document, changes);
            for (var source : request.pages()) {
                source.read(reader, (image, dpi) -> {
                    if (pages[0] >= limits.maxPages()) {
                        throw new LimitExceededException("More than " + limits.maxPages() + " pages");
                    }
                    checkTime(start, allowed);
                    // Before OCR: an engine may change the image it gets.
                    var picture = ImageEncoder.encode(document, image, changes);
                    var words = ocrEngine == null ? List.<OcrWord>of()
                            : Objects.requireNonNull(ocrEngine.recognize(image, dpi), "OcrEngine returned null");
                    // OCR can be slow: check again before the text is written.
                    checkTime(start, allowed);
                    addPage(document, textLayer, pages[0] + 1, picture, dpi, words);
                    pages[0]++;
                });
            }
            checkTime(start, allowed);
            MetadataWriter.write(document, request.metadata(), conformance, Instant.now());
            ColorManager.addOutputIntent(document);
            setFileId(document);
            pdf = save(document);
        }
        checkTime(start, allowed);
        var report = validator.validate(pdf, conformance);
        if (report.status() == ValidationReport.Status.NON_COMPLIANT) {
            throw new PdfaComplianceException(report);
        }
        return new ArchiveResult(pdf, report, actions);
    }

    private void checkTime(long start, long allowed) {
        if (System.nanoTime() - start >= allowed) {
            throw new LimitExceededException("Took longer than " + limits.timeout());
        }
    }

    /** Saves through a temp file: a growing buffer would hold the PDF twice. */
    static byte[] save(PDDocument document) throws IOException {
        var file = Files.createTempFile("pdfa4j", ".pdf");
        Closeable deleteFile = () -> Files.deleteIfExists(file); // scans hold personal data
        try (deleteFile) {
            document.save(file.toFile());
            // shortcut: the PDF is held in memory once, return a file when outputs exceed the heap or 2 GB
            return Files.readAllBytes(file);
        }
    }

    private void setFileId(PDDocument document) {
        var bytes = new byte[16];
        random.nextBytes(bytes);
        var id = new COSArray();
        id.add(new COSString(bytes));
        id.add(new COSString(bytes));
        document.getDocument().setDocumentID(id);
    }

    private static void addPage(PDDocument document, TextLayer textLayer, int pageNumber,
            PDImageXObject picture, int dpi, List<OcrWord> words) throws IOException {
        float width = picture.getWidth() * POINTS_PER_INCH / dpi;
        float height = picture.getHeight() * POINTS_PER_INCH / dpi;
        var page = new PDPage(new PDRectangle(width, height));
        document.addPage(page);
        try (var content = new PDPageContentStream(document, page)) {
            content.drawImage(picture, 0, 0, width, height);
            textLayer.write(content, pageNumber, words, picture.getWidth(), picture.getHeight(), dpi);
        }
    }

    public static final class Builder {
        private Conformance conformance = Conformance.PDFA_3U;
        private PdfaValidator validator;
        private Limits limits = Limits.defaults();
        private OcrEngine ocrEngine;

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

        /**
         * Adds an invisible text layer. Without an engine, pages have no text. The archiver may be
         * used from several threads, so the engine may be called from several threads at once.
         */
        public Builder ocrEngine(OcrEngine engine) {
            this.ocrEngine = Objects.requireNonNull(engine, "engine");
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
