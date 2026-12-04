// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.nio.file.Path;
import java.util.Objects;

/**
 * A TIFF, JPEG or PNG file. Each page of a TIFF becomes a page of the PDF. Other formats and CMYK colours are refused.
 *
 * <p>Damage inside a JPEG can go unnoticed, because JPEG has no checksum.
 */
public record ImageSource(Path path) {

    public ImageSource {
        Objects.requireNonNull(path, "path");
    }

    public static ImageSource of(Path path) {
        return new ImageSource(path);
    }
}
