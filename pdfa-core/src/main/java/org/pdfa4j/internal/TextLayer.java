// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 thomashartm, olliejp
package org.pdfa4j.internal;

import java.awt.Rectangle;
import java.io.IOException;
import java.util.List;
import java.util.function.Consumer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode;
import org.apache.pdfbox.util.Matrix;
import org.pdfa4j.OcrWord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes invisible text over the words of a page. One instance serves one document. */
public final class TextLayer {

    private static final Logger LOG = LoggerFactory.getLogger(TextLayer.class);
    private static final String FONT = "NotoSans-Regular.ttf";
    // Share of the box height between the baseline and the bottom of the box (room for descenders).
    private static final float DESCENT = 0.2f;

    private final PDDocument document;
    private final Consumer<String> changes;
    private PDType0Font font;

    /** @param changes gets a note for every word that is left out */
    public TextLayer(PDDocument document, Consumer<String> changes) {
        this.document = document;
        this.changes = changes;
    }

    public void write(PDPageContentStream content, int pageNumber, List<OcrWord> words, int pixelWidth,
            int pixelHeight, int dpi)
            throws IOException {
        float scale = 72f / dpi;
        float pageHeight = pixelHeight * scale;
        var page = new Rectangle(0, 0, pixelWidth, pixelHeight);
        int skipped = 0;
        for (var ocr : words) {
            // Cut the box to the page: a huge box would break the PDF limits for numbers.
            var box = page.intersection(new Rectangle(ocr.x(), ocr.y(), ocr.width(), ocr.height()));
            var word = new OcrWord(ocr.text(), box.x, box.y, box.width, box.height);
            if (word.text().isBlank()) {
                continue;
            }
            if (box.isEmpty()) {
                changes.accept("a word is missing from the searchable text, because it is outside the page: " + word.text());
                continue;
            }
            float size = word.height() * scale;
            float natural = width(word.text()) / 1000f * size;
            if (natural <= 0) {
                skipped++;
                changes.accept("a word is missing from the searchable text, because of its characters: " + word.text());
                continue;
            }
            float baseline = pageHeight - (word.y() + word.height()) * scale + DESCENT * size;
            content.beginText();
            content.setRenderingMode(RenderingMode.NEITHER);
            content.setFont(font(), size);
            content.setHorizontalScaling(100f * word.width() * scale / natural);
            content.setTextMatrix(Matrix.getTranslateInstance(word.x() * scale, baseline));
            // The trailing space keeps close words apart in extracted text. It is not part of the width.
            content.showText(word.text() + " ");
            content.endText();
        }
        if (skipped > 0) {
            // The log has no words: scans hold personal data.
            LOG.warn("Skipped {} words with characters that cannot be written on page {}", skipped, pageNumber);
        }
    }

    /** Width in thousandths of the font size; 0 if the text cannot be written. */
    private float width(String text) throws IOException {
        // The font has glyphs for these, but they break PDF/A rules or extract as line breaks.
        if (text.chars().anyMatch(c -> c == 0xFEFF || Character.isISOControl(c))) {
            return 0;
        }
        try {
            return font().getStringWidth(text);
        } catch (IllegalArgumentException e) {
            return 0; // the font lacks a character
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
