// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PdfaArchiverTest {

    @TempDir
    Path dir;

    @Test
    void requiresAnExplicitValidator() {
        assertThrows(IllegalStateException.class, () -> PdfaArchiver.builder().build());
    }

    @Test
    void rejectsRequestWithoutPages() {
        assertThrows(IllegalStateException.class, () -> ArchiveRequest.builder().build());
    }

    @Test
    void pageSizeFollowsDpi() throws Exception {
        var pdf = archive(png("a.png", new BufferedImage(300, 600, BufferedImage.TYPE_INT_RGB)));
        try (var doc = Loader.loadPDF(pdf)) {
            assertEquals(72f, doc.getPage(0).getMediaBox().getWidth(), 0.01f);
            assertEquals(144f, doc.getPage(0).getMediaBox().getHeight(), 0.01f);
        }
    }

    @Test
    void returnsTheValidatorsReportWithoutActions() throws Exception {
        var path = png("a.png", new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB));
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
        assertEquals(ValidationReport.Status.NOT_CHECKED, result.validation().status());
        assertEquals(List.of(), result.actions());
        assertThrows(UnsupportedOperationException.class, () -> result.actions().add("x"));
    }

    @Test
    void rejectsPagesTooLargeForJpeg() throws Exception {
        var path = png("wide.png", new BufferedImage(65_501, 1, BufferedImage.TYPE_BYTE_GRAY));
        assertThrows(UnsupportedInputException.class, () -> archive(path));
    }

    @Test
    void keepsTheColoursOfEveryImageType() throws Exception {
        var ink = new Color(200, 30, 30);
        check(binary(0xFF000000, 0xFFFFFFFF));
        // an inverted palette: index 0 is white, so a raw bit copy would come out inverted
        check(binary(0xFFFFFFFF, 0xFF000000));
        check(binary(0xFF000000, 0xFFFFFFFF));
        check(binary(0xFFFFFFFF, 0xFFFFFF00));
        check(two(BufferedImage.TYPE_BYTE_GRAY, Color.BLACK, Color.WHITE));
        check(two(BufferedImage.TYPE_USHORT_GRAY, Color.BLACK, Color.WHITE));
        check(two(BufferedImage.TYPE_INT_RGB, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_3BYTE_BGR, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_BYTE_INDEXED, ink, Color.WHITE));
        check(two(BufferedImage.TYPE_INT_ARGB, ink, Color.WHITE));
    }

    private static BufferedImage binary(int leftRgb, int rightRgb) {
        // index 0 gets the left colour, index 1 the right colour, so the raw bits are 0 | 1
        var palette = new IndexColorModel(1, 2, new byte[] {(byte) (leftRgb >> 16), (byte) (rightRgb >> 16)},
                new byte[] {(byte) (leftRgb >> 8), (byte) (rightRgb >> 8)},
                new byte[] {(byte) leftRgb, (byte) rightRgb});
        var image = new BufferedImage(40, 40, BufferedImage.TYPE_BYTE_BINARY, palette);
        for (int x = 20; x < 40; x++) {
            for (int y = 0; y < 40; y++) {
                image.getRaster().setSample(x, y, 0, 1);
            }
        }
        return image;
    }

    private static BufferedImage two(int type, Color left, Color right) {
        var image = new BufferedImage(40, 40, type);
        var g = image.createGraphics();
        g.setColor(left);
        g.fillRect(0, 0, 20, 40);
        g.setColor(right);
        g.fillRect(20, 0, 20, 40);
        g.dispose();
        return image;
    }

    /** The rendered page must show the colours of the source image. */
    private void check(BufferedImage image) throws Exception {
        var pdf = archive(png("c.png", image));
        try (var doc = Loader.loadPDF(pdf)) {
            var rendered = new PDFRenderer(doc).renderImageWithDPI(0, 300);
            for (int x : new int[] {5, 35}) {
                var expected = new Color(image.getRGB(x, 20));
                var actual = new Color(rendered.getRGB(x, 20));
                assertTrue(close(expected, actual), "type " + image.getType() + " x " + x + ": " + actual
                        + " instead of " + expected);
            }
        }
    }

    private static boolean close(Color a, Color b) {
        return Math.abs(a.getRed() - b.getRed()) < 12 && Math.abs(a.getGreen() - b.getGreen()) < 12
                && Math.abs(a.getBlue() - b.getBlue()) < 12;
    }

    /** A PNG without a resolution is read as 300 dpi. */
    private Path png(String name, BufferedImage image) throws IOException {
        var path = dir.resolve(name);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private byte[] archive(Path path) throws IOException {
        var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
        var out = new ByteArrayOutputStream();
        result.writeTo(out);
        return out.toByteArray();
    }
}
