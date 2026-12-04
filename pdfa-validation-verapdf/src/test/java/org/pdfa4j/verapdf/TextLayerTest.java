// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.pdfa4j.ArchiveRequest;
import org.pdfa4j.ArchiveResult;
import org.pdfa4j.Conformance;
import org.pdfa4j.ImageSource;
import org.pdfa4j.OcrEngine;
import org.pdfa4j.OcrWord;
import org.pdfa4j.PdfaArchiver;

class TextLayerTest {

    @TempDir
    Path dir;

    @ParameterizedTest
    @EnumSource(Conformance.class)
    void textIsSearchableAndCompliant(Conformance level) throws Exception {
        var result = archive(level, 1, (page, dpi) -> List.of(
                new OcrWord("Rechnung", 300, 600, 600, 60),
                new OcrWord("Zürich", 300, 700, 400, 60),
                new OcrWord("CHF", 300, 800, 200, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        var text = text(result);
        assertTrue(text.contains("Rechnung") && text.contains("Zürich") && text.contains("CHF"), text);
    }

    @Test
    void textSitsOnTheWord() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1,
                (page, dpi) -> List.of(new OcrWord("Rechnung", 300, 600, 600, 60)));
        var positions = new ArrayList<TextPosition>();
        try (var doc = Loader.loadPDF(bytes(result))) {
            new PDFTextStripper() {
                @Override
                protected void processTextPosition(TextPosition p) {
                    positions.add(p);
                }
            }.getText(doc);
        }
        var first = positions.get(0);
        var last = positions.get(positions.size() - 1);
        assertEquals(72, first.getX(), 1);
        assertEquals(216, last.getX() + last.getWidth(), 1);
        assertTrue(first.getY() >= 144 && first.getY() <= 158.4, "baseline " + first.getY());
    }

    @Test
    void ligatureLettersComeBackUnchanged() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> List.of(
                new OcrWord("Offizier", 100, 100, 500, 60),
                new OcrWord("Auflage", 100, 200, 500, 60),
                new OcrWord("Schifffahrt", 100, 300, 500, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        var text = text(result);
        assertTrue(text.contains("Offizier") && text.contains("Auflage") && text.contains("Schifffahrt"), text);
    }

    @Test
    void fontIsEmbeddedOncePerDocument() throws Exception {
        var result = archive(Conformance.PDFA_3U, 2,
                (page, dpi) -> List.of(new OcrWord("Rechnung", 300, 600, 600, 60)));
        try (var doc = Loader.loadPDF(bytes(result))) {
            var fonts = new java.util.HashSet<Object>();
            for (var page : doc.getPages()) {
                for (var name : page.getResources().getFontNames()) {
                    fonts.add(page.getResources().getFont(name).getCOSObject());
                }
            }
            assertEquals(1, fonts.size());
        }
    }

    @Test
    void slowOcrStopsBeforeTheTextIsWritten() throws Exception {
        Path scan = dir.resolve("slow.png");
        ImageIO.write(new BufferedImage(100, 100, BufferedImage.TYPE_BYTE_GRAY), "png", scan.toFile());
        var archiver = PdfaArchiver.builder().validator(new VeraPdfValidator())
                .limits(new org.pdfa4j.Limits(10, 10_000_000L, java.time.Duration.ofMillis(200)))
                .ocrEngine((page, dpi) -> {
                    java.util.concurrent.locks.LockSupport.parkNanos(400_000_000L);
                    return List.of(new OcrWord("late", 1, 1, 10, 10));
                }).build();
        org.junit.jupiter.api.Assertions.assertThrows(org.pdfa4j.LimitExceededException.class,
                () -> archiver.archive(ArchiveRequest.builder().addPages(ImageSource.of(scan)).build()));
    }

    private ArchiveResult archive(Conformance level, int pages, OcrEngine engine) throws Exception {
        Path scan = dir.resolve("scan.png");
        var image = new BufferedImage(2480, 3508, BufferedImage.TYPE_BYTE_GRAY);
        ImageIO.write(image, "png", scan.toFile());
        var request = ArchiveRequest.builder();
        for (int i = 0; i < pages; i++) {
            request.addPages(ImageSource.of(scan));
        }
        return PdfaArchiver.builder().conformance(level).validator(new VeraPdfValidator()).ocrEngine(engine)
                .build().archive(request.build());
    }

    private static byte[] bytes(ArchiveResult result) throws Exception {
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        return out.toByteArray();
    }

    private static String text(ArchiveResult result) throws Exception {
        try (var doc = Loader.loadPDF(bytes(result))) {
            return new PDFTextStripper().getText(doc);
        }
    }
}
