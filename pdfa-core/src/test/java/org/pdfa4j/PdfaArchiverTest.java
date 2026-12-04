// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.xmpbox.XMPMetadata;
import org.apache.xmpbox.xml.DomXmpParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfaArchiverTest {

    @TempDir
    Path dir;

    @Test
    void requiresAnExplicitValidator() {
        assertThrows(IllegalStateException.class, () -> PdfaArchiver.builder().build());
    }

    @Test
    void rejectsRequestWithoutPages() {
        assertThrows(IllegalStateException.class, () -> ArchiveRequest.builder().build());
    }

    @Test
    void nonCompliantOutputIsNeverReturned() throws Exception {
        var report = new ValidationReport(ValidationReport.Status.NON_COMPLIANT, Conformance.PDFA_3U, List.of("6.1-1"));
        var archiver = PdfaArchiver.builder().validator((pdf, conformance) -> report).build();
        var request = ArchiveRequest.builder()
                .addPages(ImageSource.of(png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB)))).build();
        var e = assertThrows(PdfaComplianceException.class, () -> archiver.archive(request));
        assertSame(report, e.report());
        assertTrue(e.getMessage().contains("6.1-1"), e.getMessage());
    }

    @Test
    void complianceExceptionSurvivesSerialization() throws Exception {
        var report = new ValidationReport(ValidationReport.Status.NON_COMPLIANT, Conformance.PDFA_3U, List.of("6.1-1"));
        var bytes = new ByteArrayOutputStream();
        try (var out = new ObjectOutputStream(bytes)) {
            out.writeObject(new PdfaComplianceException(report));
        }
        try (var in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            assertEquals(report, ((PdfaComplianceException) in.readObject()).report());
        }
    }

    @Test
    void hashMatchesWrittenBytes() throws Exception {
        var path = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(out.toByteArray())),
                result.sha256());
    }

    @Test
    void enforcesPageLimit() throws Exception {
        var two = TiffFixtures.write(dir.resolve("two.tif"), ByteOrder.BIG_ENDIAN, 20, 20);
        assertThrows(LimitExceededException.class, () -> archiveWith(limits(1, Duration.ofMinutes(1)), two));
        assertTrue(archiveWith(limits(2, Duration.ofMinutes(1)), two).length > 0);
        // the limit covers all sources together
        var one = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        assertThrows(LimitExceededException.class, () -> archiveWith(limits(1, Duration.ofMinutes(1)), one, one));
    }

    @Test
    void stopsAnEndlessTiffAtThePageLimit() throws Exception {
        var path = TiffFixtures.write(dir.resolve("loop.tif"), ByteOrder.BIG_ENDIAN, 20);
        TiffFixtures.loop(path);
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> archiveWith(limits(3, Duration.ofMinutes(1)), path)));
    }

    @Test
    void enforcesTimeout() throws Exception {
        var path = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        assertThrows(LimitExceededException.class, () -> archiveWith(limits(10, Duration.ZERO), path));
        assertTrue(archiveWith(limits(10, ChronoUnit.FOREVER.getDuration()), path).length > 0);
    }

    @Test
    void stopsAnEndlessTiffAtTheTimeout() throws Exception {
        var path = TiffFixtures.write(dir.resolve("loop.tif"), ByteOrder.BIG_ENDIAN, 20);
        TiffFixtures.loop(path);
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> archiveWith(limits(Integer.MAX_VALUE, Duration.ofMillis(200)), path)));
    }

    /** Decoding each of these takes ten seconds or more without a deadline; a 300 ms timeout must stop it long before that. */
    @Test
    void timeoutStopsAJpegWithThousandsOfScans() throws Exception {
        var many = JpegFixtures.repeatLastScan(JpegFixtures.flat(4000), 300);
        assertStopsQuickly(Files.write(dir.resolve("many.jpg"), many));
    }

    @Test
    void timeoutStopsThemBehindAnEmptyFirstImage() throws Exception {
        var many = JpegFixtures.repeatLastScan(JpegFixtures.flat(4000), 300);
        var out = new ByteArrayOutputStream();
        out.write(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9});
        out.write(many);
        assertStopsQuickly(Files.write(dir.resolve("empty-first.jpg"), out.toByteArray()));
    }

    @Test
    void timeoutStopsAJpegInsideATiffWhoseByteCountIsTooSmall() throws Exception {
        var many = JpegFixtures.repeatLastScan(JpegFixtures.flat(4000), 3000);
        var new7 = TiffFixtures.jpegTiff(dir.resolve("new.tif"), 7, false, many);
        TiffFixtures.setEntry(new7, 279, 100);
        var old6 = TiffFixtures.jpegTiff(dir.resolve("old.tif"), 6, false, many);
        TiffFixtures.setEntry(old6, 514, 100);
        assertStopsQuickly(new7);
        assertStopsQuickly(old6);
    }

    @Test
    void timeoutStopsManyTilesThatShareOneLargeJpeg() throws Exception {
        assertStopsQuickly(TiffFixtures.sharedJpegTiff(dir.resolve("shared.tif"), JpegFixtures.flat(4000), 300));
    }

    @Test
    void timeoutStopsAStripWithJpegTables() throws Exception {
        var split = JpegFixtures.splitTables(JpegFixtures.repeatLastScan(JpegFixtures.flat(4000), 3000));
        assertStopsQuickly(TiffFixtures.jpegTablesTiff(dir.resolve("tables.tif"), 7, split[0], split[1]));
    }

    private void assertStopsQuickly(Path path) {
        assertTimeoutPreemptively(Duration.ofSeconds(4), () -> assertThrows(LimitExceededException.class,
                () -> archiveWith(limits(10, Duration.ofMillis(300)), path), path.toString()));
    }

    private static Limits limits(int maxPages, Duration timeout) {
        return new Limits(maxPages, Limits.defaults().maxPixelsPerPage(), timeout, 1);
    }

    private byte[] archiveWith(Limits limits, Path... paths) throws IOException {
        var request = ArchiveRequest.builder();
        for (var path : paths) {
            request.addPages(ImageSource.of(path));
        }
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).limits(limits).build()
                .archive(request.build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        return out.toByteArray();
    }

    @Test
    void pageSizeFollowsDpi() throws Exception {
        var pdf = archive(png("a.png", new BufferedImage(300, 600, BufferedImage.TYPE_INT_RGB)));
        try (var doc = Loader.loadPDF(pdf)) {
            assertEquals(72f, doc.getPage(0).getMediaBox().getWidth(), 0.01f);
            assertEquals(144f, doc.getPage(0).getMediaBox().getHeight(), 0.01f);
        }
    }

    @Test
    void returnsTheValidatorsReportAndReadOnlyActions() throws Exception {
        var path = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
        assertEquals(ValidationReport.Status.NOT_CHECKED, result.validation().status());
        assertEquals(2, result.actions().size(), result.actions().toString()); // 300 dpi assumed, stored as JPEG
        assertThrows(UnsupportedOperationException.class, () -> result.actions().add("x"));
    }

    @Test
    void theOcrEngineCannotChangeThePicture() throws Exception {
        var white = two(BufferedImage.TYPE_INT_RGB, Color.WHITE, Color.WHITE);
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).ocrEngine((page, dpi) -> {
            var g = page.createGraphics();
            g.setColor(Color.BLACK);
            g.fillRect(0, 0, 40, 40);
            g.dispose();
            return List.of();
        }).build().archive(ArchiveRequest.builder().addPages(ImageSource.of(png("white.png", white))).build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        try (var doc = Loader.loadPDF(out.toByteArray())) {
            assertEquals(0xFFFFFF, new PDFRenderer(doc).renderImageWithDPI(0, 300).getRGB(20, 20) & 0xFFFFFF);
        }
    }

    @Test
    void leavesNoTempFileBehind() throws Exception {
        var path = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        var before = tempFiles();
        archive(path);
        assertEquals(before, tempFiles());
        var closed = new PDDocument();
        closed.close();
        assertThrows(IOException.class, () -> PdfaArchiver.save(closed));
        assertEquals(before, tempFiles());
    }

    @Test
    void aMissingTempFileDoesNotHideTheFirstError() throws Exception {
        var failure = new IOException("disk full");
        try (var document = new PDDocument() {
            @Override
            public void save(File file) throws IOException {
                Files.delete(file.toPath());
                throw failure;
            }
        }) {
            assertSame(failure, assertThrows(IOException.class, () -> PdfaArchiver.save(document)));
        }
    }

    static Set<Path> tempFiles() throws IOException {
        try (var files = Files.list(Path.of(System.getProperty("java.io.tmpdir")))) {
            return files.filter(f -> f.getFileName().toString().startsWith("pdfa4j")).collect(Collectors.toSet());
        }
    }

    @Test
    void rejectsPagesTooLargeForJpeg() throws Exception {
        var path = png("wide.png", new BufferedImage(65_501, 1, BufferedImage.TYPE_BYTE_GRAY));
        assertThrows(UnsupportedInputException.class, () -> archive(path));
    }

    @Test
    void keepsTheColoursOfEveryImageType() throws Exception {
        var ink = new Color(200, 30, 30);
        check(binary(0xFF000000, 0xFFFFFFFF));
        // an inverted palette: index 0 is white, so a raw bit copy would come out inverted
        check(binary(0xFFFFFFFF, 0xFF000000));
        check(binary(0xFFFFFFFF, 0xFFFFFF00));
        check(two(BufferedImage.TYPE_BYTE_GRAY, Color.BLACK, Color.WHITE));
        check(two(BufferedImage.TYPE_USHORT_GRAY, Color.BLACK, Color.WHITE));
        check(two(BufferedImage.TYPE_INT_RGB, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_3BYTE_BGR, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_BYTE_INDEXED, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_INT_ARGB, ink, Color.WHITE));
    }

    @Test
    void usesCcittForBlackAndWhiteAndJpegForTheRest() throws Exception {
        assertEquals(COSName.CCITTFAX_DECODE, filterOf(binary(0xFF000000, 0xFFFFFFFF)));
        assertEquals(COSName.CCITTFAX_DECODE, filterOf(binary(0xFFFFFFFF, 0xFF000000)));
        assertEquals(COSName.DCT_DECODE, filterOf(two(BufferedImage.TYPE_BYTE_GRAY, Color.BLACK, Color.WHITE)));
        assertEquals(COSName.DCT_DECODE, filterOf(two(BufferedImage.TYPE_INT_RGB, Color.RED, Color.WHITE)));
        assertEquals(COSName.DCT_DECODE, filterOf(binary(0xFFFFFFFF, 0xFFFFFF00)));
    }

    @Test
    void writesBlackAndWhitePagesWiderThanJpegAllows() throws Exception {
        var image = new BufferedImage(65_501, 1, BufferedImage.TYPE_BYTE_BINARY);
        assertEquals(COSName.CCITTFAX_DECODE, filterOf(image));
    }

    @Test
    void keepsEveryGreyLevel() throws Exception {
        for (int bits : new int[] {8, 16}) {
            checkRamp(ramp(true, bits, false, 255), 1, bits);
            checkRamp(ramp(true, bits, true, 255), 1, bits);
            checkRamp(ramp(false, bits, false, 255), 3, bits);
            checkRamp(ramp(false, bits, true, 255), 3, bits);
        }
    }

    @Test
    void blendsPartialTransparencyOnWhite() throws Exception {
        // v * a + 255 * (1 - a) with a = 128 / 255; 16-bit samples are v * 257 and alpha 128 * 257
        for (int bits : new int[] {8, 16}) {
            var grey = ramp(true, bits, true, 128);
            var rgb = ramp(false, bits, true, 128);
            var expected = new int[256];
            for (int v = 0; v < 256; v++) {
                expected[v] = (int) Math.round(v * 128 / 255.0 + 255 * 127 / 255.0);
            }
            checkAgainst(grey, expected, 1);
            checkAgainst(rgb, expected, 3);
        }
    }

    @Test
    void infoMatchesXmp() throws Exception {
        var pdf = archive(Conformance.PDFA_3U, "Rechnung & Müller");
        try (var doc = Loader.loadPDF(pdf)) {
            var info = doc.getDocumentInformation();
            var xmp = xmp(doc);
            assertEquals("Rechnung & Müller", info.getTitle());
            assertEquals("Rechnung & Müller", xmp.getDublinCoreSchema().getTitle());
            assertEquals(info.getProducer(), xmp.getAdobePDFSchema().getProducer());
            assertEquals(info.getCreationDate().toInstant(), xmp.getXMPBasicSchema().getCreateDate().toInstant());
            assertEquals(info.getModificationDate().toInstant(), xmp.getXMPBasicSchema().getModifyDate().toInstant());
            assertEquals(info.getCreationDate().toInstant(), info.getModificationDate().toInstant());
        }
    }

    @Test
    void keepsAwkwardTitlesIdenticalInBothPlaces() throws Exception {
        for (var title : List.of("Rechnung & Müller <1>", "Rechnung \uD83D\uDE00", "Zeile 1\nZeile 2",
                "a\tb", "a\rb", "a\u0085b", "", "  padded  ")) {
            try (var doc = Loader.loadPDF(archive(Conformance.PDFA_3U, title))) {
                assertEquals(title, doc.getDocumentInformation().getTitle());
                assertEquals(title, xmp(doc).getDublinCoreSchema().getTitle());
            }
        }
    }

    @Test
    void rejectsTitlesXmlCannotHold() {
        for (var title : List.of("a\u0000b", "a\u0008b", "a\uFFFEb", "a\uD800b")) {
            assertThrows(IllegalArgumentException.class,
                    () -> DocumentMetadata.builder().title(title).build(), title);
        }
    }

    @Test
    void writesTheConformanceLevelIntoTheXmp() throws Exception {
        for (var level : Conformance.values()) {
            try (var doc = Loader.loadPDF(archive(level, null))) {
                var id = xmp(doc).getPDFAIdentificationSchema();
                assertEquals(3, id.getPart());
                assertEquals(level == Conformance.PDFA_3U ? "U" : "B", id.getConformance());
            }
        }
    }

    @Test
    void worksWithoutTitle() throws Exception {
        try (var doc = Loader.loadPDF(archive(Conformance.PDFA_3U, null))) {
            assertEquals(null, doc.getDocumentInformation().getTitle());
            assertEquals(null, xmp(doc).getDublinCoreSchema());
            assertEquals(doc.getDocumentInformation().getProducer(), xmp(doc).getAdobePDFSchema().getProducer());
        }
    }

    @Test
    void addsTheColourProfile() throws Exception {
        try (var doc = Loader.loadPDF(archive(Conformance.PDFA_3U, null))) {
            var intents = doc.getDocumentCatalog().getOutputIntents();
            assertEquals(1, intents.size());
            assertEquals(3, intents.get(0).getDestOutputIntent().getInt(COSName.N));
        }
    }

    @Test
    void setsTrailerId() throws Exception {
        var first = trailerId(archive(Conformance.PDFA_3U, null));
        var second = trailerId(archive(Conformance.PDFA_3U, null));
        assertEquals(2, first.size());
        assertEquals(2, second.size());
        assertTrue(first.getString(0).length() > 0);
        assertNotEquals(first.getString(0), second.getString(0));
    }

    private static COSArray trailerId(byte[] pdf) throws IOException {
        try (var doc = Loader.loadPDF(pdf)) {
            return doc.getDocument().getTrailer().getCOSArray(COSName.ID);
        }
    }

    private static XMPMetadata xmp(PDDocument doc) throws Exception {
        try (var in = doc.getDocumentCatalog().getMetadata().createInputStream()) {
            return new DomXmpParser().parse(in);
        }
    }

    private byte[] archive(Conformance level, String title) throws IOException {
        var metadata = DocumentMetadata.builder().title(title).build();
        var result = PdfaArchiver.builder().conformance(level).validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(png("t.png",
                        new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB)))).metadata(metadata).build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        return out.toByteArray();
    }

    /** 256 columns, one grey level (or an RGB ramp) per column. Alpha is applied to every pixel. */
    private static BufferedImage ramp(boolean grey, int bits, boolean alpha, int alphaLevel) {
        int bands = (grey ? 1 : 3) + (alpha ? 1 : 0);
        int type = bits == 8 ? DataBuffer.TYPE_BYTE : DataBuffer.TYPE_USHORT;
        var space = ColorSpace.getInstance(grey ? ColorSpace.CS_GRAY : ColorSpace.CS_sRGB);
        var model = new ComponentColorModel(space, alpha, false,
                alpha ? Transparency.TRANSLUCENT : Transparency.OPAQUE, type);
        var raster = Raster.createInterleavedRaster(type, 256, 16, bands, null);
        int scale = bits == 8 ? 1 : 257;
        for (int x = 0; x < 256; x++) {
            for (int y = 0; y < 16; y++) {
                for (int b = 0; b < bands; b++) {
                    boolean isAlpha = alpha && b == bands - 1;
                    raster.setSample(x, y, b, (isAlpha ? alphaLevel : x) * scale);
                }
            }
        }
        return new BufferedImage(model, raster, false, null);
    }

    private void checkRamp(BufferedImage image, int channels, int bits) throws Exception {
        var expected = new int[256];
        for (int v = 0; v < 256; v++) {
            expected[v] = v;
        }
        checkAgainst(image, expected, channels);
    }

    /** Every column of the rendered page must be the expected level in all channels, give or take JPEG noise. */
    private void checkAgainst(BufferedImage image, int[] expected, int channels) throws Exception {
        var pdf = archive(png("ramp.png", image));
        try (var doc = Loader.loadPDF(pdf)) {
            var rendered = new PDFRenderer(doc).renderImageWithDPI(0, 300);
            // The page is 61.44 points wide, so the renderer drops the last, partial column.
            for (int x = 0; x < 255; x++) {
                var color = new Color(rendered.getRGB(x, 8));
                for (int c : new int[] {color.getRed(), color.getGreen(), color.getBlue()}) {
                    assertTrue(Math.abs(c - expected[x]) <= 4, "level " + x + " of " + image.getColorModel()
                            + " came out as " + c + ", expected " + expected[x]);
                }
            }
        }
    }

    private COSName filterOf(BufferedImage image) throws Exception {
        try (var doc = Loader.loadPDF(archive(png("f.png", image)))) {
            var resources = doc.getPage(0).getResources();
            var name = resources.getXObjectNames().iterator().next();
            var xObject = (PDImageXObject) resources.getXObject(name);
            return (COSName) xObject.getCOSObject().getFilters();
        }
    }

    private static BufferedImage binary(int leftRgb, int rightRgb) {
        // index 0 gets the left colour, index 1 the right colour, so the raw bits are 0 | 1
        var palette = new IndexColorModel(1, 2, new byte[] {(byte) (leftRgb >> 16), (byte) (rightRgb >> 16)},
                new byte[] {(byte) (leftRgb >> 8), (byte) (rightRgb >> 8)},
                new byte[] {(byte) leftRgb, (byte) rightRgb});
        var image = new BufferedImage(40, 40, BufferedImage.TYPE_BYTE_BINARY, palette);
        for (int x = 20; x < 40; x++) {
            for (int y = 0; y < 40; y++) {
                image.getRaster().setSample(x, y, 0, 1);
            }
        }
        return image;
    }

    private static BufferedImage two(int type, Color left, Color right) {
        var image = new BufferedImage(40, 40, type);
        var g = image.createGraphics();
        g.setColor(left);
        g.fillRect(0, 0, 20, 40);
        g.setColor(right);
        g.fillRect(20, 0, 20, 40);
        g.dispose();
        return image;
    }

    /** The rendered page must show the colours of the source image. */
    private void check(BufferedImage image) throws Exception {
        var pdf = archive(png("c.png", image));
        try (var doc = Loader.loadPDF(pdf)) {
            var rendered = new PDFRenderer(doc).renderImageWithDPI(0, 300);
            for (int x : new int[] {5, 35}) {
                var expected = new Color(image.getRGB(x, 20));
                var actual = new Color(rendered.getRGB(x, 20));
                assertTrue(close(expected, actual), "type " + image.getType() + " x " + x + ": " + actual
                        + " instead of " + expected);
            }
        }
    }

    private static boolean close(Color a, Color b) {
        return Math.abs(a.getRed() - b.getRed()) < 12 && Math.abs(a.getGreen() - b.getGreen()) < 12
                && Math.abs(a.getBlue() - b.getBlue()) < 12;
    }

    /** A PNG without a resolution is read as 300 dpi. */
    private Path png(String name, BufferedImage image) throws IOException {
        var path = dir.resolve(name);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private byte[] archive(Path path) throws IOException {
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        return out.toByteArray();
    }
}
