// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.verapdf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.pdfa4j.ArchiveRequest;
import org.pdfa4j.ArchiveResult;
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
    @EnumSource(Conformance.class)
    void bothLevelsPass(Conformance level) throws Exception {
        assertTrue(archive(BufferedImage.TYPE_INT_RGB, level, null).validation().compliant());
    }

    @ParameterizedTest
    @EnumSource(Conformance.class)
    void awkwardTitlesStayCompliant(Conformance level) throws Exception {
        for (var title : new String[] {"Rechnung & Müller <1>", "Rechnung \uD83D\uDE00", "Zeile 1\nZeile 2"}) {
            var result = archive(BufferedImage.TYPE_INT_RGB, level, title);
            assertTrue(result.validation().compliant(), title + ": " + result.validation().failedRules());
        }
    }

    @Test
    void oneArchiverServesManyThreads() throws Exception {
        Path scan = dir.resolve("shared.png");
        ImageIO.write(new BufferedImage(30, 30, BufferedImage.TYPE_INT_RGB), "png", scan.toFile());
        var archiver = PdfaArchiver.builder().validator(new VeraPdfValidator()).build();
        var request = ArchiveRequest.builder().addPages(ImageSource.of(scan)).build();
        var pool = Executors.newFixedThreadPool(8);
        try {
            var results = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> archiver.archive(request).validation().compliant()));
            }
            for (var result : results) {
                assertTrue(result.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void requestWithoutMetadataStaysCompliant() throws Exception {
        Path scan = dir.resolve("plain.png");
        ImageIO.write(new BufferedImage(30, 30, BufferedImage.TYPE_INT_RGB), "png", scan.toFile());
        var result = PdfaArchiver.builder().validator(new VeraPdfValidator()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(scan)).build());
        assertTrue(result.validation().compliant(), result.validation().failedRules().toString());
    }

    private ArchiveResult archive(int imageType, Conformance level, String title) throws Exception {
        Path scan = dir.resolve("scan.png");
        ImageIO.write(new BufferedImage(300, 600, imageType), "png", scan.toFile());
        return PdfaArchiver.builder().conformance(level).validator(new VeraPdfValidator()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(scan))
                        .metadata(DocumentMetadata.builder().title(title).build()).build());
    }
}
