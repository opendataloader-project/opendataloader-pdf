/*
 * Copyright 2025-2026 Hancom Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.opendataloader.pdf.issues;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.testsupport.TestSamples;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #958: text that the PDF draws more than one time at almost the same place is repeated in the output.
 *
 * <p>Some PDFs make text look bold: they draw each glyph of a heading again, a small distance away. In the PDF of
 * the issue, each glyph of the heading has four copies: at (x, y), at (x - 0.24, y - 0.24), at (x, y - 0.24), and
 * at (x - 0.24, y). The font size is 15.96 pt. The first glyph is one text object of its own. Then each text object
 * has two glyphs: the same glyph two times (the array moves back by the width of the glyph less 0.24 pt), or a glyph
 * and the next glyph. Thus no two text objects have the same text at the same place, and the step that removes the
 * same text drawn again does not find them. The expected output has the heading one time.
 *
 * <p>The samples and the outputs stay in {@code target/test-samples/}, in the folders whose names start with
 * {@code issue-958}.
 */
class Issue958OverprintedGlyphsTest {

    private static final float HEADING_SIZE = 15.96f;
    private static final float BODY_SIZE = 10;
    private static final float OFFSET = 0.24f;
    private static final float LEFT = 72;
    private static final float HEADING_BASELINE = 700;
    private static final float BODY_BASELINE = 670;
    private static final float LINE_DISTANCE = 14;
    private static final String HEADING = "Annual Summary";
    private static final String[] BODY = {"The figures below are for the full year, from the first day of",
        "the year to the last day. Each table gives the totals in its last row."};
    private static final String SYMPTOM = "the overprinted glyphs are repeated in the text";
    private static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

    /** The glyphs of the heading have four copies each, in text objects of two glyphs, as in the PDF of the issue. */
    @Test
    void headingDrawnFourTimesInPairsOfGlyphsIsOutputOnce() throws IOException {
        String text = convert("four-copies", content -> {
            drawFourCopiesInPairsOfGlyphs(content, HEADING, LEFT, HEADING_BASELINE);
            drawBody(content);
        });

        assertHeadingOnce(text);
    }

    /** The heading is drawn one time as one text object, and again 0.24 pt away as one text object for each word. */
    @Test
    void headingDrawnTwiceInOtherGroupsIsOutputOnce() throws IOException {
        String text = convert("two-copies", content -> {
            drawText(content, HEADING, LEFT, HEADING_BASELINE, HEADING_SIZE);
            String firstWord = "Annual ";
            drawText(content, firstWord, LEFT + OFFSET, HEADING_BASELINE - OFFSET, HEADING_SIZE);
            drawText(content, "Summary", LEFT + OFFSET + width(firstWord, HEADING_SIZE),
                HEADING_BASELINE - OFFSET, HEADING_SIZE);
            drawBody(content);
        });

        assertHeadingOnce(text);
    }

    /**
     * The heading is one text array that draws each glyph two times: the array moves back, draws the glyph again
     * 0.24 pt to the right, and moves back to the end of the first copy. The start of each second copy is then the
     * end of the first copy.
     */
    @Test
    void headingDrawnTwiceInOneTextArrayIsOutputOnce() throws IOException {
        String text = convert("one-array", content -> {
            drawTwoCopiesInOneTextArray(content, HEADING, LEFT, HEADING_BASELINE);
            drawBody(content);
        });

        assertHeadingOnce(text);
    }

    /** Guard: text drawn one time keeps each glyph, also the same glyphs next to each other ("ll", "ee", "..."). */
    @Test
    void textDrawnOnceKeepsSameGlyphsNextToEachOther() throws IOException {
        String[] lines = {"Bookkeeping and coffee: all small bills will be paid...", "Illegal balloon, little puppy."};
        String text = convert("drawn-once", content -> {
            drawText(content, HEADING, LEFT, HEADING_BASELINE, HEADING_SIZE);
            for (int i = 0; i < lines.length; i++) {
                drawText(content, lines[i], LEFT, BODY_BASELINE - i * LINE_DISTANCE, BODY_SIZE);
            }
        });

        assertHeadingOnce(text);
        for (String line : lines) {
            assertTrue(text.contains(line), "text drawn one time lost glyphs (" + line + "): " + text);
        }
    }

    /** Guard: the same text at other places stays: on two lines, and in two columns on one line. */
    @Test
    void sameTextAtOtherPlacesIsKept() throws IOException {
        String text = convert("other-places", content -> {
            drawText(content, HEADING, LEFT, HEADING_BASELINE, HEADING_SIZE);
            drawText(content, "Total of the year", LEFT, BODY_BASELINE, BODY_SIZE);
            drawText(content, "Total of the year", LEFT, BODY_BASELINE - LINE_DISTANCE, BODY_SIZE);
            drawText(content, "North region", LEFT, BODY_BASELINE - 3 * LINE_DISTANCE, BODY_SIZE);
            drawText(content, "North region", LEFT + 250, BODY_BASELINE - 3 * LINE_DISTANCE, BODY_SIZE);
        });

        assertEquals(2, occurrences(text, "Total of the year"), "the same text on two lines is lost: " + text);
        assertEquals(2, occurrences(text, "North region"), "the same text in two columns is lost: " + text);
    }

