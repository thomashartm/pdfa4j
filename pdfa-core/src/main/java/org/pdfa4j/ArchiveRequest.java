// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** The scans to archive, in page order. */
public final class ArchiveRequest {

    private final List<ImageSource> pages;

    private ArchiveRequest(List<ImageSource> pages) {
        this.pages = pages;
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<ImageSource> pages() {
        return pages;
    }

    public static final class Builder {
        private final List<ImageSource> pages = new ArrayList<>();

        private Builder() {}

        public Builder addPages(ImageSource source) {
            pages.add(Objects.requireNonNull(source, "source"));
            return this;
        }

        public ArchiveRequest build() {
            if (pages.isEmpty()) {
                throw new IllegalStateException("A request needs at least one page source");
            }
            return new ArchiveRequest(List.copyOf(pages));
        }
    }
}
