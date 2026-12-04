// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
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

    /**
     * Passes each page to the consumer in order. On an error, earlier pages may already have been passed on.
     */
    public void read(ImageSource source, PageConsumer consumer) throws IOException {
        var name = String.valueOf(source.path().getFileName());
        try (var in = new FileImageInputStream(source.path().toFile())) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new UnsupportedInputException("Not a readable image: " + name);
            }
            var reader = readers.next();
            var truncated = new AtomicBoolean();
            // The JDK reports cut-off files only as warnings. These texts are not localized:
            // "Ignored java.io.EOFException" comes from the TIFF reader, the other from libjpeg.
            reader.addIIOReadWarningListener((origin, warning) -> {
                if (warning.startsWith("Ignored java.io.EOFException")
                        || warning.contains("premature end of data segment")) {
                    truncated.set(true);
                }
            });
            try {
                reader.setInput(in);
                // Never count pages up front: a hostile TIFF can chain its pages in a loop.
                for (int i = 0; hasPage(reader, i, name, truncated); i++) {
                    consumer.accept(decode(reader, i, name, truncated), DEFAULT_DPI);
                }
            } finally {
                reader.dispose();
            }
        }
    }

    private static boolean hasPage(ImageReader reader, int index, String name, AtomicBoolean truncated) {
        try {
            reader.getWidth(index);
            return true;
        } catch (IndexOutOfBoundsException e) {
            // Only the JDK's own "no such page" signal; array errors from corrupt data are subclasses.
            if (index > 0 && !truncated.get() && e.getClass() == IndexOutOfBoundsException.class) {
                return false;
            }
            throw unreadable(name, index, e);
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    private BufferedImage decode(ImageReader reader, int index, String name, AtomicBoolean truncated) {
        try {
            // Header check first: a hostile file must not make us allocate the pixels.
            long pixels = (long) reader.getWidth(index) * reader.getHeight(index);
            if (pixels > limits.maxPixelsPerPage()) {
                throw new LimitExceededException(
                        name + " page " + (index + 1) + " has " + pixels + " pixels, limit is " + limits.maxPixelsPerPage());
            }
            var image = reader.read(index);
            if (truncated.get()) {
                throw new IOException("file is cut off");
            }
            return image;
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    private static UnsupportedInputException unreadable(String name, int index, Throwable cause) {
        return new UnsupportedInputException("Not a readable image: " + name + " page " + (index + 1), cause);
    }
}
