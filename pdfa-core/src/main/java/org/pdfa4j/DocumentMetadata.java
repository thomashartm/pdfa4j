// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

/** Optional document properties. Immutable. */
public final class DocumentMetadata {

    private final String title;

    private DocumentMetadata(String title) {
        this.title = title;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The title, or {@code null} when none was set. */
    public String title() {
        return title;
    }

    public static final class Builder {
        private String title;

        private Builder() {}

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        /** @throws IllegalArgumentException if the title has characters that XML cannot hold */
        public DocumentMetadata build() {
            if (title != null) {
                title.codePoints().filter(c -> !isXmlChar(c)).findFirst().ifPresent(c -> {
                    throw new IllegalArgumentException(
                            "The title has a character XML does not allow: U+" + String.format("%04X", c));
                });
            }
            return new DocumentMetadata(title);
        }

        // XML 1.0 Char production; String.codePoints() yields a lone surrogate as is, which fails this test
        private static boolean isXmlChar(int c) {
            return c == 0x9 || c == 0xA || c == 0xD || (c >= 0x20 && c <= 0xD7FF)
                    || (c >= 0xE000 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0x10FFFF);
        }
    }
}
