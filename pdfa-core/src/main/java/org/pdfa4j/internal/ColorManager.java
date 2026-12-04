// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ColorConvertOp;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.InflaterInputStream;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;

/** Brings page images to sRGB and adds the sRGB colour profile that PDF/A needs for device colours. */
public final class ColorManager {

    private static final String PROFILE = "sRGB2014.icc";
    private static final int MAX_PROFILE_BYTES = 4 << 20; // common RGB profiles have 500 bytes to 1 MB

    private ColorManager() {}

    /** Returns the same image if it has no colour profile or is already sRGB. Grey stays grey. */
    static BufferedImage toSrgb(BufferedImage image) {
        var space = image.getColorModel().getColorSpace();
        // The JDK gives all grey pages without a profile this one space.
        boolean grey = space.getType() == ColorSpace.TYPE_GRAY && space != ColorSpace.getInstance(ColorSpace.CS_GRAY);
        if (!grey && (space.getType() == ColorSpace.TYPE_GRAY || space.isCS_sRGB())) {
            return image;
        }
        // Much faster than drawImage, which converts pixel by pixel.
        var srgb = new ColorConvertOp(null).filter(image, new BufferedImage(image.getWidth(), image.getHeight(),
                image.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_3BYTE_BGR));
        return grey ? oneChannel(srgb) : srgb;
    }

    /** For grey pages: red, green and blue are the same. */
    private static BufferedImage oneChannel(BufferedImage srgb) {
        boolean alpha = srgb.getColorModel().hasAlpha();
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), alpha, false,
                srgb.getTransparency(), DataBuffer.TYPE_BYTE);
        var raster = model.createCompatibleWritableRaster(srgb.getWidth(), srgb.getHeight());
        raster.setRect(srgb.getRaster().createChild(0, 0, srgb.getWidth(), srgb.getHeight(), 0, 0,
                alpha ? new int[] {1, 3} : new int[] {1}));
        return new BufferedImage(model, raster, false, null);
    }

    /** The profile that the JDK ignores; empty if it is missing, damaged or harmful. */
    static byte[] pngProfile(IIOMetadata metadata) {
        var root = (IIOMetadataNode) metadata.getAsTree(metadata.getNativeMetadataFormatName());
        var chunk = (IIOMetadataNode) root.getElementsByTagName("iCCP").item(0);
        if (chunk != null) {
            try (var in = new InflaterInputStream(new ByteArrayInputStream((byte[]) chunk.getUserObject()))) {
                var profile = in.readNBytes(MAX_PROFILE_BYTES + 1);
                return isHarmful(profile) ? new byte[0] : profile;
            } catch (IOException e) {
                // counts as missing
            }
        }
        return new byte[0];
    }

    /**
     * Tells if a profile can block the thread or fill the memory, both outside the control of Java: processing steps
     * (tags D2B and B2D) can repeat without end, a lookup table can claim to be larger than its file, and the JDK copies
     * every tag, also when many of them share the same bytes.
     */
    static boolean isHarmful(byte[] profile) {
        var data = ByteBuffer.wrap(profile);
        long tagBytes = 0;
        for (int entry = 132; entry + 12 <= profile.length && (entry - 132) / 12 < data.getInt(128); entry += 12) {
            int tag = data.getInt(entry) >>> 8;
            if (tag == 0x443242 || tag == 0x423244 // D2B, B2D
                    || (tag == 0x413242 || tag == 0x423241) // A2B, B2A
                            && tableSize(data, data.getInt(entry + 4)) > profile.length) {
                return true;
            }
            tagBytes += data.getInt(entry + 8) & 0xFFFFFFFFL;
        }
        return Math.max(tagBytes, profile.length) > MAX_PROFILE_BYTES;
    }

    private static double tableSize(ByteBuffer data, int start) {
        try {
            boolean oneSide = data.get(start) == 'm' && data.get(start + 1) == 'f'; // mft1, mft2: all sides are equal
            int sides = oneSide ? start + 10 : start + data.getInt(start + 24);
            if (sides == start) {
                return 0; // only curves
            }
            double size = data.get(start + 9) & 255;
            for (int i = 0; i < data.get(start + 8); i++) {
                size *= data.get(oneSide ? sides : sides + i) & 255;
            }
            return size;
        } catch (IndexOutOfBoundsException e) {
            return 0; // the JDK ignores it too
        }
    }

    /** Returns the same image if the profile is missing, damaged or made for another kind of image. */
    static BufferedImage applyProfile(BufferedImage image, byte[] profile) {
        try {
            var space = new ICC_ColorSpace(ICC_Profile.getInstance(profile));
            if (space.getType() != ColorSpace.TYPE_RGB && space.getType() != ColorSpace.TYPE_GRAY) {
                return image;
            }
            return image.getColorModel() instanceof IndexColorModel palette
                    ? convertPalette(image, palette, space) : toSrgb(withSpace(image, space));
        } catch (RuntimeException e) {
            return image;
        }
    }

    private static BufferedImage convertPalette(BufferedImage image, IndexColorModel palette, ColorSpace space) {
        int size = palette.getMapSize();
        var before = new int[size];
        palette.getRGBs(before);
        var row = new BufferedImage(size, 1, BufferedImage.TYPE_4BYTE_ABGR);
        row.setRGB(0, 0, size, 1, before, 0, size);
        var after = toSrgb(withSpace(row, space)).getRGB(0, 0, size, 1, null, 0, size);
        return Arrays.equals(before, after) ? image : new BufferedImage(new IndexColorModel(palette.getPixelSize(), size,
                after, 0, palette.hasAlpha(), -1, palette.getTransferType()), image.getRaster(), false, null);
    }

    private static BufferedImage withSpace(BufferedImage image, ColorSpace space) {
        var old = image.getColorModel();
        var model = new ComponentColorModel(space, old.hasAlpha(), old.isAlphaPremultiplied(), old.getTransparency(),
                old.getTransferType());
        return new BufferedImage(model, image.getRaster(), old.isAlphaPremultiplied(), null);
    }

    public static void addOutputIntent(PDDocument document) throws IOException {
        try (var in = ColorManager.class.getResourceAsStream(PROFILE)) {
            if (in == null) {
                throw new IOException("The colour profile " + PROFILE + " is missing from the library");
            }
            var intent = new PDOutputIntent(document, in);
            intent.setInfo("sRGB2014");
            intent.setOutputCondition("sRGB2014");
            intent.setOutputConditionIdentifier("sRGB2014");
            intent.setRegistryName("http://www.color.org");
            document.getDocumentCatalog().addOutputIntent(intent);
        }
    }
}
