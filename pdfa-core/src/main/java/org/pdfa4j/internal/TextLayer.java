// SPDX-License-Identifier: Apache-2.0
package org.pdfa4j.internal;

import java.io.IOException;
import java.util.List;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.pdfa4j.OcrWord;

/** Writes invisible text over the words of a page. One instance serves one document. */
public final class TextLayer {

    private static final String FONT = "NotoSans-Regular.ttf";
    // Share of the box height between the baseline and the bottom of the box (room for descenders).
    private static final float DESCENT = 0.2f;

    private final PDDocument document;
    private PDType0Font font;

    public TextLayer(PDDocument document) {
        this.document = document;
    }

    public void write(PDPageContentStream content, List<OcrWord> words, float pageHeight, int dpi)
            throws IOException {
        float scale = 72f / dpi;
        for (var word : words) {
            if (word.text().isBlank() || word.width() <= 0 || word.height() <= 0) {
                continue;
            }
            var f = font();
            float size = word.height() * scale;
            float natural = f.getStringWidth(word.text()) / 1000f * size;
            if (natural <= 0) {
                continue;
            }
            float baseline = pageHeight - (word.y() + word.height()) * scale + DESCENT * size;
            content.beginText();
            content.setRenderingMode(RenderingMode.NEITHER);
            content.setFont(f, size);
            content.setHorizontalScaling(100f * word.width() * scale / natural);
            content.setTextMatrix(Matrix.getTranslateInstance(word.x() * scale, baseline));
            content.showText(word.text());
            content.endText();
        }
    }

    private PDType0Font font() throws IOException {
        if (font == null) {
            try (var in = TextLayer.class.getResourceAsStream(FONT)) {
                if (in == null) {
                    throw new IOException("The font " + FONT + " is missing from the library");
                }
                font = PDType0Font.load(document, in);
            }
        }
        return font;
    }
}
