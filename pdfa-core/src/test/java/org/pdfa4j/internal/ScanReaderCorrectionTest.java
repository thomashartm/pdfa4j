// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.Set;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.ImageSource;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
import org.pdfa4j.UnsupportedInputException;

class ScanReaderCorrectionTest {

    private static final int BLOCK = 8;
    private static final String TIFF_FORMAT = "javax_imageio_tiff_image_1.0";

    // Block coordinates of the marked blocks after the correction, for 10x5 blocks with marks at top-left (A)
    // and top-right (B): {orientation, width in blocks, height in blocks, Ax, Ay, Bx, By}.
    private static final int[][] ORIENTATIONS = {
        {1, 10, 5, 0, 0, 9, 0},
        {2, 10, 5, 9, 0, 0, 0},
        {3, 10, 5, 9, 4, 0, 4},
        {4, 10, 5, 0, 4, 9, 4},
        {5, 5, 10, 0, 0, 0, 9},
        {6, 5, 10, 4, 0, 4, 9},
        {7, 5, 10, 4, 9, 4, 0},
        {8, 5, 10, 0, 9, 0, 0},
    };

    @TempDir
    Path dir;

    private final ScanReader reader = new ScanReader(Limits.defaults());

    private record Page(BufferedImage image, int dpi) {}

    private List<Page> readAll(Path path) throws IOException {
        return readAll(reader, path);
    }

    private static List<Page> readAll(ScanReader scanReader, Path path) throws IOException {
        var pages = new ArrayList<Page>();
        scanReader.read(ImageSource.of(path), (image, dpi) -> pages.add(new Page(image, dpi)));
        return pages;
    }

    private static IIOMetadataNode field(int number, String type, String value) {
        var field = new IIOMetadataNode("TIFFField");
        field.setAttribute("number", String.valueOf(number));
        var list = new IIOMetadataNode(type + "s");
        var entry = new IIOMetadataNode(type);
        entry.setAttribute("value", value);
        list.appendChild(entry);
        field.appendChild(list);
        return field;
    }

