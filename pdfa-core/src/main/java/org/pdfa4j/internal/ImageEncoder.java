// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.util.function.Consumer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.graphics.image.CCITTFactory;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.pdfa4j.UnsupportedInputException;

/** Encodes a page image: CCITT G4 for black and white, JPEG for the rest. */
public final class ImageEncoder {

    // The JPEG format stores width and height in 16 bits.
    private static final int MAX_JPEG_SIDE = 65_500;
    private static final int BLACK = 0xFF000000;
    private static final int WHITE = 0xFFFFFFFF;
    private static final float JPEG_QUALITY = 0.9f;

    private ImageEncoder() {}

    public static PDImageXObject encode(PDDocument document, BufferedImage image, Consumer<String> changes)
            throws IOException {
        if (isBlackAndWhite(image)) {
            return CCITTFactory.createFromImage(document, image);
        }
        if (image.getWidth() > MAX_JPEG_SIDE || image.getHeight() > MAX_JPEG_SIDE) {
            throw new UnsupportedInputException("Page of " + image.getWidth() + "x" + image.getHeight()
                    + " pixels is too large: JPEG allows at most " + MAX_JPEG_SIDE + " pixels per side");
        }
        changes.accept("the picture was stored as a JPEG, which can change fine details");
        return JPEGFactory.createFromImage(document, eightBit(image), JPEG_QUALITY);
    }

    /** The JPEG writer only takes 8-bit grey or RGB; 16-bit, indexed and alpha images must be redrawn. */
    private static BufferedImage eightBit(BufferedImage image) {
        int type = image.getType();
        if (type == BufferedImage.TYPE_BYTE_GRAY || type == BufferedImage.TYPE_INT_RGB
                || type == BufferedImage.TYPE_3BYTE_BGR) {
            return image;
        }
        boolean grey = image.getColorModel().getColorSpace().getType() == ColorSpace.TYPE_GRAY;
        return redraw(image, grey ? BufferedImage.TYPE_BYTE_GRAY : BufferedImage.TYPE_INT_RGB);
    }

    /** A coloured 1-bit palette must not go through CCITT: it would turn into black and white. */
    private static boolean isBlackAndWhite(BufferedImage image) {
        if (!(image.getColorModel() instanceof IndexColorModel palette) || palette.getPixelSize() != 1) {
            return false;
        }
        int first = palette.getRGB(0) | 0xFF000000;
        int second = palette.getRGB(1) | 0xFF000000;
        return (first == BLACK && second == WHITE) || (first == WHITE && second == BLACK);
    }

    private static BufferedImage redraw(BufferedImage image, int type) {
        var copy = new BufferedImage(image.getWidth(), image.getHeight(), type);
        var g = copy.createGraphics();
        try {
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return copy;
    }
}
