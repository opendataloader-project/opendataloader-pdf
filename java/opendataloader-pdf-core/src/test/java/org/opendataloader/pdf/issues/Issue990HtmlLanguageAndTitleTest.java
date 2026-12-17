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

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.common.PDMetadata;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.api.FilterConfig;
import org.opendataloader.pdf.html.HtmlGenerator;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.processors.ExtractionResult;
import org.opendataloader.pdf.testsupport.TestSamples;
import org.opendataloader.pdf.utils.SanitizationRule;
import org.opendataloader.pdf.utils.SanitizationRuleException;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #990: the HTML output has {@code <html lang="und">} and the name of the input file in {@code <title>},
 * also when the document has a language and a title.
 *
 * <p>The expected output has the {@code /Lang} of the document catalog as the language, and the title of the
 * document as the title: the title of the Info dictionary, then the title of the XMP metadata, as in the JSON
 * output. A document without a well-formed {@code /Lang} keeps {@code und}, and a document without a title
 * keeps the name of the input file.
 *
 * <p>Each sample is a page with two lines of text. The samples and the outputs stay in
 * {@code target/test-samples/}, in the folders whose names start with {@code issue-990}.
 */
class Issue990HtmlLanguageAndTitleTest {

    private static final String LANGUAGE_MESSAGE = "the html element does not have the language of the document: ";
    private static final String TITLE_MESSAGE = "the title element does not have the title of the document: ";
    private static final String CONTROL_TITLE = "Quarterly\u0001\u001b report\n\u202Efdp.exe\uFDD0";

    /** The document of the issue: the catalog has a language. */
    @Test
    void languageOfTheCatalogIsTheLanguageOfTheHtmlElement() throws IOException {
        String head = head(convert("language", document -> document.getDocumentCatalog().setLanguage("en-US")));

        assertTrue(head.contains("<html lang=\"en-US\">"), LANGUAGE_MESSAGE + head);
    }

