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
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.api.OpenDataLoaderPDF;
import org.opendataloader.pdf.hybrid.HybridClientFactory;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.testsupport.TestSamples;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #998: numbered body paragraphs at the bottom of consecutive pages are not a page footer. The footer
 * detection grows a footer upward from the bottom of the page, one element at a time, while the
 * elements of two pages look like a numbering sequence. "Section 6: ..." on one page and "Section 5: ..."
 * on the next do, so every numbered paragraph near the bottom was dropped. A running page number repeats
 * the same words and changes only its number ("Page 1 of 10", "Page 2 of 10").
 *
 * <p>Each sample page has a line at the top, three numbered paragraphs of two lines in the bottom third,
 * and a page number at the right margin. The paragraphs have different texts, so none of them is
 * repeated page furniture. The backend response has the paragraphs as {@code text}. It marks the page number
 * as {@code page_footer}, or leaves it as {@code text} for the detection to find.
 */
class Issue998NumberedParagraphsAreNotFooterTest {

    private static final String[][] PARAGRAPHS = {
        {
            "Section 5: Members of the board shall receive mileage as set by the county board.",
            "Section 6: Members shall not hold another public position that conflicts with this one.",
            "Section 7: A member who misses three meetings in a row leaves a vacancy on the board."
        },
        {
            "Section 4: The director keeps the records and minutes of the board of the county.",
            "Section 5: The director prepares the annual budget for the board to review each year.",
            "Section 6: The director runs the daily business of the board and of its staff members."
        }
    };
    private static final String[][] NO_PARAGRAPHS = {{}, {}};
    private static final String[] TOP_LINES = {
        "The board meets on the first Monday of each month.",
        "Minutes of each meeting are approved at the next one."
    };
    private static final String[] BARE_PAGE_NUMBERS = {"1", "2"};
    private static final String[] PAGE_NUMBERS_WITH_WORDS = {"Page 1 of 10", "Page 2 of 10"};
    private static final String LINE_BREAK = "\n";
    // A two-line footer: the first line is the same on every page, the second changes in two words.
    private static final String[] TWO_LINE_FOOTERS = {
        "Annual report" + LINE_BREAK + "Chapter 1 Page 1", "Annual report" + LINE_BREAK + "Chapter 2 Page 2"
    };

    private static final float LEFT = 60;
    private static final float RIGHT_MARGIN = 550;
    private static final float TOP_BASELINE = 780;
    private static final float[] PARAGRAPH_BASELINES = {150, 114, 78};
    private static final float LINE_HEIGHT = 12;
    private static final float PAGE_NUMBER_BASELINE = 50;
    private static final float TEXT_SIZE = 10;
    private static final float PAGE_NUMBER_SIZE = 8;

    // Boxes in the backend response, in PDF points, around the lines they hold.
    private static final float BOX_ABOVE_BASELINE = 9;
    private static final float BOX_BELOW_BASELINE = 3;

    private static final String FOOTER = "footer";
    private static final String DOCLING_TEXT = "text";
    private static final String DOCLING_PAGE_FOOTER = "page_footer";
    private static final String BODY_LAYER = "body";
    private static final String FURNITURE_LAYER = "furniture";

