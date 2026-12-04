// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.metadata.IIOMetadataNode;

/** Builds TIFF files for tests. */
public final class TiffFixtures {

    private TiffFixtures() {}

    /** Writes one RGB page per width, 50 pixels high. */
    public static Path write(Path path, ByteOrder order, int... widths) throws IOException {
        var writer = ImageIO.getImageWritersByFormatName("tiff").next();
        try (var out = ImageIO.createImageOutputStream(path.toFile())) {
            writer.setOutput(out);
            var streamMetadata = writer.getDefaultStreamMetadata(null);
            var root = new IIOMetadataNode(streamMetadata.getNativeMetadataFormatName());
            var byteOrder = new IIOMetadataNode("ByteOrder");
            byteOrder.setAttribute("value", order.toString());
            root.appendChild(byteOrder);
            streamMetadata.setFromTree(streamMetadata.getNativeMetadataFormatName(), root);
            for (int i = 0; i < widths.length; i++) {
                var image = new IIOImage(new BufferedImage(widths[i], 50, BufferedImage.TYPE_INT_RGB), null, null);
                if (i == 0) {
                    writer.prepareWriteSequence(streamMetadata);
                }
                writer.writeToSequence(image, null);
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return path;
    }

    /** Makes the first page point back to itself, so the page list never ends. */
    public static void loop(Path path) throws IOException {
        var bytes = Files.readAllBytes(path);
        var buffer = wrap(bytes);
        buffer.putInt(firstNextPointer(buffer), buffer.getInt(4));
        Files.write(path, bytes);
    }

    public static ByteBuffer wrap(byte[] tiff) {
        return ByteBuffer.wrap(tiff).order(tiff[0] == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    }

    /** Offset of the next-IFD pointer of the first page of a TIFF. */
    public static int firstNextPointer(ByteBuffer tiff) {
        int ifd = tiff.getInt(4);
        return ifd + 2 + 12 * tiff.getShort(ifd);
    }
}
