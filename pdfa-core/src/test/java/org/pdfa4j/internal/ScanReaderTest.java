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
import java.nio.ByteBuffer;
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
import javax.imageio.metadata.IIOMetadataNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.ImageSource;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
import org.pdfa4j.UnsupportedInputException;

class ScanReaderTest {

    @TempDir
    Path dir;

    private final ScanReader reader = new ScanReader(Limits.defaults());

    private Path tiff(String name, int... widths) throws IOException {
        return tiff(name, ByteOrder.BIG_ENDIAN, widths);
    }

    private Path tiff(String name, ByteOrder order, int... widths) throws IOException {
        var path = dir.resolve(name);
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var streamMetadata = writer.getDefaultStreamMetadata(null);
            var root = new IIOMetadataNode(streamMetadata.getNativeMetadataFormatName());
            var byteOrder = new IIOMetadataNode("ByteOrder");
            byteOrder.setAttribute("value", order.toString());
            root.appendChild(byteOrder);
            streamMetadata.setFromTree(streamMetadata.getNativeMetadataFormatName(), root);
            for (int i = 0; i < widths.length; i++) {
                var image = new IIOImage(new BufferedImage(widths[i], 50, BufferedImage.TYPE_INT_RGB), null, null);
                if (i == 0) {
                    writer.prepareWriteSequence(streamMetadata);
                }
                writer.writeToSequence(image, null);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return path;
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

    private static ByteBuffer wrap(byte[] tiff) {
        return ByteBuffer.wrap(tiff).order(tiff[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    }

    // Offset of the next-IFD pointer of the first page of a TIFF.
    private static int firstNextPointer(ByteBuffer tiff) {
        int ifd = tiff.getInt(4);
        return ifd + 2 + 12 * tiff.getShort(ifd);
    }

    @Test
    void doesNotWalkAnEndlessTiffUpFront() throws IOException {
        var path = tiff("loop.tif", 20);
        var bytes = Files.readAllBytes(path);
        var buffer = wrap(bytes);
        buffer.putInt(firstNextPointer(buffer), buffer.getInt(4));
        Files.write(path, bytes);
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
        var secondIfd = wrap(bytes).getInt(firstNextPointer(wrap(bytes)));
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
            var bytes = jpeg(progressive);
            var path = Files.write(dir.resolve("noeoi-" + progressive + ".jpg"), Arrays.copyOf(bytes, bytes.length - 2));
            assertThrows(UnsupportedInputException.class, () -> readAll(path), "progressive " + progressive);
        }
    }

    @Test
    void rejectsProgressiveJpegCutBeforeALaterScan() throws IOException {
        var bytes = jpeg(true);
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
    void readsIntactProgressiveJpeg() throws IOException {
        var path = Files.write(dir.resolve("progressive.jpg"), jpeg(true));
        assertEquals(1, readAll(path).size());
    }

    @Test
    void rejectsTiffWithAZeroFilledPageHeader() throws IOException {
        for (var order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for (int zeroed : new int[] {1, 2, 3}) {
                var path = tiff("zero-" + order + zeroed + ".tif", order, 20, 30, 40);
                var bytes = Files.readAllBytes(path);
                var buffer = wrap(bytes);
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

    private byte[] jpeg(boolean progressive) throws IOException {
        var image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var random = new Random(1);
        for (int x = 0; x < 200; x++) {
            for (int y = 0; y < 200; y++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var param = writer.getDefaultWriteParam();
        if (progressive) {
            param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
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
