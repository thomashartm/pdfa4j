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
import java.util.Arrays;
import java.util.zip.InflaterInputStream;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.color.PDOutputIntent;

/** Brings page images to sRGB and adds the sRGB colour profile that PDF/A needs for device colours. */
public final class ColorManager {

    private static final String PROFILE = "sRGB2014.icc";
    static final int MAX_PROFILE_BYTES = 4 << 20; // common RGB profiles have 500 bytes to 1 MB

    private ColorManager() {}

    /** Returns the same image if it has no colour profile or is already sRGB. Grey stays grey. */
    static BufferedImage toSrgb(BufferedImage image) {
        var space = image.getColorModel().getColorSpace();
        // The JDK gives all grey pages without a profile this one space.
        boolean grey = space.getType() == ColorSpace.TYPE_GRAY && space != ColorSpace.getInstance(ColorSpace.CS_GRAY);
        if (!grey && (space.getType() != ColorSpace.TYPE_RGB || space.isCS_sRGB())) {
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

    /** Like {@link #toSrgb}, with the profile that the JDK ignores. A damaged or huge profile counts as missing. */
    static BufferedImage applyPngProfile(BufferedImage image, IIOMetadata metadata) {
        var root = (IIOMetadataNode) metadata.getAsTree(metadata.getNativeMetadataFormatName());
        var chunk = (IIOMetadataNode) root.getElementsByTagName("iCCP").item(0);
        if (chunk == null) {
            return image;
        }
        try (var in = new InflaterInputStream(new ByteArrayInputStream((byte[]) chunk.getUserObject()))) {
            var bytes = in.readNBytes(MAX_PROFILE_BYTES + 1);
            return bytes.length > MAX_PROFILE_BYTES ? image : applyProfile(image, bytes);
        } catch (IOException e) {
            return image;
        }
    }

    /** Returns the same image if the profile is damaged or made for another kind of image. */
    private static BufferedImage applyProfile(BufferedImage image, byte[] profile) {
        try {
            var space = new ICC_ColorSpace(ICC_Profile.getInstance(profile));
            return image.getColorModel() instanceof IndexColorModel palette
                    ? convertPalette(image, palette, space) : toSrgb(withSpace(image, space));
        } catch (RuntimeException e) {
            return image;
        }
    }

    /** The JDK has already converted RGB pages. Those only get a new object, which shows the change. */
    static BufferedImage applyJpegProfile(BufferedImage image, byte[] profile) {
        if (image.getColorModel().getNumColorComponents() == 1) {
            return applyProfile(image, profile);
        }
        var probe = new BufferedImage(1, 1, BufferedImage.TYPE_3BYTE_BGR);
        return applyProfile(probe, profile) == probe ? image
                : new BufferedImage(image.getColorModel(), image.getRaster(), false, null);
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
