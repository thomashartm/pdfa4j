// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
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

    // Small reads let a decoder get through only a few JPEG scans between two checks of the deadline.
    private static final int MAX_READ = 512;
    private static final int MAX_SCANS = 100; // real progressive files have about 10

    private final Limits limits;
    private final Runnable deadline;

    public ScanReader(Limits limits) {
        this(limits, () -> {});
    }

    /** @param deadline run on every read of the file; throws {@link LimitExceededException} when time is up */
    public ScanReader(Limits limits, Runnable deadline) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
    }

    /**
     * Passes each page to the consumer in order. On an error, earlier pages may already have been passed on.
     */
    public void read(ImageSource source, PageConsumer consumer) throws IOException {
        var name = String.valueOf(source.path().getFileName());
        try (var in = new DeadlineStream(source.path().toFile(), name)) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new UnsupportedInputException("Not a readable image: " + name);
            }
            var reader = readers.next();
            try {
                reader.setInput(in);
                // Never count pages up front: a hostile TIFF can chain its pages in a loop.
                // Only TIFF has pages. Phone JPEGs often carry a second image (preview, HDR map) behind the first.
                boolean multiPage = reader.getFormatName().toLowerCase(Locale.ROOT).startsWith("tif");
                for (int i = 0; (i == 0 || multiPage) && hasPage(reader, i, name); i++) {
                    var geometry = PageGeometry.read(reader, i, in);
                    in.countScans = multiPage && usesJpeg(reader, i);
                    consumer.accept(decode(reader, i, name, in, geometry), geometry.dpi());
                }
            } finally {
                reader.dispose();
            }
        }
    }

    private static boolean usesJpeg(ImageReader reader, int index) {
        try {
            var compression = TIFFDirectory.createFromMetadata(reader.getImageMetadata(index))
                    .getTIFFField(BaselineTIFFTagSet.TAG_COMPRESSION);
            return compression == null || compression.getAsLong(0) == 6 || compression.getAsLong(0) == 7;
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return true; // unknown: the safe side is to count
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

    private static RuntimeException unreadable(String name, int index, Throwable cause) {
        // A decoder may wrap what our stream threw.
        for (var t = cause; t != null; t = t.getCause()) {
            if (t instanceof LimitExceededException limit) {
                return limit;
            }
        }
        return new UnsupportedInputException("Not a readable image: " + name + " page " + (index + 1), cause);
    }

    /**
     * Checks the deadline on every read. A JPEG strip of a TIFF with JPEGTables is copied into memory and decoded
     * from there, so the deadline cannot stop its scans; for those pages the stream counts them as it passes them.
     */
    private final class DeadlineStream extends FileImageInputStream {
        private final String name;
        boolean countScans;
        private int scans;
        private int previous;

        DeadlineStream(File file, String name) throws IOException {
            super(file);
            this.name = name;
        }

        @Override
        public void seek(long pos) throws IOException {
            scans = 0;
            previous = 0;
            super.seek(pos);
        }

        @Override
        public int read() throws IOException {
            deadline.run();
            int b = super.read();
            if (b >= 0 && countScans) {
                count(b);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            deadline.run();
            int n = super.read(b, off, Math.min(len, MAX_READ));
            for (int i = 0; countScans && i < n; i++) {
                count(b[off + i] & 255);
            }
            return n;
        }

        // Entropy-coded data never holds FF DA: a stray FF is always followed by 00.
        private void count(int b) {
            if (previous == 0xFF && b == 0xDA && ++scans > MAX_SCANS) {
                throw new LimitExceededException(name + " has more than " + MAX_SCANS + " JPEG scans in one strip");
            }
            previous = b;
        }
    }
}
