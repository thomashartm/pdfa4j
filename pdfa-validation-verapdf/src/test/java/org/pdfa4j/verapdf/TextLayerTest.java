// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pdfa4j.ArchiveRequest;
import org.pdfa4j.ArchiveResult;
import org.pdfa4j.Conformance;
import org.pdfa4j.ImageSource;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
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
        var last = positions.stream().filter(p -> !p.getUnicode().isBlank()).reduce((a, b) -> b).orElseThrow();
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
            var fonts = new HashSet<Object>();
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
        var read = new AtomicBoolean();
        var words = new AbstractList<OcrWord>() {
            @Override
            public OcrWord get(int index) {
                read.set(true);
                return new OcrWord("late", 1, 1, 10, 10);
            }

            @Override
            public int size() {
                read.set(true);
                return 1;
            }
        };
        var archiver = PdfaArchiver.builder().validator(new VeraPdfValidator())
                .limits(new Limits(10, 10_000_000L, Duration.ofMillis(200), 1_000_000L))
                .ocrEngine((page, dpi) -> {
                    LockSupport.parkNanos(400_000_000L);
                    return words;
                }).build();
        assertThrows(LimitExceededException.class,
                () -> archiver.archive(ArchiveRequest.builder().addPages(ImageSource.of(scan)).build()));
        assertTrue(!read.get(), "the words were read after the time was up");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 6, 10})
    void closeWordsStaySeparate(int gap) throws Exception {
        var words = new ArrayList<OcrWord>();
        int x = 100;
        for (var w : new String[] {"Das", "ist", "ein", "Test"}) {
            int width = 40 * w.length();
            words.add(new OcrWord(w, x, 100, width, 60));
            x += width + gap;
        }
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> words);
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        assertEquals("Das ist ein Test", text(result).trim());
    }

    @Test
    void wordsOfDifferentHeightAndLinesStayInOrder() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> List.of(
                new OcrWord("Ich", 100, 100, 120, 60), new OcrWord("an", 226, 120, 80, 40),
                new OcrWord("Tag", 312, 100, 120, 60), new OcrWord("gypsum", 438, 90, 240, 80),
                new OcrWord("ende", 684, 100, 160, 60),
                new OcrWord("Zweite", 100, 300, 240, 60), new OcrWord("Zeile", 346, 300, 200, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        assertEquals("Ich an Tag gypsum ende Zweite Zeile", text(result).trim().replaceAll("\\s+", " "));
        assertTrue(!text(result).contains("  "), text(result));
    }

    @Test
    void badBoxesAreCutToThePage() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> List.of(
                new OcrWord("Huge", 0, 100, Integer.MAX_VALUE, 60),
                new OcrWord("Partly", 2400, 200, 400, 60),
                new OcrWord("Outside", 5000, 300, 400, 60),
                new OcrWord("Below", 100, 9000, 400, 60),
                new OcrWord("Overflow", Integer.MAX_VALUE - 5, 400, 400, 60),
                new OcrWord("Inside", 100, 500, 400, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        var text = text(result);
        assertTrue(text.contains("Inside") && text.contains("Huge") && text.contains("Partly"), text);
        assertTrue(!text.contains("Outside") && !text.contains("Below") && !text.contains("Overflow"), text);
    }

    @Test
    void unicodeComesBackUnchanged() throws Exception {
        var words = List.of("u\u0308", "\u20AC", "\u2013", "\u201E\u201C", "\u0391\u03B2\u03B3", "\u0416\u0443\u043A");
        var boxes = new ArrayList<OcrWord>();
        for (int i = 0; i < words.size(); i++) {
            boxes.add(new OcrWord(words.get(i), 100, 100 + 100 * i, 300, 60));
        }
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> boxes);
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        var text = text(result);
        for (var w : words) {
            assertTrue(text.contains(w), w + " missing in " + text);
        }
    }

    @Test
    void unknownGlyphSkipsOnlyThatWord() throws Exception {
        var result = archive(Conformance.PDFA_3U, 2, (page, dpi) -> List.of(
                new OcrWord("Total", 100, 100, 300, 60),
                new OcrWord("\u8ACB\u6C42\u66F8", 100, 200, 300, 60),
                new OcrWord("a\tb", 100, 300, 300, 60),
                new OcrWord("a\u0001b", 100, 400, 300, 60),
                new OcrWord("\uD83D\uDE00", 100, 500, 300, 60),
                new OcrWord("x\uD83Dy", 100, 600, 300, 60),
                new OcrWord("Mix\u8ACBed", 100, 700, 300, 60),
                new OcrWord("a\u0000b", 100, 900, 300, 60),
                new OcrWord("a\uFEFFb", 100, 1000, 300, 60),
                new OcrWord("a\rb", 100, 1100, 300, 60),
                new OcrWord("Ende", 100, 1200, 300, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        var text = text(result);
        assertTrue(text.contains("Total") && text.contains("Ende"), text);
        assertTrue(!text.contains("Mix") && !text.contains("Mixed"), text);
        int skippedPerPage = 9;
        assertEquals(skippedPerPage * 2, skippedWords(result).size(), result.actions().toString());
        assertTrue(skippedWords(result).stream().anyMatch(a -> a.contains("Page 1") && a.contains("\u8ACB\u6C42\u66F8")));
        assertTrue(skippedWords(result).stream().anyMatch(a -> a.contains("Page 2") && a.contains("Mix\u8ACBed")));
    }

    @Test
    void emptyPageIsCompliant() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1, (page, dpi) -> List.of());
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        assertEquals(List.of(), skippedWords(result));
    }

    @Test
    void documentWithOnlyUnknownWordsIsCompliantWithoutFont() throws Exception {
        var result = archive(Conformance.PDFA_3U, 1,
                (page, dpi) -> List.of(new OcrWord("\u8ACB\u6C42\u66F8", 100, 100, 300, 60)));
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
        assertEquals(1, skippedWords(result).size());
        assertTrue(!hasEmbeddedFont(result));
        var known = archive(Conformance.PDFA_3U, 1, (page, dpi) -> List.of(new OcrWord("Total", 100, 100, 300, 60)));
        assertTrue(hasEmbeddedFont(known));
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

    private static List<String> skippedWords(ArchiveResult result) {
        return result.actions().stream().filter(a -> a.contains("searchable text")).toList();
    }

    private static boolean hasEmbeddedFont(ArchiveResult result) throws Exception {
        try (var doc = Loader.loadPDF(bytes(result))) {
            for (var page : doc.getPages()) {
                for (var name : page.getResources().getFontNames()) {
                    if (page.getResources().getFont(name).isEmbedded()) {
                        return true;
                    }
                }
            }
            return false;
        }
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
