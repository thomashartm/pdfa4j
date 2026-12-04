// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.ImageSource;
import org.pdfa4j.JpegFixtures;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
import org.pdfa4j.TiffFixtures;
import org.pdfa4j.UnsupportedInputException;

class ScanReaderTest {

    @TempDir
    Path dir;

    private final ScanReader reader = new ScanReader(Limits.defaults());

    private Path tiff(String name, int... widths) throws IOException {
        return tiff(name, ByteOrder.BIG_ENDIAN, widths);
    }

    private Path tiff(String name, ByteOrder order, int... widths) throws IOException {
        return TiffFixtures.write(dir.resolve(name), order, widths);
    }

    private List<BufferedImage> readAll(Path path) throws IOException {
        var pages = new ArrayList<BufferedImage>();
        reader.read(ImageSource.of(path), (image, dpi) -> pages.add(image));
        return pages;
    }

    @Test
    void readsEveryTiffPageInOrder() throws IOException {
        var pages = readAll(tiff("scan.tif", 100, 200, 300));
        assertEquals(List.of(100, 200, 300), pages.stream().map(BufferedImage::getWidth).toList());
    }

    @Test
    void readsPngAndJpeg() throws IOException {
        for (var format : List.of("png", "jpg")) {
            var path = dir.resolve("scan." + format);
            ImageIO.write(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), format, path.toFile());
            var seen = new ArrayList<Integer>();
            reader.read(ImageSource.of(path), (image, dpi) -> {
                seen.add(image.getWidth());
                assertEquals(300, dpi);
            });
            assertEquals(List.of(40), seen, format);
        }
    }

    @Test
    void keepsBilevelImages() throws IOException {
        var path = dir.resolve("bw.tif");
        ImageIO.write(new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_BINARY), "tiff", path.toFile());
        assertEquals(BufferedImage.TYPE_BYTE_BINARY, readAll(path).get(0).getType());
    }

    @Test
    void rejectsUnreadableFile() throws IOException {
        var path = Files.writeString(dir.resolve("scan.png"), "not an image");
        var e = assertThrows(UnsupportedInputException.class, () -> readAll(path));
        assertTrue(e.getMessage().contains("scan.png"), e.getMessage());
    }

    @Test
    void rejectsTruncatedFileWithNameAndCause() throws IOException {
        var path = tiff("cut.tif", 200, 200, 200);
        var bytes = Files.readAllBytes(path);
        Files.write(path, Arrays.copyOf(bytes, bytes.length / 2));
        var e = assertThrows(UnsupportedInputException.class, () -> readAll(path));
        assertTrue(e.getMessage().contains("cut.tif"), e.getMessage());
        assertNotNull(e.getCause());
    }

    @Test
    void missingFileIsAnOrdinaryIoException() {
        assertThrows(IOException.class, () -> readAll(dir.resolve("gone.png")));
    }

    @Test
    void rejectsTooManyPixels() throws IOException {
        var path = dir.resolve("big.png");
        ImageIO.write(new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), "png", path.toFile());
        var small = new ScanReader(new Limits(500, 9_999, Limits.defaults().timeout()));
        var called = new ArrayList<Object>();
        assertThrows(LimitExceededException.class,
                () -> small.read(ImageSource.of(path), (image, dpi) -> called.add(image)));
        assertTrue(called.isEmpty());
    }

    @Test
    void consumerExceptionsPassThroughUnchanged() throws IOException {
        var path = tiff("scan.tif", 10, 20);
        var failure = new IOException("disk full");
        var thrown = assertThrows(IOException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> { throw failure; }));
        assertSame(failure, thrown);
        var unchecked = new IllegalStateException("boom");
        assertSame(unchecked, assertThrows(IllegalStateException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> { throw unchecked; })));
    }

    @Test
    void doesNotWalkAnEndlessTiffUpFront() throws IOException {
        var path = tiff("loop.tif", 20);
        TiffFixtures.loop(path);
        var failure = new IOException("enough");
        var pages = new ArrayList<Integer>();
        var thrown = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(IOException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> {
                    if (pages.size() == 3) {
                        throw failure;
                    }
                    pages.add(image.getWidth());
                })));
        assertSame(failure, thrown);
        assertEquals(3, pages.size());
    }

    @Test
    void tiffCutBeforeALaterPageHeaderIsNotTheEndOfTheFile() throws IOException {
        var path = tiff("cut.tif", 20, 30, 40);
        var bytes = Files.readAllBytes(path);
        var secondIfd = TiffFixtures.wrap(bytes).getInt(TiffFixtures.firstNextPointer(TiffFixtures.wrap(bytes)));
        Files.write(path, Arrays.copyOf(bytes, secondIfd));
        var pages = new ArrayList<Integer>();
        var e = assertThrows(UnsupportedInputException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> pages.add(image.getWidth())));
        assertTrue(e.getMessage().contains("cut.tif"), e.getMessage());
        assertEquals(List.of(20), pages);
    }

    @Test
    void rejectsTiffWhenOnlyALaterPageIsTooLarge() throws IOException {
        var path = tiff("mixed.tif", 10, 10, 300);
        var limited = new ScanReader(new Limits(500, 1_000, Limits.defaults().timeout()));
        var pages = new ArrayList<Integer>();
        assertThrows(LimitExceededException.class,
                () -> limited.read(ImageSource.of(path), (image, dpi) -> pages.add(image.getWidth())));
        assertEquals(2, pages.size());
    }

    private byte[] noisyImage(String format) throws IOException {
        var image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var random = new Random(1);
        for (int x = 0; x < 200; x++) {
            for (int y = 0; y < 200; y++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }

    @Test
    void rejectsCutOffJpegAndPng() throws IOException {
        for (var format : List.of("jpg", "png")) {
            var bytes = noisyImage(format);
            for (double part : new double[] {0.3, 0.6, 0.9, 0.99}) {
                var path = dir.resolve("cut-" + part + "." + format);
                Files.write(path, Arrays.copyOf(bytes, (int) (bytes.length * part)));
                var e = assertThrows(UnsupportedInputException.class, () -> readAll(path), format + " " + part);
                assertTrue(e.getMessage().contains("cut-"), e.getMessage());
            }
        }
    }

    @Test
    void readsJpegWithBytesAfterItsEnd() throws IOException {
        var bytes = noisyImage("jpg");
        var padded = Arrays.copyOf(bytes, bytes.length + 64);
        var path = Files.write(dir.resolve("padded.jpg"), padded);
        assertEquals(1, readAll(path).size());
    }

    @Test
    void rejectsJpegMissingOnlyItsEndMarker() throws IOException {
        for (var progressive : List.of(false, true)) {
            var bytes = JpegFixtures.jpeg(progressive);
            var path = Files.write(dir.resolve("noeoi-" + progressive + ".jpg"), Arrays.copyOf(bytes, bytes.length - 2));
            assertThrows(UnsupportedInputException.class, () -> readAll(path), "progressive " + progressive);
        }
    }

    @Test
    void rejectsProgressiveJpegCutBeforeALaterScan() throws IOException {
        var bytes = JpegFixtures.jpeg(true);
        var cuts = new ArrayList<Integer>();
        for (int i = 1; i < bytes.length; i++) {
            if ((bytes[i - 1] & 0xFF) == 0xFF && (bytes[i] & 0xFF) == 0xDA) {
                cuts.add(i - 1);
            }
        }
        assertTrue(cuts.size() > 2, "expected several scans, found " + cuts.size());
        for (int cut : cuts.subList(1, cuts.size())) {
            var path = Files.write(dir.resolve("scan-cut-" + cut + ".jpg"), Arrays.copyOf(bytes, cut));
            assertThrows(UnsupportedInputException.class, () -> readAll(path), "cut at " + cut);
        }
    }

    @Test
    void ignoresWhatFollowsTheFirstImage() throws IOException {
        var first = JpegFixtures.jpeg(true);
        var behind = JpegFixtures.repeatLastScan(JpegFixtures.jpeg(true), 150);
        var both = new ByteArrayOutputStream();
        both.write(first);
        both.write(behind);
        var pages = readAll(Files.write(dir.resolve("two-images.jpg"), both.toByteArray()));
        assertEquals(1, pages.size());
    }

    @Test
    void readsTiffsWithJpegCompression() throws IOException {
        var image = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        for (var tiling : new int[] {0, 128}) {
            var writer = ImageIO.getImageWritersByFormatName("tiff").next();
            var param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionType("JPEG");
            if (tiling > 0) {
                param.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
                param.setTiling(tiling, tiling, 0, 0);
            }
            var path = dir.resolve("jpeg-" + tiling + ".tif");
            try (var out = ImageIO.createImageOutputStream(path.toFile())) {
                writer.setOutput(out);
                writer.write(null, new IIOImage(image, null, null), param);
            } finally {
                writer.dispose();
            }
            assertEquals(1, readAll(path).size(), "tile size " + tiling);
        }
        var normal = JpegFixtures.jpeg(true);
        assertEquals(1, readAll(TiffFixtures.jpegTiff(dir.resolve("p7.tif"), 7, false, normal)).size());
        assertEquals(1, readAll(TiffFixtures.jpegTiff(dir.resolve("p6.tif"), 6, false, normal)).size());
        assertEquals(1, readAll(TiffFixtures.jpegTiff(dir.resolve("tiles.tif"), 7, true, normal, normal)).size());
        var split = JpegFixtures.splitTables(normal);
        assertEquals(1, readAll(TiffFixtures.jpegTablesTiff(dir.resolve("tables.tif"), 7, split[0], split[1])).size());
    }

    @Test
    void refusesAJpegStripWithTablesAndTooManyScans() throws IOException {
        // Such a strip is decoded from memory, so only counting its scans can stop it.
        var split = JpegFixtures.splitTables(JpegFixtures.repeatLastScan(JpegFixtures.jpeg(true), 300));
        var path = TiffFixtures.jpegTablesTiff(dir.resolve("tables-many.tif"), 7, split[0], split[1]);
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> { })));
    }

    private void assertTooLarge(Path path) {
        // The page has 200 x 200 pixels per strip or tile, the hidden JPEG 400 x 400.
        var limited = new ScanReader(new Limits(500, 100_000, Limits.defaults().timeout()));
        assertThrows(LimitExceededException.class,
                () -> limited.read(ImageSource.of(path), (image, dpi) -> { }), path.toString());
    }

    @Test
    void refusesALargeJpegHiddenInASmallTiffPage() throws IOException {
        var jpeg = JpegFixtures.flat(400);
        var split = JpegFixtures.splitTables(jpeg);
        for (int compression : new int[] {6, 7}) {
            assertTooLarge(TiffFixtures.jpegTiff(dir.resolve("plain" + compression + ".tif"), compression, false, jpeg));
            assertTooLarge(TiffFixtures.jpegTablesTiff(
                    dir.resolve("tables" + compression + ".tif"), compression, split[0], split[1]));
        }
    }

    @Test
    void refusesALargeJpegWhoseFrameHeaderStartsInTheTables() throws IOException {
        var jpeg = JpegFixtures.flat(400);
        int header = JpegFixtures.frameHeader(jpeg);
        for (int cut = header; cut <= header + 19; cut++) {
            assertTooLarge(TiffFixtures.jpegTablesTiff(dir.resolve("cut" + cut + ".tif"), 7,
                    Arrays.copyOf(jpeg, cut), Arrays.copyOfRange(jpeg, cut, jpeg.length)));
        }
    }

    @Test
    void refusesALargeJpegCompletedByLeftoversOfThePreviousTile() throws IOException {
        // The JDK reuses one buffer for all tiles, so a short tile is followed by the end of the one before it.
        var small = JpegFixtures.splitTables(JpegFixtures.flat(200));
        var large = JpegFixtures.splitTables(JpegFixtures.flat(400))[1];
        int header = JpegFixtures.frameHeader(large);
        int comment = small[1].length;
        var shifted = new byte[large.length + comment + 4];
        shifted[0] = (byte) 0xFF;
        shifted[1] = (byte) 0xD8;
        shifted[2] = (byte) 0xFF;
        shifted[3] = (byte) 0xFE;
        shifted[4] = (byte) ((comment + 2) >> 8);
        shifted[5] = (byte) (comment + 2);
        System.arraycopy(large, 2, shifted, comment + 6, large.length - 2);
        int start = header + comment + 4;
        var first = shifted.clone();
        System.arraycopy(small[1], 0, first, 0, small[1].length);
        first[start] = 0;
        assertTooLarge(TiffFixtures.jpegTablesTiff(dir.resolve("leftovers.tif"), 7, small[0],
                first, Arrays.copyOf(shifted, start + 1)));
    }

    @Test
    void refusesASmallPageWithOneHugeTile() throws IOException {
        var path = TiffFixtures.jpegTiff(dir.resolve("tile.tif"), 7, true, JpegFixtures.jpeg(false));
        TiffFixtures.setEntry(path, 322, 400);
        TiffFixtures.setEntry(path, 323, 400);
        assertTooLarge(path);
    }

    @Test
    void readsAnUncompressedTiffWithoutCompressionTag() throws IOException {
        var image = new BufferedImage(200, 200, BufferedImage.TYPE_BYTE_GRAY);
        for (int x = 0; x < 200; x++) {
            for (int y = 0; y < 200; y++) {
                image.getRaster().setSample(x, y, 0, x % 2 == 0 ? 0xFF : 0xDA);
            }
        }
        var path = dir.resolve("untagged.tif");
        ImageIO.write(image, "tiff", path.toFile());
        TiffFixtures.hideEntry(path, 259);
        var page = readAll(path).get(0);
        assertEquals(0xFF, page.getRaster().getSample(0, 0, 0));
        assertEquals(0xDA, page.getRaster().getSample(1, 0, 0));
    }

    @Test
    void readsIntactProgressiveJpeg() throws IOException {
        var path = Files.write(dir.resolve("progressive.jpg"), JpegFixtures.jpeg(true));
        assertEquals(1, readAll(path).size());
    }

    @Test
    void rejectsTiffWithAZeroFilledPageHeader() throws IOException {
        for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for (int zeroed : new int[] {1, 2, 3}) {
                var path = tiff("zero-" + order + zeroed + ".tif", order, 20, 30, 40);
                var bytes = Files.readAllBytes(path);
                var buffer = TiffFixtures.wrap(bytes);
                int ifd = buffer.getInt(4);
                for (int i = 0; i < Math.min(zeroed, 2); i++) {
                    ifd = buffer.getInt(ifd + 2 + 12 * buffer.getShort(ifd));
                }
                // zeroed == 3: everything from the last page header to the end of the file
                int length = zeroed == 3 ? bytes.length - ifd : 2 + 12 * buffer.getShort(ifd) + 4;
                Arrays.fill(bytes, ifd, ifd + length, (byte) 0);
                Files.write(path, bytes);
                var e = assertThrows(UnsupportedInputException.class, () -> readAll(path), order + " page " + zeroed);
                assertTrue(e.getMessage().contains("zero-"), e.getMessage());
            }
        }
    }

    @Test
    void readsLittleEndianTiff() throws IOException {
        var pages = readAll(tiff("le.tif", ByteOrder.LITTLE_ENDIAN, 20, 30, 40));
        assertEquals(List.of(20, 30, 40), pages.stream().map(BufferedImage::getWidth).toList());
    }

    @Test
    void readsOnlyTheFirstImageOfAJpegWithAHiddenSecondOne() throws IOException {
        var first = new BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB);
        var second = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(first, "jpg", bytes);
        ImageIO.write(second, "jpg", bytes);
        var path = Files.write(dir.resolve("photo.jpg"), bytes.toByteArray());
        var pages = readAll(path);
        assertEquals(1, pages.size());
        assertEquals(300, pages.get(0).getWidth());
        assertEquals(200, pages.get(0).getHeight());
    }
}
