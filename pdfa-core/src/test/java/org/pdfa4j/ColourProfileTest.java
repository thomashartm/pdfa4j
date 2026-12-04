// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadataNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.internal.ScanReader;

/** The linear RGB profile turns the stored colour (128, 40, 10) into (188, 110, 56). */
class ColourProfileTest {

    private static final int STORED = new Color(128, 40, 10).getRGB();
    private static final int CONVERTED = new Color(188, 110, 56).getRGB();
    private static final byte[] PROFILE = ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData();
    private static final byte[] GREY_PROFILE = ICC_Profile.getInstance(ColorSpace.CS_GRAY).getData();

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

    /** A linear grey profile turns the stored grey 128 into 188. */
    @Test
    void appliesGreyProfilesAndKeepsThePageGrey() throws IOException {
        var files = greyFiles(GREY_PROFILE);
        for (int type : new int[] {DataBuffer.TYPE_BYTE, DataBuffer.TYPE_USHORT}) {
            var model = new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), true, false,
                    Transparency.TRANSLUCENT, type);
            var image = new BufferedImage(model, model.createCompatibleWritableRaster(256, 40), false, null);
            int scale = type == DataBuffer.TYPE_BYTE ? 1 : 257;
            for (int i = 0; i < 256 * 40; i++) {
                image.getRaster().setPixel(i % 256, i / 256, new int[] {128 * scale, 255 * scale});
            }
            files.add(Files.move(png(image, GREY_PROFILE), dir.resolve("alpha" + type + ".png")));
            files.add(TiffFixtures.tagged(dir.resolve("alpha" + type + ".tif"), image, 300, 300, 1, GREY_PROFILE));
        }
        for (var path : files) {
            var result = PdfaArchiver.builder().validator(PdfaValidator.none()).build()
                    .archive(ArchiveRequest.builder().addPages(ImageSource.of(path)).build());
            assertTrue(result.actions().contains("Page 1: the colours were converted to sRGB"), path.toString());
            var out = new ByteArrayOutputStream();
            result.writeTo(out);
            try (var doc = Loader.loadPDF(out.toByteArray())) {
                var resources = doc.getPage(0).getResources();
                var picture = (PDImageXObject) resources.getXObject(resources.getXObjectNames().iterator().next());
                assertEquals(PDDeviceGray.INSTANCE, picture.getColorSpace(), path.toString());
                assertEquals(188, picture.getImage().getRaster().getSample(128, 20, 0), 2, path.toString());
            }
        }
    }

    @Test
    void greyWithoutAProfileStaysExactlyTheSame() throws IOException {
        for (var path : greyFiles(null)) {
            new ScanReader(Limits.defaults()).read(ImageSource.of(path), (image, dpi) -> {
                var expected = ImageIO.read(path.toFile()).getRaster();
                assertArrayEquals(expected.getPixels(0, 0, 256, 40, (int[]) null),
                        image.getRaster().getPixels(0, 0, 256, 40, (int[]) null), path.toString());
            });
        }
    }

    /** 256 grey levels from left to right, as TIFF, PNG and JPEG. */
    private List<Path> greyFiles(byte[] profile) throws IOException {
        var files = new ArrayList<Path>();
        for (int type : new int[] {BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_USHORT_GRAY}) {
            var image = new BufferedImage(256, 40, type);
            for (int i = 0; i < 256 * 40; i++) {
                image.getRaster().setSample(i % 256, i / 256, 0, i % 256 * (type == BufferedImage.TYPE_BYTE_GRAY ? 1 : 257));
            }
            files.add(TiffFixtures.tagged(dir.resolve(type + ".tif"), image, 300, 300, 1, profile));
            files.add(Files.move(png(image, profile), dir.resolve(type + ".png")));
            if (type == BufferedImage.TYPE_BYTE_GRAY) {
                var jpeg = new ByteArrayOutputStream();
                ImageIO.write(image, "jpg", jpeg);
                files.add(Files.write(dir.resolve("grey.jpg"),
                        profile == null ? jpeg.toByteArray() : TiffFixtures.withProfile(jpeg.toByteArray(), profile)));
            }
        }
        return files;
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
        var path = dir.resolve("a.png");
        if (profile == null) {
            ImageIO.write(image, "png", path.toFile());
            return path;
        }
        var packed = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(packed)) {
            out.write(profile);
        }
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
