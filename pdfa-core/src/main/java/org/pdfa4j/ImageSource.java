// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.nio.file.Path;
import java.util.Objects;

public record ImageSource(Path path) {

    public ImageSource {
        Objects.requireNonNull(path, "path");
    }

    public static ImageSource of(Path path) {
        return new ImageSource(path);
    }
}
