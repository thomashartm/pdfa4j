// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.ImageInputStream;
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
    public void read(Path path, PageConsumer consumer) throws IOException {
        read(path, String.valueOf(path.getFileName()), consumer);
    }

    /** Works on a copy of the stream, because the decoders jump around in the file. */
    public void read(String name, Callable<InputStream> content, PageConsumer consumer) throws IOException {
        var copy = Files.createTempFile("pdfa4j", ".scan"); // only the owner can open it
        Closeable deleteCopy = () -> Files.deleteIfExists(copy); // scans hold personal data
        try (deleteCopy) {
            copy(name, content, copy);
            read(copy, name, consumer);
        }
    }

    private void copy(String name, Callable<InputStream> content, Path target) throws IOException {
        deadline.run();
        var in = callerCode(name, content);
        if (in == null) {
            throw new IOException("The data stream is null: " + name);
        }
        Closeable closeStream = () -> callerCode(name, () -> {
            in.close();
            return null;
        });
        // WRITE alone never creates a file: a new one would not be private.
        try (closeStream; var out = Files.newOutputStream(target, StandardOpenOption.WRITE)) {
            var buffer = new byte[8192];
            long size = 0;
            int n;
            while ((n = callerCode(name, () -> in.read(buffer))) >= 0) {
                deadline.run();
                size += n;
                if (size > limits.maxStreamBytes()) {
                    throw new LimitExceededException(name + " has more than " + limits.maxStreamBytes() + " bytes");
                }
                out.write(buffer, 0, n);
            }
        }
    }

    /** A cloud client may throw anything, and none of it means a bad picture. */
    private static <T> T callerCode(String name, Callable<T> code) throws IOException {
        try {
            return code.call();
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("Cannot read the data stream: " + name, e);
        }
    }

    private void read(Path path, String name, PageConsumer consumer) throws IOException {
        try (var in = new DeadlineStream(path.toFile(), name)) {
            var reader = findReader(in, name);
            try {
                reader.setInput(in);
                // Never count pages up front: a hostile TIFF can chain its pages in a loop.
                // Only TIFF has pages. Phone JPEGs often carry a second image (preview, HDR map) behind the first.
                boolean multiPage = reader.getFormatName().toLowerCase(Locale.ROOT).startsWith("tif");
                in.hideProfiles = !reader.getFormatName().equalsIgnoreCase("png");
                for (int i = 0; (i == 0 || multiPage) && hasPage(reader, i, name); i++) {
                    var geometry = PageGeometry.read(reader, i, in);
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

    /** Refuses harmful colour profiles. Returns the first one in the JPEG data of the page, if any. */
    private static byte[] readProfile(ImageReader reader, int index, String name, DeadlineStream in) throws IOException {
        long start = 0;
        if (!reader.getFormatName().equalsIgnoreCase("jpeg")) {
            var tags = TIFFDirectory.createFromMetadata(reader.getImageMetadata(index));
            var profile = tags.getTIFFField(BaselineTIFFTagSet.TAG_ICC_PROFILE);
            if (profile != null && profile.getData() instanceof byte[] bytes) {
                refuseHarmful(bytes, index, name);
            }
            var compression = tags.getTIFFField(BaselineTIFFTagSet.TAG_COMPRESSION);
            in.checkJpeg = compression != null && (compression.getAsLong(0) == 6 || compression.getAsLong(0) == 7);
            var offsets = IntStream.of(BaselineTIFFTagSet.TAG_JPEG_INTERCHANGE_FORMAT,
                    BaselineTIFFTagSet.TAG_STRIP_OFFSETS, BaselineTIFFTagSet.TAG_TILE_OFFSETS)
                    .mapToObj(tags::getTIFFField).filter(Objects::nonNull).findFirst();
            if (!in.checkJpeg || offsets.isEmpty()) {
                return new byte[0];
            }
            start = offsets.get().getAsLong(0);
        }
        var profile = PageGeometry.jpegProfile(in, start);
        refuseHarmful(profile, index, name);
        return profile;
    }

    private static void refuseHarmful(byte[] profile, int index, String name) {
        if (ColorManager.isHarmful(profile)) {
            throw new UnsupportedInputException(name + " page " + (index + 1)
                    + " has a colour profile that can take too much time or memory");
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
            ImageReader reader, int index, String name, DeadlineStream in, PageGeometry geometry) {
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
            var profile = reader.getFormatName().equalsIgnoreCase("png")
                    ? ColorManager.pngProfile(reader.getImageMetadata(index)) : readProfile(reader, index, name, in);
            checkColours(reader, index, name);
            var image = reader.read(index);
            if (reader.getFormatName().equalsIgnoreCase("jpeg") && !endsWithEoi(in)) {
                // libjpeg only warns (in the user's language) and returns a partly grey page.
                throw new IOException("JPEG has no end-of-image marker");
            }
            // Nested, so that no variable keeps an older copy of the page in memory.
            return geometry.correct(onWhite(toSrgb(image, profile)), changes);
        } catch (IOException | RuntimeException e) {
            throw unreadable(name, index, e);
        }
    }

    private BufferedImage toSrgb(BufferedImage image, byte[] profile) {
        // The second call is for the profile of a TIFF, which the JDK has put into the image.
        var srgb = ColorManager.toSrgb(ColorManager.applyProfile(image, profile));
        if (srgb != image) {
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

    /** Refuses pages that need too much memory per pixel, and CMYK, which the JDK shows in wrong colours. */
    private static void checkColours(ImageReader reader, int index, String name) throws IOException {
        var type = reader.getImageTypes(index).next(); // the one that read() uses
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
        boolean hideProfiles;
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
            return b < 0 ? b : check(b);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            deadline.run();
            int n = super.read(b, off, Math.min(len, MAX_READ));
            for (int i = off; i < off + n; i++) {
                b[i] = (byte) check(b[i] & 255);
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
                b[i] = (byte) check(b[i] & 255);
            }
        }

        /**
         * Returns the byte to pass on. The JDK applies every profile that it finds in JPEG data, without a limit, so it
         * must not recognise their header "ICC_PROFILE" and 0: the 0 becomes 1.
         */
        private int check(int b) {
            marker = (marker << 8 | fields >>> 56) & 0xFFFF;
            fields = fields << 8 | b;
            if (hideProfiles && fields == 0x50524F46494C4500L && marker == 0x435F) {
                return 1;
            }
            if (checkJpeg) {
                checkMarker();
            }
            return b;
        }

        // Entropy-coded data never holds these markers: a stray FF is always followed by 00.
        private void checkMarker() {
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
