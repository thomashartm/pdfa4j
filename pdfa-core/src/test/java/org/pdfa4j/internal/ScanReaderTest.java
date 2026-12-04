// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
}
