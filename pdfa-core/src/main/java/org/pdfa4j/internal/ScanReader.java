// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Objects;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import org.pdfa4j.ImageSource;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
import org.pdfa4j.UnsupportedInputException;

/** Reads the pages of an image file one at a time. */
public final class ScanReader {

    // Real resolution handling comes with ticket 04.
    private static final int DEFAULT_DPI = 300;

    @FunctionalInterface
    public interface PageConsumer {
        void accept(BufferedImage image, int dpi) throws IOException;
    }

    private final Limits limits;

    public ScanReader(Limits limits) {
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    public void read(ImageSource source, PageConsumer consumer) throws IOException {
        var name = String.valueOf(source.path().getFileName());
        try (var in = new FileImageInputStream(source.path().toFile())) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new UnsupportedInputException("Not a readable image: " + name);
            }
            var reader = readers.next();
            try {
                reader.setInput(in);
                int pages = pageCount(reader, name);
                for (int i = 0; i < pages; i++) {
                    consumer.accept(decode(reader, i, name), DEFAULT_DPI);
                }
            } finally {
                reader.dispose();
            }
        }
    }

    private static int pageCount(ImageReader reader, String name) {
        try {
            return reader.getNumImages(true);
        } catch (IOException | RuntimeException e) {
            throw new UnsupportedInputException("Not a readable image: " + name, e);
        }
    }

    private BufferedImage decode(ImageReader reader, int index, String name) {
        try {
            // Header check first: a hostile file must not make us allocate the pixels.
            long pixels = (long) reader.getWidth(index) * reader.getHeight(index);
            if (pixels > limits.maxPixelsPerPage()) {
                throw new LimitExceededException(
                        name + " page " + (index + 1) + " has " + pixels + " pixels, limit is " + limits.maxPixelsPerPage());
            }
            return reader.read(index);
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new UnsupportedInputException("Not a readable image: " + name + " page " + (index + 1), e);
        }
    }
}
