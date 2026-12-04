// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.util.Objects;

/** One recognised word. The box is in pixels of the page image, origin at the top left. */
public record OcrWord(String text, int x, int y, int width, int height) {

    public OcrWord {
        Objects.requireNonNull(text, "text");
    }
}
