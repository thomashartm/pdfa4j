// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** The scans to archive, in page order. */
public final class ArchiveRequest {

    private final List<ImageSource> pages;

    private final DocumentMetadata metadata;

    private ArchiveRequest(List<ImageSource> pages, DocumentMetadata metadata) {
        this.pages = pages;
        this.metadata = metadata;
    }

    public static Builder builder() {
        return new Builder();
    }

    public List<ImageSource> pages() {
        return pages;
    }

    public DocumentMetadata metadata() {
        return metadata;
    }

    public static final class Builder {
        private final List<ImageSource> pages = new ArrayList<>();
        private DocumentMetadata metadata = DocumentMetadata.builder().build();

        private Builder() {}

        /** Adds all pages of a TIFF, or the picture of a JPEG or PNG. */
        public Builder addPages(ImageSource source) {
            pages.add(Objects.requireNonNull(source, "source"));
            return this;
        }

        public Builder metadata(DocumentMetadata metadata) {
            this.metadata = Objects.requireNonNull(metadata, "metadata");
            return this;
        }

        public ArchiveRequest build() {
            if (pages.isEmpty()) {
                throw new IllegalStateException("A request needs at least one page source");
            }
            return new ArchiveRequest(List.copyOf(pages), metadata);
        }
    }
}
