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
    void refusesJpegWhoseScansStartAfterAnEmptyImage() throws IOException {
        var many = JpegFixtures.repeatLastScan(JpegFixtures.jpeg(true), 150);
        var tablesOnly = new ByteArrayOutputStream();
        tablesOnly.write(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xFE, 0, 4, 'h', 'i', (byte) 0xFF,
            (byte) 0xD9});
        tablesOnly.write(many);
        var path = Files.write(dir.resolve("empty-first.jpg"), tablesOnly.toByteArray());
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> { })));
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
    }

    @Test
    void refusesJpegWithTooManyScansInsideATiff() throws IOException {
        var normal = JpegFixtures.jpeg(true);
        var many = JpegFixtures.repeatLastScan(normal, 300);
        var files = List.of(TiffFixtures.jpegTiff(dir.resolve("s7.tif"), 7, false, many),
                TiffFixtures.jpegTiff(dir.resolve("s6.tif"), 6, false, many),
                TiffFixtures.jpegTiff(dir.resolve("t7.tif"), 7, true, normal, many));
        for (var path : files) {
            assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                    () -> reader.read(ImageSource.of(path), (image, dpi) -> { }), path.toString()));
        }
    }

    @Test
    void doesNotDecodeTheSizeAJpegInsideATiffClaims() throws IOException {
        // A strip that says it is 30000 x 30000 pixels must not cost more than the strip itself.
        var jpeg = JpegFixtures.jpeg(false);
        for (int i = 0; i < jpeg.length - 9; i++) {
            if ((jpeg[i] & 255) == 0xFF && (jpeg[i + 1] & 255) == 0xC0) {
                jpeg[i + 5] = (byte) (30_000 >> 8);
                jpeg[i + 6] = (byte) 30_000;
                jpeg[i + 7] = (byte) (30_000 >> 8);
                jpeg[i + 8] = (byte) 30_000;
            }
        }
        var path = TiffFixtures.jpegTiff(dir.resolve("claims.tif"), 7, false, jpeg);
        assertEquals(1, assertTimeoutPreemptively(Duration.ofSeconds(30), () -> readAll(path)).size());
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
    void refusesJpegWithTooManyScans() throws IOException {
        var bytes = JpegFixtures.repeatLastScan(JpegFixtures.jpeg(true), 150);
        var path = Files.write(dir.resolve("many-scans.jpg"), bytes);
        var decoded = new ArrayList<Integer>();
        var e = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> decoded.add(1))));
        assertTrue(e.getMessage().contains("many-scans.jpg"), e.getMessage());
        assertEquals(0, decoded.size());
        assertEquals(1, readAll(Files.write(dir.resolve("few-scans.jpg"), JpegFixtures.repeatLastScan(JpegFixtures.jpeg(true), 50))).size());
    }

    @Test
    void doesNotCountScanMarkersInsideAnAppSegment() throws IOException {
        var bytes = JpegFixtures.jpeg(true);
        var segment = new byte[65_533];
        for (int i = 2; i + 1 < segment.length; i += 2) {
            segment[i] = (byte) 0xFF;
            segment[i + 1] = (byte) 0xDA;
        }
        segment[0] = (byte) (segment.length >> 8);
        segment[1] = (byte) segment.length;
        var out = new ByteArrayOutputStream();
        out.write(bytes, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        out.write(segment);
        out.write(bytes, 2, bytes.length - 2);
        assertEquals(1, readAll(Files.write(dir.resolve("thumb.jpg"), out.toByteArray())).size());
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
