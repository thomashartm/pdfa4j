// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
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
        var path = dir.resolve(name);
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            for (int i = 0; i < widths.length; i++) {
                var image = new IIOImage(new BufferedImage(widths[i], 50, BufferedImage.TYPE_INT_RGB), null, null);
                if (i == 0) {
                    writer.prepareWriteSequence(null);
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

    // Offset of the next-IFD pointer of the first page of a big-endian (ImageIO-written) TIFF.
    private static int firstNextPointer(ByteBuffer tiff) {
        int ifd = tiff.getInt(4);
        return ifd + 2 + 12 * tiff.getShort(ifd);
    }

    @Test
    void doesNotWalkAnEndlessTiffUpFront() throws IOException {
        var path = tiff("loop.tif", 20);
        var bytes = Files.readAllBytes(path);
        var buffer = ByteBuffer.wrap(bytes);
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
        var secondIfd = ByteBuffer.wrap(bytes).getInt(firstNextPointer(ByteBuffer.wrap(bytes)));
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
        var out = new java.io.ByteArrayOutputStream();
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
}
