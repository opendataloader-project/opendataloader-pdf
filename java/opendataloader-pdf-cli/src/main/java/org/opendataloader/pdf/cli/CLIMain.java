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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.cli.*;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.api.OpenDataLoaderPDF;
import org.opendataloader.pdf.api.cli.CLIOptions;
import org.opendataloader.pdf.exceptions.EncryptedTaggedPdfNotSupportedException;
import org.opendataloader.pdf.exceptions.InvalidPdfFileException;
import org.opendataloader.pdf.exceptions.TempDirectoryNotWritableException;
import org.opendataloader.pdf.utils.FileUtils;
import org.opendataloader.pdf.utils.SanitizationRuleException;
import org.verapdf.exceptions.InvalidPasswordException;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.Logger;

public class CLIMain {

    private static final Logger LOGGER = Logger.getLogger(CLIMain.class.getCanonicalName());

    private static final String HELP = "[options] <INPUT FILE OR FOLDER>...\n Options:";

    /**
     * Environment variable with the arguments as a JSON array of strings, read
     * only when the command line has no arguments. On Windows the Java launcher
     * decodes the command line with the ANSI code page of the system, so
     * characters outside it (Greek, Cyrillic, CJK on a Western-locale system)
     * become "?". The Python wrapper passes such arguments here, with non-ASCII
     * characters written as JSON escapes, so the value is ASCII.
     */
    static final String ARGS_ENVIRONMENT_VARIABLE = "OPENDATALOADER_PDF_ARGS";

    private enum InputSource { CLI_ARGUMENT, DIRECTORY_CHILD }

