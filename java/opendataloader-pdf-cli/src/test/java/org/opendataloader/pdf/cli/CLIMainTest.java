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
package org.opendataloader.pdf.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CLIMainTest {

    @TempDir
    Path tempDir;

    @Test
    void testDuplicateOutputNamesRejectFileArgumentsBeforeAnyConversion() throws IOException {
        Path first = writeTextPdf("spring/report.pdf", "Spring report has twelve completed orders.");
        Path second = writeTextPdf("autumn/report.pdf", "Autumn report has eight completed orders.");
        Path unique = writeTextPdf("summary.pdf", "Annual summary has twenty completed orders.");
        Path output = Files.createDirectory(tempDir.resolve("out"));
        Path previous = output.resolve("report.txt");
        Files.writeString(previous, "Existing output");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(),
            unique.toString(), first.toString(), second.toString()
        }), stdout);

        assertEquals(2, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(first.toString()), stdout[0]);
        assertTrue(stdout[0].contains(second.toString()), stdout[0]);
        assertEquals("Existing output", Files.readString(previous));
        assertFalse(Files.exists(output.resolve("summary.txt")));
    }

    @Test
    void testDuplicateOutputNamesInSubfoldersIgnoreCase() throws IOException {
        Path first = writeTextPdf("input/spring/Report.PDF", "Spring report has twelve completed orders.");
        Path second = writeTextPdf("input/autumn/report.pdf", "Autumn report has eight completed orders.");
        Path output = tempDir.resolve("out");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), tempDir.resolve("input").toString()
        }), stdout);

        assertEquals(2, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(first.toString()), stdout[0]);
        assertTrue(stdout[0].contains(second.toString()), stdout[0]);
        assertFalse(Files.exists(output));
    }

    @Test
    void testDuplicateOutputNamesAcrossFileAndFolderUsingDefaultOutput() throws IOException {
        Path first = writeTextPdf("spring/report.pdf", "Spring report has twelve completed orders.");
        Path second = writeTextPdf("autumn/report.pdf", "Autumn report has eight completed orders.");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", first.toString(), second.getParent().toString()
        }), stdout);

        assertEquals(2, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(first.toString()), stdout[0]);
        assertTrue(stdout[0].contains(second.toString()), stdout[0]);
        assertFalse(Files.exists(first.resolveSibling("report.txt")));
        assertFalse(Files.exists(second.resolveSibling("report.txt")));
    }

    @Test
    void testSamePdfGivenTwiceDoesNotCollide() throws IOException {
        Path pdf = writeTextPdf("spring/report.pdf", "Quarterly report for spring.");
        Path alias = pdf.getParent().resolve(".").resolve(pdf.getFileName());
        Path output = tempDir.resolve("out");

        int exitCode = CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), pdf.toString(), alias.toString()
        });

        assertEquals(0, exitCode);
        assertTrue(Files.readString(output.resolve("report.txt")).contains("Quarterly report for spring."));
    }

    @Test
    void testPdfAndItsContainingFolderDoNotCollide() throws IOException {
        Path pdf = writeTextPdf("spring/report.pdf", "Quarterly report for spring.");
        Path output = tempDir.resolve("out");

        int exitCode = CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), pdf.toString(), pdf.getParent().toString()
        });

        assertEquals(0, exitCode);
        assertTrue(Files.readString(output.resolve("report.txt")).contains("Quarterly report for spring."));
    }

    @Test
    void testNonPdfDirectoryChildDoesNotReserveOutputName() throws IOException {
        writeTextPdf("input/spring/report.pdf", "Quarterly report for spring.");
        Path invalid = tempDir.resolve("input/autumn/report.pdf");
        Files.createDirectories(invalid.getParent());
        Files.write(invalid, new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0});
        Path output = tempDir.resolve("out");

        int exitCode = CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), tempDir.resolve("input").toString()
        });

        assertEquals(0, exitCode);
        assertTrue(Files.readString(output.resolve("report.txt")).contains("Quarterly report for spring."));
    }

    @Test
    void testGreekSigmaFormsCollideBeforeConversion() throws IOException {
        Path first = writeTextPdf("spring/Σ.pdf", "Quarterly report for spring.");
        Path second = writeTextPdf("autumn/ς.pdf", "Quarterly report for autumn.");
        Path output = tempDir.resolve("out");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), first.toString(), second.toString()
        }), stdout);

        assertEquals(2, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(first.toString()), stdout[0]);
        assertTrue(stdout[0].contains(second.toString()), stdout[0]);
        assertFalse(Files.exists(output));
    }

    @Test
    void testSharpSAndDoubleSCollideBeforeConversion() throws IOException {
        assertSharpSCollision("ß.pdf", "SS.pdf");
    }

    @Test
    void testCapitalSharpSAndLowercaseDoubleSCollideBeforeConversion() throws IOException {
        assertSharpSCollision("ẞ.pdf", "ss.pdf");
    }

    private void assertSharpSCollision(String firstName, String secondName) throws IOException {
        Path first = writeTextPdf("spring/" + firstName, "Quarterly report for spring.");
        Path second = writeTextPdf("autumn/" + secondName, "Quarterly report for autumn.");
        Path output = tempDir.resolve("out");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), first.toString(), second.toString()
        }), stdout);

        assertEquals(2, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(first.toString()), stdout[0]);
        assertTrue(stdout[0].contains(second.toString()), stdout[0]);
        assertFalse(Files.exists(output));
    }

    @Test
    void testDuplicateOutputNamesAllowedWhenWritingToStdout() throws IOException {
        String firstText = "Spring report has twelve completed orders.";
        String secondText = "Autumn report has eight completed orders.";
        Path first = writeTextPdf("spring/report.pdf", firstText);
        Path second = writeTextPdf("autumn/report.pdf", secondText);
        Path output = tempDir.resolve("out");

        String[] stdout = new String[1];
        int exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "text", "--to-stdout", "--output-dir", output.toString(),
            first.toString(), second.toString()
        }), stdout);

        assertEquals(0, exitCode, stdout[0]);
        assertTrue(stdout[0].contains(firstText), stdout[0]);
        assertTrue(stdout[0].contains(secondText), stdout[0]);
        assertFalse(Files.exists(output.resolve("report.txt")));
    }

    @Test
    void testDistinctOutputNamesStillAllowReplacingExistingFiles() throws IOException {
        String reportText = "Spring report has twelve completed orders.";
        String summaryText = "Annual summary has twenty completed orders.";
        Path first = writeTextPdf("spring/report.pdf", reportText);
        Path second = writeTextPdf("autumn/summary.pdf", summaryText);
        Path output = Files.createDirectory(tempDir.resolve("out"));
        Path previous = output.resolve("report.txt");
        Files.writeString(previous, "Existing output");

        assertEquals(0, CLIMain.run(new String[]{
            "--format", "text", "--output-dir", output.toString(), first.toString(), second.toString()
        }));
        assertEquals(reportText, Files.readString(previous).strip());
        assertEquals(summaryText, Files.readString(output.resolve("summary.txt")).strip());
    }

    private Path writeTextPdf(String name, String text) throws IOException {
        Path target = tempDir.resolve(name);
        Files.createDirectories(target.getParent());
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 650);
                content.showText(text);
                content.endText();
            }
            document.save(target.toFile());
        }
        return target;
    }

    /**
     * When processing a PDF file throws any exception, CLIMain.run() must return
     * a non-zero exit code. This test uses a malformed PDF with hybrid mode
     * targeting an unreachable server, which triggers an exception during processing.
     *
     * <p>Before this fix, processFile() caught all exceptions and logged them at
     * SEVERE level but never propagated the failure to the exit code.
     *
     * <p>Regression test for https://github.com/opendataloader-project/opendataloader-pdf/issues/287
     */
    @Test
    void testProcessingFailureReturnsNonZeroExitCode() throws IOException {
        // Create a minimal PDF file so processFile is actually invoked
        // (the file must exist and end in .pdf to pass the isPdfFile check)
        Path testPdf = tempDir.resolve("test.pdf");
        Files.write(testPdf, "%PDF-1.4 minimal".getBytes());

        // Use an unreachable hybrid URL — the processing will fail either at
        // the hybrid availability check or during PDF parsing, both of which
        // must result in a non-zero exit code.
        int exitCode = CLIMain.run(new String[]{
            "--hybrid", "docling-fast",
            "--hybrid-url", "http://127.0.0.1:59999",
            testPdf.toString()
        });

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when file processing fails");
    }

    /**
     * When a directory contains a file that fails processing, run() must return
     * non-zero, even though other files in the directory may succeed. The
     * "failure" here must be a genuine processing error (unreachable hybrid
     * backend), not a corrupt-content classification — corrupt PDFs inside a
     * directory are silently skipped by design (see
     * {@link #testCorruptPdfInsideDirectoryIsSilentlySkipped()}), so the test
     * uses a parseable PDF and lets the hybrid availability check fail.
     */
    @Test
    void testDirectoryWithFailingFileReturnsNonZeroExitCode() throws IOException {
        Path dir = tempDir.resolve("docs");
        Files.createDirectory(dir);
        Path testPdf = dir.resolve("bad.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.save(testPdf.toFile());
        }

        int exitCode = CLIMain.run(new String[]{
            "--hybrid", "docling-fast",
            "--hybrid-url", "http://127.0.0.1:59999",
            dir.toString()
        });

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when any file in directory fails");
    }

    /**
     * An invalid --hybrid-chunk-size value must fail fast with a non-zero exit
     * code before any processing starts.
     */
    @Test
    void testInvalidHybridChunkSizeReturnsNonZeroExitCode() throws IOException {
        Path testPdf = tempDir.resolve("test.pdf");
        // A parseable one-page PDF: a non-zero exit must be attributable to
        // option validation, not to malformed input failing during processing.
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(testPdf.toFile());
        }

        int exitCode = CLIMain.run(new String[]{
            "--hybrid-chunk-size", "0",
            testPdf.toString()
        });

        // Exit code 2 is CLIMain's option-validation failure path
        // (IllegalArgumentException from createConfigFromCommandLine).
        assertEquals(2, exitCode,
            "Exit code must be 2 (option validation failure) for an invalid --hybrid-chunk-size value");
    }

    /**
     * An invalid --sanitize-rules file must stop the run with exit code 2 before
     * any file is processed, and the message must name the rule.
     */
    @Test
    void testInvalidSanitizeRulesFileReturnsExitCodeTwoBeforeProcessing() throws IOException {
        Path testPdf = tempDir.resolve("test.pdf");
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(testPdf.toFile());
        }
        Path rules = tempDir.resolve("rules.json");
        Files.write(rules, ("{\"rules\": [{\"id\": \"bad-regex\", \"pattern\": \"(unclosed\","
            + " \"replacement\": \"x\"}]}").getBytes(StandardCharsets.UTF_8));
        Path outputDir = tempDir.resolve("out");

        PrintStream originalOut = System.out;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int exitCode;
        System.setOut(new PrintStream(output, true, "UTF-8"));
        try {
            exitCode = CLIMain.run(new String[]{
                "--sanitize-rules", rules.toString(),
                "--output-dir", outputDir.toString(),
                testPdf.toString()
            });
        } finally {
            System.setOut(originalOut);
        }

        assertEquals(2, exitCode, "Exit code must be 2 (option validation failure)");
        String printed = new String(output.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(printed.contains("bad-regex"), "The message must name the rule: " + printed);
        assertFalse(Files.exists(outputDir), "No file may be processed");
    }

    /**
     * {@code --format tagged-pdf} is removed: the run stops with exit code 2 before any file is
     * processed, and the message says where the tagged PDF output went.
     */
    @Test
    void testRemovedTaggedPdfFormatReturnsExitCodeTwoWithGuidance() throws IOException {
        Path testPdf = tempDir.resolve("test.pdf");
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            document.save(testPdf.toFile());
        }
        Path outputDir = tempDir.resolve("out");

        String[] stdout = new String[1];
        long exitCode = runCapturingStdout(() -> CLIMain.run(new String[]{
            "--format", "json,tagged-pdf",
            "--output-dir", outputDir.toString(),
            testPdf.toString()
        }), stdout);

        assertEquals(2, exitCode, "Exit code must be 2 (option validation failure)");
        assertTrue(stdout[0].contains("--format tagged-pdf is removed"), "The message must say so: " + stdout[0]);
        assertTrue(stdout[0].contains("OpenDataLoader Accessure"), "The message must name the library: " + stdout[0]);
        assertTrue(stdout[0].contains("https://github.com/opendataloader-project/opendataloader-pdf-accessure"),
            "The message must give the link: " + stdout[0]);
        assertFalse(Files.exists(outputDir), "No file may be processed");
    }

    /**
     * Normal invocation with no arguments should return 0 (just prints help).
     */
    @Test
    void testNoArgumentsReturnsZero() {
        int exitCode = CLIMain.run(new String[]{});
        assertEquals(0, exitCode);
    }

    /**
     * Invalid CLI arguments (e.g., unrecognized option) must return exit code 2,
     * following POSIX convention for command-line usage errors.
     */
    @Test
    void testInvalidArgumentsReturnsExitCode2() {
        int exitCode = CLIMain.run(new String[]{"--no-such-option"});
        assertEquals(2, exitCode);
    }

    /**
     * Non-existent input file must return non-zero exit code.
     */
    @Test
    void testNonExistentFileReturnsNonZeroExitCode() {
        int exitCode = CLIMain.run(new String[]{"/nonexistent/path/file.pdf"});
        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when input file does not exist");
    }

    /**
     * A non-PDF file given directly on the command line must produce a clear
     * error message on stdout and a non-zero exit code, instead of silently
     * exiting with success.
     *
     * <p>Regression test for PDFDLOSP-5.
     */
    @Test
    void testNonPdfTopLevelArgumentEmitsErrorAndFails() throws IOException {
        Path png = tempDir.resolve("abcd.png");
        Files.write(png, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});

        String stdout = captureStdoutOf(() -> CLIMain.run(new String[]{png.toString()}));

        assertTrue(stdout.contains("'abcd.png' is not a PDF file"),
            "stdout must mention the offending file name and that it is not a PDF; got: " + stdout);
        assertTrue(stdout.contains("Input must be a PDF file or a folder containing PDF files"),
            "stdout must guide the user to valid input; got: " + stdout);
    }

    @Test
    void testNonPdfTopLevelArgumentReturnsNonZeroExitCode() throws IOException {
        Path png = tempDir.resolve("abcd.png");
        Files.write(png, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});

        int exitCode = CLIMain.run(new String[]{png.toString()});

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when the top-level argument is not a PDF");
    }

    /**
     * Non-PDF files inside a directory must continue to be silently skipped —
     * batch-folder processing with mixed file types is a legitimate use case
     * and must not regress.
     */
    @Test
    void testNonPdfFileInsideDirectoryIsSilentlySkipped() throws IOException {
        Path dir = tempDir.resolve("mixed");
        Files.createDirectory(dir);
        Files.write(dir.resolve("note.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        Files.write(dir.resolve("readme.txt"), "hello".getBytes(StandardCharsets.UTF_8));

        String stdout = captureStdoutOf(() -> CLIMain.run(new String[]{dir.toString()}));

        assertFalse(stdout.contains("is not a PDF file"),
            "Files discovered during directory traversal must not trigger the top-level error; got: " + stdout);
    }

    @Test
    void testDirectoryWithOnlyNonPdfFilesReturnsZero() throws IOException {
        Path dir = tempDir.resolve("non-pdf-only");
        Files.createDirectory(dir);
        Files.write(dir.resolve("note.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});

        int exitCode = CLIMain.run(new String[]{dir.toString()});

        assertEquals(0, exitCode,
            "Directories containing only non-PDF files must succeed (silent skip)");
    }

    /**
     * A folder containing zero processable PDFs must emit a clear "No PDF files
     * found" message instead of exiting silently with status 0 — without this
     * the user cannot distinguish "wrong folder", "empty folder", and
     * "successful run". The path shown is the literal argument the user typed
     * (File#getPath), so {@code .} and trailing-slash inputs render correctly.
     *
     * <p>Regression test for PDFDLOSP-15.
     */
    @Test
    void testEmptyDirectoryEmitsNoPdfFoundMessage() throws IOException {
        Path dir = tempDir.resolve("empty");
        Files.createDirectory(dir);

        String[] stdoutHolder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{dir.toString()}),
            stdoutHolder);

        assertEquals(0, exitCode, "Empty folder is not an error");
        assertTrue(stdoutHolder[0].contains("No PDF files found in '" + dir + "'"),
            "stdout must report that no PDFs were found; got: " + stdoutHolder[0]);
    }

    @Test
    void testDirectoryWithOnlyNonPdfFilesEmitsNoPdfFoundMessage() throws IOException {
        Path dir = tempDir.resolve("basic_images");
        Files.createDirectory(dir);
        Files.write(dir.resolve("a.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        Files.write(dir.resolve("b.jpg"), new byte[]{(byte) 0xFF, (byte) 0xD8});

        String[] stdoutHolder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{dir.toString()}),
            stdoutHolder);

        assertEquals(0, exitCode);
        assertTrue(stdoutHolder[0].contains("No PDF files found in '" + dir + "'"),
            "stdout must report that no PDFs were found; got: " + stdoutHolder[0]);
    }

    /**
     * Subdirectories must aggregate into the top-level summary rather than
     * emit their own "No PDF files found" / "Processed N..." lines — only the
     * user-supplied folder path appears in the output.
     */
    @Test
    void testNestedSubdirectoriesAggregateIntoTopLevelSummary() throws IOException {
        Path top = tempDir.resolve("top");
        Path sub = top.resolve("sub");
        Files.createDirectories(sub);
        Files.write(sub.resolve("nested.pdf"), "%PDF-1.4 minimal".getBytes(StandardCharsets.UTF_8));

        String[] stdoutHolder = new String[1];
        runCapturingStdout(
            () -> CLIMain.run(new String[]{top.toString()}),
            stdoutHolder);

        assertTrue(stdoutHolder[0].contains("Processed 1 PDF file in '" + top + "'"),
            "stdout must summarize at the top-level folder including nested PDFs; got: "
                + stdoutHolder[0]);
        assertFalse(stdoutHolder[0].contains("in '" + sub + "'"),
            "stdout must not emit a separate summary for nested subdirectories; got: "
                + stdoutHolder[0]);
    }

    @Test
    void testDirectoryWithMultiplePdfsEmitsProcessedSummary() throws IOException {
        Path dir = tempDir.resolve("docs");
        Files.createDirectory(dir);
        Files.write(dir.resolve("a.pdf"), "%PDF-1.4 minimal".getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("b.pdf"), "%PDF-1.4 minimal".getBytes(StandardCharsets.UTF_8));

        String[] stdoutHolder = new String[1];
        runCapturingStdout(
            () -> CLIMain.run(new String[]{dir.toString()}),
            stdoutHolder);

        assertTrue(stdoutHolder[0].contains("Processed 2 PDF files in '" + dir + "'"),
            "stdout must summarize with plural 'files' when count > 1; got: "
                + stdoutHolder[0]);
    }

    /**
     * When the command line mixes a valid PDF argument with a top-level non-PDF
     * argument, the run must fail overall but only the non-PDF entry should
     * produce the user-facing error message.
     */
    @Test
    void testMixedTopLevelArgumentsReportOnlyNonPdfAndFailOverall() throws IOException {
        Path png = tempDir.resolve("note.png");
        Files.write(png, new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        Path pdf = tempDir.resolve("doc.pdf");
        Files.write(pdf, "%PDF-1.4 minimal".getBytes(StandardCharsets.UTF_8));

        String[] stdoutHolder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{pdf.toString(), png.toString()}),
            stdoutHolder);

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when any top-level argument is not a PDF");
        assertTrue(stdoutHolder[0].contains("'note.png' is not a PDF file"),
            "stdout must call out the non-PDF argument by name; got: " + stdoutHolder[0]);
    }

    /**
     * Password-protected PDF with no password supplied must produce a single
     * user-friendly error message (no verapdf stack trace) and exit non-zero.
     *
     * <p>Regression test for PDFDLOSP-9.
     */
    @Test
    void testPasswordProtectedWithoutPasswordEmitsFriendlyError() throws IOException {
        Path pdf = createPasswordProtectedPdf(tempDir.resolve("locked.pdf"), "1234");

        String[] holder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{pdf.toString()}),
            holder);

        assertNotEquals(0, exitCode, "exit code must be non-zero");
        assertTrue(holder[0].contains("'locked.pdf' is password-protected"),
            "stdout must call out the file by name and explain it is password-protected; got: " + holder[0]);
        assertTrue(holder[0].contains("--password"),
            "stdout must guide the user to the --password option; got: " + holder[0]);
        assertFalse(holder[0].contains("InvalidPasswordException"),
            "stdout must not expose internal exception type; got: " + holder[0]);
        assertFalse(holder[0].contains("at org.verapdf"),
            "stdout must not expose a stack trace; got: " + holder[0]);
    }

    /**
     * Password-protected PDF with an incorrect password must produce a single
     * user-friendly error message (no verapdf stack trace) and exit non-zero.
     *
     * <p>Regression test for PDFDLOSP-9.
     */
    @Test
    void testPasswordProtectedWithWrongPasswordEmitsFriendlyError() throws IOException {
        Path pdf = createPasswordProtectedPdf(tempDir.resolve("locked.pdf"), "1234");

        String[] holder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{pdf.toString(), "--password", "wrongpw"}),
            holder);

        assertNotEquals(0, exitCode, "exit code must be non-zero");
        assertTrue(holder[0].contains("Incorrect password for 'locked.pdf'"),
            "stdout must report incorrect password and the file name; got: " + holder[0]);
        assertFalse(holder[0].contains("InvalidPasswordException"),
            "stdout must not expose internal exception type; got: " + holder[0]);
        assertFalse(holder[0].contains("at org.verapdf"),
            "stdout must not expose a stack trace; got: " + holder[0]);
    }

    /**
     * Correct password must keep the existing success path: exit code 0 and
     * the JSON output produced next to the input. Regression guard for the
     * happy case while fixing PDFDLOSP-9.
     */
    @Test
    void testPasswordProtectedWithCorrectPasswordSucceeds() throws IOException {
        Path pdf = createPasswordProtectedPdf(tempDir.resolve("locked.pdf"), "1234");

        int exitCode = CLIMain.run(new String[]{pdf.toString(), "--password", "1234"});

        assertEquals(0, exitCode, "correct password must keep exit code 0");
        assertTrue(Files.exists(tempDir.resolve("locked.json")),
            "JSON output must be produced next to the input PDF");
    }

    private static Path createPasswordProtectedPdf(Path target, String password) throws IOException {
        try (PDDocument document = new PDDocument()) {
            document.addPage(new PDPage());
            AccessPermission permissions = new AccessPermission();
            StandardProtectionPolicy policy = new StandardProtectionPolicy(password, password, permissions);
            policy.setEncryptionKeyLength(128);
            document.protect(policy);
            document.save(target.toFile());
        }
        return target;
    }

    // --- PDFDLOSP-21: hybrid backend unavailable, stack-trace guard -------

    /**
     * When the hybrid backend is unreachable and {@code --hybrid-fallback} is
     * NOT supplied, CLIMain must surface the friendly fail-fast message
     * (including the new {@code --hybrid-fallback} hint) via the SEVERE log
     * record and must never leak a Java stack trace to stdout. Regression for
     * PDFDLOSP-21.
     */
    @Test
    void testHybridUnavailableWithoutFallbackEmitsFriendlyMessageNoStackTrace() throws IOException {
        Path testPdf = tempDir.resolve("ok.pdf");
        // Minimal but valid-enough header so the file reaches HybridDocumentProcessor.
        // PDF parsing happens after health-check on this branch.
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.save(testPdf.toFile());
        }

        // Reserve an ephemeral port and release it so connect() is refused.
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        String[] stdoutHolder = new String[1];
        StringBuilder logCapture = new StringBuilder();
        java.util.logging.Logger cliLogger = java.util.logging.Logger.getLogger(
            "org.opendataloader.pdf.cli.CLIMain");
        java.util.logging.Handler captureHandler = new java.util.logging.Handler() {
            @Override public void publish(java.util.logging.LogRecord record) {
                logCapture.append(record.getMessage()).append('\n');
                Throwable thrown = record.getThrown();
                while (thrown != null) {
                    logCapture.append(thrown).append('\n');
                    for (StackTraceElement frame : thrown.getStackTrace()) {
                        logCapture.append("\tat ").append(frame).append('\n');
                    }
                    thrown = thrown.getCause();
                }
            }
            @Override public void flush() {}
            @Override public void close() {}
        };
        cliLogger.addHandler(captureHandler);
        int exitCode;
        try {
            exitCode = (int) runCapturingStdout(() -> CLIMain.run(new String[]{
                "--hybrid", "docling-fast",
                "--hybrid-mode", "full",
                "--hybrid-url", "http://127.0.0.1:" + closedPort,
                "--output", tempDir.toString(),
                testPdf.toString()
            }), stdoutHolder);
        } finally {
            cliLogger.removeHandler(captureHandler);
        }

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when hybrid backend is unreachable and fallback is off");

        String out = stdoutHolder[0];
        assertFalse(out.contains("\tat "),
            "stdout must not contain a Java stack trace ('\\tat '); got: " + out);

        String logged = logCapture.toString();
        assertTrue(logged.contains("Hybrid server is not available"),
            "Log output should explain that the hybrid backend is unreachable; got: " + logged);
        assertTrue(logged.contains("--hybrid-fallback"),
            "Log output should include the --hybrid-fallback recovery hint; got: " + logged);
    }

    // --- PDFDLOSP-14: magic-number guard regressions ----------------------

    private static final byte[] JPEG_PREFIX = new byte[]{
        (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
        0x00, 0x10, 'J', 'F', 'I', 'F', 0x00
    };

    /**
     * A .pdf-named file whose content is not actually PDF must produce the
     * user-facing magic-number error on stdout, fail with non-zero exit, AND
     * must not leak any veraPDF internal stack trace. Regression for
     * PDFDLOSP-14.
     */
    @Test
    void testPdfExtensionWithNonPdfContentEmitsMagicNumberError() throws IOException {
        Path fakePdf = tempDir.resolve("fake.pdf");
        Files.write(fakePdf, JPEG_PREFIX);

        String[] stdoutHolder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{fakePdf.toString()}),
            stdoutHolder);

        assertNotEquals(0, exitCode,
            "Exit code must be non-zero when input content is not PDF");
        assertTrue(stdoutHolder[0].contains("'fake.pdf' is not a valid PDF file (missing %PDF- header)"),
            "stdout must contain the magic-number error; got: " + stdoutHolder[0]);
    }

    /**
     * Stack-trace leakage guard: the veraPDF internals must NEVER appear on
     * stdout for the non-PDF-content case. This is the core regression we
     * are preventing — if the catch branch is reverted or the guard moves
     * back behind PDDocument construction, this test fails.
     */
    @Test
    void testPdfExtensionWithNonPdfContentDoesNotLeakStackTrace() throws IOException {
        Path fakePdf = tempDir.resolve("fake.pdf");
        Files.write(fakePdf, JPEG_PREFIX);

        String[] stdoutHolder = new String[1];
        runCapturingStdout(
            () -> CLIMain.run(new String[]{fakePdf.toString()}),
            stdoutHolder);

        String out = stdoutHolder[0];
        assertFalse(out.toLowerCase(java.util.Locale.ROOT).contains("verapdf"),
            "Output must not contain 'verapdf'; got: " + out);
        assertFalse(out.contains("java.io.IOException:"),
            "Output must not contain 'java.io.IOException:'; got: " + out);
        assertFalse(out.contains("\tat "),
            "Output must not contain a Java stack trace ('\\tat '); got: " + out);
    }

    /**
     * A directory containing a .pdf-named non-PDF file alongside another
     * non-PDF file must (a) NOT print the top-level magic-number error to
     * stdout, (b) still exit 0 (silent skip preserves PR #496's batch-folder
     * semantics), and (c) emit a single WARNING log line so operators can
     * investigate why a file was skipped. Captures CLIMain's JUL logger
     * directly because java.util.logging routes WARNING to a ConsoleHandler
     * on stderr by default and may be suppressed entirely under --quiet.
     */
    @Test
    void testPdfExtensionNonPdfInsideDirectoryIsSilentlySkipped() throws IOException {
        Path dir = tempDir.resolve("mixed");
        Files.createDirectory(dir);
        Files.write(dir.resolve("fake.pdf"), JPEG_PREFIX);
        Files.write(dir.resolve("note.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});

        List<LogRecord> records = new ArrayList<>();
        String[] stdoutHolder = new String[1];
        int exitCode = (int) captureLogsOf(records, () -> runCapturingStdout(
            () -> CLIMain.run(new String[]{dir.toString()}),
            stdoutHolder)).intValue();

        assertEquals(0, exitCode,
            "Directory containing only invalid files must still exit 0 (silent skip)");
        assertFalse(stdoutHolder[0].contains("Error:"),
            "Directory traversal must not surface 'Error:' on stdout; got: " + stdoutHolder[0]);
        assertFalse(stdoutHolder[0].contains("missing %PDF- header"),
            "Directory traversal must not surface the magic-number error on stdout; got: "
            + stdoutHolder[0]);
        long warningMatches = records.stream().filter(r ->
                r.getLevel() == Level.WARNING
                && r.getMessage() != null
                && r.getMessage().contains("'fake.pdf'")
                && r.getMessage().contains("missing %PDF- header")).count();
        assertEquals(1L, warningMatches,
            "Exactly one WARNING log must name the offending file and the missing header; "
            + "got: " + records);
    }

    /**
     * A PDF with a valid {@code %PDF-} header but a corrupt or truncated body
     * must surface the friendly "corrupted or truncated content" error on
     * stdout, exit non-zero, AND must not leak a veraPDF stack trace. The
     * wording must also be distinct from the missing-header case so users
     * can tell the two failure modes apart.
     */
    @Test
    void testCorruptPdfShowsCorruptedFileErrorWithoutStackTrace() throws IOException {
        Path corrupt = tempDir.resolve("corrupt.pdf");
        // Valid header, but nothing else — veraPDF will fail at parse time.
        Files.write(corrupt, "%PDF-1.4\n<garbage>".getBytes(StandardCharsets.UTF_8));

        String[] stdoutHolder = new String[1];
        int exitCode = (int) runCapturingStdout(
            () -> CLIMain.run(new String[]{corrupt.toString()}),
            stdoutHolder);

        String out = stdoutHolder[0];
        assertNotEquals(0, exitCode,
            "Corrupt PDF must still fail (non-zero exit); got stdout: " + out);
        assertTrue(out.contains("'corrupt.pdf' is not a valid PDF file (corrupted or truncated content)"),
            "stdout must surface the friendly corrupted-content error; got: " + out);
        assertFalse(out.contains("missing %PDF- header"),
            "Corrupt-but-headered PDFs must NOT be misreported as missing the header; got: "
            + out);
        assertFalse(out.toLowerCase(java.util.Locale.ROOT).contains("verapdf"),
            "Output must not contain 'verapdf'; got: " + out);
        assertFalse(out.contains("java.io.IOException:"),
            "Output must not contain 'java.io.IOException:'; got: " + out);
        assertFalse(out.contains("\tat "),
            "Output must not contain a Java stack trace ('\\tat '); got: " + out);
    }

    /**
     * A corrupt-but-headered PDF inside a directory must follow the same
     * batch-folder semantics as a non-PDF-content file: WARNING log, no
     * {@code Error:} on stdout, exit 0. This mirrors
     * {@link #testPdfExtensionNonPdfInsideDirectoryIsSilentlySkipped()} for
     * the corrupted-body branch so both failure modes route through the
     * same {@link InvalidPdfFileException} handler in CLIMain.
     */
    @Test
    void testCorruptPdfInsideDirectoryIsSilentlySkipped() throws IOException {
        Path dir = tempDir.resolve("mixed-corrupt");
        Files.createDirectory(dir);
        Files.write(dir.resolve("corrupt.pdf"),
            "%PDF-1.4\n<garbage>".getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("note.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});

        List<LogRecord> records = new ArrayList<>();
        String[] stdoutHolder = new String[1];
        int exitCode = (int) captureLogsOf(records, () -> runCapturingStdout(
            () -> CLIMain.run(new String[]{dir.toString()}),
            stdoutHolder)).intValue();

        assertEquals(0, exitCode,
            "Directory traversal must exit 0 even when a child is a corrupt PDF "
            + "(silent-skip semantics); got stdout: " + stdoutHolder[0]);
        assertFalse(stdoutHolder[0].contains("Error:"),
            "Directory traversal must not surface 'Error:' on stdout; got: " + stdoutHolder[0]);
        long warningMatches = records.stream().filter(r ->
                r.getLevel() == Level.WARNING
                && r.getMessage() != null
                && r.getMessage().contains("'corrupt.pdf'")
                && r.getMessage().contains("corrupted or truncated")).count();
        assertEquals(1L, warningMatches,
            "Exactly one WARNING log must name the offending file and describe "
            + "the corrupted-content failure; got: " + records);
    }

    /**
     * Runs {@code action} with a temporary {@link Handler} attached to
     * {@link CLIMain}'s JUL logger, collecting every {@link LogRecord} into
     * {@code sink}. Restores the prior handler list and level on exit.
     *
     * <p>JUL is global; this helper assumes sequential test execution
     * (JUnit 5 + Surefire default). Returns whatever {@code action} returned.
     */
    private static <T> T captureLogsOf(List<LogRecord> sink, java.util.concurrent.Callable<T> action) {
        Logger logger = Logger.getLogger(CLIMain.class.getCanonicalName());
        Level priorLevel = logger.getLevel();
        boolean priorUseParent = logger.getUseParentHandlers();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) { sink.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        capture.setLevel(Level.ALL);
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
        try {
            return action.call();
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(priorLevel);
            logger.setUseParentHandlers(priorUseParent);
        }
    }

    @Test
    void testResolveArgumentsPrefersCommandLine() {
        String[] args = {"input.pdf"};

        assertSame(args, CLIMain.resolveArguments(args, "[\"other.pdf\"]"));
        assertSame(args, CLIMain.resolveArguments(args, null));
    }

    /**
     * On Windows the Java launcher turns non-ASCII arguments into "?", so the
     * Python wrapper passes them as JSON in OPENDATALOADER_PDF_ARGS.
     */
    @Test
    void testResolveArgumentsReadsJsonWithoutCommandLine() throws IOException {
        String[] expected = {"έγγραφο.pdf", "--markdown-page-separator", "\n--- %page-number% ---\n"};
        String json = new ObjectMapper().writeValueAsString(expected);

        assertArrayEquals(expected, CLIMain.resolveArguments(new String[0], json));
    }

    @Test
    void testResolveArgumentsRejectsValueThatIsNotArrayOfStrings() {
        for (String json : new String[]{"input.pdf", "{\"a\": 1}", "[\"input.pdf\", null]", "null",
                "[1]", "[true]", "[[\"input.pdf\"]]"}) {
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                () -> CLIMain.resolveArguments(new String[0], json), json);
            assertTrue(exception.getMessage().contains(CLIMain.ARGS_ENVIRONMENT_VARIABLE), json);
        }
    }

    /**
     * Arguments from OPENDATALOADER_PDF_ARGS keep their Unicode names, so the
     * output file and the image links in Markdown use the real names, not
     * Windows short (8.3) names.
     */
    @Test
    void testNonAsciiNamesFromEnvironmentArgumentsReachOutput() throws IOException {
        Path samplePdf = Paths.get("../../samples/pdf/1901.03003.pdf");
        assumeTrue(Files.exists(samplePdf), "Sample PDF not found");
        Path inputPdf;
        try {
            inputPdf = tempDir.resolve("έγγραφο.pdf");
        } catch (InvalidPathException exception) {
            // A POSIX JVM in a non-UTF-8 locale cannot store Greek file names
            assumeTrue(false, "File system cannot store non-ASCII file names");
            return;
        }
        Files.copy(samplePdf, inputPdf);
        Path outputDir = tempDir.resolve("έξοδος");
        Path imageDir = tempDir.resolve("εικόνες");
        String json = new ObjectMapper().writeValueAsString(new String[]{
            inputPdf.toString(),
            "--output-dir", outputDir.toString(),
            "--format", "markdown",
            "--image-output", "external",
            "--image-dir", imageDir.toString(),
            "--quiet"
        });

        int exitCode = CLIMain.run(CLIMain.resolveArguments(new String[0], json));

        assertEquals(0, exitCode);
        String markdown = Files.readString(outputDir.resolve("έγγραφο.md"), StandardCharsets.UTF_8);
        assertTrue(markdown.contains("](<εικόνες/"), "Markdown links must name the image folder");
    }

    private static String captureStdoutOf(Runnable action) {
        String[] holder = new String[1];
        runCapturingStdout(() -> {
            action.run();
            return 0;
        }, holder);
        return holder[0];
    }

    // System.setOut is JVM-global; this helper assumes sequential test
    // execution (JUnit 5 + maven-surefire default). Revisit if parallel
    // test execution is enabled — concurrent captures would interleave.
    private static long runCapturingStdout(java.util.concurrent.Callable<Integer> action, String[] stdoutHolder) {
        PrintStream originalOut = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            int exitCode = action.call();
            stdoutHolder[0] = buffer.toString(StandardCharsets.UTF_8);
            return exitCode;
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        } finally {
            System.setOut(originalOut);
        }
    }
}
