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
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Review668_HeadingCasesTest {

    private static final float LEFT = 72;
    private static final float BODY = 10;

    @TempDir
    Path dir;

    @Test
    void romanNumeralSectionTitleIsAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("I. INTRODUCTION", BODY, Style.REGULAR)
                .body(3)
                .line("II. RELATED WORK", BODY, Style.REGULAR)
                .body(3);
        assertEquals("heading", typeOf(convert("roman-title", page), "I. INTRODUCTION"));
    }

    @Test
    void equationLineIsNotAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("U[t] = βU[t − 1] + I[t] (2)", 12, Style.GREEK)
                .body(3);
        assertEquals("paragraph", typeOf(convert("equation", page), "U[t] ="));
    }

    @Test
    void tableHeaderRowIsNotAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("Strategy Acc. P@100R R@100P", BODY, Style.BOLD)
                .line("Baseline 81.2 72.4 65.0", BODY, Style.REGULAR)
                .line("Ours 88.9 80.1 71.3", BODY, Style.REGULAR)
                .body(3);
        assertNotHeading(typeOf(convert("table-header", page), "Strategy Acc."));
    }

    @Test
    void dropCapIsNotAHeading() throws IOException {
        Page page = new Page()
                .body(2)
                .line("V", 30, Style.REGULAR)
                .line("ISUAL PLACE recognition serves as a key task for the navigation of a robot in a known area", BODY, Style.REGULAR)
                .line("of the town, and the method of this paper learns the places with a network of spikes.", BODY, Style.REGULAR)
                .body(3);
        assertNotHeading(typeOf(convert("drop-cap", page), "V"));
    }

    @Test
    void numberAndTitleWithAGapStayAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .split("1", "Introduction", 16, 28)
                .body(3);
        assertEquals("heading", typeOf(convert("number-gap-title", page), "1 Introduction"));
    }

    @Test
    void headingWithAbbreviationsStaysAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("Comparison of Avg. and Max. Values", 16, Style.BOLD)
                .body(3);
        assertEquals("heading", typeOf(convert("abbreviation-title", page), "Comparison of Avg."));
    }

    @Test
    void headingWithAGreekLetterAndAnEqualsSignStaysAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("The Case of α = 0.5", 18, Style.GREEK)
                .body(3);
        assertEquals("heading", typeOf(convert("greek-title", page), "The Case of"));
    }

    @Test
    void numberedParagraphStaysAParagraph() throws IOException {
        Page page = new Page()
                .body(2)
                .line("1. Each member of the board signs the minutes of the", BODY, Style.REGULAR)
                .line("meeting before the next meeting, and the secretary keeps", BODY, Style.REGULAR)
                .line("them in the town hall for each member of the town.", BODY, Style.REGULAR)
                .body(3);
        assertEquals("paragraph", typeOf(convert("numbered-paragraph", page), "1. Each member"));
    }

    @Test
    void numberedListStaysAList() throws IOException {
        Page page = new Page()
                .body(2)
                .line("1. Buy the tickets at the desk", BODY, Style.REGULAR)
                .line("2. Pay at the counter of the hall", BODY, Style.REGULAR)
                .body(3);
        assertEquals("list item", typeOf(convert("numbered-list", page), "1. Buy the tickets"));
    }

    @Test
    void sectionTitleAboveItsFirstSubsectionTitleStaysAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("2. Methods", 16, Style.BOLD)
                .line("2.1 Data", 13, Style.BOLD)
                .body(3);
        JsonNode document = convert("section-subsection", page);
        assertEquals("heading", typeOf(document, "2. Methods"));
        assertEquals("heading", typeOf(document, "2.1 Data"));
    }

    @Test
    void numberedRunInParagraphWithAShortFirstLineStaysAParagraph() throws IOException {
        Page page = new Page()
                .body(2)
                .line("1) Standard assignment: a neuron", BODY, Style.REGULAR)
                .line("is mapped to the class that gives it the most spikes", BODY, Style.REGULAR)
                .line("in the training, and the test uses this class.", BODY, Style.REGULAR)
                .body(3);
        assertEquals("paragraph", typeOf(convert("run-in-paragraph", page), "1) Standard assignment"));
    }

    @Test
    void numberedFootnoteStaysAParagraph() throws IOException {
        Page page = new Page()
                .body(4)
                .line("2. Content in this section is adapted from", 8, Style.REGULAR)
                .line("an entry of an online encyclopedia, with changes.", 8, Style.REGULAR);
        assertNotHeading(typeOf(convert("footnote", page), "2. Content in this section"));
    }

    @Test
    void nestedNumberedListStaysAList() throws IOException {
        Page page = new Page()
                .body(2)
                .line("1. Embodying sustainability values", BODY, Style.REGULAR)
                .indented("1.1 Valuing sustainability", 18)
                .indented("1.2 Supporting fairness", 18)
                .line("2. Embracing complexity in sustainability", BODY, Style.REGULAR)
                .indented("2.1 Systems thinking", 18)
                .indented("2.2 Critical thinking", 18)
                .body(3);
        assertEquals("list item", typeOf(convert("nested-list", page), "1. Embodying sustainability"));
    }

    private static void assertNotHeading(String type) {
        if ("heading".equals(type)) {
            throw new AssertionError("expected a type other than heading, but was heading");
        }
    }

    private static String typeOf(JsonNode document, String text) {
        JsonNode found = null;
        List<JsonNode> stack = new ArrayList<>();
        document.path("kids").forEach(stack::add);
        while (!stack.isEmpty()) {
            JsonNode node = stack.remove(stack.size() - 1);
            if (node.path("content").asText().startsWith(text)) {
                found = node;
            }
            node.path("kids").forEach(stack::add);
            node.path("list items").forEach(stack::add);
        }
        return found == null ? "missing" : found.path("type").asText();
    }

    private JsonNode convert(String name, Page page) throws IOException {
        Path pdf = dir.resolve(name + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage pdfPage = new PDPage(PDRectangle.LETTER);
            document.addPage(pdfPage);
            PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            PDFont greek;
            try (InputStream font = PDDocument.class.getResourceAsStream(
                    "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
                greek = PDType0Font.load(document, font);
            }
            try (PDPageContentStream content = new PDPageContentStream(document, pdfPage)) {
                for (Line line : page.lines) {
                    PDFont font = line.style == Style.BOLD ? bold : line.style == Style.GREEK ? greek : regular;
                    content.beginText();
                    content.setFont(font, line.size);
                    content.newLineAtOffset(line.x, line.baseline);
                    content.showText(line.text);
                    content.endText();
                }
            }
            document.save(pdf.toFile());
        }
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.setGenerateJSON(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        return new ObjectMapper().readTree(dir.resolve(name + ".json").toFile());
    }

    private enum Style { REGULAR, BOLD, GREEK }

    private static final class Page {
        final List<Line> lines = new ArrayList<>();
        float baseline = 720;
        int paragraphs;

        private static final String[][] TEXT = {
                {"The members of the board meet in the town hall on the first day of each month, and the",
                        "secretary of the board writes the minutes of the meeting and signs them before the",
                        "next meeting of the board of the town."},
                {"A robot that moves in a known area must find the places that it saw before, also when",
                        "the light changes or other objects are in the way, so that it can correct its path",
                        "on the map of the area."},
                {"The network learns each place from a short series of images, and it keeps the weights",
                        "of the connections between its layers when a new place comes, so that the old places",
                        "stay in the memory of the network."},
                {"We compare the method with two other methods on three sets of images from roads and",
                        "parks, and we measure how often the first answer of each method is the right place",
                        "of the set."}};

        Page body(int count) {
            for (int i = 0; i < count; i++) {
                String[] paragraph = TEXT[paragraphs % TEXT.length];
                paragraphs++;
                baseline -= 6;
                for (String text : paragraph) {
                    add(text, BODY);
                }
                baseline -= 6;
            }
            return this;
        }

        Page line(String text, float size, Style style) {
            baseline -= 6;
            lines.add(new Line(text, LEFT, baseline, size, style));
            baseline -= size + 8;
            return this;
        }

        Page indented(String text, float indent) {
            lines.add(new Line(text, LEFT + indent, baseline, BODY, Style.REGULAR));
            baseline -= 12;
            return this;
        }

        Page split(String number, String title, float size, float gap) {
            baseline -= 6;
            lines.add(new Line(number, LEFT, baseline, size, Style.BOLD));
            lines.add(new Line(title, LEFT + size + gap, baseline, size, Style.BOLD));
            baseline -= size + 8;
            return this;
        }

        private void add(String text, float size) {
            lines.add(new Line(text, LEFT, baseline, size, Style.REGULAR));
            baseline -= 12;
        }
    }

    private static final class Line {
        final String text;
        final float x;
        final float baseline;
        final float size;
        final Style style;

        Line(String text, float x, float baseline, float size, Style style) {
            this.text = text;
            this.x = x;
            this.baseline = baseline;
            this.size = size;
            this.style = style;
        }
    }
}
