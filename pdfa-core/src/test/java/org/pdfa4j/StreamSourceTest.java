// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.LockSupport;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StreamSourceTest {

    private static final boolean POSIX = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");

    @TempDir
    Path dir;

    private Set<Path> before;

    @BeforeEach
    void listTempFiles() throws IOException {
        before = PdfaArchiverTest.tempFiles();
    }

    @AfterEach
    void leavesNoTempFileBehind() throws IOException {
        assertEquals(before, PdfaArchiverTest.tempFiles());
    }

    @Test
    void givesTheSamePagesAsALocalFile() throws Exception {
        var path = TiffFixtures.write(dir.resolve("scan.tif"), ByteOrder.BIG_ENDIAN, 100, 200, 300);
        var local = archive(Limits.defaults(), ImageSource.of(path));
        var streamed = archive(Limits.defaults(), ImageSource.of("scan.tif", () -> Files.newInputStream(path)));
        assertEquals(local.actions(), streamed.actions());
        var expected = pictures(local);
        var actual = pictures(streamed);
        assertEquals(3, actual.size());
        for (int i = 0; i < 3; i++) {
            assertArrayEquals(expected.get(i), actual.get(i), "page " + (i + 1));
        }
    }

    @Test
    void opensOneStreamAtATimeAndKeepsOnePrivateCopy() throws Exception {
        var events = new ArrayList<String>();
        var request = ArchiveRequest.builder().addPages(recorded("a", events)).addPages(recorded("b", events)).build();
        var archiver = PdfaArchiver.builder().validator(PdfaValidator.none()).ocrEngine((page, dpi) -> {
            events.add("page");
            var copy = newTempFiles();
            assertEquals(1, copy.size());
            if (POSIX) {
                assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(copy.get(0))));
            }
            return List.of();
        }).build();
        var once = List.of("open a", "close a", "page", "open b", "close b", "page");
        archiver.archive(request);
        assertEquals(once, events);
        events.clear();
        archiver.archive(request); // a request can be used again
        assertEquals(once, events);
    }

    private ImageSource recorded(String name, List<String> events) {
        return ImageSource.of(name, () -> {
            events.add("open " + name);
            for (var file : newTempFiles()) {
                assertEquals(0, Files.size(file), "the previous scan is still there");
            }
            return new ByteArrayInputStream(png()) {
                @Override
                public void close() {
                    events.add("close " + name);
                }
            };
        });
    }

    @Test
    void deletesTheCopyWhenALaterStepFails() {
        var failure = new IOException("OCR failed");
        var archiver = PdfaArchiver.builder().validator(PdfaValidator.none()).ocrEngine((page, dpi) -> {
            throw failure;
        }).build();
        var request = ArchiveRequest.builder().addPages(ImageSource.of("a.png", () -> new ByteArrayInputStream(png())));
        assertSame(failure, assertThrows(IOException.class, () -> archiver.archive(request.build())));
    }

    @Test
    void aMissingCopyHidesNoErrorAndLosesNoPdf() throws Exception {
        assumeTrue(POSIX, "Windows does not delete open files");
        var source = ImageSource.of("a.png", () -> new ByteArrayInputStream(png()));
        var request = ArchiveRequest.builder().addPages(source).build();
        var builder = PdfaArchiver.builder().validator(PdfaValidator.none());
        builder.ocrEngine((page, dpi) -> {
            deleteCopy();
            return List.of();
        }).build().archive(request);
        var failure = new IOException("OCR failed");
        var archiver = builder.ocrEngine((page, dpi) -> {
            deleteCopy();
            throw failure;
        }).build();
        assertSame(failure, assertThrows(IOException.class, () -> archiver.archive(request)));
        var offline = new IOException("connection reset");
        assertIoError(offline, () -> {
            deleteCopy();
            throw offline;
        });
    }

    /** A new file would not be private. */
    @Test
    void neverCreatesTheCopyAgain() {
        assertThrows(NoSuchFileException.class, () -> archive(Limits.defaults(), ImageSource.of("a.png", () -> {
            deleteCopy();
            return new ByteArrayInputStream(png());
        })));
    }

    private void deleteCopy() throws IOException {
        for (var file : newTempFiles()) {
            Files.delete(file);
        }
    }

    @Test
    void stopsCopyingAtTheLimit() {
        var stream = new Endless(0);
        var e = assertTimeoutPreemptively(Duration.ofSeconds(30), () -> assertThrows(LimitExceededException.class,
                () -> archive(limits(100_000, Duration.ofMinutes(1)), ImageSource.of("huge.tif", () -> stream))));
        assertTrue(e.getMessage().contains("huge.tif") && e.getMessage().contains("100000"), e.getMessage());
        assertTrue(stream.bytes < 200_000, stream.bytes + " bytes were read");
        assertTrue(stream.closed);
    }

    @Test
    void theLimitIsTheLargestAllowedSizeAndOnlyForStreams() throws Exception {
        var png = png();
        var source = ImageSource.of("a.png", () -> new ByteArrayInputStream(png));
        archive(limits(png.length, Duration.ofMinutes(1)), source);
        var tooSmall = limits(png.length - 1, Duration.ofMinutes(1));
        assertThrows(LimitExceededException.class, () -> archive(tooSmall, source));
        archive(tooSmall, ImageSource.of(Files.write(dir.resolve("a.png"), png)));
        assertEquals(2_000_000_000L, Limits.defaults().maxStreamBytes());
    }

    @Test
    void theTimeoutStopsASlowStream() {
        var stream = new Endless(10);
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThrows(LimitExceededException.class,
                () -> archive(limits(Long.MAX_VALUE, Duration.ofMillis(200)), ImageSource.of("slow", () -> stream))));
        assertTrue(stream.closed);
    }

    @Test
    void opensNoStreamAfterTheTimeout() {
        var opened = new ArrayList<String>();
        assertThrows(LimitExceededException.class,
                () -> archive(limits(1_000_000, Duration.ZERO), recorded("late", opened)));
        assertEquals(List.of(), opened);
    }

    @Test
    void anErrorOfTheStreamIsNotABadPicture() {
        for (var failure : List.of(new IOException("connection reset"), new IllegalStateException("cloud is down"))) {
            assertIoError(failure, () -> {
                throw failure;
            });
            var stream = new Endless(0) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (bytes > 0) {
                        if (failure instanceof IOException io) {
                            throw io;
                        }
                        throw (RuntimeException) failure;
                    }
                    return super.read(b, off, len);
                }
            };
            assertIoError(failure, () -> stream);
            assertTrue(stream.closed);
        }
        var failure = new IllegalStateException("cloud is down");
        assertIoError(failure, () -> new ByteArrayInputStream(png()) {
            @Override
            public void close() {
                throw failure;
            }
        });
    }

    private void assertIoError(Exception failure, Callable<InputStream> content) {
        var e = assertThrows(IOException.class, () -> archive(Limits.defaults(), ImageSource.of("scan.tif", content)));
        assertTrue(e.getMessage().contains("scan.tif"), e.getMessage());
        assertSame(failure, e.getCause());
    }

    @Test
    void keepsTheThreadInterrupted() {
        var failure = new InterruptedException();
        assertIoError(failure, () -> {
            throw failure;
        });
        assertTrue(Thread.interrupted());
    }

    @Test
    void refusesNull() {
        var e = assertThrows(IOException.class,
                () -> archive(Limits.defaults(), ImageSource.of("scan.tif", () -> null)));
        assertEquals("The data stream is null: scan.tif", e.getMessage());
        assertThrows(NullPointerException.class, () -> ImageSource.of(null, InputStream::nullInputStream));
        assertThrows(NullPointerException.class, () -> ImageSource.of("scan.tif", null));
        assertThrows(NullPointerException.class, () -> ImageSource.of(null));
    }

    @Test
    void anEmptyStreamGivesTheErrorOfAnEmptyFile() throws Exception {
        var path = Files.createFile(dir.resolve("empty.tif"));
        var local = assertThrows(UnsupportedInputException.class,
                () -> archive(Limits.defaults(), ImageSource.of(path)));
        var streamed = assertThrows(UnsupportedInputException.class,
                () -> archive(Limits.defaults(), ImageSource.of("empty.tif", InputStream::nullInputStream)));
        assertEquals(local.getMessage(), streamed.getMessage());
    }

    @Test
    void errorsUseTheGivenName() {
        var source = ImageSource.of("bucket/a.png", () -> new ByteArrayInputStream(png()));
        var limit = assertThrows(LimitExceededException.class,
                () -> archive(new Limits(1, 99, Duration.ofMinutes(1), 1_000_000), source));
        assertEquals("bucket/a.png page 1 has 100 pixels, limit is 99", limit.getMessage());
        var cut = ImageSource.of("bucket/cut.png", () -> new ByteArrayInputStream(png(), 0, 40));
        var bad = assertThrows(UnsupportedInputException.class, () -> archive(Limits.defaults(), cut));
        assertEquals("Not a readable image: bucket/cut.png page 1", bad.getMessage());
    }

    /** Never ends. Gives 1000 bytes per read, after a pause. */
    private static class Endless extends InputStream {
        private final int pauseMillis;
        long bytes;
        boolean closed;

        Endless(int pauseMillis) {
            this.pauseMillis = pauseMillis;
        }

        @Override
        public int read() {
            throw new AssertionError("reading single bytes is slow");
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            LockSupport.parkNanos(pauseMillis * 1_000_000L);
            int n = Math.min(len, 1000);
            bytes += n;
            return n;
        }

        @Override
        public void close() {
            assertFalse(closed);
            closed = true;
        }
    }

    private static Limits limits(long maxStreamBytes, Duration timeout) {
        return new Limits(10, 1_000_000, timeout, maxStreamBytes);
    }

    private static ArchiveResult archive(Limits limits, ImageSource source) throws IOException {
        return PdfaArchiver.builder().validator(PdfaValidator.none()).limits(limits).build()
                .archive(ArchiveRequest.builder().addPages(source).build());
    }

    private static byte[] png() throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    /** The size of each page and the stored bytes of its picture. */
    private static List<byte[]> pictures(ArchiveResult result) throws IOException {
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        var pictures = new ArrayList<byte[]>();
        try (var doc = Loader.loadPDF(out.toByteArray())) {
            for (var page : doc.getPages()) {
                var picture = new ByteArrayOutputStream();
                picture.writeBytes(page.getMediaBox().toString().getBytes());
                for (var name : page.getResources().getXObjectNames()) {
                    var image = (PDImageXObject) page.getResources().getXObject(name);
                    try (var raw = image.getCOSObject().createRawInputStream()) {
                        raw.transferTo(picture);
                    }
                }
                pictures.add(picture.toByteArray());
            }
        }
        return pictures;
    }

    private List<Path> newTempFiles() throws IOException {
        return PdfaArchiverTest.tempFiles().stream().filter(file -> !before.contains(file)).toList();
    }
}
