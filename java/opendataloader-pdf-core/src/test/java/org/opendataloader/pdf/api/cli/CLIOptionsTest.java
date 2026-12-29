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
package org.opendataloader.pdf.api.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.CommandLineParser;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.hybrid.HybridConfig;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CLIOptionsTest {

    @TempDir
    Path tempDir;

    private File testPdf;
    private Options options;
    private CommandLineParser parser;

    @BeforeEach
    void setUp() throws IOException {
        testPdf = tempDir.resolve("test.pdf").toFile();
        Files.createFile(testPdf.toPath());
        options = CLIOptions.defineOptions();
        parser = new DefaultParser();
    }

    @Test
    void testDefineOptions_containsImageOutputOption() {
        assertTrue(options.hasOption("image-output"));
    }

    @Test
    void testDefineOptions_containsImageFormatOption() {
        assertTrue(options.hasOption("image-format"));
    }

    @Test
    void testCreateConfig_withImageOutputEmbedded() throws ParseException {
        String[] args = {"--image-output", "embedded", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.isEmbedImages());
        assertEquals(Config.IMAGE_OUTPUT_EMBEDDED, config.getImageOutput());
    }

    @Test
    void testCreateConfig_withImageOutputExternal() throws ParseException {
        String[] args = {"--image-output", "external", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.isEmbedImages());
        assertEquals(Config.IMAGE_OUTPUT_EXTERNAL, config.getImageOutput());
    }

    @Test
    void testCreateConfig_defaultImageOutput() throws ParseException {
        // Default should be external
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.isEmbedImages());
        assertFalse(config.isImageOutputOff());
        assertEquals(Config.IMAGE_OUTPUT_EXTERNAL, config.getImageOutput());
    }

    @Test
    void testCreateConfig_withImageOutputOff() throws ParseException {
        String[] args = {"--image-output", "off", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.isEmbedImages());
        assertTrue(config.isImageOutputOff());
        assertEquals(Config.IMAGE_OUTPUT_OFF, config.getImageOutput());
    }

    @ParameterizedTest
    @ValueSource(strings = {"png", "jpeg"})
    void testCreateConfig_withValidImageFormat(String format) throws ParseException {
        String[] args = {"--image-format", format, testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(format, config.getImageFormat());
    }

    @Test
    void testCreateConfig_withUppercaseImageFormat() throws ParseException {
        String[] args = {"--image-format", "JPEG", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("jpeg", config.getImageFormat());
    }

    @Test
    void testCreateConfig_withInvalidImageFormat() throws ParseException {
        String[] args = {"--image-format", "bmp", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withEmptyImageFormat() throws ParseException {
        String[] args = {"--image-format", "", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withImageOutputAndImageFormat() throws ParseException {
        String[] args = {"--image-output", "embedded", "--image-format", "jpeg", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.isEmbedImages());
        assertEquals("jpeg", config.getImageFormat());
    }

    @Test
    void testCreateConfig_imageFormatWithExternalOutput() throws ParseException {
        String[] args = {"--image-output", "external", "--image-format", "jpeg", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.isEmbedImages());
        assertEquals("jpeg", config.getImageFormat());
    }

    @Test
    void testCreateConfig_withWebpImageFormat_shouldFail() throws ParseException {
        // WebP is not supported
        String[] args = {"--image-format", "webp", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testDefaultImageFormat() throws ParseException {
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(Config.IMAGE_FORMAT_PNG, config.getImageFormat());
    }

    @Test
    void testCreateConfig_withInvalidImageOutput() throws ParseException {
        String[] args = {"--image-output", "invalid", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withUppercaseImageOutput() throws ParseException {
        String[] args = {"--image-output", "EMBEDDED", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.isEmbedImages());
    }

    @Test
    void testCreateConfig_defaultReadingOrder() throws ParseException {
        // Default should be xycut (new default)
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(Config.READING_ORDER_XYCUT, config.getReadingOrder());
    }

    @Test
    void testCreateConfig_withReadingOrderOff() throws ParseException {
        String[] args = {"--reading-order", "off", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(Config.READING_ORDER_OFF, config.getReadingOrder());
    }

    // ===== Pages Option Tests =====

    @Test
    void testDefineOptions_containsPagesOption() {
        assertTrue(options.hasOption("pages"));
    }

    @Test
    void testCreateConfig_withPages() throws ParseException {
        String[] args = {"--pages", "1,3,5-7", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("1,3,5-7", config.getPages());
        assertEquals(List.of(1, 3, 5, 6, 7), config.getPageNumbers());
    }

    @Test
    void testCreateConfig_withSinglePage() throws ParseException {
        String[] args = {"--pages", "5", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("5", config.getPages());
        assertEquals(List.of(5), config.getPageNumbers());
    }

    @Test
    void testCreateConfig_withPageRange() throws ParseException {
        String[] args = {"--pages", "1-10", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("1-10", config.getPages());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), config.getPageNumbers());
    }

    @Test
    void testCreateConfig_defaultPages() throws ParseException {
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertNull(config.getPages());
        assertTrue(config.getPageNumbers().isEmpty());
    }

    @Test
    void testCreateConfig_withInvalidPages() throws ParseException {
        String[] args = {"--pages", "abc", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withReversePageRange() throws ParseException {
        String[] args = {"--pages", "5-3", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    // ===== Image Directory Option Tests =====

    @Test
    void testDefineOptions_containsImageDirOption() {
        assertTrue(options.hasOption("image-dir"));
    }

    @Test
    void testCreateConfig_withImageDir() throws ParseException {
        Path customDir = tempDir.resolve("custom-images");
        String[] args = {"--image-dir", customDir.toString(), testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(customDir.toString(), config.getImageDir());
    }

    @Test
    void testCreateConfig_defaultImageDir() throws ParseException {
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertNull(config.getImageDir()); // null means use default
    }

    @Test
    void testCreateConfig_withImageDirAndOutputDir() throws ParseException {
        Path outputDir = tempDir.resolve("output");
        Path imageDir = tempDir.resolve("images");
        String[] args = {"-o", outputDir.toString(), "--image-dir", imageDir.toString(), testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(outputDir.toString(), config.getOutputFolder());
        assertEquals(imageDir.toString(), config.getImageDir());
    }

    @Test
    void testCreateConfig_withEmptyImageDir() throws ParseException {
        String[] args = {"--image-dir", "", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertNull(config.getImageDir()); // empty string treated as null (use default)
    }

    @Test
    void testCreateConfig_withWhitespaceImageDir() throws ParseException {
        String[] args = {"--image-dir", "   ", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertNull(config.getImageDir()); // whitespace-only treated as null (use default)
    }

    // ===== Hybrid Mode Option Tests =====

    @Test
    void testDefineOptions_containsHybridModeOption() {
        assertTrue(options.hasOption("hybrid-mode"));
    }

    @Test
    void testDefineOptions_containsHybridOcrOption() {
        // --hybrid-ocr is deprecated but still accepted for backward compatibility
        assertTrue(options.hasOption("hybrid-ocr"));
    }

    @Test
    void testCreateConfig_withHybridModeAuto() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", "--hybrid-mode", "auto", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("auto", config.getHybridConfig().getMode());
        assertFalse(config.getHybridConfig().isFullMode());
    }

    @Test
    void testCreateConfig_withHybridModeFull() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", "--hybrid-mode", "full", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("full", config.getHybridConfig().getMode());
        assertTrue(config.getHybridConfig().isFullMode());
    }

    @Test
    void testCreateConfig_withInvalidHybridMode() throws ParseException {
        String[] args = {"--hybrid-mode", "invalid", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withDeprecatedHybridOcr() throws ParseException {
        // --hybrid-ocr is deprecated; it should print a warning but not throw
        String[] args = {"--hybrid", "docling-fast", "--hybrid-ocr", "force", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        // Should not throw, just prints deprecation warning
        Config config = CLIOptions.createConfigFromCommandLine(cmd);
        assertNotNull(config);
    }

    @Test
    void testCreateConfig_defaultHybridMode() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("auto", config.getHybridConfig().getMode());
    }

    @Test
    void testCreateConfig_withDoclingBackend() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals("docling-fast", config.getHybrid());
        assertTrue(config.isHybridEnabled());
    }

    @Test
    void testCreateConfig_defaultHybridFallbackIsFalse() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.getHybridConfig().isFallbackToJava(),
            "hybrid fallback should be disabled by default to fail-fast when server is unavailable");
    }

    @Test
    void testCreateConfig_withHybridFallbackExplicit() throws ParseException {
        String[] args = {"--hybrid", "docling-fast", "--hybrid-fallback", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.getHybridConfig().isFallbackToJava(),
            "hybrid fallback should be enabled when explicitly passed");
    }

    @Test
    void testCreateConfig_defaultIncludeLinksIsFalse() throws ParseException {
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertFalse(config.isIncludeLinks(), "the output should have no links without --include-links");
    }

    @Test
    void testCreateConfig_withIncludeLinks() throws ParseException {
        String[] args = {"--include-links", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.isIncludeLinks(), "--include-links should write the links");
    }

    @Test
    void testCreateConfig_withThreadsZero_throws() throws ParseException {
        String[] args = {"--threads", "0", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testCreateConfig_withInvalidTableMethod_throws() throws ParseException {
        String[] args = {"--table-method", "invalid", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });
    }

    @Test
    void testAddAllTo_registersAllOptions() {
        Options ext = new Options();
        CLIOptions.addAllTo(ext);
        assertTrue(ext.hasOption("hybrid"));
        assertTrue(ext.hasOption("hybrid-mode"));
        assertTrue(ext.hasOption("format"));
        assertTrue(ext.hasOption("threads"));
    }

    @Test
    void testApplyAllTo_appliesCoreOptions() throws ParseException {
        Options ext = new Options();
        CLIOptions.addAllTo(ext);
        ext.addOption(null, "downstream-only", true, "Downstream-specific");

        // Use --hybrid off so normalize() does not reset threads to 1.
        String[] args = {"--hybrid", "off",
                         "--threads", "2",
                         "--downstream-only", "value"};
        CommandLine cmd = parser.parse(ext, args);

        Config config = new Config();
        config.setOutputFolder(tempDir.toString());
        CLIOptions.applyAllTo(config, cmd);

        assertEquals("off", config.getHybrid());
        assertEquals(2, config.getThreads());
        // downstream-only is not consumed by applyAllTo — that is the caller's job.
        assertEquals("value", cmd.getOptionValue("downstream-only"));
    }

    @Test
    void testAddAllTo_preservesPreexistingDownstreamOptions() {
        Options ext = new Options();
        ext.addOption(null, "ua-foo", true, "Pdfua-specific option");
        ext.addOption(null, "ua-bar", false, "Pdfua-specific flag");
        CLIOptions.addAllTo(ext);

        assertTrue(ext.hasOption("ua-foo"));
        assertTrue(ext.hasOption("ua-bar"));
        assertTrue(ext.hasOption("hybrid"));
        assertTrue(ext.hasOption("threads"));
    }

    @Test
    void testAddAllTo_calledTwice_isIdempotent() {
        Options ext = new Options();
        CLIOptions.addAllTo(ext);
        int afterFirst = ext.getOptions().size();
        // commons-cli's Options.addOption silently replaces by long-name, so calling
        // addAllTo twice does not throw and does not duplicate. Pin this so a future
        // commons-cli upgrade that changes the behavior surfaces here.
        CLIOptions.addAllTo(ext);
        assertEquals(afterFirst, ext.getOptions().size());
    }

    // ===== --format spec separation =====

    @Test
    void testDefineOptions_markdownWithHtmlIsExportedAsBooleanFlag() {
        // --markdown-with-html is the official way to enable HTML-in-Markdown.
        assertTrue(options.hasOption("markdown-with-html"));
    }

    @Test
    void testCreateConfig_formatMarkdownPlusMarkdownWithHtml() throws ParseException {
        String[] args = {"--format", "markdown", "--markdown-with-html", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertTrue(config.isGenerateMarkdown());
        assertTrue(config.isUseHTMLInMarkdown());
    }

    @Test
    void testCreateConfig_formatMarkdownWithHtmlEmitsDeprecationWarning() throws ParseException {
        String stderr = captureStderr(() -> {
            String[] args = {"--format", "markdown-with-html", testPdf.getAbsolutePath()};
            CommandLine cmd = parser.parse(options, args);
            Config config = CLIOptions.createConfigFromCommandLine(cmd);
            assertTrue(config.isGenerateMarkdown());
            assertTrue(config.isUseHTMLInMarkdown());
        });
        assertTrue(stderr.contains("--format markdown-with-html is deprecated"),
                "expected deprecation warning, got: " + stderr);
    }

    @Test
    void testCreateConfig_formatMarkdownWithImagesEmitsDeprecationWarning() throws ParseException {
        // --format markdown-with-images used to look distinct but produced the same output
        // as --format markdown. Now it warns and behaves the same; image extraction is controlled by
        // --image-output instead.
        String stderr = captureStderr(() -> {
            String[] args = {"--format", "markdown-with-images", testPdf.getAbsolutePath()};
            CommandLine cmd = parser.parse(options, args);
            Config config = CLIOptions.createConfigFromCommandLine(cmd);
            assertTrue(config.isGenerateMarkdown());
        });
        assertTrue(stderr.contains("--format markdown-with-images is deprecated"),
                "expected deprecation warning, got: " + stderr);
    }

    @Test
    void testCreateConfig_formatMarkdownAloneDoesNotWarn() throws ParseException {
        String stderr = captureStderr(() -> {
            String[] args = {"--format", "markdown", testPdf.getAbsolutePath()};
            CommandLine cmd = parser.parse(options, args);
            Config config = CLIOptions.createConfigFromCommandLine(cmd);
            assertTrue(config.isGenerateMarkdown());
            assertFalse(config.isUseHTMLInMarkdown());
        });
        assertFalse(stderr.contains("deprecated"), "expected no deprecation warning, got: " + stderr);
    }

    @ParameterizedTest
    @ValueSource(strings = {"tagged-pdf", "json,tagged-pdf", "Tagged-PDF"})
    void testCreateConfig_taggedPdfIsRemovedAndTheErrorNamesTheLibraryThatHasIt(String formats) {
        String[] args = {"--format", formats, testPdf.getAbsolutePath()};
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CommandLine cmd = parser.parse(options, args);
            CLIOptions.createConfigFromCommandLine(cmd);
        });
        assertEquals(CLIOptions.TAGGED_PDF_REMOVED, ex.getMessage());
        assertTrue(ex.getMessage().contains("OpenDataLoader Accessure"), ex.getMessage());
        assertTrue(ex.getMessage().contains("https://github.com/opendataloader-project/opendataloader-pdf-accessure"),
                ex.getMessage());
    }

    @Test
    void testCreateConfig_formatValuesNoLongerNameTaggedPdf() {
        String[] args = {"--format", "bogus", testPdf.getAbsolutePath()};
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CommandLine cmd = parser.parse(options, args);
            CLIOptions.createConfigFromCommandLine(cmd);
        });
        assertFalse(ex.getMessage().contains("tagged-pdf"), ex.getMessage());
        assertFalse(options.getOption("format").getDescription().contains("tagged-pdf"),
                options.getOption("format").getDescription());
    }

    @Test
    void testCreateConfig_formatUnsupportedValueErrorDropsDeprecatedNames() {
        String[] args = {"--format", "bogus", testPdf.getAbsolutePath()};
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CommandLine cmd = parser.parse(options, args);
            CLIOptions.createConfigFromCommandLine(cmd);
        });
        String msg = ex.getMessage();
        assertFalse(msg.contains("markdown-with-html"),
                "deprecated value must not appear in supported-values list: " + msg);
        assertFalse(msg.contains("markdown-with-images"),
                "deprecated value must not appear in supported-values list: " + msg);
    }

    private static String captureStderr(ThrowingRunnable r) {
        PrintStream originalErr = System.err;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (PrintStream captured = new PrintStream(buf, true, StandardCharsets.UTF_8)) {
            System.setErr(captured);
            r.run();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            System.setErr(originalErr);
        }
        return buf.toString(StandardCharsets.UTF_8);
    }

    // ===== Hybrid Chunk Size Option Tests =====

    @Test
    void testDefineOptions_containsHybridChunkSizeOption() {
        assertTrue(options.hasOption("hybrid-chunk-size"));
    }

    @Test
    void testCreateConfig_withHybridChunkSize() throws ParseException {
        String[] args = {"--hybrid-chunk-size", "10", testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(10, config.getHybridConfig().getChunkSize());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "abc"})
    void testCreateConfig_withInvalidHybridChunkSize(String value) throws ParseException {
        String[] args = {"--hybrid-chunk-size", value, testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });

        // The normalized message names the invalid value, and the original
        // parse/rejection exception is preserved as the cause: a
        // NumberFormatException for non-numeric input, or the HybridConfig
        // rejection for zero/negative values.
        assertEquals(String.format("Invalid chunk size value '%s'. Must be a positive integer.", value),
                ex.getMessage());
        assertNotNull(ex.getCause());
        if ("abc".equals(value)) {
            assertInstanceOf(NumberFormatException.class, ex.getCause());
        } else {
            assertInstanceOf(IllegalArgumentException.class, ex.getCause());
            assertEquals("Chunk size must be positive: " + value, ex.getCause().getMessage());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void testCreateConfig_blankHybridChunkSizeRejected(String value) throws ParseException {
        String[] args = {"--hybrid-chunk-size", value, testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });

        // A blank value is rejected before parsing with its own message, not
        // normalized through the invalid-value path.
        assertEquals("Option --hybrid-chunk-size requires a positive integer.", ex.getMessage());
    }

    @Test
    void testCreateConfig_defaultHybridChunkSize() throws ParseException {
        String[] args = {testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        Config config = CLIOptions.createConfigFromCommandLine(cmd);

        assertEquals(HybridConfig.DEFAULT_CHUNK_SIZE, config.getHybridConfig().getChunkSize());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  "})
    void testCreateConfig_blankHybridTimeoutRejected(String value) throws ParseException {
        String[] args = {"--hybrid-timeout", value, testPdf.getAbsolutePath()};
        CommandLine cmd = parser.parse(options, args);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> {
            CLIOptions.createConfigFromCommandLine(cmd);
        });

        assertEquals("Option --hybrid-timeout requires a non-negative integer.", ex.getMessage());
    }

    /**
     * The default of --hybrid-chunk-size is in HybridConfig, in the CLI option, and in the help
     * text of the option (#708). The option goes to options.json, from which the Python and Node
     * wrappers are generated. test_cli_options.py compares options.json with the JAR: {@code npm
     * run sync} runs this test before it exports options.json, so this test cannot read it.
     */
    @Test
    void testHybridChunkSizeDefault_isTheSameInEachSource() throws IOException {
        String expected = String.valueOf(HybridConfig.DEFAULT_CHUNK_SIZE);

        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        CLIOptions.exportOptionsAsJson(new PrintStream(exported, true, StandardCharsets.UTF_8));
        JsonNode cliOption = hybridChunkSizeOption(
                new ObjectMapper().readTree(exported.toString(StandardCharsets.UTF_8)));
        assertEquals(expected, cliOption.path("default").asText(), "default of the CLI option");
        assertTrue(cliOption.path("description").asText().endsWith("Default: " + expected),
                "the CLI help gives another default: " + cliOption.path("description").asText());
    }

    private static JsonNode hybridChunkSizeOption(JsonNode root) {
        for (JsonNode option : root.path("options")) {
            if ("hybrid-chunk-size".equals(option.path("name").asText())) {
                return option;
            }
        }
        return fail("no hybrid-chunk-size option in " + root);
    }

    // ===== --to-stdout (#492) =====

    @ParameterizedTest
    @ValueSource(strings = {"", "json", "html", "pdf", "markdown,text", "markdown,json"})
    void testCreateConfig_toStdoutRefusesAFormatThatStdoutCannotCarry(String formats) throws ParseException {
        CommandLine cmd = parser.parse(options, toStdoutArgs(formats));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
            () -> CLIOptions.createConfigFromCommandLine(cmd));
        assertTrue(error.getMessage().contains("--format text or --format markdown"), error.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "markdown", "markdown-with-images", "markdown-with-html"})
    void testCreateConfig_toStdoutAcceptsTextOrMarkdown(String format) throws ParseException {
        Config config = CLIOptions.createConfigFromCommandLine(parser.parse(options, toStdoutArgs(format)));

        assertTrue(config.isOutputStdout());
    }

    @Test
    void testCreateConfig_toStdoutAcceptsTheHiddenMarkdownOption() throws ParseException {
        String[] args = {"--to-stdout", "--markdown", testPdf.getAbsolutePath()};

        Config config = CLIOptions.createConfigFromCommandLine(parser.parse(options, args));

        assertTrue(config.isGenerateMarkdown());
    }

    @Test
    void testCreateConfig_withoutToStdoutAcceptsTwoFormats() throws ParseException {
        String[] args = {"--format", "markdown,json", testPdf.getAbsolutePath()};

        Config config = CLIOptions.createConfigFromCommandLine(parser.parse(options, args));

        assertTrue(config.isGenerateMarkdown() && config.isGenerateJSON());
    }

    private String[] toStdoutArgs(String formats) {
        return formats.isEmpty()
            ? new String[]{"--to-stdout", testPdf.getAbsolutePath()}
            : new String[]{"--to-stdout", "--format", formats, testPdf.getAbsolutePath()};
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
