// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Random;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;

/** Builds JPEG files for tests. */
public final class JpegFixtures {

    private JpegFixtures() {}

    /** A 200x200 noise image; progressive files have about 10 scans. */
    public static byte[] jpeg(boolean progressive) throws IOException {
        var image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        var random = new Random(1);
        for (int x = 0; x < 200; x++) {
            for (int y = 0; y < 200; y++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        return encode(image, progressive);
    }

    private static byte[] encode(BufferedImage image, boolean progressive) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        var param = writer.getDefaultWriteParam();
        if (progressive) {
            param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
        }
        var bytes = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    /** Appends copies of the last scan (header and data) in front of the end marker. */
    public static byte[] repeatLastScan(byte[] jpeg, int copies) {
        int i = 2;
        int lastScan = -1;
        while (i < jpeg.length - 1) {
            if ((jpeg[i] & 255) != 0xFF) {
                i++;
                continue;
            }
            int marker = jpeg[i + 1] & 255;
            if (marker == 0 || marker == 0xFF || (marker >= 0xD0 && marker <= 0xD7)) {
                i += marker == 0xFF ? 1 : 2;
                continue;
            }
            if (marker == 0xD9) {
                break;
            }
            if (marker == 0xDA) {
                lastScan = i;
            }
            i += 2 + (((jpeg[i + 2] & 255) << 8) | (jpeg[i + 3] & 255));
        }
        int end = jpeg.length - 2;
        var out = new ByteArrayOutputStream();
        out.write(jpeg, 0, end);
        for (int c = 0; c < copies; c++) {
            out.write(jpeg, lastScan, end - lastScan);
        }
        out.write(jpeg, end, 2);
        return out.toByteArray();
    }

    /** A progressive size x size image of one colour: tiny to store, slow to decode scan by scan. */
    public static byte[] flat(int size) throws IOException {
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(new java.awt.Color(120, 130, 140));
        g.fillRect(0, 0, size, size);
        g.dispose();
        return encode(image, true);
    }

    /** Offset of the frame header, which holds the image size. */
    public static int frameHeader(byte[] jpeg) {
        int i = 2;
        while ((jpeg[i + 1] & 255) != 0xC0 && (jpeg[i + 1] & 255) != 0xC2) {
            i += 2 + (((jpeg[i + 2] & 255) << 8) | (jpeg[i + 3] & 255));
        }
        return i;
    }

    /** Splits a JPEG into a tables-only stream (SOI, DQT, EOI) and the same image without its DQT segments. */
    public static byte[][] splitTables(byte[] jpeg) {
        var tables = new ByteArrayOutputStream();
        var rest = new ByteArrayOutputStream();
        tables.write(0xFF);
        tables.write(0xD8);
        rest.write(jpeg, 0, 2);
        int i = 2;
        int marker = 0;
        while (marker != 0xDA) { // the scan and everything behind it stays
            marker = jpeg[i + 1] & 255;
            int length = 2 + (((jpeg[i + 2] & 255) << 8) | (jpeg[i + 3] & 255));
            if (marker == 0xDA) {
                rest.write(jpeg, i, jpeg.length - i);
            } else {
                (marker == 0xDB ? tables : rest).write(jpeg, i, length);
                i += length;
            }
        }
        tables.write(0xFF);
        tables.write(0xD9);
        return new byte[][] {tables.toByteArray(), rest.toByteArray()};
    }
}
