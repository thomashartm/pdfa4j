// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Every change to a page must be in the list, and nothing else. */
class ArchiveActionsTest {

    private static final String DPI = "the file gives no usable resolution, so 300 dpi was assumed";
    private static final String STRETCHED = "the picture was stretched, because the file has different resolutions for width and height";
    private static final String WHITE = "transparent parts were put on white";
    private static final String SRGB = "the colours were converted to sRGB";
    private static final String JPEG = "the picture was stored as a JPEG, which can change fine details";
    private static final byte[] PROFILE = ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData();

    @TempDir
    Path dir;

    @Test
    void anUnchangedPageGivesNoEntry() throws IOException {
        assertEquals(List.of(), actions(null, tiff("bw.tif", BufferedImage.TYPE_BYTE_BINARY, 300, 300, 1, null)));
    }

    @Test
    void namesThePageOfEveryChange() throws IOException {
        var bw = tiff("bw.tif", BufferedImage.TYPE_BYTE_BINARY, 300, 300, 1, null);
        var fax = tiff("fax.tif", BufferedImage.TYPE_BYTE_BINARY, 200, 100, 1, null);
        var grey = tiff("grey.tif", BufferedImage.TYPE_BYTE_GRAY, 300, 300, 1, null);
        assertEquals(List.of("Page 2: " + STRETCHED, "Page 4: " + JPEG), actions(null, bw, fax, bw, grey));
    }

    @Test
    void saysHowThePictureWasTurned() throws IOException {
        var turns = List.of("mirrored", "rotated", "mirrored", "rotated and mirrored", "rotated",
                "rotated and mirrored", "rotated");
        for (int orientation = 2; orientation <= 8; orientation++) {
            var path = tiff("o.tif", BufferedImage.TYPE_BYTE_BINARY, 300, 300, orientation, null);
            assertEquals(List.of("Page 1: the picture was " + turns.get(orientation - 2) + ", as the file asks for"),
                    actions(null, path));
        }
    }

    @Test
    void listsTransparencyOnlyWhenThereIsSome() throws IOException {
        var image = new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB);
        var path = dir.resolve("a.png");
        ImageIO.write(image, "png", path.toFile());
        assertEquals(List.of("Page 1: " + WHITE, "Page 1: " + DPI, "Page 1: " + JPEG), actions(null, path));
        for (int i = 0; i < 1600; i++) {
            image.setRGB(i % 40, i / 40, 0xFF102030);
        }
        ImageIO.write(image, "png", path.toFile());
        assertEquals(List.of("Page 1: " + DPI, "Page 1: " + JPEG), actions(null, path));
    }

    @Test
    void listsConvertedColours() throws IOException {
        var tiff = tiff("icc.tif", BufferedImage.TYPE_INT_RGB, 300, 300, 1, PROFILE);
        assertEquals(List.of("Page 1: " + SRGB, "Page 1: " + JPEG), actions(null, tiff));

        var plain = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 40, BufferedImage.TYPE_INT_RGB), "jpg", plain);
        var path = Files.write(dir.resolve("icc.jpg"), TiffFixtures.withProfile(plain.toByteArray(), PROFILE));
        assertEquals(List.of("Page 1: " + SRGB, "Page 1: " + DPI, "Page 1: " + JPEG), actions(null, path));
    }

    @Test
    void listsConvertedColoursOfAJpegStoredAsRgb() throws IOException {
        var plain = new ByteArrayOutputStream();
        var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (var out = ImageIO.createImageOutputStream(plain)) {
            writer.setOutput(out);
            // A raster is stored as it is. Without a JFIF marker, the Adobe marker below says that it is RGB.
            writer.write(null, new IIOImage(Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, 40, 40, 3, null),
                    null, null), null);
        } finally {
            writer.dispose();
        }
        var adobe = HexFormat.of().parseHex("ffd8ffee000e41646f626500640000000000");
        var rgb = ByteBuffer.allocate(plain.size() + 16).put(adobe).put(plain.toByteArray(), 2, plain.size() - 2).array();
        var path = Files.write(dir.resolve("rgb.jpg"), TiffFixtures.withProfile(rgb, PROFILE));
        assertEquals(List.of("Page 1: " + SRGB, "Page 1: " + DPI, "Page 1: " + JPEG), actions(null, path));
    }

    @Test
    void listsWordsThatWereLeftOut() throws IOException {
        var bw = tiff("bw.tif", BufferedImage.TYPE_BYTE_BINARY, 300, 300, 1, null);
        OcrEngine engine = (page, dpi) -> List.of(new OcrWord("Total", 0, 0, 30, 10),
                new OcrWord("請求書", 0, 10, 30, 10), new OcrWord("Ende", 500, 0, 30, 10));
        assertEquals(List.of(
                "Page 1: a word is missing from the searchable text, because of its characters: 請求書",
                "Page 1: a word is missing from the searchable text, because it is outside the page: Ende"),
                actions(engine, bw));
    }

    private Path tiff(String name, int type, int xDpi, int yDpi, int orientation, byte[] profile) throws IOException {
        return TiffFixtures.tagged(dir.resolve(name), new BufferedImage(40, 40, type), xDpi, yDpi, orientation, profile);
    }

    private static List<String> actions(OcrEngine engine, Path... paths) throws IOException {
        var archiver = PdfaArchiver.builder().validator(PdfaValidator.none());
        if (engine != null) {
            archiver.ocrEngine(engine);
        }
        var request = ArchiveRequest.builder();
        for (var path : paths) {
            request.addPages(ImageSource.of(path));
        }
        return archiver.build().archive(request.build()).actions();
    }
}
