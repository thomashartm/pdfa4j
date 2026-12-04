// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pdfa4j.ImageSource;
import org.pdfa4j.Limits;
import org.pdfa4j.UnsupportedInputException;

/** What the reader refuses before it decodes anything. */
class ScanReaderFormatTest {

    @TempDir
    Path dir;

    @Test
    void refusesEverythingButTiffJpegAndPng() throws IOException {
        for (var format : List.of("bmp", "gif")) {
            var path = dir.resolve("scan." + format);
            ImageIO.write(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), format, path.toFile());
            assertRefused(path, "Not a TIFF, JPEG or PNG");
        }
    }

    @Test
    void refusesABmpThatHoldsAPng() throws IOException {
        var png = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "png", png);
        // file header (14 bytes), then an info header (40 bytes) with compression 5, which means PNG
        var bmp = ByteBuffer.allocate(54 + png.size()).order(ByteOrder.LITTLE_ENDIAN);
        bmp.put((byte) 'B').put((byte) 'M').putInt(54 + png.size()).putInt(0).putInt(54);
        bmp.putInt(40).putInt(40).putInt(30).putShort((short) 1).putShort((short) 24).putInt(5).putInt(png.size());
        bmp.position(54).put(png.toByteArray());
        assertRefused(Files.write(dir.resolve("png.bmp"), bmp.array()), "Not a TIFF, JPEG or PNG");
    }

    private static void assertRefused(Path path, String reason) {
        var reader = new ScanReader(Limits.defaults());
        var e = assertThrows(UnsupportedInputException.class,
                () -> reader.read(ImageSource.of(path), (image, dpi) -> { }), path.toString());
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }
}
