// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.Color;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;
import java.util.function.Consumer;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.pdfa4j.LimitExceededException;
import org.w3c.dom.Node;

/**
 * Resolution and orientation of one page, and the pixel changes that make it display correctly.
 *
 * <p>Image files are untrusted: damaged metadata gives 300 dpi and no rotation, never an error.
 */
final class PageGeometry {

    private static final int DEFAULT_DPI = 300;
    private static final int MIN_DPI = 100;
    private static final int MAX_DPI = 1200;
    private static final int MAX_AXIS_RATIO = 4;
    private static final double MM_PER_INCH = 25.4;
    private static final double CM_PER_INCH = 2.54;
    private static final List<String> ORIENTATION_NAMES = List.of(
            "Normal", "FlipH", "Rotate180", "FlipV", "FlipHRotate90", "Rotate270", "FlipVRotate90", "Rotate90");
    private static final String STANDARD_FORMAT = "javax_imageio_1.0";

    private static final PageGeometry NEUTRAL = new PageGeometry(1, Double.NaN, Double.NaN);

    private final int orientation;
    private final double xDpi;
    private final double yDpi;
    private final boolean assumedDpi;
    private byte[] jpegProfile = {};

    private PageGeometry(int orientation, double xDpi, double yDpi) {
        this.orientation = orientation >= 1 && orientation <= 8 ? orientation : 1;
        boolean plausible = plausible(xDpi, yDpi);
        this.xDpi = plausible ? xDpi : DEFAULT_DPI;
        this.yDpi = plausible ? yDpi : DEFAULT_DPI;
        this.assumedDpi = !plausible;
    }

    // Fax scans have a low vertical resolution (98), so only the higher axis must be in range.
    // If the axes are far apart, neither is trusted. NaN and zero fail the comparisons.
    private static boolean plausible(double xDpi, double yDpi) {
        double high = Math.max(xDpi, yDpi);
        double low = Math.min(xDpi, yDpi);
        return high >= MIN_DPI && high <= MAX_DPI && low > 0 && high / low <= MAX_AXIS_RATIO;
    }

    /** Reads the geometry of one page. Call it before decoding: it moves the stream and puts it back. */
    static PageGeometry read(ImageReader reader, int index, ImageInputStream in) {
        try {
            // The JDK's JPEG metadata parser fails on common photo layouts (EXIF before JFIF, no JFIF).
            return reader.getFormatName().equalsIgnoreCase("jpeg") ? readJpeg(in, 0) : readMetadata(reader, index);
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return NEUTRAL;
        }
    }

    /** The resolution of the corrected page: the higher of the two, as its pixels are square. */
    int dpi() {
        return (int) Math.round(Math.max(xDpi, yDpi));
    }

    /** The colour profile of the JPEG that starts at this position; empty if there is none. */
    static byte[] jpegProfile(ImageInputStream in, long start) {
        try {
            return readJpeg(in, start).jpegProfile;
        } catch (LimitExceededException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            return NEUTRAL.jpegProfile;
        }
    }

    /** Pixel count after {@link #correct}, for checking limits before any pixel memory exists. */
    long correctedPixels(int width, int height) {
        long scaledWidth = scaled(width, xFactor());
        long scaledHeight = scaled(height, yFactor());
        // Both sides are below 2^31 here, so the product cannot overflow a long.
        return scaledWidth > Integer.MAX_VALUE || scaledHeight > Integer.MAX_VALUE
                ? Long.MAX_VALUE
                : scaledWidth * scaledHeight;
    }

    /** Makes the pixels of the image square and turns it upright; keeps its colour model. */
    BufferedImage correct(BufferedImage source, Consumer<String> changes) {
        int width = source.getWidth();
        int height = source.getHeight();
        // The caller has checked the pixel limit, so the scaled sides fit an int.
        int scaledWidth = Math.toIntExact(scaled(width, xFactor()));
        int scaledHeight = Math.toIntExact(scaled(height, yFactor()));
        if (assumedDpi) {
            changes.accept("the file gives no usable resolution, so " + DEFAULT_DPI + " dpi was assumed");
        }
        if (scaledWidth != width || scaledHeight != height) {
            changes.accept("the picture was stretched, because the file has different resolutions for width and height");
        }
        if (orientation != 1) {
            changes.accept("the picture was " + switch (orientation) {
                case 2, 4 -> "mirrored";
                case 5, 7 -> "rotated and mirrored";
                default -> "rotated";
            } + ", as the file asks for");
        }
        if (orientation == 1 && scaledWidth == width && scaledHeight == height) {
            return source;
        }
        boolean swapped = orientation >= 5;
        int targetWidth = swapped ? scaledHeight : scaledWidth;
        int targetHeight = swapped ? scaledWidth : scaledHeight;
        var model = source.getColorModel();
        var target = new BufferedImage(model, source.getRaster().createCompatibleWritableRaster(targetWidth, targetHeight),
                model.isAlphaPremultiplied(), null);
        // Copies raw pixels (nearest neighbour), so 1-bit images stay 1-bit and no colour is invented.
        var from = source.getRaster();
        var to = target.getRaster();
        Object pixel = null;
        for (int y = 0; y < targetHeight; y++) {
            for (int x = 0; x < targetWidth; x++) {
                // Position in the scaled, not yet turned image; EXIF orientation values 1 to 8.
                int u;
                int v;
                switch (orientation) {
                    case 2 -> { u = scaledWidth - 1 - x; v = y; }
                    case 3 -> { u = scaledWidth - 1 - x; v = scaledHeight - 1 - y; }
                    case 4 -> { u = x; v = scaledHeight - 1 - y; }
                    case 5 -> { u = y; v = x; }
                    case 6 -> { u = y; v = scaledHeight - 1 - x; }
                    case 7 -> { u = scaledWidth - 1 - y; v = scaledHeight - 1 - x; }
                    case 8 -> { u = scaledWidth - 1 - y; v = x; }
                    default -> { u = x; v = y; }
                }
                pixel = from.getDataElements((int) ((long) u * width / scaledWidth),
                        (int) ((long) v * height / scaledHeight), pixel);
                to.setDataElements(x, y, pixel);
            }
        }
        return target;
    }