    private static void assertHeadingOnce(String text) {
        assertTrue(text.contains(HEADING) && occurrences(text, "Summary") == 1, SYMPTOM + ": " + text);
    }

    /**
     * Draws each glyph four times, 0.24 pt apart, as the PDF of the issue does. The first glyph is one text object.
     * For glyph i, one text object draws it at (x - 0.24, y - 0.24), moves back, and draws it at (x, y - 0.24). The
     * next text object draws it at (x - 0.24, y) and then draws glyph i + 1 at its place.
     */
    private static void drawFourCopiesInPairsOfGlyphs(PDPageContentStream content, String text, float x, float y)
        throws IOException {
        content.beginText();
        content.setFont(FONT, HEADING_SIZE);
        content.setTextMatrix(Matrix.getTranslateInstance(x, y));
        content.showText(text.substring(0, 1));
        float lineX = x;
        float lineY = y;
        float glyphX = x;
        for (int i = 0; i < text.length(); i++) {
            String glyph = text.substring(i, i + 1);
            float glyphWidth = width(glyph, HEADING_SIZE);
            content.newLineAtOffset(glyphX - OFFSET - lineX, y - OFFSET - lineY);
            lineX = glyphX - OFFSET;
            lineY = y - OFFSET;
            content.showTextWithPositioning(new Object[]{glyph, (glyphWidth - OFFSET) * 1000 / HEADING_SIZE, glyph});
            content.newLineAtOffset(0, OFFSET);
            lineY = y;
            if (i + 1 < text.length()) {
                content.showTextWithPositioning(new Object[]{glyph, -OFFSET * 1000 / HEADING_SIZE,
                    text.substring(i + 1, i + 2)});
            } else {
                content.showText(glyph);
            }
            glyphX += glyphWidth;
        }
        content.endText();
    }

    private static void drawTwoCopiesInOneTextArray(PDPageContentStream content, String text, float x, float y)
        throws IOException {
        List<Object> array = new ArrayList<>();
        for (int i = 0; i < text.length(); i++) {
            String glyph = text.substring(i, i + 1);
            array.add(glyph);
            array.add((width(glyph, HEADING_SIZE) - OFFSET) * 1000 / HEADING_SIZE);
            array.add(glyph);
            array.add(OFFSET * 1000 / HEADING_SIZE);
        }
        content.beginText();
        content.setFont(FONT, HEADING_SIZE);
        content.newLineAtOffset(x, y);
        content.showTextWithPositioning(array.toArray());
        content.endText();
    }

    private static void drawBody(PDPageContentStream content) throws IOException {
        for (int i = 0; i < BODY.length; i++) {
            drawText(content, BODY[i], LEFT, BODY_BASELINE - i * LINE_DISTANCE, BODY_SIZE);
        }
    }

    private static void drawText(PDPageContentStream content, String text, float x, float y, float size)
        throws IOException {
        content.beginText();
        content.setFont(FONT, size);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
    }

    private static float width(String text, float size) throws IOException {
        return FONT.getStringWidth(text) / 1000 * size;
    }

    private static int occurrences(String text, String part) {
        int count = 0;
        for (int index = text.indexOf(part); index >= 0; index = text.indexOf(part, index + part.length())) {
            count++;
        }
        return count;
    }

    /** Converts a one-page sample, and returns the text of all elements, one element on each line. */
    private static String convert(String name, Page page) throws IOException {
        Path directory = TestSamples.emptyDirectory("issue-958-" + name);
        Path pdf = directory.resolve(name + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage pdfPage = new PDPage(PDRectangle.A4);
            document.addPage(pdfPage);
            try (PDPageContentStream content = new PDPageContentStream(document, pdfPage)) {
                page.draw(content);
            }
            document.save(pdf.toFile());
        }
        Config config = new Config();
        config.setOutputFolder(directory.toString());
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        JsonNode json = new ObjectMapper().readTree(directory.resolve(name + ".json").toFile());
        List<String> texts = new ArrayList<>();
        List<JsonNode> stack = new ArrayList<>();
        json.path("kids").forEach(stack::add);
        while (!stack.isEmpty()) {
            JsonNode node = stack.remove(0);
            if (node.has("content")) {
                texts.add(node.path("content").asText());
            }
            node.path("kids").forEach(stack::add);
            node.path("list items").forEach(stack::add);
        }
        return String.join("\n", texts);
    }

    private interface Page {
        void draw(PDPageContentStream content) throws IOException;
    }
}
