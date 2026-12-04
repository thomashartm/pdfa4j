// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Color;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The linear RGB profile turns the stored colour (128, 40, 10) into (188, 110, 56). */
class ColourProfileTest {

    private static final int STORED = new Color(128, 40, 10).getRGB();
    private static final int CONVERTED = new Color(188, 110, 56).getRGB();
    private static final byte[] PROFILE = ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData();

    @TempDir
    Path dir;

    @Test
    void appliesTheProfileOfATiff() throws IOException {
        for (int type : new int[] {BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB}) {
            assertColour(CONVERTED, TiffFixtures.tagged(dir.resolve("a.tif"), filled(type), 300, 300, 1, PROFILE));
        }
    }

    @Test
    void appliesTheProfileOfAPng() throws IOException {
        for (int type : new int[] {BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB}) {
            assertColour(CONVERTED, png(filled(type), PROFILE));
        }
        var palette = new IndexColorModel(8, 1, new int[] {STORED}, 0, false, -1, 0);
        assertColour(CONVERTED, png(new BufferedImage(40, 40, BufferedImage.TYPE_BYTE_INDEXED, palette), PROFILE));
    }

    @Test
    void blackAndWhiteStaysBlackAndWhite() throws IOException {
        var palette = new IndexColorModel(1, 2, new int[] {0, 0xFFFFFF}, 0, false, -1, 0);
        var path = png(new BufferedImage(40, 40, BufferedImage.TYPE_BYTE_BINARY, palette), PROFILE);
        try (var doc = Loader.loadPDF(archive(path))) {
            var resources = doc.getPage(0).getResources();
            var picture = resources.getXObject(resources.getXObjectNames().iterator().next());
            assertEquals(COSName.CCITTFAX_DECODE, picture.getCOSObject().getFilters());
        }
    }

    @Test
    void ignoresADamagedOrHugeProfile() throws IOException {
        assertColour(STORED, png(filled(BufferedImage.TYPE_INT_RGB), new byte[500]));
        assertColour(STORED, png(filled(BufferedImage.TYPE_INT_RGB), Arrays.copyOf(PROFILE, 100_000_000)));
    }

    private static BufferedImage filled(int type) {
        var image = new BufferedImage(40, 40, type);
        for (int i = 0; i < 1600; i++) {
            image.setRGB(i % 40, i / 40, STORED);
        }
        return image;
    }

    private Path png(BufferedImage image, byte[] profile) throws IOException {
        var packed = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(packed)) {
            out.write(profile);
        }
        var path = dir.resolve("a.png");
        var writer = ImageIO.getImageWritersByFormatName("png").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var metadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null);
            var chunk = new IIOMetadataNode("iCCP");
            chunk.setAttribute("profileName", "test");
            chunk.setAttribute("compressionMethod", "deflate");
            chunk.setUserObject(packed.toByteArray());
            var root = new IIOMetadataNode("javax_imageio_png_1.0");
            root.appendChild(chunk);
            metadata.mergeTree("javax_imageio_png_1.0", root);
            writer.write(new IIOImage(image, null, metadata));
        } finally {
            writer.dispose();
        }
        return path;
    }

    private static byte[] archive(Path path) throws IOException {
        var out = new ByteArrayOutputStream();
        PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build()).writeTo(out);
        return out.toByteArray();
    }

    private static void assertColour(int expected, Path path) throws IOException {
        try (var doc = Loader.loadPDF(archive(path))) {
            var actual = new Color(new PDFRenderer(doc).renderImageWithDPI(0, 300).getRGB(20, 20));
            var wanted = new Color(expected);
            assertEquals(wanted.getRed(), actual.getRed(), 3, path + " " + actual);
            assertEquals(wanted.getGreen(), actual.getGreen(), 3, path + " " + actual);
            assertEquals(wanted.getBlue(), actual.getBlue(), 3, path + " " + actual);
        }
    }
}
