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
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class Review668_RegressionCasesTest {

    private static final float LEFT = 72;
    private static final float BODY = 10;

    @TempDir
    Path dir;

    @Test
    void bylineWithAnInitialStaysAParagraph() throws IOException {
        Page page = new Page()
                .body(3)
                .line("J. Smith, Editor", BODY, Style.REGULAR)
                .body(3);
        assertEquals("paragraph", typeOfContaining(convert("byline", page), "J. Smith"));
    }

    @Test
    void headingWithACitationStaysAHeading() throws IOException {
        Page page = new Page()
                .body(3)
                .line("Related Work [12]", 16, Style.BOLD)
                .body(3);
        assertEquals("heading", typeOfContaining(convert("citation-title", page), "Related Work"));
    }

    private static String typeOfContaining(JsonNode document, String text) {
        List<JsonNode> found = new ArrayList<>();
        collect(document, text, found);
        return found.isEmpty() ? "missing" : found.get(found.size() - 1).path("type").asText();
    }

    private static void collect(JsonNode node, String text, List<JsonNode> found) {
        if (node.isObject() && node.has("type") && node.path("content").asText().contains(text)) {
            found.add(node);
        }
        node.elements().forEachRemaining(child -> collect(child, text, found));
    }

    private JsonNode convert(String name, Page page) throws IOException {
        Path out = dir;
        Path pdf = out.resolve(name + ".pdf");
        try (PDDocument document = new PDDocument()) {
            PDPage pdfPage = new PDPage(PDRectangle.LETTER);
            document.addPage(pdfPage);
            PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            try (PDPageContentStream content = new PDPageContentStream(document, pdfPage)) {
                write(content, page.lines, regular, bold, regular);
            }
            document.save(pdf.toFile());
        }
        return convertFile(out, pdf, name);
    }

    private static JsonNode convertFile(Path out, Path pdf, String name) throws IOException {
        Config config = new Config();
        config.setOutputFolder(out.toString());
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        return new ObjectMapper().readTree(out.resolve(name + ".json").toFile());
    }

    private static void write(PDPageContentStream content, List<Line> lines, PDFont regular, PDFont bold, PDFont other)
            throws IOException {
        for (Line line : lines) {
            PDFont font = line.style == Style.BOLD ? bold : line.style == Style.REGULAR ? regular : other;
            content.beginText();
            content.setFont(font, line.size);
            content.newLineAtOffset(line.x, line.baseline);
            content.showText(line.text);
            content.endText();
        }
    }

    private enum Style { REGULAR, BOLD }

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
                    lines.add(new Line(text, LEFT, baseline, BODY, Style.REGULAR));
                    baseline -= 12;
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
