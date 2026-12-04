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

    // Grey, alpha, result, and the result if the grey is already multiplied by alpha (-1: not possible).
    private static final int[][] CASES = {
        {0, 0, 255, 255}, {0, 255, 0, 0}, {255, 255, 255, 255}, {100, 255, 100, 100}, {0, 128, 127, 127},
        {100, 128, 177, 227}, {128, 128, 191, 255}, {10, 254, 11, 11}, {200, 1, 255, -1}, {200, 100, 233, -1},
    };

    @Test
    void blendsGreyWithAlpha() {
        for (int bits : new int[] {8, 16}) {
            for (int[] c : CASES) {
                assertEquals(c[2], blend(bits, false, c[0], c[1]), bits + " bit, grey " + c[0] + ", alpha " + c[1]);
                if (c[3] >= 0) {
                    assertEquals(c[3], blend(bits, true, c[0], c[1]),
                            bits + " bit, premultiplied, grey " + c[0] + ", alpha " + c[1]);
                }
            }
        }
    }

    @Test
    void clampsInvalidPremultipliedGreyToWhite() {
        for (int bits : new int[] {8, 16}) {
            assertEquals(255, blend(bits, true, 255, 0), bits + " bit");
        }
    }

    /** Takes 8-bit values and scales them to the bit depth. */
    private static int blend(int bits, boolean premultiplied, int grey, int alpha) {
        int type = bits == 8 ? DataBuffer.TYPE_BYTE : DataBuffer.TYPE_USHORT;
        int scale = bits == 8 ? 1 : 257;
        var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, premultiplied,
                Transparency.TRANSLUCENT, type);
        var raster = Raster.createInterleavedRaster(type, 1, 1, 2, null);
        raster.setPixel(0, 0, new int[] {grey * scale, alpha * scale});
        return PageGeometry.onWhite(new BufferedImage(model, raster, premultiplied, null)).getRaster().getSample(0, 0, 0);
    }
}
