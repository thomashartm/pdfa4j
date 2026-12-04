// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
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
import javax.imageio.stream.FileImageOutputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.graphics.color.PDDeviceGray;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.internal.ScanReader;

/** The linear RGB profile turns the stored colour (128, 40, 10) into (188, 110, 56). */
class ColourProfileTest {

    private static final int STORED = new Color(128, 40, 10).getRGB();
    private static final int CONVERTED = new Color(188, 110, 56).getRGB();
    private static final byte[] PROFILE = ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData();
    private static final byte[] GREY_PROFILE = ICC_Profile.getInstance(ColorSpace.CS_GRAY).getData();

    /** One processing step, a matrix. A hostile file has many thousands, which nothing can stop. */
    private static final byte[] STEPS = TiffFixtures.withTag(PROFILE, "D2B0", ByteBuffer.allocate(84)
            .put("mpet".getBytes(StandardCharsets.ISO_8859_1)).putInt(0).putInt(0x30003).putInt(1).putInt(24).putInt(60)
            .put("matf".getBytes(StandardCharsets.ISO_8859_1)).putInt(0).putInt(0x30003)
            .putFloat(0.4f).putFloat(0).putFloat(0).putFloat(0).putFloat(0.4f).putFloat(0)
            .putFloat(0).putFloat(0).putFloat(0.4f));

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

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void neverAppliesAProfileWithProcessingSteps() throws IOException {
        var image = filled(BufferedImage.TYPE_INT_RGB);
        assertColour(STORED, png(image, STEPS));
        assertRefused(Files.write(dir.resolve("a.jpg"), TiffFixtures.withProfile(jpeg(image), STEPS)));
        assertRefused(TiffFixtures.tagged(dir.resolve("a.tif"), image, 300, 300, 1, STEPS));
    }

    /** The JDK copies every tag, so 80 tags that share 60 KB take 4.8 MB, and a 4 MB profile would take 320 MB. */
    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void neverAppliesAProfileWithOverlappingTags() throws IOException {
        var profile = TiffFixtures.withTag(PROFILE, "data", ByteBuffer.allocate(60_000));
        int first = 132 + 12 * ByteBuffer.wrap(profile).getInt(128);
        for (int i = 10; i < 90; i++) {
            profile = TiffFixtures.withTag(profile, "my" + i, ByteBuffer.allocate(4));
        }
        var table = ByteBuffer.wrap(profile);
        for (int entry = first; entry < first + 80 * 12; entry += 12) {
            table.putLong(entry + 4, table.getLong(first - 8)); // offset and length of "data"
        }
        var image = filled(BufferedImage.TYPE_INT_RGB);
        assertColour(STORED, png(image, profile));
        assertRefused(Files.write(dir.resolve("a.jpg"), TiffFixtures.withProfile(jpeg(image), profile)));
        assertRefused(TiffFixtures.tagged(dir.resolve("a.tif"), image, 300, 300, 1, profile));
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void refusesAHarmfulProfileOnTheSecondPage() throws IOException {
        var later = TiffFixtures.write(dir.resolve("later.tif"), ByteOrder.LITTLE_ENDIAN, 50);
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = new FileImageOutputStream(later.toFile())) {
            writer.setOutput(out);
            var space = new ICC_ColorSpace(ICC_Profile.getInstance(STEPS));
            var model = new ComponentColorModel(space, false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
            writer.writeInsert(-1, new IIOImage(new BufferedImage(model, model.createCompatibleWritableRaster(40, 40),
                    false, null), null, null), null);
        } finally {
            writer.dispose();
        }
        assertTrue(assertRefused(later).contains("page 2"));
    }

    /** A 3-input table with 255 steps per side takes 100 MB, with 15 outputs 500 MB; the file holds none of it. */
    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void refusesATableThatIsLargerThanTheProfile() throws IOException {
        var table = ByteBuffer.allocate(64).put("mft2\0\0\0\0\3\17\377".getBytes(StandardCharsets.ISO_8859_1));
        assertRefused(TiffFixtures.tagged(dir.resolve("a.tif"), filled(BufferedImage.TYPE_INT_RGB), 300, 300, 1,
                TiffFixtures.withTag(PROFILE, "A2B0", table)));
    }

    /** The JDK would apply the profile of the inner JPEG without any limit. */
    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void checksTheProfileOfAJpegInsideATiff() throws IOException {
        var image = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        image.createGraphics().drawImage(filled(BufferedImage.TYPE_INT_RGB), 0, 0, 200, 200, null);
        var path = dir.resolve("a.tif");
        var jpeg = TiffFixtures.withProfile(jpeg(image), STEPS);
        for (int compression : new int[] {6, 7}) {
            assertColour(CONVERTED, TiffFixtures.jpegTiff(path, compression, false,
                    TiffFixtures.withProfile(jpeg(image), PROFILE)));
            assertRefused(TiffFixtures.jpegTiff(path, compression, false, jpeg));
        }
        // Only the second tile has the profile.
        assertColour(STORED, TiffFixtures.jpegTiff(path, 7, true, jpeg(image), jpeg));
        // The profile header is split between the tables and the strip.
        assertColour(STORED, TiffFixtures.jpegTablesTiff(path, 7, Arrays.copyOf(jpeg, 12),
                Arrays.copyOfRange(jpeg, 12, jpeg.length)));
        // Without a width, the JDK opens the JPEG before the page starts.
        TiffFixtures.hideEntry(TiffFixtures.jpegTiff(path, 6, false, jpeg), 256);
        assertRefused(path);
    }

    /** Lab pixels are not RGB, whatever the PNG says. */
    @Test
    void ignoresAProfileForOtherColoursInAPng() throws IOException {
        var lab = PROFILE.clone();
        System.arraycopy("Lab ".getBytes(StandardCharsets.ISO_8859_1), 0, lab, 16, 4);
        assertColour(STORED, png(filled(BufferedImage.TYPE_INT_RGB), lab));
    }

    private static String assertRefused(Path path) {
        var e = assertThrows(UnsupportedInputException.class, () -> archive(path), path.toString());
        assertTrue(e.getMessage().contains("colour profile"), e.getMessage());
        return e.getMessage();
    }

    private static byte[] jpeg(BufferedImage image) throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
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
