// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
import org.pdfa4j.ImageSource;
import org.pdfa4j.LimitExceededException;
import org.pdfa4j.Limits;
import org.pdfa4j.UnsupportedInputException;

/** Reads the pages of an image file one at a time. */
public final class ScanReader {

    @FunctionalInterface
    public interface PageConsumer {
        void accept(BufferedImage image, int dpi) throws IOException;
    }

    private static final int MAX_JPEG_SCANS = 100;
    private static final int SOS = 0xDA;
    private static final int EOI = 0xD9;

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
            try {
                reader.setInput(in);
                // Never count pages up front: a hostile TIFF can chain its pages in a loop.
                // Only TIFF has pages. Phone JPEGs often carry a second image (preview, HDR map) behind the first.
                var format = reader.getFormatName().toLowerCase(Locale.ROOT);
                boolean multiPage = format.startsWith("tif");
                if (format.equals("jpeg")) {
                    checkScanCount(source.path(), name);
                }
                for (int i = 0; (i == 0 || multiPage) && hasPage(reader, i, name); i++) {
                    var geometry = PageGeometry.read(reader, i, in);
                    consumer.accept(decode(reader, i, name, in, geometry), geometry.dpi());
                }
            } finally {
                reader.dispose();
            }
        }
    }

    // Each scan of a progressive JPEG makes the decoder pass over the whole image again, and no timeout can
    // interrupt one decode. Real files have about 10 scans.
    private static void checkScanCount(Path path, String name) throws IOException {
        int scans = 0;
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            in.skipNBytes(2); // SOI
            int marker = nextMarker(in);
            while (marker != EOI) {
                if (marker == SOS && ++scans > MAX_JPEG_SCANS) {
                    throw new LimitExceededException(
                            name + " has more than " + MAX_JPEG_SCANS + " scans, which is far beyond normal files");
                }
                // Skipping by length keeps markers inside segments (an APP thumbnail) out of the count.
                boolean standalone = marker == 0x01 || marker >= 0xD0 && marker <= 0xD8;
                if (!standalone) {
                    in.skipNBytes(in.readUnsignedShort() - 2);
                }
                marker = nextMarker(in);
            }
        } catch (EOFException truncated) {
            // The decoder reports truncated files itself.
        }
    }

    /** Reads on to the next marker code, passing over entropy-coded data, stuffed zeros and fill bytes. */
    private static int nextMarker(DataInputStream in) throws IOException {
        while (true) {
            if (in.readUnsignedByte() != 0xFF) {
                continue;
            }
            int code = in.readUnsignedByte();
            while (code == 0xFF) {
                code = in.readUnsignedByte();
            }
            if (code != 0 && !(code >= 0xD0 && code <= 0xD7)) {
                return code;
            }
        }
    }

    private static boolean hasPage(ImageReader reader, int index, String name) {
        try {
            reader.getWidth(index);
            return true;
        } catch (IndexOutOfBoundsException e) {
            // Only the JDK's own "no such page" signal; array errors from corrupt data are subclasses.
            if (index > 0 && e.getClass() == IndexOutOfBoundsException.class) {
                return false;
            }
            throw unreadable(name, index, e);
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    private BufferedImage decode(
            ImageReader reader, int index, String name, ImageInputStream in, PageGeometry geometry) {
        try {
            // Header check first: a hostile file must not make us allocate the pixels.
            long pixels = geometry.correctedPixels(reader.getWidth(index), reader.getHeight(index));
            if (pixels > limits.maxPixelsPerPage()) {
                throw new LimitExceededException(
                        name + " page " + (index + 1) + " has " + pixels + " pixels, limit is " + limits.maxPixelsPerPage());
            }
            var image = reader.read(index);
            if (reader.getFormatName().equalsIgnoreCase("jpeg") && !endsWithEoi(in)) {
                // libjpeg only warns (in the user's language) and returns a partly grey page.
                throw new IOException("JPEG has no end-of-image marker");
            }
            return geometry.correct(image);
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    // After a full decode the stream sits right behind the end marker; extra bytes after it are fine.
    private static boolean endsWithEoi(ImageInputStream in) throws IOException {
        long end = in.getStreamPosition();
        if (end < 2) {
            return false;
        }
        in.seek(end - 2);
        return in.readUnsignedShort() == 0xFFD9;
    }

    private static UnsupportedInputException unreadable(String name, int index, Throwable cause) {
        return new UnsupportedInputException("Not a readable image: " + name + " page " + (index + 1), cause);
    }
}