    /** The document of the issue: the Info dictionary has a title. */
    @Test
    void titleOfTheInfoDictionaryIsTheTitle() throws IOException {
        String head = head(convert("info-title", document -> setInfoTitle(document, "Quarterly report")));

        assertTrue(head.contains("<title>Quarterly report</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: only the XMP metadata has a title. */
    @Test
    void titleOfTheXmpMetadataIsTheTitleWithoutAnInfoTitle() throws IOException {
        String head = head(convert("xmp-title", document -> setXmpTitle(document, "Annual summary")));

        assertTrue(head.contains("<title>Annual summary</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: the Info title is used before the XMP title, as in the JSON output. */
    @Test
    void titleOfTheInfoDictionaryIsUsedBeforeTheXmpTitle() throws IOException {
        String head = head(convert("both-titles", document -> {
            setInfoTitle(document, "Quarterly report");
            setXmpTitle(document, "Annual summary");
        }));

        assertTrue(head.contains("<title>Quarterly report</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: the title is text of the document, so its markup characters are escaped. */
    @Test
    void markupCharactersOfTheTitleAreEscaped() throws IOException {
        String head = head(convert("markup-title",
            document -> setInfoTitle(document, "Profit </title><script>alert(1)</script> A&B")));

        assertTrue(head.contains("<title>Profit &lt;/title&gt;&lt;script&gt;alert(1)&lt;/script&gt; A&amp;B</title>"),
            TITLE_MESSAGE + head);
        assertFalse(head.contains("<script>"), "the title of the document adds markup to the head: " + head);
    }

    /** Variant: an encrypted document, whose strings are encrypted in the file. */
    @Test
    void languageAndTitleOfAnEncryptedDocumentAreRead() throws IOException {
        String head = head(convert("encrypted", document -> {
            document.getDocumentCatalog().setLanguage("de");
            setInfoTitle(document, "Quarterly report");
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            try {
                document.protect(policy);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }));

        assertTrue(head.contains("<html lang=\"de\">"), LANGUAGE_MESSAGE + head);
        assertTrue(head.contains("<title>Quarterly report</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: a subclass of the generator gives its own language and title. */
    @Test
    void subclassCanGiveTheLanguageAndTheTitle() throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-990-subclass");
        Path pdf = writePdf(dir.resolve("subclass.pdf"), document -> {
            document.getDocumentCatalog().setLanguage("en-US");
            setInfoTitle(document, "Quarterly report");
        });
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        try (ExtractionResult extraction = DocumentProcessor.extractContents(pdf.toString(), new Config());
             HtmlGenerator generator = new OwnHeadHtmlGenerator(pdf.toFile(), config)) {
            generator.writeToHtml(extraction.getContents());
        }
        String head = head(Files.readString(dir.resolve("subclass.html"), StandardCharsets.UTF_8));

        assertTrue(head.contains("<html lang=\"ko\">"), LANGUAGE_MESSAGE + head);
        assertTrue(head.contains("<title>Own &lt;title&gt;</title>"), TITLE_MESSAGE + head);
    }

    /** Guard: a document without a language keeps the undetermined language. */
    @Test
    void documentWithoutALanguageKeepsTheUndeterminedLanguage() throws IOException {
        String head = head(convert("no-language", document -> setInfoTitle(document, "Quarterly report")));

        assertTrue(head.contains("<html lang=\"und\">"), "the language is not und: " + head);
    }

    /** Guard: a language that is not a well-formed language tag is not written to the output. */
    @Test
    void languageThatIsNotALanguageTagIsNotWritten() throws IOException {
        for (String language : new String[] {"en\" onload=\"alert(1)", "English (United States)", "en_US", " ", ""}) {
            String head = head(convert("bad-language", document -> document.getDocumentCatalog().setLanguage(language)));

            assertTrue(head.contains("<html lang=\"und\">"), "the language is not und for '" + language + "': " + head);
        }
    }

    /** Guard: a well-formed tag without a language subtag of two or three letters is not written to the output. */
    @Test
    void languageNameIsNotWritten() throws IOException {
        for (String language : new String[] {"English", "Deutsch", "engl"}) {
            String head = head(convert("language-name", document -> document.getDocumentCatalog().setLanguage(language)));

            assertTrue(head.contains("<html lang=\"und\">"), "the language is not und for '" + language + "': " + head);
        }
    }

    /** Guard: with the filter of sensitive data, the rules apply to the title, as to the text of the pages. */
    @Test
    void sensitiveDataOfTheTitleIsReplacedWithTheFilter() throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-990-sanitized-title");
        Path pdf = writePdf(dir.resolve("sanitized-title.pdf"),
            document -> setInfoTitle(document, "Report for jane.doe@example.org"));
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.setGenerateHtml(true);
        config.getFilterConfig().setFilterSensitiveData(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        String head = head(Files.readString(dir.resolve("sanitized-title.html"), StandardCharsets.UTF_8));

        assertFalse(head.contains("jane.doe@example.org"), "the title has sensitive data with the filter: " + head);
    }

    /** Variant: a rule of the filter matches the title that is written, with its white space made one space. */
    @Test
    void ruleOfTheFilterMatchesTheTitleThatIsWritten() throws IOException {
        String head = head(convert("rule-title", document -> setInfoTitle(document, "Project\u00A0\n Falcon plan"),
            new SanitizationRule(Pattern.compile("Project Falcon"), "[codename]")));

        assertTrue(head.contains("<title>[codename] plan</title>"), TITLE_MESSAGE + head);
    }

    /** Guard: invisible characters of the title do not hide sensitive data from the rules of the filter. */
    @Test
    void invisibleCharactersDoNotHideSensitiveDataOfTheTitle() throws IOException {
        String head = head(convert("hidden-sensitive-title",
            document -> setInfoTitle(document, "Contact jane.doe@exa\u200Bmple.org"),
            FilterConfig.createDefaultRules().toArray(new SanitizationRule[0])));

        assertFalse(head.contains("jane.doe@example.org"), "the title has sensitive data with the filter: " + head);
    }

    /** Guard: soft hyphens and invisible operators of the title do not hide sensitive data from the rules. */
    @Test
    void formatCharactersDoNotHideSensitiveDataOfTheTitle() throws IOException {
        String head = head(convert("format-sensitive-title",
            document -> setInfoTitle(document, "Card 4111\u20621111\u206211111111 of jane.doe@exa\u00ADmple.org"),
            FilterConfig.createDefaultRules().toArray(new SanitizationRule[0])));

        assertFalse(head.contains("4111"), "the title has sensitive data with the filter: " + head);
        assertFalse(head.contains("jane.doe"), "the title has sensitive data with the filter: " + head);
    }

    /** Variant: the rules of the filter apply once to the title, as to the text of the pages. */
    @Test
    void ruleOfTheFilterIsAppliedOnceToTheTitle() throws IOException {
        String head = head(convert("rule-once-title", document -> setInfoTitle(document, "Falcon plan"),
            new SanitizationRule(Pattern.compile("Falcon"), "Falcon (redacted)")));

        assertTrue(head.contains("<title>Falcon (redacted) plan</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: the format characters that scripts and emoji need stay in the title. */
    @Test
    void formatCharactersOfScriptsAndEmojiStayInTheTitle() throws IOException {
        String title = "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F"
            + " \u06DD\u0661\u0662 \u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645 \uD83D\uDC69\u200D\uD83D\uDCBB";
        String head = head(convert("script-title", document -> setInfoTitle(document, title)));

        assertTrue(head.contains("<title>" + title + "</title>"), TITLE_MESSAGE + head);
    }

    /** Variant: a rule of the filter that fails on the title fails the conversion, as on the text of a page. */
    @Test
    void ruleThatFailsOnTheTitleFailsTheConversion() throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-990-failing-rule-title");
        Path pdf = writePdf(dir.resolve("failing-rule-title.pdf"),
            document -> setInfoTitle(document, "a".repeat(200_000)));
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.setGenerateHtml(true);
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        config.setGenerateText(true);
        config.getFilterConfig().setFilterSensitiveData(true);
        config.getFilterConfig().setFilterRules(List.of(new SanitizationRule(Pattern.compile("(?:a|b)+"), "x")));

        assertThrows(SanitizationRuleException.class, () -> DocumentProcessor.processFile(pdf.toString(), config),
            "the conversion does not fail when a rule of the filter fails on the title");
        try (var outputs = Files.list(dir)) {
            assertEquals(List.of("failing-rule-title.pdf"),
                outputs.map(path -> path.getFileName().toString()).collect(Collectors.toList()), "an output is left");
        }
    }

    /** Problem: a rule that fails on the title leaves the HTML file of an earlier conversion as it is. */
    @Test
    void ruleThatFailsOnTheTitleKeepsAnEarlierHtmlFile() throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-990-failing-rule-earlier-html");
        Path pdf = writePdf(dir.resolve("earlier.pdf"), document -> setInfoTitle(document, "a".repeat(200_000)));
        Path html = Files.writeString(dir.resolve("earlier.html"), "earlier", StandardCharsets.UTF_8);
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.getFilterConfig().setFilterSensitiveData(true);
        config.getFilterConfig().setFilterRules(List.of(new SanitizationRule(Pattern.compile("(?:a|b)+"), "x")));

        try (ExtractionResult extraction = DocumentProcessor.extractContents(pdf.toString(), new Config())) {
            assertThrows(SanitizationRuleException.class, () -> new HtmlGenerator(pdf.toFile(), config),
                "the generator is created when a rule of the filter fails on the title");
        }

        assertEquals("earlier", Files.readString(html, StandardCharsets.UTF_8), "the earlier HTML file is changed");
    }

    /** Guard: the noncharacters of the supplementary planes are not a title. */
    @Test
    void noncharactersOfAllPlanesAreNoTitle() throws IOException {
        String head = head(convert("plane-noncharacter-title",
            document -> setInfoTitle(document, "\uD83F\uDFFE\uD83F\uDFFF\uDBFF\uDFFF")));

        assertTrue(head.contains("<title>plane-noncharacter-title.pdf</title>"),
            "the title is not the name of the input file: " + head);
    }

    /** Guard: a title that the rules of the filter make blank keeps the name of the input file. */
    @Test
    void titleThatTheFilterMakesBlankKeepsTheNameOfTheInputFile() throws IOException {
        String head = head(convert("filtered-blank-title", document -> setInfoTitle(document, "Project Falcon"),
            new SanitizationRule(Pattern.compile("Project Falcon"), " ")));

        assertTrue(head.contains("<title>filtered-blank-title.pdf</title>"),
            "the title is not the name of the input file: " + head);
    }

    /** Variant: an Info title of no-break spaces is no title, so the title of the XMP metadata is used. */
    @Test
    void xmpTitleIsUsedWhenTheInfoTitleHasOnlyNoBreakSpaces() throws IOException {
        String head = head(convert("no-break-space-title", document -> {
            setInfoTitle(document, "\u00A0\u00A0");
            setXmpTitle(document, "Annual review");
        }));

        assertTrue(head.contains("<title>Annual review</title>"), TITLE_MESSAGE + head);
    }

    /** Guard: a title of Unicode spaces, separators, and zero width spaces is no title. */
    @Test
    void titleOfUnicodeSpacesKeepsTheNameOfTheInputFile() throws IOException {
        String head = head(convert("unicode-space-title",
            document -> setInfoTitle(document, "\u00A0\u2028\u3000\u200B\uFEFF\u200D\uFE0F")));

        assertTrue(head.contains("<title>unicode-space-title.pdf</title>"),
            "the title is not the name of the input file: " + head);
    }

    /** Variant: control characters, line breaks, bidirectional controls, and noncharacters in the title. */
    @Test
    void titleOfTheDocumentIsWrittenAsOneLineOfVisibleCharacters() throws IOException {
        String head = head(convert("control-title", document -> setInfoTitle(document, CONTROL_TITLE)));

        assertTrue(head.contains("<title>Quarterly report fdp.exe</title>"), TITLE_MESSAGE + head);
    }

    /** Guard: control characters, bidirectional controls, and noncharacters of the title are not written. */
    @Test
    void titleIsOneLineOfVisibleCharacters() throws IOException {
        String head = head(convert("control-title", document -> setInfoTitle(document, CONTROL_TITLE)));
        String title = head.substring(head.indexOf("<title>"), head.indexOf("</title>"));

        for (String character : new String[] {"\u0001", "\u001b", "\n", "\u202E", "\uFDD0"}) {
            assertFalse(title.contains(character), "the title has invisible characters: " + head);
        }
    }

    /** Guard: a document without a title keeps the name of the input file. */
    @Test
    void documentWithoutATitleKeepsTheNameOfTheInputFile() throws IOException {
        String head = head(convert("no-title", document -> document.getDocumentCatalog().setLanguage("en-US")));

        assertTrue(head.contains("<title>no-title.pdf</title>"), "the title is not the name of the input file: " + head);
    }

    /** Guard: a title without visible characters is no title. */
    @Test
    void blankTitleKeepsTheNameOfTheInputFile() throws IOException {
        String head = head(convert("blank-title", document -> {
            setInfoTitle(document, "  ");
            setXmpTitle(document, " ");
        }));

        assertTrue(head.contains("<title>blank-title.pdf</title>"), "the title is not the name of the input file: " + head);
    }

    /** Guard: the language and the title change only the head. */
    @Test
    void bodyIsTheSameWithAndWithoutLanguageAndTitle() throws IOException {
        String plain = convert("body-plain", document -> { });
        String described = convert("body-described", document -> {
            document.getDocumentCatalog().setLanguage("en-US");
            setInfoTitle(document, "Quarterly report");
        });

        assertTrue(body(plain).contains("This page has one heading and one paragraph of text."),
            "the body has no text: " + plain);
        assertTrue(body(plain).equals(body(described)), "the body is not the same: " + described);
    }

    static class OwnHeadHtmlGenerator extends HtmlGenerator {
        OwnHeadHtmlGenerator(File inputPdf, Config config) throws IOException {
            super(inputPdf, config);
        }

        // No @Override: the class also compiles on a build without these methods.
        protected String getDocumentLanguage() {
            return "ko";
        }

        protected String getDocumentTitle() {
            return "Own <title>";
        }
    }

    private interface Sample {
        void describe(PDDocument document) throws IOException;
    }

    private static String convert(String name, Sample sample) throws IOException {
        return convert(name, sample, new SanitizationRule[0]);
    }

    private static String convert(String name, Sample sample, SanitizationRule... rules) throws IOException {
        Path dir = TestSamples.emptyDirectory("issue-990-" + name);
        Path pdf = writePdf(dir.resolve(name + ".pdf"), sample);
        Config config = new Config();
        config.setOutputFolder(dir.toString());
        config.setGenerateHtml(true);
        if (rules.length > 0) {
            config.getFilterConfig().setFilterSensitiveData(true);
            config.getFilterConfig().setFilterRules(List.of(rules));
        }
        DocumentProcessor.processFile(pdf.toString(), config);
        return Files.readString(dir.resolve(name + ".html"), StandardCharsets.UTF_8);
    }

    private static Path writePdf(Path pdf, Sample sample) throws IOException {
        try (PDDocument document = TestSamples.textDocument(1,
            "Quarterly report", "This page has one heading and one paragraph of text.")) {
            sample.describe(document);
            document.save(pdf.toFile());
        }
        return pdf;
    }

    private static void setInfoTitle(PDDocument document, String title) {
        PDDocumentInformation information = new PDDocumentInformation();
        information.setTitle(title);
        document.setDocumentInformation(information);
    }

    private static void setXmpTitle(PDDocument document, String title) throws IOException {
        String xmp = "<?xpacket begin=\"﻿\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>"
            + "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">"
            + "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">"
            + "<rdf:Description rdf:about=\"\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
            + "<dc:title><rdf:Alt><rdf:li xml:lang=\"x-default\">" + title + "</rdf:li></rdf:Alt></dc:title>"
            + "</rdf:Description></rdf:RDF></x:xmpmeta><?xpacket end=\"w\"?>";
        document.getDocumentCatalog().setMetadata(
            new PDMetadata(document, new ByteArrayInputStream(xmp.getBytes(StandardCharsets.UTF_8))));
    }

    private static String head(String html) {
        int end = html.indexOf("</head>");
        assertTrue(end > 0, "the output has no head: " + html);
        return html.substring(0, end);
    }

    private static String body(String html) {
        return html.substring(html.indexOf("</head>"));
    }
}