    /** Writes a TIFF; a null dpi writes no resolution tags, a null orientation no orientation tag. */
    private Path tiff(String name, BufferedImage image, String xDpi, String yDpi, Integer orientation)
            throws IOException {
        var path = dir.resolve(name);
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var metadata = writer.getDefaultImageMetadata(
                    ImageTypeSpecifier.createFromRenderedImage(image), writer.getDefaultWriteParam());
            var ifd = new IIOMetadataNode("TIFFIFD");
            if (xDpi != null) {
                ifd.appendChild(field(282, "TIFFRational", xDpi + "/1"));
                ifd.appendChild(field(283, "TIFFRational", yDpi + "/1"));
                ifd.appendChild(field(296, "TIFFShort", "2"));
            }
            if (orientation != null) {
                ifd.appendChild(field(274, "TIFFShort", String.valueOf(orientation)));
            }
            var root = new IIOMetadataNode(TIFF_FORMAT);
            root.appendChild(ifd);
            metadata.mergeTree(TIFF_FORMAT, root);
            writer.write(null, new IIOImage(image, null, metadata), writer.getDefaultWriteParam());
        } finally {
            writer.dispose();
        }
        return path;
    }

    private static BufferedImage marked(int type) {
        var image = new BufferedImage(10 * BLOCK, 5 * BLOCK, type);
        var g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.setColor(Color.BLACK);
        g.fillRect(0, 0, BLOCK, BLOCK);
        g.fillRect(9 * BLOCK, 0, BLOCK, BLOCK);
        g.dispose();
        return image;
    }

    private static void assertMarks(int[] expected, BufferedImage image) {
        assertEquals(expected[1] * BLOCK, image.getWidth(), "width");
        assertEquals(expected[2] * BLOCK, image.getHeight(), "height");
        var dark = new HashSet<List<Integer>>();
        for (int by = 0; by < expected[2]; by++) {
            for (int bx = 0; bx < expected[1]; bx++) {
                int rgb = image.getRGB(bx * BLOCK + BLOCK / 2, by * BLOCK + BLOCK / 2);
                if ((rgb & 0xFF) < 100) {
                    dark.add(List.of(bx, by));
                }
            }
        }
        assertEquals(Set.of(List.of(expected[3], expected[4]), List.of(expected[5], expected[6])), dark,
                "marked blocks for orientation " + expected[0]);
    }

    private static byte[] plainJpeg(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    private static String exif(String ifdEntries, int count) {
        return exif(ifdEntries, count, "");
    }

    // Big-endian EXIF segment with the TIFF header at offset 0 of the payload; `tail` holds values the entries point to.
    private static String exif(String ifdEntries, int count, String tail) {
        int length = 2 + 6 + 8 + 2 + 12 * count + 4 + tail.length() / 2;
        return "ffe1" + String.format("%04x", length) + "457869660000" + "4d4d002a00000008"
                + String.format("%04x", count) + ifdEntries + "00000000" + tail;
    }

    private static String orientationEntry(int value) {
        return "0112" + "0003" + "00000001" + String.format("%04x", value) + "0000";
    }

    private enum Layout { AFTER_JFIF, BEFORE_JFIF, NO_JFIF }

    private Path jpegWithExif(String name, BufferedImage image, Layout layout, String exifHex) throws IOException {
        var jpeg = plainJpeg(image);
        var exif = HexFormat.of().parseHex(exifHex);
        var out = new ByteArrayOutputStream();
        int split = layout == Layout.AFTER_JFIF ? 20 : 2;
        out.write(jpeg, 0, split);
        out.write(exif);
        int rest = layout == Layout.NO_JFIF ? 20 : split;
        out.write(jpeg, rest, jpeg.length - rest);
        return Files.write(dir.resolve(name), out.toByteArray());
    }

    private Path jpegWithJfifDensity(String name, int units, int x, int y) throws IOException {
        var bytes = plainJpeg(marked(BufferedImage.TYPE_INT_RGB));
        bytes[13] = (byte) units;
        bytes[14] = (byte) (x >> 8);
        bytes[15] = (byte) x;
        bytes[16] = (byte) (y >> 8);
        bytes[17] = (byte) y;
        return Files.write(dir.resolve(name), bytes);
    }

    @Test
    void readsDpiFromFile() throws IOException {
        var tiff = tiff("dpi.tif", new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB), "200", "200", null);
        assertEquals(200, readAll(tiff).get(0).dpi());
        assertEquals(200, readAll(jpegWithJfifDensity("dpi.jpg", 1, 200, 200)).get(0).dpi());
        assertEquals(254, readAll(jpegWithJfifDensity("dpcm.jpg", 2, 100, 100)).get(0).dpi());
    }

    @Test
    void readsDpiFromExifWhenThereIsNoJfif() throws IOException {
        var entries = "011a" + "0005" + "00000001" + "00000026" + "011b" + "0005" + "00000001" + "0000002e";
        var path = jpegWithExif("exifdpi.jpg", marked(BufferedImage.TYPE_INT_RGB), Layout.NO_JFIF,
                exif(entries, 2, "000000c8" + "00000001" + "0000012c" + "00000001"));
        // x = 200, y = 300: pixels become square at 300 dpi
        var page = readAll(path).get(0);
        assertEquals(300, page.dpi());
        assertEquals(15 * BLOCK, page.image().getWidth());
    }

    @Test
    void readsDpiFromPng() throws IOException {
        var image = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        var writer = ImageIO.getImageWritersByFormatName("png").next();
        var path = dir.resolve("dpi.png");
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null);
            // 150 dpi is 5906 pixels per metre
            var root = new IIOMetadataNode("javax_imageio_png_1.0");
            var physical = new IIOMetadataNode("pHYs");
            physical.setAttribute("pixelsPerUnitXAxis", "5906");
            physical.setAttribute("pixelsPerUnitYAxis", "5906");
            physical.setAttribute("unitSpecifier", "meter");
            root.appendChild(physical);
            metadata.mergeTree("javax_imageio_png_1.0", root);
            writer.write(new IIOImage(image, null, metadata));
        } finally {
            writer.dispose();
        }
        assertEquals(150, readAll(path).get(0).dpi());
    }

    @Test
    void missingOrImplausibleDpiBecomes300() throws IOException {
        var png = dir.resolve("none.png");
        ImageIO.write(new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
        assertEquals(300, readAll(png).get(0).dpi());
        assertEquals(300, readAll(jpegWithJfifDensity("one.jpg", 1, 1, 1)).get(0).dpi());
        assertEquals(300, readAll(jpegWithJfifDensity("zero.jpg", 1, 0, 0)).get(0).dpi());
        assertEquals(300, readAll(jpegWithJfifDensity("aspect.jpg", 0, 1, 1)).get(0).dpi());
        var plain = new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB);
        for (var dpi : List.of("99", "1201", "72", "0")) {
            var page = readAll(tiff("dpi" + dpi + ".tif", plain, dpi, dpi, null)).get(0);
            assertEquals(300, page.dpi(), dpi);
            assertEquals(40, page.image().getWidth(), dpi);
        }
        assertEquals(300, readAll(tiff("none.tif", plain, null, null, null)).get(0).dpi());
    }

    @Test
    void oneImplausibleAxisMakesBothDefault() throws IOException {
        var page = readAll(tiff("mixed.tif", new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "1", "200", null))
                .get(0);
        assertEquals(300, page.dpi());
        assertEquals(40, page.image().getWidth());
        assertEquals(20, page.image().getHeight());
    }

    @Test
    void rotatesByExifOrientation() throws IOException {
        for (var layout : Layout.values()) {
            for (var expected : ORIENTATIONS) {
                var path = jpegWithExif("exif-" + layout + expected[0] + ".jpg", marked(BufferedImage.TYPE_INT_RGB),
                        layout, exif(orientationEntry(expected[0]), 1));
                var page = readAll(path).get(0);
                assertMarks(expected, page.image());
                assertEquals(300, page.dpi());
            }
        }
    }

    @Test
    void rotatesTiffByOrientationTag() throws IOException {
        for (var expected : ORIENTATIONS) {
            var path = tiff("o" + expected[0] + ".tif", marked(BufferedImage.TYPE_INT_RGB), "300", "300", expected[0]);
            assertMarks(expected, readAll(path).get(0).image());
        }
    }

    @Test
    void invalidTiffOrientationKeepsTheDpiAndDoesNotRotate() throws IOException {
        for (int invalid : new int[] {0, 9}) {
            var path = tiff("invalid" + invalid + ".tif", marked(BufferedImage.TYPE_INT_RGB), "200", "200", invalid);
            var page = readAll(path).get(0);
            assertEquals(200, page.dpi(), "orientation " + invalid);
            assertMarks(ORIENTATIONS[0], page.image());
        }
    }

    @Test
    void rotatesLittleEndianExif() throws IOException {
        var entry = "1201" + "0300" + "01000000" + "0600" + "0000";
        var hex = "ffe10022" + "457869660000" + "49492a0008000000" + "0100" + entry + "00000000";
        var path = jpegWithExif("le.jpg", marked(BufferedImage.TYPE_INT_RGB), Layout.BEFORE_JFIF, hex);
        assertMarks(ORIENTATIONS[5], readAll(path).get(0).image());
    }

    @Test
    void keepsBilevelImagesBilevelWhenRotatedAndScaled() throws IOException {
        for (var expected : ORIENTATIONS) {
            var path = tiff("bw" + expected[0] + ".tif", marked(BufferedImage.TYPE_BYTE_BINARY), "200", "200",
                    expected[0]);
            var image = readAll(path).get(0).image();
            assertEquals(BufferedImage.TYPE_BYTE_BINARY, image.getType());
            assertMarks(expected, image);
        }
        var fax = tiff("fax.tif", marked(BufferedImage.TYPE_BYTE_BINARY), "200", "100", 6);
        var page = readAll(fax).get(0);
        assertEquals(BufferedImage.TYPE_BYTE_BINARY, page.image().getType());
        assertEquals(200, page.dpi());
    }

    @Test
    void damagedExifMeansNoRotation() throws IOException {
        var bad = new ArrayList<String>();
        bad.add(exif(orientationEntry(9), 1));
        bad.add(exif(orientationEntry(0), 1));
        // IFD offset far past the end of the segment
        bad.add("ffe10022457869660000" + "4d4d002a7fffffff" + "0001" + orientationEntry(6) + "00000000");
        // negative IFD offset
        bad.add("ffe10022457869660000" + "4d4d002affffff00" + "0001" + orientationEntry(6) + "00000000");
        // entry count much larger than the data
        bad.add("ffe10022457869660000" + "4d4d002a00000008" + "ffff" + orientationEntry(6) + "00000000");
        // resolution value offset outside the segment
        bad.add(exif(orientationEntry(6) + "011a" + "0005" + "00000001" + "7fffff00", 2));
        // zero denominator
        bad.add(exif("011a" + "0005" + "00000001" + "0000001a", 1, "0000000100000000"));
        // not a TIFF header at all
        bad.add("ffe10022457869660000" + "0000000000000000" + "0001" + orientationEntry(6) + "00000000");
        // too short for a header
        bad.add("ffe100084578696600004d4d");
        for (int i = 0; i < bad.size(); i++) {
            var path = jpegWithExif("bad" + i + ".jpg", marked(BufferedImage.TYPE_INT_RGB), Layout.AFTER_JFIF,
                    bad.get(i));
            var page = readAll(path).get(0);
            assertEquals(10 * BLOCK, page.image().getWidth(), "case " + i);
            assertEquals(5 * BLOCK, page.image().getHeight(), "case " + i);
            assertEquals(300, page.dpi(), "case " + i);
        }
    }

    @Test
    void readsJpegWithNoMetadataSegmentsAtAll() throws IOException {
        var jpeg = plainJpeg(marked(BufferedImage.TYPE_INT_RGB));
        var stripped = new ByteArrayOutputStream();
        stripped.write(jpeg, 0, 2);
        stripped.write(jpeg, 20, jpeg.length - 20);
        var page = readAll(Files.write(dir.resolve("bare.jpg"), stripped.toByteArray())).get(0);
        assertEquals(10 * BLOCK, page.image().getWidth());
        assertEquals(300, page.dpi());
    }

    @Test
    void flattensTransparencyOnWhite() throws IOException {
        var path = dir.resolve("clear.png");
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB), "png", path.toFile());
        var image = readAll(path).get(0).image();
        assertEquals(0xFFFFFFFF, image.getRGB(5, 5));
        assertFalse(image.getColorModel().hasAlpha());
    }

    @Test
    void flattensPartialTransparencyOnWhite() throws IOException {
        var source = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, 0xFF000000);
        source.setRGB(1, 0, 0x00000000);
        var path = dir.resolve("half.png");
        ImageIO.write(source, "png", path.toFile());
        var image = readAll(path).get(0).image();
        assertEquals(0xFF000000, image.getRGB(0, 0));
        assertEquals(0xFFFFFFFF, image.getRGB(1, 0));
    }

    @Test
    void makesPixelsSquareAtTheHigherResolution() throws IOException {
        var plain = new BufferedImage(100, 50, BufferedImage.TYPE_INT_RGB);
        var page = readAll(tiff("fax.tif", plain, "200", "100", null)).get(0);
        assertEquals(100, page.image().getWidth());
        assertEquals(100, page.image().getHeight());
        assertEquals(200, page.dpi());
        var wide = readAll(tiff("wide.tif", plain, "100", "200", null)).get(0);
        assertEquals(200, wide.image().getWidth());
        assertEquals(50, wide.image().getHeight());
        assertEquals(200, wide.dpi());
    }

    @Test
    void acceptsFaxResolutionBelowTheLimitOnTheLowerAxis() throws IOException {
        var plain = new BufferedImage(100, 49, BufferedImage.TYPE_INT_RGB);
        var page = readAll(tiff("fax204.tif", plain, "204", "98", null)).get(0);
        assertEquals(204, page.dpi());
        assertEquals(100, page.image().getWidth());
        assertEquals(102, page.image().getHeight());
    }

    @Test
    void axesMoreThanFourTimesApartAreNotTrusted() throws IOException {
        var plain = new BufferedImage(100, 50, BufferedImage.TYPE_INT_RGB);
        var page = readAll(tiff("far.tif", plain, "1000", "200", null)).get(0);
        assertEquals(300, page.dpi());
        assertEquals(100, page.image().getWidth());
        assertEquals(50, page.image().getHeight());
        assertEquals(200, readAll(tiff("four.tif", plain, "200", "50", null)).get(0).dpi());
    }

    // Rewrites the ImageWidth entry of a one-pixel-high TIFF to a LONG with the given value.
    private Path withHeaderWidth(Path tiff, long width) throws IOException {
        var bytes = Files.readAllBytes(tiff);
        var buffer = ByteBuffer.wrap(bytes);
        int ifd = buffer.getInt(4);
        for (int i = 0; i < buffer.getShort(ifd); i++) {
            int entry = ifd + 2 + 12 * i;
            if (buffer.getShort(entry) == 256) {
                buffer.putShort(entry + 2, (short) 4);
                buffer.putInt(entry + 8, (int) width);
            }
        }
        return Files.write(tiff, bytes);
    }

    @Test
    void scaledSizeThatWrapsAnIntIsStillOverTheLimit() throws IOException {
        var limited = new ScanReader(new Limits(500, 200_000_000, Limits.defaults().timeout()));
        // At 100x400 dpi the width grows 4 times: 1.1 billion gives 4.4 billion, 2^30 gives 2^32 (0 as an int).
        for (long width : new long[] {1_100_000_000L, 1L << 30}) {
            var bilevel = new BufferedImage(8, 1, BufferedImage.TYPE_BYTE_BINARY);
            var path = withHeaderWidth(tiff("wrap" + width + ".tif", bilevel, "100", "400", null), width);
            var pages = new ArrayList<Page>();
            assertThrows(LimitExceededException.class,
                    () -> limited.read(ImageSource.of(path), (image, dpi) -> pages.add(new Page(image, dpi))),
                    "width " + width);
            assertTrue(pages.isEmpty());
        }
    }

    @Test
    void implausibleJfifDensityDoesNotHideExifResolution() throws IOException {
        var entries = "011a" + "0005" + "00000001" + "00000026" + "011b" + "0005" + "00000001" + "0000002e";
        var path = jpegWithExif("both.jpg", marked(BufferedImage.TYPE_INT_RGB), Layout.AFTER_JFIF,
                exif(entries, 2, "000000c8" + "00000001" + "000000c8" + "00000001"));
        var bytes = Files.readAllBytes(path);
        bytes[13] = 1;
        bytes[14] = bytes[16] = 0;
        bytes[15] = bytes[17] = 1;
        Files.write(path, bytes);
        assertEquals(200, readAll(path).get(0).dpi());
    }

    @Test
    void skipsFillBytesAndMarkersWithoutLengthInFrontOfExif() throws IOException {
        for (var filler : List.of("ff", "ffffff", "ff01", "ffd0ff")) {
            var path = jpegWithExif("fill.jpg", marked(BufferedImage.TYPE_INT_RGB), Layout.AFTER_JFIF,
                    filler + exif(orientationEntry(6), 1));
            assertMarks(ORIENTATIONS[5], readAll(path).get(0).image());
        }
    }

    @Test
    void randomDamageToTheMetadataSegmentsGivesAPageOrUnsupportedInput() throws IOException {
        var entries = orientationEntry(6) + "011a" + "0005" + "00000001" + "00000032" + "011b" + "0005" + "00000001"
                + "0000003a";
        var original = Files.readAllBytes(jpegWithExif("fuzz.jpg", marked(BufferedImage.TYPE_INT_RGB),
                Layout.AFTER_JFIF, exif(entries, 3, "000000c8" + "00000001" + "000000c8" + "00000001")));
        int damaged = 20 + 2 + 2 + 6 + 8 + 2 + 36 + 4 + 16;
        var random = new Random(42);
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            for (int run = 0; run < 300; run++) {
                var bytes = original.clone();
                for (int i = 1 + random.nextInt(4); i > 0; i--) {
                    bytes[2 + random.nextInt(damaged - 2)] = (byte) random.nextInt(256);
                }
                var path = Files.write(dir.resolve("fuzz-" + run + ".jpg"), bytes);
                try {
                    readAll(path);
                } catch (UnsupportedInputException expected) {
                    // a damaged file may be refused, but nothing else may come out
                }
            }
        });
    }

    @Test
    void scalesBeforeRotating() throws IOException {
        var plain = new BufferedImage(100, 50, BufferedImage.TYPE_INT_RGB);
        var page = readAll(tiff("fax6.tif", plain, "100", "200", 6)).get(0);
        assertEquals(50, page.image().getWidth());
        assertEquals(200, page.image().getHeight());
    }

    @Test
    void limitHoldsForTheScaledSize() throws IOException {
        var path = tiff("fax.tif", new BufferedImage(100, 50, BufferedImage.TYPE_INT_RGB), "200", "100", null);
        var limited = new ScanReader(new Limits(500, 6_000, Limits.defaults().timeout()));
        var pages = new ArrayList<Page>();
        assertThrows(LimitExceededException.class,
                () -> limited.read(ImageSource.of(path), (image, dpi) -> pages.add(new Page(image, dpi))));
        assertTrue(pages.isEmpty());
    }
}
