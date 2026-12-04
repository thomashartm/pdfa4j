// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import org.junit.jupiter.api.Test;

class PageGeometryOnWhiteTest {

    private static final int[] ALPHAS = {0, 1, 128, 254, 255};

    @Test
    void blendsGreyWithAlphaExactly() {
        for (int bits : new int[] {8, 16}) {
            for (boolean premultiplied : new boolean[] {false, true}) {
                check(bits, premultiplied);
            }
        }
    }

    @Test
    void clampsInvalidPremultipliedGreyToWhite() {
        for (int bits : new int[] {8, 16}) {
            int type = bits == 8 ? DataBuffer.TYPE_BYTE : DataBuffer.TYPE_USHORT;
            var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, true,
                    Transparency.TRANSLUCENT, type);
            var raster = Raster.createInterleavedRaster(type, 1, 1, 2, null);
            raster.setSample(0, 0, 0, (1 << bits) - 1); // grey 100 %, alpha 0: brighter than white
            raster.setSample(0, 0, 1, 0);
            var flat = PageGeometry.onWhite(new BufferedImage(model, raster, true, null));
            assertEquals(255, flat.getRaster().getSample(0, 0, 0), bits + " bit");
        }
    }

    /** Rows are the alpha values, columns the 256 grey levels, scaled to the bit depth. */
    private static void check(int bits, boolean premultiplied) {
        long max = (1L << bits) - 1;
        int type = bits == 8 ? DataBuffer.TYPE_BYTE : DataBuffer.TYPE_USHORT;
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, premultiplied,
                Transparency.TRANSLUCENT, type);
        var raster = Raster.createInterleavedRaster(type, 256, ALPHAS.length, 2, null);
        long[][] grey = new long[ALPHAS.length][256];
        long[] alpha = new long[ALPHAS.length];
        for (int row = 0; row < ALPHAS.length; row++) {
            alpha[row] = ALPHAS[row] * max / 255;
            for (int level = 0; level < 256; level++) {
                long sample = level * max / 255;
                // A premultiplied sample can never exceed its alpha.
                grey[row][level] = premultiplied ? Math.min(sample, alpha[row]) : sample;
                raster.setSample(level, row, 0, grey[row][level]);
                raster.setSample(level, row, 1, alpha[row]);
            }
        }
        var flat = PageGeometry.onWhite(new BufferedImage(model, raster, premultiplied, null));
        for (int row = 0; row < ALPHAS.length; row++) {
            for (int level = 0; level < 256; level++) {
                // Exact rational result, rounded half up: (covered + white behind) / max * 255.
                long numerator = premultiplied
                        ? (grey[row][level] + max - alpha[row]) * 255 * max
                        : (grey[row][level] * alpha[row] + (max - alpha[row]) * max) * 255;
                long expected = (2 * numerator + max * max) / (2 * max * max);
                assertEquals(expected, flat.getRaster().getSample(level, row, 0),
                        bits + " bit, premultiplied " + premultiplied + ", alpha " + alpha[row] + ", level " + level);
            }
        }
    }
}