    private static final boolean FOOTERS = true;
    private static final boolean NOT_FOOTERS = false;
    private static final boolean INCLUDE_HEADER_FOOTER = true;
    private static final boolean EXCLUDE_HEADER_FOOTER = false;
    private static final boolean BACKEND_MARKS_PAGE_NUMBERS = true;
    private static final boolean BACKEND_RETURNS_PAGE_NUMBERS_AS_TEXT = false;

    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        // HybridClientFactory caches clients per backend name, so a client wired
        // to another test's URL would otherwise receive our requests.
        HybridClientFactory.shutdown();

        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        try {
            if (server != null) {
                server.close();
            }
        } finally {
            OpenDataLoaderPDF.shutdown();
        }
    }

    @Test
    void numberedParagraphsAboveAPageNumberAreNotDropped() throws IOException {
        List<JsonNode> elements = convert("paragraphs", PARAGRAPHS, BARE_PAGE_NUMBERS, BACKEND_MARKS_PAGE_NUMBERS,
            EXCLUDE_HEADER_FOOTER);
        assertEquals(expectedTexts(PARAGRAPHS), joinedText(elements, NOT_FOOTERS),
            "every numbered paragraph is in the output: " + elements);
        assertTrue(joinedText(elements, FOOTERS).isEmpty(),
            "the page numbers show without --include-header-footer: " + elements);
    }

    @Test
    void barePageNumbersAreStillFooters() throws IOException {
        List<JsonNode> elements = convert("bare-numbers", PARAGRAPHS, BARE_PAGE_NUMBERS,
            BACKEND_RETURNS_PAGE_NUMBERS_AS_TEXT, INCLUDE_HEADER_FOOTER);
        assertEquals(expectedTexts(PARAGRAPHS), joinedText(elements, NOT_FOOTERS),
            "the numbered paragraphs are not part of the footer: " + elements);
        assertEquals("1 2", joinedText(elements, FOOTERS), "each page number is a footer: " + elements);
    }

    @Test
    void pageNumbersWithWordsAreStillFooters() throws IOException {
        List<JsonNode> elements = convert("numbers-with-words", PARAGRAPHS, PAGE_NUMBERS_WITH_WORDS,
            BACKEND_RETURNS_PAGE_NUMBERS_AS_TEXT, INCLUDE_HEADER_FOOTER);
        assertEquals(expectedTexts(PARAGRAPHS), joinedText(elements, NOT_FOOTERS),
            "the numbered paragraphs are not part of the footer: " + elements);
        assertEquals(PAGE_NUMBERS_WITH_WORDS[0] + " " + PAGE_NUMBERS_WITH_WORDS[1], joinedText(elements, FOOTERS),
            "each page number is a footer: " + elements);
    }

    @Test
    void pageNumbersAloneAreStillFooters() throws IOException {
        // The detection must still find a page number without numbered paragraphs above it.
        List<JsonNode> elements = convert("numbers-alone", NO_PARAGRAPHS, BARE_PAGE_NUMBERS,
            BACKEND_RETURNS_PAGE_NUMBERS_AS_TEXT, INCLUDE_HEADER_FOOTER);
        assertEquals(expectedTexts(NO_PARAGRAPHS), joinedText(elements, NOT_FOOTERS),
            "the top lines are the only body text: " + elements);
        assertEquals("1 2", joinedText(elements, FOOTERS), "each page number is a footer: " + elements);
    }

    @Test
    void twoLineFootersWithTheSameFirstLineAreStillFooters() throws IOException {
        List<JsonNode> elements = convert("two-line-footers", NO_PARAGRAPHS, TWO_LINE_FOOTERS,
            BACKEND_RETURNS_PAGE_NUMBERS_AS_TEXT, INCLUDE_HEADER_FOOTER);
        assertEquals(expectedTexts(NO_PARAGRAPHS), joinedText(elements, NOT_FOOTERS),
            "the top lines are the only body text: " + elements);
        assertEquals("Annual report Chapter 1 Page 1 Annual report Chapter 2 Page 2",
            joinedText(elements, FOOTERS), "each two-line footer is a footer: " + elements);
    }

    /** The text of both pages in reading order: the top line, then the numbered paragraphs. */
    private static String expectedTexts(String[][] paragraphs) {
        List<String> expected = new ArrayList<>();
        for (int page = 0; page < paragraphs.length; page++) {
            expected.add(TOP_LINES[page]);
            expected.addAll(List.of(paragraphs[page]));
        }
        return String.join(" ", expected);
    }

    private List<JsonNode> convert(String name, String[][] paragraphs, String[] pageNumbers,
                                   boolean backendMarksPageNumbers, boolean includeHeaderFooter)
            throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-998-" + name);
        Path pdf = dir.resolve(name + ".pdf");
        createSample(pdf, paragraphs, pageNumbers);
        server.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        server.enqueue(new MockResponse.Builder()
            .body(convertResponse(paragraphs, pageNumbers, backendMarksPageNumbers))
            .addHeader("Content-Type", "application/json")
            .build());

        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.setGenerateJSON(true);
        config.setIncludeHeaderFooter(includeHeaderFooter);
        config.setHybrid("docling-fast");
        config.getHybridConfig().setMode("full");
        config.getHybridConfig().setUrl(server.url("").toString().replaceAll("/$", ""));
        DocumentProcessor.processFile(pdf.toString(), config);

        List<JsonNode> elements = new ArrayList<>();
        new ObjectMapper().readTree(dir.resolve(name + ".json").toFile()).path("kids").forEach(elements::add);
        return elements;
    }

    private static void createSample(Path pdf, String[][] paragraphs, String[] pageNumbers)
            throws IOException {
        PDType1Font font = helvetica();
        try (PDDocument document = new PDDocument()) {
            for (int page = 0; page < paragraphs.length; page++) {
                PDPage pdPage = new PDPage(PDRectangle.A4);
                document.addPage(pdPage);
                try (PDPageContentStream content = new PDPageContentStream(document, pdPage)) {
                    write(content, font, TEXT_SIZE, LEFT, TOP_BASELINE, TOP_LINES[page]);
                    for (int i = 0; i < paragraphs[page].length; i++) {
                        String[] lines = twoLines(paragraphs[page][i]);
                        write(content, font, TEXT_SIZE, LEFT, PARAGRAPH_BASELINES[i], lines[0]);
                        write(content, font, TEXT_SIZE, LEFT, PARAGRAPH_BASELINES[i] - LINE_HEIGHT, lines[1]);
                    }
                    String[] footerLines = pageNumbers[page].split(LINE_BREAK);
                    for (int line = 0; line < footerLines.length; line++) {
                        write(content, font, PAGE_NUMBER_SIZE, pageNumberLeft(font, pageNumbers[page]),
                            PAGE_NUMBER_BASELINE - line * LINE_HEIGHT, footerLines[line]);
                    }
                }
            }
            document.save(pdf.toFile());
        }
    }

    private static String[] twoLines(String text) {
        int split = text.indexOf(' ', text.length() / 2);
        return new String[] {text.substring(0, split), text.substring(split + 1)};
    }

    /** The page number ends at the right margin. */
    private static float pageNumberLeft(PDType1Font font, String pageNumber) throws IOException {
        float widest = 0;
        for (String line : pageNumber.split(LINE_BREAK)) {
            widest = Math.max(widest, font.getStringWidth(line));
        }
        return RIGHT_MARGIN - PAGE_NUMBER_SIZE * widest / 1000;
    }

    private static PDType1Font helvetica() {
        return new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    }

    private static void write(PDPageContentStream content, PDType1Font font, float size,
                              float x, float y, String text) throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
    }

    private static String convertResponse(String[][] paragraphs, String[] pageNumbers,
                                          boolean backendMarksPageNumbers) throws IOException {
        PDType1Font font = helvetica();
        List<String> texts = new ArrayList<>();
        List<String> pages = new ArrayList<>();
        for (int page = 1; page <= paragraphs.length; page++) {
            pages.add("\"" + page + "\": {}");
            String topLine = TOP_LINES[page - 1];
            texts.add(text(page, DOCLING_TEXT, BODY_LAYER, topLine, LEFT, TOP_BASELINE + BOX_ABOVE_BASELINE,
                LEFT + TEXT_SIZE * font.getStringWidth(topLine) / 1000, TOP_BASELINE - BOX_BELOW_BASELINE));
            for (int i = 0; i < paragraphs[page - 1].length; i++) {
                String[] lines = twoLines(paragraphs[page - 1][i]);
                float widest = Math.max(font.getStringWidth(lines[0]), font.getStringWidth(lines[1]));
                texts.add(text(page, DOCLING_TEXT, BODY_LAYER, paragraphs[page - 1][i], LEFT,
                    PARAGRAPH_BASELINES[i] + BOX_ABOVE_BASELINE, LEFT + TEXT_SIZE * widest / 1000,
                    PARAGRAPH_BASELINES[i] - LINE_HEIGHT - BOX_BELOW_BASELINE));
            }
            String number = pageNumbers[page - 1];
            float numberLeft = pageNumberLeft(font, number);
            String label = DOCLING_TEXT;
            String layer = BODY_LAYER;
            if (backendMarksPageNumbers) {
                label = DOCLING_PAGE_FOOTER;
                layer = FURNITURE_LAYER;
            }
            int footerLines = number.split(LINE_BREAK).length;
            texts.add(text(page, label, layer, number.replace(LINE_BREAK, " "), numberLeft,
                PAGE_NUMBER_BASELINE + BOX_ABOVE_BASELINE, RIGHT_MARGIN,
                PAGE_NUMBER_BASELINE - (footerLines - 1) * LINE_HEIGHT - BOX_BELOW_BASELINE));
        }
        return "{"
            + "\"status\": \"success\","
            + "\"document\": {\"json_content\": {"
            + "\"texts\": [" + String.join(",", texts) + "],"
            + "\"pages\": {" + String.join(",", pages) + "}"
            + "}},"
            + "\"processing_time\": 0.5,"
            + "\"errors\": [],"
            + "\"failed_pages\": []"
            + "}";
    }

    private static String text(int page, String label, String layer, String text,
                               float left, float top, float right, float bottom) {
        return "{\"label\": \"" + label + "\", \"content_layer\": \"" + layer + "\", \"text\": \"" + text + "\","
            + "\"prov\": [{\"page_no\": " + page + ", \"bbox\": {\"l\": " + left + ", \"t\": " + top
            + ", \"r\": " + right + ", \"b\": " + bottom + ", \"coord_origin\": \"BOTTOMLEFT\"}}]}";
    }

    /** The lines of text in an element, in reading order: its own content, or those of the elements in it. */
    private static List<String> textsIn(JsonNode element) {
        List<String> texts = new ArrayList<>();
        if (element.has("content")) {
            texts.add(element.get("content").asText());
        }
        element.path("kids").forEach(kid -> texts.addAll(textsIn(kid)));
        element.path("list items").forEach(item -> texts.addAll(textsIn(item)));
        return texts;
    }

    /** The text of the elements that are footers, or of all the others, in one line. */
    private static String joinedText(List<JsonNode> elements, boolean footers) {
        List<String> texts = new ArrayList<>();
        for (JsonNode element : elements) {
            if (FOOTER.equals(element.get("type").asText()) == footers) {
                texts.addAll(textsIn(element));
            }
        }
        return String.join(" ", texts).replaceAll("\\s+", " ").trim();
    }
}