    /**
     * Unwinds the traversal when the environment itself is unusable, so a batch
     * run reports the cause once instead of once per file. Unchecked so it can
     * pass through {@code processDirectory} without widening its signature.
     */
    private static final class EnvironmentNotUsableException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private EnvironmentNotUsableException(Throwable cause) {
            super(cause.getMessage(), cause);
        }
    }

    /**
     * Result of processing a path: whether all files succeeded, and how many
     * PDF files were processed under it (counted recursively for directories,
     * 1 or 0 for a single file). Used by {@link #processDirectory} to print a
     * clear summary when a user-supplied folder contains no PDFs (PDFDLOSP-15).
     */
    private static final class PathResult {
        final boolean allSucceeded;
        final int pdfCount;

        PathResult(boolean allSucceeded, int pdfCount) {
            this.allSucceeded = allSucceeded;
            this.pdfCount = pdfCount;
        }
    }

    public static void main(String[] args) {
        try {
            args = resolveArguments(args, System.getenv(ARGS_ENVIRONMENT_VARIABLE));
        } catch (IllegalArgumentException exception) {
            System.out.println(exception.getMessage());
            System.exit(2);
        }
        int exitCode = run(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    /**
     * Returns the command-line arguments, or the arguments of
     * {@link #ARGS_ENVIRONMENT_VARIABLE} if the command line has none.
     *
     * @param args command-line arguments
     * @param argumentsJson value of the environment variable, or null if it is not set
     * @return the arguments to run with
     * @throws IllegalArgumentException if the value is not a JSON array of strings
     */
    static String[] resolveArguments(String[] args, String argumentsJson) {
        if (args.length > 0 || argumentsJson == null) {
            return args;
        }
        // Read a tree, not String[]: Jackson would turn 1 or true into the string "1" or "true".
        JsonNode node;
        try {
            node = new ObjectMapper().readTree(argumentsJson);
        } catch (JsonProcessingException exception) {
            node = null;
        }
        if (node == null || !node.isArray()) {
            throw new IllegalArgumentException(
                ARGS_ENVIRONMENT_VARIABLE + " must be a JSON array of strings");
        }
        String[] arguments = new String[node.size()];
        for (int i = 0; i < arguments.length; i++) {
            if (!node.get(i).isTextual()) {
                throw new IllegalArgumentException(
                    ARGS_ENVIRONMENT_VARIABLE + " must be a JSON array of strings");
            }
            arguments[i] = node.get(i).textValue();
        }
        return arguments;
    }

    /**
     * Runs the CLI with the given arguments and returns the exit code.
     *
     * @param args command-line arguments
     * @return 0 on success, non-zero on failure
     */
    static int run(String[] args) {
        Options options = CLIOptions.defineOptions();
        HelpFormatter formatter = new HelpFormatter();
        CommandLine commandLine;
        try {
            commandLine = new DefaultParser().parse(options, args);
        } catch (ParseException e) {
            System.out.println(e.getMessage());
            formatter.printHelp(HELP, options);
            return 2;
        }

        // Handle --export-options before requiring input files
        if (commandLine.hasOption(CLIOptions.EXPORT_OPTIONS_LONG_OPTION)) {
            CLIOptions.exportOptionsAsJson(System.out);
            return 0;
        }

        if (commandLine.getArgs().length < 1) {
            formatter.printHelp(HELP, options);
            return 0;
        }

        String[] arguments = commandLine.getArgs();

        Config config;
        boolean quiet;
        try {
            config = CLIOptions.createConfigFromCommandLine(commandLine);
            quiet = commandLine.hasOption(CLIOptions.QUIET_OPTION) || commandLine.hasOption("quiet");
        } catch (IllegalArgumentException exception) {
            System.out.println(exception.getMessage());
            formatter.printHelp(HELP, options);
            return 2;
        }
        // Every CLI input shares one output directory, even when it was inferred
        // from the first argument. Check the whole batch before any file writes.
        if (!config.isOutputStdout()) {
            Map<String, File> inputsByBaseName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (String argument : arguments) {
                if (reportOutputCollision(new File(argument), inputsByBaseName)) {
                    return 2;
                }
            }
        }
        configureLogging(quiet);
        boolean hasFailure = false;
        try {
            for (String argument : arguments) {
                if (!processPath(new File(argument), config, InputSource.CLI_ARGUMENT).allSucceeded) {
                    hasFailure = true;
                }
            }
        } catch (EnvironmentNotUsableException exception) {
            System.out.println("Error: " + exception.getMessage());
            return 3;
        } finally {
            // Release resources (e.g., hybrid client thread pools)
            OpenDataLoaderPDF.shutdown();
        }
        return hasFailure ? 1 : 0;
    }

    private static boolean reportOutputCollision(File file, Map<String, File> inputsByBaseName) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (reportOutputCollision(child, inputsByBaseName)) {
                        return true;
                    }
                }
            }
        } else if (isPdfFile(file) && hasPdfHeader(file)) {
            // Default Windows and macOS volumes treat names differing only by case as equal.
            String baseName = FileUtils.getOutputBaseName(file.getName());
            // Uppercase the full string so sharp s expands to SS. The JDK does not expand capital sharp s.
            String collisionKey = baseName.toUpperCase(Locale.ROOT).replace("\u1E9E", "SS");
            File previous = inputsByBaseName.putIfAbsent(collisionKey, file);
            if (previous != null && !isSameInput(previous, file)) {
                System.out.println("Error: Output filename collision for '" + previous.getPath() + "' and '"
                    + file.getPath() + "'. Both inputs would use the same output basename in the output directory.");
                return true;
            }
        }
        return false;
    }

    private static boolean hasPdfHeader(File file) {
        try {
            return FileUtils.hasPdfHeader(file.toPath());
        } catch (IOException unreadable) {
            // Let normal processing report unreadable inputs using its existing exit behavior.
            return false;
        }
    }

    private static boolean isSameInput(File first, File second) {
        try {
            return Files.isSameFile(first.toPath(), second.toPath());
        } catch (IOException unreadable) {
            // Do not suppress a collision when the inputs cannot be confirmed to be identical.
            return false;
        }
    }

    private static void configureLogging(boolean quiet) {
        if (!quiet) {
            return;
        }
        Logger rootLogger = Logger.getLogger("");
        rootLogger.setLevel(Level.OFF);
        for (Handler handler : rootLogger.getHandlers()) {
            handler.setLevel(Level.OFF);
        }
        LOGGER.setLevel(Level.OFF);
    }

    /**
     * Processes a file or directory, returning true if all files succeeded.
     *
     * <p>{@code source} distinguishes user-provided arguments
     * ({@link InputSource#CLI_ARGUMENT}) from files discovered during directory
     * traversal ({@link InputSource#DIRECTORY_CHILD}): a non-PDF given directly
     * on the command line is reported as an error, while non-PDF files inside a
     * directory are silently skipped (preserves batch-folder processing).
     */
    private static PathResult processPath(File file, Config config, InputSource source) {
        if (!file.exists()) {
            // Log the file name only, not the absolute path: WARNING lines are
            // routinely shipped to CI/centralized logging, and an absolute path
            // would leak the system username and directory layout (CWE-200).
            LOGGER.log(Level.WARNING, "File or folder '" + displayName(file) + "' not found.");
            return new PathResult(false, 0);
        }
        if (file.isDirectory()) {
            return processDirectory(file, config, source);
        }
        if (file.isFile()) {
            boolean isPdf = isPdfFile(file);
            if (source == InputSource.CLI_ARGUMENT && !isPdf) {
                System.out.println("Error: '" + file.getName()
                    + "' is not a PDF file. Input must be a PDF file or a folder containing PDF files.");
                return new PathResult(false, 0);
            }
            return new PathResult(processFile(file, config, source), isPdf ? 1 : 0);
        }
        return new PathResult(true, 0);
    }

    /**
     * Counts PDF files processed under the directory rooted at {@code file}
     * (recursively), so the CLI can surface a clear summary when a
     * user-supplied folder contains no PDFs. Without this feedback the program
     * would exit silently with status 0 and the user could not distinguish
     * "wrong folder", "empty folder", and "successful run" (PDFDLOSP-15).
     *
     * <p>The summary is only printed for folders given directly on the command
     * line ({@link InputSource#CLI_ARGUMENT}) — nested subdirectories aggregate
     * upward into the top-level count rather than each printing their own line.
     *
     * <p>The summary line is the final <em>result</em> of the run, not a log
     * entry, and is therefore intentionally emitted on stdout even under
     * {@code --quiet}. {@code --quiet} suppresses processing logs; users
     * still need to see whether anything was actually processed. The path
     * shown is {@link File#getPath()} (the literal argument the user typed,
     * e.g. {@code .} or {@code basic_images}) rather than {@link File#getName()},
     * which would be empty for {@code .} or trailing-slash inputs.
     */
    private static PathResult processDirectory(File file, Config config, InputSource source) {
        File[] children = file.listFiles();
        if (children == null) {
            // File name only — see the not-found branch above (CWE-200).
            LOGGER.log(Level.WARNING, "Unable to read folder '" + displayName(file) + "'.");
            return new PathResult(false, 0);
        }
        boolean allSucceeded = true;
        int pdfCount = 0;
        for (File child : children) {
            PathResult childResult = processPath(child, config, InputSource.DIRECTORY_CHILD);
            if (!childResult.allSucceeded) {
                allSucceeded = false;
            }
            pdfCount += childResult.pdfCount;
        }
        if (source == InputSource.CLI_ARGUMENT) {
            if (pdfCount == 0) {
                System.out.println("No PDF files found in '" + file.getPath() + "'.");
            } else {
                System.out.println("Processed " + pdfCount + " PDF file"
                    + (pdfCount == 1 ? "" : "s") + " in '" + file.getPath() + "'.");
            }
        }
        return new PathResult(allSucceeded, pdfCount);
    }

    /**
     * Processes a single PDF file.
     *
     * <p>{@code source} controls how an {@link InvalidPdfFileException} from
     * the magic-number guard is surfaced: {@link InputSource#CLI_ARGUMENT}
     * routes it to stdout as a user-facing error and fails the run;
     * {@link InputSource#DIRECTORY_CHILD} logs a WARNING and treats the file
     * as silently skipped so batch-folder runs can still exit 0.
     *
     * @param file the file to process
     * @param config the processing configuration
     * @param source whether the file came from a CLI argument or directory traversal
     * @return true if processing succeeded (or the file was a silently
     *         skipped non-PDF inside a directory), false on error.
     */
    private static boolean processFile(File file, Config config, InputSource source) {
        if (!isPdfFile(file)) {
            LOGGER.log(Level.FINE, "Skipping non-PDF file " + file.getAbsolutePath());
            return true;
        }
        try {
            OpenDataLoaderPDF.processFile(file.getAbsolutePath(), config);
            return true;
        } catch (InvalidPdfFileException invalid) {
            if (source == InputSource.CLI_ARGUMENT) {
                System.out.println("Error: " + invalid.getMessage());
                return false;
            }
            LOGGER.log(Level.WARNING, invalid.getMessage() + " Skipping.");
            return true;
        } catch (InvalidPasswordException exception) {
            String password = config.getPassword();
            String message = (password == null || password.isEmpty())
                ? "Error: '" + file.getName() + "' is password-protected. Use --password option."
                : "Error: Incorrect password for '" + file.getName() + "'.";
            System.out.println(message);
            return false;
        } catch (EncryptedTaggedPdfNotSupportedException exception) {
            System.out.println("Error: " + exception.getMessage());
            return false;
        } catch (SanitizationRuleException exception) {
            // A rule from --sanitize-rules failed on this file. Print it, also under --quiet,
            // so the user knows which rule to fix. The message has no document text.
            System.out.println("Error: '" + file.getName() + "': " + exception.getMessage());
            return false;
        } catch (TempDirectoryNotWritableException exception) {
            // Environment failure, not a problem with this file: every remaining
            // file would fail the same way. Abort instead of repeating it per file.
            throw new EnvironmentNotUsableException(exception);
        } catch (Exception exception) {
            LOGGER.log(Level.SEVERE, "Exception during processing file " + file.getAbsolutePath() + ": " +
                exception.getMessage());
            return false;
        } finally {
            StaticContainers.closeImagesUtils();
        }
    }

    private static boolean isPdfFile(File file) {
        if (!file.isFile()) {
            return false;
        }
        String name = file.getName();
        return name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    /**
     * Returns the file name without its parent directories, so WARNING logs do
     * not disclose the absolute path (and with it the system username and
     * directory layout). Falls back to the literal path when the name is empty
     * (e.g. {@code .} or a filesystem root) so the message is never blank.
     */
    private static String displayName(File file) {
        String name = file.getName();
        return name.isEmpty() ? file.getPath() : name;
    }
}
