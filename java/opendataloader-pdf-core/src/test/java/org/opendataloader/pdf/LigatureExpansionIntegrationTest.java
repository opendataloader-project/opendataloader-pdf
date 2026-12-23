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
package org.opendataloader.pdf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A ToUnicode CMap that maps the fi, fl and ffi glyphs to U+FB01, U+FB02 and U+FB03, as TeX and InDesign output
 * does. The words keep their letters in every output ("office", not "oﬃce").
 */
class LigatureExpansionIntegrationTest {

    private static final String PDF = "/ligatures.pdf";
    private static final String SENTENCE = "The final office floor plan";

    @TempDir
    Path tempDir;

    @Test
    void jsonContentHasTheLettersOfTheLigatures() throws IOException {
        Config config = new Config();
        config.setGenerateJSON(true);
        convert(config);

        String json = Files.readString(tempDir.resolve("ligatures.json"));
        JsonNode root = new ObjectMapper().readTree(json);
        assertTrue(root.findValues("content").stream().anyMatch(content -> content.asText().equals(SENTENCE)),
            "JSON content should read \"" + SENTENCE + "\": " + json);
        assertNoLigature(json);
    }

    @Test
    void textMarkdownAndHtmlHaveTheLettersOfTheLigatures() throws IOException {
        Config config = new Config();
        config.setGenerateText(true);
        config.setGenerateMarkdown(true);
        config.setGenerateHtml(true);
        convert(config);

        for (String output : new String[]{"ligatures.txt", "ligatures.md", "ligatures.html"}) {
            String text = Files.readString(tempDir.resolve(output));
            assertTrue(text.contains(SENTENCE), output + " should contain \"" + SENTENCE + "\": " + text);
            assertNoLigature(text);
        }
    }

    private static void assertNoLigature(String text) {
        assertFalse(text.chars().anyMatch(ch -> ch >= 0xFB00 && ch <= 0xFB06), "a ligature is left in: " + text);
    }

    private void convert(Config config) throws IOException {
        Path inputPdf = tempDir.resolve("ligatures.pdf");
        try (InputStream sample = getClass().getResourceAsStream(PDF)) {
            if (sample == null) {
                throw new IOException("Missing regression PDF resource: " + PDF);
            }
            Files.copy(sample, inputPdf);
        }
        config.setOutputFolder(tempDir.toString());
        DocumentProcessor.processFile(inputPdf.toString(), config);
    }
}
