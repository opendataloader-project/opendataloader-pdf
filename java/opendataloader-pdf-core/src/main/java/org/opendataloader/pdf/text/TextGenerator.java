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
package org.opendataloader.pdf.text;

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.entities.SemanticFormField;
import org.opendataloader.pdf.utils.FileUtils;
import org.opendataloader.pdf.utils.Ligatures;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;

import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Generates a plain text representation of the extracted PDF contents.
 */
public class TextGenerator implements Closeable {

    private static final Logger LOGGER = Logger.getLogger(TextGenerator.class.getCanonicalName());
    private static final String INDENT = "  ";

    private final java.io.Writer textWriter;
    private final String textFileName;
    private final String lineSeparator = System.lineSeparator();
    private final String textPageSeparator;
    /**
     * Page numbers (1-based) selected by --pages; an empty set means all pages.
     * Sourced from the raw {@link Config#getPageNumbers()} list (not the
     * validated set built by {@code DocumentProcessor.getValidPageNumbers}).
     * Safe to compare against {@code pageIndex + 1} because the surrounding
     * loop is bounded by the document's actual page count, so out-of-range
     * values from the raw list are never tested for membership.
     */
    private final Set<Integer> selectedPageNumbers;
    private final boolean includeHeaderFooter;

    /**
     * Opens {@code <name>.txt} in the output folder, where {@code <name>} is
     * {@link FileUtils#getOutputBaseName(String)} of the input name.
     *
     * @param inputPdf the input PDF, which names the output
     * @param config the configuration settings
     * @throws IOException if the text file cannot be created
     */
    public TextGenerator(File inputPdf, Config config) throws IOException {
        String cutPdfFileName = inputPdf.getName();
        this.textFileName = config.getOutputFolder() + File.separator + FileUtils.getOutputBaseName(cutPdfFileName) + ".txt";
        this.textWriter = new FileWriter(textFileName, StandardCharsets.UTF_8);
        this.textPageSeparator = config.getTextPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
    }

    /**
     * Creates a TextGenerator that writes to an arbitrary Writer (e.g., stdout).
     */
    public TextGenerator(java.io.Writer writer, Config config) {
        this.textFileName = null;
        this.textWriter = writer;
        this.textPageSeparator = config.getTextPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
    }

    public void writeToText(List<List<IObject>> contents) {
        try {
            for (int pageIndex = 0; pageIndex < contents.size(); pageIndex++) {
                if (selectedPageNumbers.isEmpty() || selectedPageNumbers.contains(pageIndex + 1)) {
                    writePageSeparator(pageIndex);
                }
                List<IObject> pageContents = contents.get(pageIndex);
                writeContents(pageContents, 0);
                if (pageIndex < contents.size() - 1) {
                    textWriter.write(lineSeparator);
                }
            }
            LOGGER.log(Level.INFO, "Created {0}", textFileName);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Unable to create text output: " + e.getMessage());
        }
    }

    private void writePageSeparator(int pageIndex) throws IOException {
        if (!textPageSeparator.isEmpty()) {
            textWriter.write(textPageSeparator.contains(Config.PAGE_NUMBER_STRING)
                ? textPageSeparator.replace(Config.PAGE_NUMBER_STRING, String.valueOf(pageIndex + 1))
                : textPageSeparator);
            textWriter.write(lineSeparator);
        }
    }

    private void writeContents(List<IObject> contents, int indentLevel) throws IOException {
        boolean first = true;
        for (IObject content : contents) {
            if (isLabelFromDesc(content)) {
                continue;
            }
            if (!first) {
                textWriter.write(lineSeparator);
            }
            write(content, indentLevel);
            first = false;
        }
    }

    private void write(IObject object, int indentLevel) throws IOException {
        if (object instanceof SemanticHeaderOrFooter) {
            if (includeHeaderFooter) {
                writeHeaderOrFooter((SemanticHeaderOrFooter) object, indentLevel);
            }
        } else if (object instanceof SemanticHeading) {
            writeMultiline(((SemanticHeading) object).getValue(), indentLevel);
        } else if (object instanceof SemanticParagraph) {
            writeMultiline(((SemanticParagraph) object).getValue(), indentLevel);
        } else if (object instanceof SemanticTextNode) {
            writeMultiline(((SemanticTextNode) object).getValue(), indentLevel);
        } else if (object instanceof PDFList) {
            writeList((PDFList) object, indentLevel);
        } else if (object instanceof SemanticTOC) {
            writeTOC((SemanticTOC) object, indentLevel);
        } else if (object instanceof TableBorder) {
            writeTable((TableBorder) object, indentLevel);
        }
    }

    private void writeHeaderOrFooter(SemanticHeaderOrFooter headerOrFooter, int indentLevel) throws IOException {
        writeContents(headerOrFooter.getContents(), indentLevel);
    }

    private void writeList(PDFList list, int indentLevel) throws IOException {
        for (ListItem item : list.getListItems()) {
            writeMultiline(item.toString(), indentLevel);
            if (!item.getContents().isEmpty()) {
                writeContents(item.getContents(), indentLevel + 1);
            }
        }
    }

