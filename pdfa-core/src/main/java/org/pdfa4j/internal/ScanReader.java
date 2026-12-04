// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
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
    private static final Set<String> FORMATS = Set.of("tif", "jpeg", "png");
    private static final int MAX_SAMPLES = 4;
    private static final int MAX_BITS = 16;

    private final Limits limits;
    private final Runnable deadline;
    private final Consumer<String> changes;

    public ScanReader(Limits limits) {
        this(limits, () -> {}, change -> {});
    }

    /**
     * @param deadline run on every read of the file; throws {@link LimitExceededException} when time is up
     * @param changes gets a note for every change to a page, before the page is passed on
     */
    public ScanReader(Limits limits, Runnable deadline, Consumer<String> changes) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.deadline = Objects.requireNonNull(deadline, "deadline");
        this.changes = Objects.requireNonNull(changes, "changes");
    }

    /**
     * Passes each page to the consumer in order. On an error, earlier pages may already have been passed on.
     */
    public void read(ImageSource source, PageConsumer consumer) throws IOException {
        var name = String.valueOf(source.path().getFileName());
        try (var in = new DeadlineStream(source.path().toFile(), name)) {
            var reader = findReader(in, name);
            try {
                reader.setInput(in);
                // Never count pages up front: a hostile TIFF can chain its pages in a loop.
                // Only TIFF has pages. Phone JPEGs often carry a second image (preview, HDR map) behind the first.
                boolean multiPage = reader.getFormatName().toLowerCase(Locale.ROOT).startsWith("tif");
                for (int i = 0; (i == 0 || multiPage) && hasPage(reader, i, name); i++) {
                    var geometry = PageGeometry.read(reader, i, in);
                    in.checkJpeg = multiPage && usesJpeg(reader, i);
                    var image = decode(reader, i, name, in, geometry);
                    in.checkJpeg = false;
                    consumer.accept(image, geometry.dpi());
                }
            } finally {
                reader.dispose();
            }
        }
    }

    /** Only the JDK's readers for these formats: a BMP can hold a whole PNG, which no limit here would see. */
    private static ImageReader findReader(ImageInputStream in, String name) throws IOException {
        var readers = ImageIO.getImageReaders(in);
        while (readers.hasNext()) {
            var reader = readers.next();
            if (reader.getClass().getModule() == ImageIO.class.getModule()
                    && FORMATS.contains(reader.getFormatName().toLowerCase(Locale.ROOT))) {
                return reader;
            }
            reader.dispose();
        }
        throw new UnsupportedInputException("Not a TIFF, JPEG or PNG image: " + name);
    }

    private static boolean usesJpeg(ImageReader reader, int index) {
        try {
            var compression = TIFFDirectory.createFromMetadata(reader.getImageMetadata(index))
                    .getTIFFField(BaselineTIFFTagSet.TAG_COMPRESSION);
            return compression != null && (compression.getAsLong(0) == 6 || compression.getAsLong(0) == 7);
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return true; // unknown: the safe side is to check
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
            if (reader.isImageTiled(index)) {
                // A tile may be larger than its page, and the JDK allocates all of it.
                pixels = Math.max(pixels, (long) reader.getTileWidth(index) * reader.getTileHeight(index));
            }
            if (pixels > limits.maxPixelsPerPage()) {
                throw new LimitExceededException(
                        name + " page " + (index + 1) + " has " + pixels + " pixels, limit is " + limits.maxPixelsPerPage());
            }
            boolean converted = checkColours(reader, index, name);
            var image = reader.read(index);
            if (reader.getFormatName().equalsIgnoreCase("jpeg") && !endsWithEoi(in)) {
                // libjpeg only warns (in the user's language) and returns a partly grey page.
                throw new IOException("JPEG has no end-of-image marker");
            }
            // Nested, so that no variable keeps an older copy of the page in memory.
            return geometry.correct(onWhite(toSrgb(image, reader, index, converted)), changes);
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    private BufferedImage toSrgb(BufferedImage image, ImageReader reader, int index, boolean converted)
            throws IOException {
        var srgb = reader.getFormatName().equals("png")
                ? ColorManager.applyPngProfile(image, reader.getImageMetadata(index)) : ColorManager.toSrgb(image);
        if (converted || srgb != image) {
            changes.accept("the colours were converted to sRGB");
        }
        return srgb;
    }

    private BufferedImage onWhite(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) {
            return image;
        }
        if (PageGeometry.hasTransparentPixel(image)) {
            changes.accept("transparent parts were put on white");
        }
        return PageGeometry.onWhite(image);
    }

    /**
     * Refuses pages that need too much memory per pixel, and CMYK, which the JDK shows in wrong colours.
     *
     * @return whether the page has an RGB colour profile other than sRGB
     */
    private static boolean checkColours(ImageReader reader, int index, String name) throws IOException {
        var types = reader.getImageTypes(index);
        var type = types.next(); // the one that read() uses
        int samples = type.getNumBands();
        int bits = Arrays.stream(type.getSampleModel().getSampleSize()).max().orElseThrow();
        var page = name + " page " + (index + 1);
        if (samples > MAX_SAMPLES || bits > MAX_BITS) {
            throw new UnsupportedInputException(page + " has " + samples + " samples of " + bits
                    + " bits per pixel, the limit is " + MAX_SAMPLES + " samples of " + MAX_BITS + " bits");
        }
        if (type.getColorModel().getColorSpace().getType() == ColorSpace.TYPE_CMYK) {
            throw new UnsupportedInputException(page + " has CMYK colours, convert it to RGB first");
        }
        boolean profile = ColorManager.needsConversion(type.getColorModel());
        while (types.hasNext()) {
            // The JPEG reader converts by itself, and offers the original colours as a second type.
            profile |= ColorManager.needsConversion(types.next().getColorModel());
        }
        return profile;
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
        if (cause instanceof UnsupportedInputException refused) {
            return refused;
        }
        // A decoder may wrap what our stream threw.
        for (var t = cause; t != null; t = t.getCause()) {
            if (t instanceof LimitExceededException limit) {
                return limit;
            }
        }
        return new UnsupportedInputException("Not a readable image: " + name + " page " + (index + 1), cause);
    }

    /**
     * Checks the deadline on every read. A JPEG inside a TIFF can be larger than its page, and with JPEGTables it is
     * decoded from memory, where the deadline cannot stop its scans; for those pages the stream checks both.
     */
    private final class DeadlineStream extends FileImageInputStream {
        private final String name;
        boolean checkJpeg;
        private int scans;
        // The last 10 bytes, which is the length of a frame header up to its component count.
        private long marker;
        private long fields;

        DeadlineStream(File file, String name) throws IOException {
            super(file);
            this.name = name;
        }

        @Override
        public void seek(long pos) throws IOException {
            scans = 0;
            super.seek(pos);
        }

        @Override
        public int read() throws IOException {
            deadline.run();
            int b = super.read();
            if (b >= 0 && checkJpeg) {
                check(b);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            deadline.run();
            int n = super.read(b, off, Math.min(len, MAX_READ));
            for (int i = 0; checkJpeg && i < n; i++) {
                check(b[off + i] & 255);
            }
            return n;
        }

        /**
         * The TIFF reader joins tables and strip in this array and decodes all of it, leftovers of the previous strip
         * included. Only the whole array shows a header that is split between those parts.
         */
        @Override
        public void readFully(byte[] b, int off, int len) throws IOException {
            super.readFully(b, off, len);
            scans = 0;
            for (int i = 0; checkJpeg && i < b.length; i++) {
                check(b[i] & 255);
            }
        }

        // Entropy-coded data never holds these markers: a stray FF is always followed by 00.
        private void check(int b) {
            marker = (marker << 8 | fields >>> 56) & 0xFFFF;
            fields = fields << 8 | b;
            if ((fields & 0xFFFF) == 0xFFDA && ++scans > MAX_SCANS) {
                throw new LimitExceededException(name + " has more than " + MAX_SCANS + " JPEG scans in one strip");
            }
            // FF C0 to FF CF, then length (2 bytes), precision (1), height (2), width (2), component count (1).
            // The decoder refuses any other length or precision, so random bytes rarely pass as a header.
            if ((marker & 0xFFF0) == 0xFFC0 && fields >>> 48 == 8 + 3 * (fields & 255) && (fields >>> 40 & 255) == 8) {
                long pixels = (fields >>> 24 & 0xFFFF) * (fields >>> 8 & 0xFFFF);
                if (pixels > limits.maxPixelsPerPage()) {
                    throw new LimitExceededException(name + " holds a JPEG with " + pixels + " pixels, limit is "
                            + limits.maxPixelsPerPage());
                }
            }
        }
    }
}
