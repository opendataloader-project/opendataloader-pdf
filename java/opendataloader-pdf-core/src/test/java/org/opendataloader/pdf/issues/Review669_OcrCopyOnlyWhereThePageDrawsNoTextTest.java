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

import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDMarkedContent;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentGroup;
import org.apache.pdfbox.pdmodel.graphics.optionalcontent.PDOptionalContentProperties;
import org.apache.pdfbox.text.PDFMarkedContentExtractor;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.api.OpenDataLoaderPDF;
import org.opendataloader.pdf.hybrid.HybridClientFactory;
import org.opendataloader.pdf.hybrid.HybridConfig;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Review of #669: the tagged PDF gets an invisible copy of a backend node's text only where the
 * page draws no text at all. The page draws a line that the default filters leave out of the
 * extraction (a line of 0.5 pt, or a line in an optional-content group that is off), between two
 * visible lines. The backend returns all three lines as nodes, as docling-fast does. On main, the
 * left-out line is not in the structure tree; it must stay out of it, and the two visible lines are
 * each read once. No backend and no network: a local mock server answers.
 */
class Review669_OcrCopyOnlyWhereThePageDrawsNoTextTest {

    private static final String TOP = "Visible paragraph about the yearly report of the office.";
    private static final String MIDDLE = "Margin note of the archive copy only";
    private static final String BOTTOM = "A second visible line closes the page.";

    @TempDir
    Path tempDir;

    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        HybridClientFactory.shutdown();
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        try {
            server.close();
        } finally {
            OpenDataLoaderPDF.shutdown();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"small", "layer"})
    void aLineThatTheFiltersLeaveOutGetsNoCopyInTheStructureTree(String kind) throws IOException {
        PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        Path pdf = writePage(tempDir.resolve(kind + ".pdf"), font, kind);
        server.enqueue(new MockResponse.Builder().code(200).body("ok").build());
        server.enqueue(new MockResponse.Builder().body(response(font, kind))
            .addHeader("Content-Type", "application/json").build());
        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        config.setGenerateTaggedPDF(true);
        config.setHybrid("docling-fast");
        config.getHybridConfig().setMode(HybridConfig.MODE_FULL);
        config.getHybridConfig().setUrl(server.url("").toString().replaceAll("/$", ""));
        DocumentProcessor.processFile(pdf.toString(), config);

        List<String> sequences = taggedSequences(tempDir.resolve(kind + "_tagged.pdf"));
        String tree = String.join(" | ", sequences);
        String joined = squeeze(String.join("", sequences));
        assertFalse(joined.contains(squeeze("Margin note")),
            "the left-out line is in the structure tree; tagged sequences: " + tree);
        assertEquals(1, count(joined, squeeze(TOP)), "the top line is not read once; tagged sequences: " + tree);
        assertEquals(1, count(joined, squeeze(BOTTOM)), "the bottom line is not read once; tagged sequences: " + tree);
    }

    /** The text without white space: the tagger can give each word its own sequence. */
    private static String squeeze(String text) {
        return text.replaceAll("\\s+", "");
    }

    private static Path writePage(Path file, PDType1Font font, String kind) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            document.addPage(page);
            PDOptionalContentGroup group = null;
            if (kind.equals("layer")) {
                PDOptionalContentProperties properties = new PDOptionalContentProperties();
                group = new PDOptionalContentGroup("notes");
                properties.addGroup(group);
                properties.setGroupEnabled(group, false);
                document.getDocumentCatalog().setOCProperties(properties);
            }
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                line(content, font, 12, 700, TOP);
                if (group != null) {
                    content.beginMarkedContent(COSName.OC, group);
                }
                line(content, font, kind.equals("small") ? 0.5f : 12, 400, MIDDLE);
                if (group != null) {
                    content.endMarkedContent();
                }
                line(content, font, 12, 120, BOTTOM);
            }
            document.save(file.toFile());
        }
        return file;
    }

    private static void line(PDPageContentStream content, PDType1Font font, float size, float y, String text)
            throws IOException {
        content.beginText();
        content.setFont(font, size);
        content.newLineAtOffset(72, y);
        content.showText(text);
        content.endText();
    }

    /** The three lines as docling-fast returns them: each node's box is the box of its text, from the bottom. */
    private static String response(PDType1Font font, String kind) throws IOException {
        float middleSize = kind.equals("small") ? 0.5f : 12;
        return "{\"status\": \"success\", \"document\": {\"json_content\": {\"texts\": ["
            + node(0, TOP, font, 12, 700) + "," + node(1, MIDDLE, font, middleSize, 400) + ","
            + node(2, BOTTOM, font, 12, 120) + "], \"tables\": [], \"pictures\": [],"
            + " \"pages\": {\"1\": {\"size\": {\"width\": 612.0, \"height\": 792.0}, \"page_no\": 1}}}},"
            + " \"processing_time\": 0.5, \"errors\": [], \"failed_pages\": []}";
    }

    private static String node(int index, String text, PDType1Font font, float size, float baseline)
            throws IOException {
        double right = 72 + font.getStringWidth(text) / 1000 * size;
        double top = baseline + 0.718 * size;
        double bottom = baseline - 0.207 * size;
        return "{\"self_ref\": \"#/texts/" + index + "\", \"content_layer\": \"body\", \"label\": \"text\","
            + " \"prov\": [{\"page_no\": 1, \"bbox\": {\"l\": 72.0, \"t\": " + top + ", \"r\": " + right
            + ", \"b\": " + bottom + ", \"coord_origin\": \"BOTTOMLEFT\"}, \"charspan\": [0, " + text.length()
            + "]}], \"orig\": \"" + text + "\", \"text\": \"" + text + "\"}";
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            n++;
        }
        return n;
    }

    private static List<String> taggedSequences(Path tagged) throws IOException {
        List<String> sequences = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(tagged.toFile())) {
            for (PDPage page : document.getPages()) {
                PDFMarkedContentExtractor extractor = new PDFMarkedContentExtractor();
                extractor.processPage(page);
                for (PDMarkedContent content : extractor.getMarkedContents()) {
                    collect(content, false, sequences);
                }
            }
        }
        return sequences;
    }

    private static void collect(PDMarkedContent content, boolean inArtifact, List<String> sequences) {
        boolean artifact = inArtifact || "Artifact".equals(content.getTag());
        StringBuilder text = new StringBuilder();
        for (Object item : content.getContents()) {
            if (item instanceof TextPosition) {
                text.append(((TextPosition) item).getUnicode());
            } else if (item instanceof PDMarkedContent) {
                collect((PDMarkedContent) item, artifact, sequences);
            }
        }
        if (!artifact && content.getMCID() >= 0 && text.length() > 0) {
            sequences.add(text.toString());
        }
    }
}