    private void writeTOC(SemanticTOC toc, int indentLevel) throws IOException {
        for (IObject item : toc.getTOCItems()) {
            if (item instanceof SemanticTOC) {
                writeTOC((SemanticTOC)item, indentLevel + 1);
            } else if (item instanceof SemanticTOCI) {
                SemanticTOCI tocItem = (SemanticTOCI) item;
                writeMultiline(tocItem.toString(), indentLevel);
                if (!tocItem.getContents().isEmpty()) {
                    writeContents(tocItem.getContents(), indentLevel + 1);
                }
            }
        }
    }

    private void writeTable(TableBorder table, int indentLevel) throws IOException {
        String indent = indent(indentLevel);
        TableBorderRow[] rows = table.getRows();
        for (int rowNumber = 0; rowNumber < rows.length; rowNumber++) {
            String rowText = cellTexts(rows[rowNumber], rowNumber)
                .collect(Collectors.joining("\t"));
            if (rowText.isEmpty()) {
                continue;
            }
            textWriter.write(indent);
            textWriter.write(rowText);
            textWriter.write(lineSeparator);
        }
    }

    /**
     * The non-empty texts of the cells of a row, in column order. A cell that spans rows or columns is at each
     * position it covers; its text is taken only at the position where it starts, as the Markdown and HTML
     * writers do (#968).
     */
    private Stream<String> cellTexts(TableBorderRow row, int rowNumber) {
        TableBorderCell[] cells = row.getCells();
        return IntStream.range(0, cells.length)
            .filter(colNumber -> cells[colNumber] != null
                && cells[colNumber].getRowNumber() == rowNumber && cells[colNumber].getColNumber() == colNumber)
            .mapToObj(colNumber -> compactWhitespace(collectPlainText(cells[colNumber].getContents())))
            .filter(text -> !text.isEmpty());
    }

    private String collectPlainText(List<IObject> contents) {
        StringBuilder builder = new StringBuilder();
        for (IObject content : contents) {
            String piece = extractPlainText(content);
            if (piece.isEmpty()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(piece);
        }
        return builder.toString();
    }

    /** True for a form field whose label is the Desc attribute, not text of the page (#929). */
    private static boolean isLabelFromDesc(IObject content) {
        return content instanceof SemanticFormField && !((SemanticFormField) content).isLabelOnPage();
    }

    private String extractPlainText(IObject content) {
        if (isLabelFromDesc(content)) {
            return "";
        }
        if (content instanceof SemanticHeaderOrFooter) {
            if (includeHeaderFooter) {
                return collectPlainText(((SemanticHeaderOrFooter) content).getContents());
            }
            return "";
        } else if (content instanceof SemanticHeading) {
            return sanitize(((SemanticHeading) content).getValue());
        } else if (content instanceof SemanticParagraph) {
            return sanitize(((SemanticParagraph) content).getValue());
        } else if (content instanceof SemanticTextNode) {
            return sanitize(((SemanticTextNode) content).getValue());
        } else if (content instanceof PDFList) {
            PDFList list = (PDFList) content;
            // The text of an item is in its lines, and only nested content is in its contents, as in writeList.
            return list.getListItems().stream()
                .map(item -> compactWhitespace(item.toString() + " " + collectPlainText(item.getContents())))
                .filter(text -> !text.isEmpty())
                .collect(Collectors.joining(" "));
        } else if (content instanceof TableBorder) {
            TableBorder table = (TableBorder) content;
            TableBorderRow[] rows = table.getRows();
            return IntStream.range(0, rows.length)
                .mapToObj(rowNumber -> cellTexts(rows[rowNumber], rowNumber).collect(Collectors.joining(" ")))
                .filter(text -> !text.isEmpty())
                .collect(Collectors.joining(" "));
        }
        return "";
    }

    private void writeMultiline(String value, int indentLevel) throws IOException {
        if (value == null) {
            return;
        }
        String sanitized = sanitize(value);
        String indent = indent(indentLevel);
        String[] lines = sanitized.split("\r?\n", -1);
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            textWriter.write(indent);
            textWriter.write(line);
            textWriter.write(lineSeparator);
        }
    }

    private String indent(int level) {
        if (level <= 0) {
            return "";
        }
        return INDENT.repeat(level);
    }

    private String sanitize(String value) {
        // U+0000 comes from a <0000> ToUnicode entry. Leave it out, as the Markdown, HTML, and JSON
        // writers do: a space here gave two spaces before a line break (#767).
        return value == null ? "" : Ligatures.expand(value).replace("\u0000", "");
    }

    private String compactWhitespace(String value) {
        if (value == null) {
            return "";
        }
        String sanitized = sanitize(value);
        return sanitized.replaceAll("\\s+", " ").trim();
    }

    @Override
    public void close() throws IOException {
        if (textWriter != null) {
            textWriter.close();
        }
    }
}