    private double xFactor() {
        return Math.max(xDpi, yDpi) / xDpi;
    }

    private double yFactor() {
        return Math.max(xDpi, yDpi) / yDpi;
    }

    private static long scaled(int pixels, double factor) {
        return Math.round(pixels * factor);
    }

    static boolean hasTransparentPixel(BufferedImage image) {
        var model = image.getColorModel();
        Object pixel = null;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                pixel = image.getRaster().getDataElements(x, y, pixel);
                if (model.getAlpha(pixel) < 255) {
                    return true;
                }
            }
        }
        return false;
    }

    static BufferedImage onWhite(BufferedImage image) {
        if (image.getColorModel() instanceof ComponentColorModel model
                && model.getColorSpace().getType() == ColorSpace.TYPE_GRAY) {
            return greyOnWhite(image, model);
        }
        var flat = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = flat.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, flat.getWidth(), flat.getHeight());
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return flat;
    }

    /** Works on the raw samples: Java's drawImage brightens the mid-tones of grey with alpha. */
    private static BufferedImage greyOnWhite(BufferedImage image, ComponentColorModel model) {
        var flat = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        var from = image.getRaster();
        var to = flat.getRaster();
        int width = image.getWidth();
        long max = (1L << model.getComponentSize(0)) - 1;
        boolean premultiplied = model.isAlphaPremultiplied();
        var grey = new int[width];
        var alpha = new int[width];
        var out = new int[width];
        for (int y = 0; y < image.getHeight(); y++) {
            from.getSamples(0, y, width, 1, 0, grey);
            from.getSamples(0, y, width, 1, 1, alpha);
            for (int x = 0; x < width; x++) {
                // Integer arithmetic in long (16-bit products overflow int), rounded half up.
                long numerator = premultiplied
                        ? (grey[x] + max - alpha[x]) * 255 * max
                        : ((long) grey[x] * alpha[x] + (max - alpha[x]) * max) * 255;
                // Invalid premultiplied data (grey above alpha) would exceed white and wrap.
                out[x] = (int) Math.min(255, (2 * numerator + max * max) / (2 * max * max));
            }
            to.setSamples(0, y, width, 1, 0, out);
        }
        return flat;
    }

    private static PageGeometry readMetadata(ImageReader reader, int index) throws IOException {
        var metadata = reader.getImageMetadata(index);
        if (metadata == null) {
            return NEUTRAL;
        }
        double xDpi = Double.NaN;
        double yDpi = Double.NaN;
        var dimension = child(metadata.getAsTree(STANDARD_FORMAT), "Dimension");
        if (dimension != null) {
            xDpi = dpiFromPixelSize(child(dimension, "HorizontalPixelSize"));
            yDpi = dpiFromPixelSize(child(dimension, "VerticalPixelSize"));
        }
        int orientation = 1;
        var node = dimension == null ? null : child(dimension, "ImageOrientation");
        // The value is null for an invalid tag such as 0. The TIFF plugin names the EXIF values 1 to 8 in this order.
        var name = node == null ? null : node.getAttributes().getNamedItem("value");
        if (name != null && name.getNodeValue() != null) {
            orientation = ORIENTATION_NAMES.indexOf(name.getNodeValue()) + 1;
        }
        return new PageGeometry(orientation, xDpi, yDpi);
    }

    private static Node child(Node parent, String name) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node.getNodeName().equals(name)) {
                return node;
            }
        }
        return null;
    }

    private static double dpiFromPixelSize(Node size) {
        if (size == null) {
            return Double.NaN;
        }
        return MM_PER_INCH / Double.parseDouble(size.getAttributes().getNamedItem("value").getNodeValue());
    }

    private static PageGeometry readJpeg(ImageInputStream in, long start) throws IOException {
        long saved = in.getStreamPosition();
        var order = in.getByteOrder();
        try {
            in.setByteOrder(ByteOrder.BIG_ENDIAN); // a TIFF around the JPEG may have the other one
            in.seek(start);
            return parseJpegHeader(in);
        } finally {
            in.setByteOrder(order);
            in.seek(saved);
        }
    }

    private static PageGeometry parseJpegHeader(ImageInputStream in) throws IOException {
        if (in.readUnsignedShort() != 0xFFD8) {
            return NEUTRAL;
        }
        var profile = new TreeMap<Byte, byte[]>(Byte::compareUnsigned); // the parts may come in any order
        Resolution jfif = null;
        Exif exif = null;
        boolean exifSeen = false;
        // Every round consumes at least 2 bytes, so a file end stops it.
        while (true) {
            if (in.read() != 0xFF) {
                break;
            }
            int code;
            do {
                code = in.read(); // 0xFF bytes before a marker are fill
            } while (code == 0xFF);
            if (code <= 0 || code == 0xDA || code == 0xD9) {
                break;
            }
            if (code == 0x01 || code >= 0xD0 && code <= 0xD7) {
                continue; // markers without a length
            }
            int length = in.readUnsignedShort() - 2;
            if (length < 0) {
                break;
            }
            if (code < 0xE0 || code > 0xE2) {
                in.skipBytes(length);
                continue;
            }
            var data = new byte[length];
            in.readFully(data);
            if (code == 0xE0 && jfif == null) {
                jfif = parseJfif(data);
            } else if (code == 0xE1 && !exifSeen && startsWith(data, "Exif\0\0")) {
                exifSeen = true;
                exif = parseExif(ByteBuffer.wrap(data, 6, data.length - 6).slice());
            } else if (code == 0xE2 && startsWith(data, "ICC_PROFILE") && data.length > 14) {
                // ScanReader changes the 0 behind the name. Then come the part number and the number of parts.
                profile.put(data[12], Arrays.copyOfRange(data, 14, data.length));
            }
        }
        // A JFIF density that makes no sense (often 1x1) must not hide a good EXIF one.
        var resolution = jfif != null && plausible(jfif.x(), jfif.y()) || exif == null ? jfif : exif.resolution();
        var geometry = new PageGeometry(exif != null ? exif.orientation() : 1,
                resolution != null ? resolution.x() : Double.NaN, resolution != null ? resolution.y() : Double.NaN);
        var joined = new ByteArrayOutputStream();
        profile.values().forEach(joined::writeBytes);
        geometry.jpegProfile = joined.toByteArray();
        return geometry;
    }

    private static boolean startsWith(byte[] data, String prefix) {
        var bytes = prefix.getBytes(StandardCharsets.ISO_8859_1);
        return data.length >= bytes.length && Arrays.equals(data, 0, bytes.length, bytes, 0, bytes.length);
    }

    private record Resolution(double x, double y) {}

    private record Exif(int orientation, Resolution resolution) {}

    // Null when the segment gives no resolution (units 0 is only an aspect ratio).
    private static Resolution parseJfif(byte[] data) {
        if (!startsWith(data, "JFIF\0") || data.length < 12 || data[7] < 1 || data[7] > 2) {
            return null;
        }
        double unit = data[7] == 2 ? CM_PER_INCH : 1;
        int x = (data[8] & 0xFF) << 8 | data[9] & 0xFF;
        int y = (data[10] & 0xFF) << 8 | data[11] & 0xFF;
        return new Resolution(x * unit, y * unit);
    }

    // Null for a damaged block; NaN resolution for a missing or unusable one.
    private static Exif parseExif(ByteBuffer tiff) {
        try {
            if (tiff.limit() < 8) {
                return null;
            }
            switch (tiff.get(0)) {
                case 'M' -> tiff.order(ByteOrder.BIG_ENDIAN);
                case 'I' -> tiff.order(ByteOrder.LITTLE_ENDIAN);
                default -> {
                    return null;
                }
            }
            if (tiff.getShort(2) != 42) {
                return null;
            }
            int ifd = tiff.getInt(4);
            int count = tiff.getShort(ifd) & 0xFFFF;
            int orientation = 1;
            double x = Double.NaN;
            double y = Double.NaN;
            int unit = 2;
            // Out-of-range offsets throw IndexOutOfBoundsException; at most 65535 entries are read.
            for (int i = 0; i < count; i++) {
                int entry = ifd + 2 + 12 * i;
                int tag = tiff.getShort(entry) & 0xFFFF;
                int type = tiff.getShort(entry + 2) & 0xFFFF;
                if (tag == 274 && type == 3) {
                    orientation = tiff.getShort(entry + 8) & 0xFFFF;
                } else if (tag == 296 && type == 3) {
                    unit = tiff.getShort(entry + 8) & 0xFFFF;
                } else if ((tag == 282 || tag == 283) && type == 5) {
                    int at = tiff.getInt(entry + 8);
                    double value = (tiff.getInt(at) & 0xFFFFFFFFL) / (double) (tiff.getInt(at + 4) & 0xFFFFFFFFL);
                    if (tag == 282) {
                        x = value;
                    } else {
                        y = value;
                    }
                }
            }
            double scale = unit == 2 ? 1 : unit == 3 ? CM_PER_INCH : Double.NaN;
            return new Exif(orientation, new Resolution(x * scale, y * scale));
        } catch (IndexOutOfBoundsException e) {
            return null;
        }
    }
}
