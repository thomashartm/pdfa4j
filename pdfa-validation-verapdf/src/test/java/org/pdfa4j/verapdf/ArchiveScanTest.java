// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pdfa4j.ArchiveRequest;
import org.pdfa4j.Conformance;
import org.pdfa4j.DocumentMetadata;
import org.pdfa4j.ImageSource;
import org.pdfa4j.PdfaArchiver;

class ArchiveScanTest {

    @TempDir
    Path dir;

    @ParameterizedTest
    @ValueSource(ints = {BufferedImage.TYPE_BYTE_BINARY, BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_INT_RGB})
    void scanBecomesCompliantPdfA3u(int imageType) throws Exception {
        var result = archive(imageType, Conformance.PDFA_3U, "Rechnung & Müller");
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
    }

    @ParameterizedTest
    @CsvSource({"PDFA_3U", "PDFA_3B"})
    void bothLevelsPass(Conformance level) throws Exception {
        assertTrue(archive(BufferedImage.TYPE_INT_RGB, level, null).validation().compliant());
    }

    @ParameterizedTest
    @ValueSource(strings = {"Rechnung & Müller <1>", "Rechnung 😀", "Zeile 1\nZeile 2"})
    void awkwardTitlesStayCompliant(String title) throws Exception {
        var result = archive(BufferedImage.TYPE_INT_RGB, Conformance.PDFA_3U, title);
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
    }

    @org.junit.jupiter.api.Test
    void requestWithoutMetadataStaysCompliant() throws Exception {
        Path scan = dir.resolve("plain.png");
        ImageIO.write(new BufferedImage(30, 30, BufferedImage.TYPE_INT_RGB), "png", scan.toFile());
        var result = PdfaArchiver.builder().validator(new VeraPdfValidator()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(scan)).build());
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
    }

    private org.pdfa4j.ArchiveResult archive(int imageType, Conformance level, String title) throws Exception {
        Path scan = dir.resolve("scan.png");
        ImageIO.write(new BufferedImage(300, 600, imageType), "png", scan.toFile());
        return PdfaArchiver.builder().conformance(level).validator(new VeraPdfValidator()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(scan))
                        .metadata(DocumentMetadata.builder().title(title).build()).build());
    }
}
