// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.pdfa4j.internal.ScanReader;

/**
 * A TIFF, JPEG or PNG file. Each page of a TIFF becomes a page of the PDF. Other formats and CMYK colours are refused.
 *
 * <p>Damage inside a JPEG can go unnoticed, because JPEG has no checksum.
 */
public abstract class ImageSource {

    private ImageSource() {}

    abstract void read(ScanReader reader, ScanReader.PageConsumer consumer) throws IOException;

    public static ImageSource of(Path path) {
        Objects.requireNonNull(path, "path");
        return new ImageSource() {
            @Override
            void read(ScanReader reader, ScanReader.PageConsumer consumer) throws IOException {
                reader.read(path, consumer);
            }
        };
    }

    /**
     * A file from a data stream, for example from cloud storage or a web upload. While its pages are read, the temp
     * directory holds a copy that only the owner can read. On Windows, the copy has the access rights of that
     * directory.
     *
     * @param name appears in error messages
     * @param content opens a new stream. Each archive call uses it once, when it reaches this source, and closes the
     *        stream.
     */
    public static ImageSource of(String name, Callable<InputStream> content) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(content, "content");
        return new ImageSource() {
            @Override
            void read(ScanReader reader, ScanReader.PageConsumer consumer) throws IOException {
                reader.read(name, content, consumer);
            }
        };
    }
}
