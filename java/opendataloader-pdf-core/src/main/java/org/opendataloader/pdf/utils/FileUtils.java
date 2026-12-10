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
package org.opendataloader.pdf.utils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * File utilities shared across the PDF processing pipeline.
 */
public class FileUtils {

    private static final int PDF_HEADER_SCAN_BYTES = 1024;

    private FileUtils() {
        // utility class — no instances
    }

    /**
     * Checks for the PDF header near the start of a file without parsing its contents.
     * A leading BOM or whitespace is allowed, as in the conversion input check.
     *
     * @throws IOException if the file cannot be read
     */
    public static boolean hasPdfHeader(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            byte[] header = in.readNBytes(PDF_HEADER_SCAN_BYTES);
            return new String(header, StandardCharsets.ISO_8859_1).contains("%PDF-");
        }
    }

    /**
     * Returns the base name of {@code fileName} by stripping the last extension.
     *
     * <p>Uses {@link String#lastIndexOf(int) lastIndexOf('.')} so it correctly handles:
     * <ul>
     *   <li>Uppercase extensions — {@code "my_paper.PDF"} → {@code "my_paper"}</li>
     *   <li>Multi-dot filenames — {@code "report.v1.2.pdf"} → {@code "report.v1.2"}</li>
     *   <li>No extension — {@code "myfile"} → {@code "myfile"}</li>
     *   <li>Hidden files / dot at index 0 — {@code ".hidden"} → {@code ".hidden"}</li>
     * </ul>
     *
     * @param fileName the plain file name (not a full path)
     * @return the file name without its last extension, or the original string if no
     *         extension is present or the only dot is at position 0
     */
    public static String getBaseName(String fileName) {
        int dotIndex = fileName.lastIndexOf('.');
        return dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
    }

    /**
     * Returns the name the outputs of an input file are named after: the input
     * name without a trailing {@code .pdf} in any case, or the whole input name
     * when it does not end in {@code .pdf}.
     *
     * <p>Only {@code .pdf} is removed, because a PDF may come under any name:
     * <ul>
     *   <li>{@code "my_paper.PDF"} → {@code "my_paper"}</li>
     *   <li>{@code "report.v1.2.pdf"} → {@code "report.v1.2"}</li>
     *   <li>{@code "3f2b9c1e"} → {@code "3f2b9c1e"}</li>
     *   <li>{@code "report.json"} → {@code "report.json"}, so its JSON output is
     *       {@code report.json.json} and does not overwrite the input</li>
     *   <li>{@code "report.txt"} → {@code "report.txt"}, so its outputs differ from
     *       those of {@code report.pdf}</li>
     * </ul>
     *
     * @param fileName the plain file name (not a full path)
     * @return the file name without a trailing {@code .pdf}
     */
    public static String getOutputBaseName(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).endsWith(".pdf")
            ? fileName.substring(0, fileName.length() - 4) : fileName;
    }
}
