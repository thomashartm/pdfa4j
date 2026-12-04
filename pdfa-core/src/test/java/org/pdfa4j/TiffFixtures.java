// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.plugins.tiff.BaselineTIFFTagSet;
import javax.imageio.plugins.tiff.TIFFDirectory;
import javax.imageio.plugins.tiff.TIFFField;
import javax.imageio.plugins.tiff.TIFFTag;

/** Builds TIFF files for tests. */
public final class TiffFixtures {

    private TiffFixtures() {}

    /** Writes one RGB page per width, 50 pixels high. */
    public static Path write(Path path, ByteOrder order, int... widths) throws IOException {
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

    /** Writes one page. A null dpi, orientation or colour profile writes no tag. */
    public static Path tagged(Path path, BufferedImage image, Integer xDpi, Integer yDpi, Integer orientation,
            byte[] profile) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var param = writer.getDefaultWriteParam();
            var tags = TIFFDirectory.createFromMetadata(
                    writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), param));
            if (xDpi != null) {
                tags.addTIFFField(field(282, TIFFTag.TIFF_RATIONAL, 1, new long[][] {{xDpi, 1}}));
                tags.addTIFFField(field(283, TIFFTag.TIFF_RATIONAL, 1, new long[][] {{yDpi, 1}}));
                tags.addTIFFField(field(296, TIFFTag.TIFF_SHORT, 1, new char[] {2}));
            }
            if (orientation != null) {
                tags.addTIFFField(field(274, TIFFTag.TIFF_SHORT, 1, new char[] {(char) orientation.intValue()}));
            }
            if (profile != null) {
                tags.addTIFFField(field(34675, TIFFTag.TIFF_UNDEFINED, profile.length, profile));
            }
            writer.write(null, new IIOImage(image, null, tags.getAsMetadata()), param);
        } finally {
            writer.dispose();
        }
        return path;
    }

    /** Puts a colour profile into a JPEG, right behind the start marker: in two parts, the second one first. */
    public static byte[] withProfile(byte[] jpeg, byte[] profile) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        int half = profile.length / 2;
        for (int part = 2; part > 0; part--) {
            var data = part == 1 ? Arrays.copyOf(profile, half) : Arrays.copyOfRange(profile, half, profile.length);
            int length = data.length + 16;
            out.write(new byte[] {(byte) 0xFF, (byte) 0xE2, (byte) (length >> 8), (byte) length});
            out.write("ICC_PROFILE\0".getBytes(StandardCharsets.ISO_8859_1));
            out.write(new byte[] {(byte) part, 2});
            out.write(data);
        }
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    /** Adds one tag to a colour profile. */
    public static byte[] withTag(byte[] profile, String tag, ByteBuffer content) {
        // The new table entry moves everything behind it by 12 bytes.
        var old = ByteBuffer.wrap(profile);
        int count = old.getInt(128);
        int start = profile.length + 12 + 3 & ~3;
        var out = ByteBuffer.allocate(start + content.capacity());
        out.put(profile, 0, 128).putInt(count + 1);
        for (int entry = 132; entry < 132 + 12 * count; entry += 12) {
            out.putInt(old.getInt(entry)).putInt(old.getInt(entry + 4) + 12).putInt(old.getInt(entry + 8));
        }
        out.put(tag.getBytes(StandardCharsets.ISO_8859_1)).putInt(start).putInt(content.capacity());
        out.put(profile, 132 + 12 * count, profile.length - 132 - 12 * count);
        out.put(start, content.array()).putInt(0, out.capacity());
        return out.array();
    }

    private static TIFFField field(int tag, int type, int count, Object data) {
        return new TIFFField(BaselineTIFFTagSet.getInstance().getTag(tag), type, count, data);
    }

    /** Makes the first page point back to itself, so the page list never ends. */
    public static void loop(Path path) throws IOException {
        var bytes = Files.readAllBytes(path);
        var buffer = wrap(bytes);
        buffer.putInt(firstNextPointer(buffer), buffer.getInt(4));
        Files.write(path, bytes);
    }

    public static ByteBuffer wrap(byte[] tiff) {
        return ByteBuffer.wrap(tiff).order(tiff[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    }

    /** Offset of the next-IFD pointer of the first page of a TIFF. */
    public static int firstNextPointer(ByteBuffer tiff) {
        int ifd = tiff.getInt(4);
        return ifd + 2 + 12 * tiff.getShort(ifd);
    }

    /**
     * Writes a little-endian TIFF around ready-made JPEG files, 200 pixels per tile or strip. Compression 7 takes
     * one tile per JPEG (or a single strip); compression 6 (old style) takes one JPEG, found through tag 513.
     */
    public static Path jpegTiff(Path path, int compression, boolean tiled, byte[]... jpegs) throws IOException {
        return build(path, compression, tiled, jpegs.length, null, jpegs);
    }

    /** Tiles that all point to the same JPEG data. */
    public static Path sharedJpegTiff(Path path, byte[] jpeg, int tiles) throws IOException {
        return build(path, 7, true, tiles, null, jpeg);
    }

    /** Abbreviated JPEG data, one strip or several tiles, with its tables in the JPEGTables tag. */
    public static Path jpegTablesTiff(Path path, int compression, byte[] tables, byte[]... parts) throws IOException {
        return build(path, compression, parts.length > 1, parts.length, tables, parts);
    }

    /** Overwrites the value of a one-value entry of the first page, such as a byte count. */
    public static void setEntry(Path path, int tag, int value) throws IOException {
        var bytes = Files.readAllBytes(path);
        var buffer = wrap(bytes);
        buffer.putInt(entry(buffer, tag) + 8, value);
        Files.write(path, bytes);
    }

    /** Gives an entry of the first page the unknown tag 260, so readers no longer find it. */
    public static void hideEntry(Path path, int tag) throws IOException {
        var bytes = Files.readAllBytes(path);
        var buffer = wrap(bytes);
        buffer.putShort(entry(buffer, tag), (short) 260);
        Files.write(path, bytes);
    }

    private static int entry(ByteBuffer buffer, int tag) {
        int ifd = buffer.getInt(4);
        for (int i = 0; i < buffer.getShort(ifd); i++) {
            int entry = ifd + 2 + 12 * i;
            if (buffer.getShort(entry) == tag) {
                return entry;
            }
        }
        throw new IllegalArgumentException("no tag " + tag);
    }

    private static Path build(Path path, int compression, boolean tiled, int tiles, byte[] tables, byte[]... jpegs)
            throws IOException {
        long size = Arrays.stream(jpegs).mapToLong(j -> j.length + 1).sum() + (tables == null ? 0 : tables.length);
        var out = ByteBuffer.allocate((int) size + 512 + 8 * tiles).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(0);
        int[] offsets = new int[jpegs.length];
        for (int i = 0; i < jpegs.length; i++) {
            offsets[i] = out.position();
            out.put(jpegs[i]);
            if (out.position() % 2 == 1) {
                out.put((byte) 0);
            }
        }
        int tablesOffset = out.position();
        if (tables != null) {
            out.put(tables);
            if (out.position() % 2 == 1) {
                out.put((byte) 0);
            }
        }
        int bitsOffset = out.position();
        out.putShort((short) 8).putShort((short) 8).putShort((short) 8);
        int arraysOffset = out.position();
        for (int i = 0; i < tiles; i++) {
            out.putInt(offsets[Math.min(i, jpegs.length - 1)]);
        }
        for (int i = 0; i < tiles; i++) {
            out.putInt(jpegs[Math.min(i, jpegs.length - 1)].length);
        }
        // tag, type (3 = SHORT, 4 = LONG, 7 = UNDEFINED), count, value; a value that does not fit is an offset
        var entries = new ArrayList<int[]>();
        entries.add(new int[] {256, 3, 1, 200 * tiles});
        entries.add(new int[] {257, 3, 1, 200});
        entries.add(new int[] {258, 3, 3, bitsOffset});
        entries.add(new int[] {259, 3, 1, compression});
        entries.add(new int[] {262, 3, 1, 6});
        entries.add(new int[] {277, 3, 1, 3});
        if (tiled) {
            entries.add(new int[] {322, 3, 1, 200});
            entries.add(new int[] {323, 3, 1, 200});
            entries.add(new int[] {324, 4, tiles, tiles == 1 ? offsets[0] : arraysOffset});
            entries.add(new int[] {325, 4, tiles, tiles == 1 ? jpegs[0].length : arraysOffset + 4 * tiles});
        } else {
            entries.add(new int[] {273, 4, 1, offsets[0]});
            entries.add(new int[] {278, 3, 1, 200});
            entries.add(new int[] {279, 4, 1, jpegs[0].length});
        }
        if (compression == 6) {
            entries.add(new int[] {513, 4, 1, offsets[0]});
            entries.add(new int[] {514, 4, 1, jpegs[0].length});
        }
        if (tables != null) {
            entries.add(new int[] {347, 7, tables.length, tablesOffset});
        }
        entries.sort((a, b) -> Integer.compare(a[0], b[0]));
        int ifd = out.position();
        out.putShort((short) entries.size());
        for (var e : entries) {
            out.putShort((short) e[0]).putShort((short) e[1]).putInt(e[2]);
            if (e[1] == 3 && e[2] == 1) {
                out.putShort((short) e[3]).putShort((short) 0);
            } else {
                out.putInt(e[3]);
            }
        }
        out.putInt(0);
        out.putInt(4, ifd);
        Files.write(path, Arrays.copyOf(out.array(), out.position()));
        return path;
    }
}
