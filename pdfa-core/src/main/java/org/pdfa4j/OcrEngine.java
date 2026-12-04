// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;

/**
 * Reads the words in a page image.
 *
 * <p>A {@link PdfaArchiver} may be used from several threads, so one engine may be called from
 * several threads at the same time. Implementations must be thread-safe.
 */
@FunctionalInterface
public interface OcrEngine {

    /**
     * @param page the upright page image, the same one that is drawn into the PDF
     * @param dpi the resolution of the image
     * @return the words found, with boxes in pixels of {@code page}; never null
     */
    List<OcrWord> recognize(BufferedImage page, int dpi) throws IOException;
}
