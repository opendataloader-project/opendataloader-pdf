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
package org.opendataloader.pdf.markdown;

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.SemanticFormField;
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.opendataloader.pdf.utils.Base64ImageUtils;
import org.opendataloader.pdf.utils.ContentSanitizer;
import org.opendataloader.pdf.utils.FileUtils;
import org.opendataloader.pdf.utils.GeneratorUtils;
import org.opendataloader.pdf.utils.ImagesUtils;
import org.opendataloader.pdf.utils.OutputType;
import org.opendataloader.pdf.utils.TextLinks;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.content.*;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.StreamInfo;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;

import java.io.Closeable;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MarkdownGenerator implements Closeable {

    protected static final Logger LOGGER = Logger.getLogger(MarkdownGenerator.class.getCanonicalName());
    protected final java.io.Writer markdownWriter;
    /** The writer under {@link #markdownWriter}: it indents the nested lists of a list item. */
    private final IndentingWriter indentingWriter;
    protected final String markdownFileName;
    protected int tableNesting = 0;
    protected boolean isImageSupported;
    protected String markdownPageSeparator;
    /**
     * Page numbers (1-based) selected by --pages; an empty set means all pages.
     * Sourced from the raw {@link Config#getPageNumbers()} list (not the
     * validated set built by {@code DocumentProcessor.getValidPageNumbers}).
     * Safe to compare against {@code pageNumber + 1} because the surrounding
     * loop is bounded by the document's actual page count, so out-of-range
     * values from the raw list are never tested for membership.
     */
    protected final Set<Integer> selectedPageNumbers;
    protected boolean embedImages = false;
    protected String imageFormat = Config.IMAGE_FORMAT_PNG;
    protected boolean includeHeaderFooter = false;
    protected static final String strikethroughTextMD = "~~";
    private static final Pattern LEADING_HEADING_OR_BULLET_MARKER = Pattern.compile("^( {0,3})(?=(?:#{1,6}|[-+*])(?:[ \\t\\n]|$))");
    private static final Pattern LEADING_ORDERED_LIST_MARKER = Pattern.compile("^( {0,3}\\d{1,9})(?=[.)](?:[ \\t\\n]|$))");
    protected static final String LIST_SEPARATOR_MD = "<!-- -->";
    private static final Pattern ORDERED_LABEL = Pattern.compile("(\\d{1,9})([.)])");
    private static final Pattern ORDERED_LIST_ITEM_START = Pattern.compile("^ {0,3}\\d{1,9}([.)])(?:[ \\t\\n]|$)");
    protected boolean useStructTree = false;
    /**
     * The delimiter ({@code .} or {@code )}) of the ordered list that the Markdown written so far ends in, or null.
     * CommonMark continues that list with the next ordered list item that has the same delimiter, also after blank
     * lines. Only a block that is not a list item ends it (CommonMark 0.31.2, 5.3). A block that writes nothing, as
     * an image whose file is not written, keeps it.
     */
    private String openOrderedListDelimiter = null;
    /** Whether that list is a tagged list that {@link #getOrderedListMarkers} wrote as an ordered list. */
    private boolean isOpenOrderedListTagged = false;
    /**
     * Stands for an image in the text of a line until the text is escaped (#642). It is a noncharacter, which
     * Unicode keeps for internal use, so the text of a document does not have it.
     */
    /** The GFM task list marker of a check box or a radio button that is on, and of one that is not (#929). */
    private static final String TASK_CHECKED = "[x]";
    private static final String TASK_UNCHECKED = "[ ]";
    /** A "|" in the text of a pipe table cell, escaped so that it does not end the cell. */
    private static final String ESCAPED_TABLE_COLUMN_SEPARATOR = "\\" + MarkdownSyntax.TABLE_COLUMN_SEPARATOR;
    private static final char INLINE_IMAGE = '\uFDD0';
    /**
     * An image in a line is at most this many times as high as the font size of the line. A line that is higher
     * than this is not written across the page, and holds no image.
     */
    private static final double MAX_INLINE_IMAGE_HEIGHT = 2;
    /**
     * An image in a line is at most this many font sizes before the first word or after the last word, about the
     * width of a space. An image a column gap away is in the next column.
     */
    private static final double MAX_INLINE_IMAGE_DISTANCE = 0.5;
    /** The images in a line of the page that is written, in the order of their centres, by line. */
    private final Map<TextLine, List<ImageChunk>> inlineImagesByLine = new IdentityHashMap<>();
    private final Set<ImageChunk> inlineImages = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The Markdown of the images that the text being written stands for, in order. */
    private final Deque<String> pendingInlineImages = new ArrayDeque<>();
    /** The link of --include-links that the text being written ends in (see {@link TextLinks.OpenLink}). */
    private final TextLinks.OpenLink openLink = new TextLinks.OpenLink();

    /**
     * Opens {@code <name>.md} in the output folder, where {@code <name>} is
     * {@link FileUtils#getOutputBaseName(String)} of the input name.
     *
     * @param inputPdf the input PDF, which names the output
     * @param config the configuration settings
     * @throws IOException if the Markdown file cannot be created
     */
    MarkdownGenerator(File inputPdf, Config config) throws IOException {
        String cutPdfFileName = inputPdf.getName();
        this.markdownFileName = config.getOutputFolder() + File.separator + FileUtils.getOutputBaseName(cutPdfFileName) + ".md";
        this.indentingWriter = new IndentingWriter(new FileWriter(markdownFileName, StandardCharsets.UTF_8));
        this.markdownWriter = indentingWriter;
        this.isImageSupported = !config.isImageOutputOff() && config.isGenerateMarkdown();
        this.markdownPageSeparator = config.getMarkdownPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.embedImages = config.isEmbedImages();
        this.imageFormat = config.getImageFormat();
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
        this.useStructTree = config.isUseStructTree();
    }

    /**
     * Creates a MarkdownGenerator that writes to an arbitrary Writer (e.g., stdout).
     */
    public MarkdownGenerator(java.io.Writer writer, Config config) {
        this.markdownFileName = null;
        this.indentingWriter = new IndentingWriter(writer);
        this.markdownWriter = indentingWriter;
        this.isImageSupported = false;
        this.markdownPageSeparator = config.getMarkdownPageSeparator();
        this.selectedPageNumbers = new HashSet<>(config.getPageNumbers());
        this.embedImages = false;
        this.imageFormat = config.getImageFormat();
        this.includeHeaderFooter = config.isIncludeHeaderFooter();
        this.useStructTree = config.isUseStructTree();
    }

    public void writeToMarkdown(List<List<IObject>> contents) {
        try {
            for (int pageNumber = 0; pageNumber < StaticContainers.getDocument().getNumberOfPages(); pageNumber++) {
                if (selectedPageNumbers.isEmpty() || selectedPageNumbers.contains(pageNumber + 1)) {
                    writePageSeparator(pageNumber);
                }
                findInlineImages(contents.get(pageNumber));
                for (IObject content : contents.get(pageNumber)) {
                    if (!isSupportedContent(content)) {
                        continue;
                    }
                    this.write(content);
                    writeContentsSeparator();
                }
            }

            LOGGER.log(Level.INFO, "Created {0}", markdownFileName);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Unable to create markdown output: " + e.getMessage());
        }
    }

    protected void writePageSeparator(int pageNumber) throws IOException {
        if (!markdownPageSeparator.isEmpty()) {
            markdownWriter.write(markdownPageSeparator.contains(Config.PAGE_NUMBER_STRING)
                ? markdownPageSeparator.replace(Config.PAGE_NUMBER_STRING, String.valueOf(pageNumber + 1))
                : markdownPageSeparator);
            writeContentsSeparator();
        }
    }

    protected boolean isSupportedContent(IObject content) {
        if (content instanceof SemanticHeaderOrFooter) {
            return includeHeaderFooter;
        }
        return content instanceof SemanticTextNode || // Heading, Paragraph etc...
            content instanceof SemanticFormula ||
            content instanceof SemanticPicture ||
            content instanceof TableBorder ||
            content instanceof PDFList ||
            content instanceof SemanticTOC ||
            (content instanceof ImageChunk && isImageSupported && !inlineImages.contains(content));
    }

    /**
     * Finds the images of the page that are in a line of text, as the icon of a button in a sentence (#642).
     * Such an image is written in its line, not as a block.
     *
     * @param pageContents The contents of the page
     */
    private void findInlineImages(List<IObject> pageContents) {
        inlineImagesByLine.clear();
        inlineImages.clear();
        if (!isImageSupported) {
            return;
        }
        List<ImageChunk> images = new ArrayList<>();
        List<TextLine> lines = new ArrayList<>();
        collectImagesAndLines(pageContents, images, lines);
        for (ImageChunk image : images) {
            TextLine line = getLineOfImage(image, lines);
            if (line != null) {
                inlineImagesByLine.computeIfAbsent(line, key -> new ArrayList<>()).add(image);
                inlineImages.add(image);
            }
        }
        for (List<ImageChunk> lineImages : inlineImagesByLine.values()) {
            lineImages.sort(Comparator.comparingDouble(MarkdownGenerator::getCenterX));
        }
    }

    /** Collects the images and the lines of text that this writer writes, also in lists, tables, and headers. */
    private void collectImagesAndLines(List<IObject> contents, List<ImageChunk> images, List<TextLine> lines) {
        for (IObject content : contents) {
            if (content instanceof ImageChunk) {
                images.add((ImageChunk) content);
            } else if (content instanceof SemanticHeaderOrFooter) {
                if (includeHeaderFooter) {
                    collectImagesAndLines(((SemanticHeaderOrFooter) content).getContents(), images, lines);
                }
            } else if (content instanceof SemanticTextNode) {
                for (TextColumn column : ((SemanticTextNode) content).getColumns()) {
                    lines.addAll(column.getLines());
                }
            } else if (content instanceof PDFList) {
                for (ListItem item : ((PDFList) content).getListItems()) {
                    lines.addAll(item.getLines());
                    collectImagesAndLines(item.getContents(), images, lines);
                }
            } else if (content instanceof TableBorder) {
                TableBorder table = (TableBorder) content;
                for (int rowNumber = 0; rowNumber < table.getNumberOfRows(); rowNumber++) {
                    for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
                        TableBorderCell cell = table.getRow(rowNumber).getCell(colNumber);
                        if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                            collectImagesAndLines(cell.getContents(), images, lines);
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns the line that holds the image, or null. The centre of the image is in the height of the line, the
     * line and the image are at most {@link #MAX_INLINE_IMAGE_HEIGHT} times as high as the font size of the line,
     * and the image is in the line or at most {@link #MAX_INLINE_IMAGE_DISTANCE} font sizes before its first word
     * or after its last word. Of two such lines, the nearer one.
     */
    private static TextLine getLineOfImage(ImageChunk image, List<TextLine> lines) {
        double centerY = (image.getBottomY() + image.getTopY()) / 2;
        TextLine nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (TextLine line : lines) {
            double fontSize = line.getFontSize();
            if (!Objects.equals(line.getPageNumber(), image.getPageNumber()) || line.getTextChunks().isEmpty()
                    || fontSize <= 0 || line.getHeight() > MAX_INLINE_IMAGE_HEIGHT * fontSize
                    || centerY < line.getBottomY() || centerY > line.getTopY()
                    || image.getHeight() > MAX_INLINE_IMAGE_HEIGHT * fontSize) {
                continue;
            }
            double distance = Math.max(0, Math.max(line.getLeftX() - image.getRightX(), image.getLeftX() - line.getRightX()));
            if (distance <= MAX_INLINE_IMAGE_DISTANCE * fontSize && distance < nearestDistance) {
                nearest = line;
                nearestDistance = distance;
            }
        }
        return nearest;
    }

    private static double getCenterX(ImageChunk image) {
        return (image.getLeftX() + image.getRightX()) / 2;
    }

    protected void writeContentsSeparator() throws IOException {
        writeLineBreak();
        writeLineBreak();
    }

    protected void write(IObject object) throws IOException {
        if (object instanceof SemanticHeaderOrFooter) {
            writeHeaderOrFooter((SemanticHeaderOrFooter) object);
        } else if (object instanceof SemanticPicture) {
            writePicture((SemanticPicture) object);
        } else if (object instanceof ImageChunk) {
            writeImage((ImageChunk) object);
        } else if (object instanceof SemanticFormula) {
            endOrderedList();
            writeFormula((SemanticFormula) object);
        } else if (object instanceof SemanticHeading) {
            writeHeading((SemanticHeading) object);
        } else if (object instanceof SemanticFormField) {
            writeFormField((SemanticFormField) object);
        } else if (object instanceof SemanticParagraph) {
            writeParagraph((SemanticParagraph) object);
        } else if (object instanceof SemanticTextNode) {
            writeSemanticTextNode((SemanticTextNode) object);
        } else if (object instanceof TableBorder) {
            endOrderedList();
            writeTable((TableBorder) object);
        } else if (object instanceof PDFList) {
            writeList((PDFList) object);
        } else if (object instanceof SemanticTOC) {
            endOrderedList();
            writeTOC((SemanticTOC) object);
        }
    }

    /** Notes that a block that is not an ordered list item is written, so no ordered list is open. */
    private void endOrderedList() {
        openOrderedListDelimiter = null;
        isOpenOrderedListTagged = false;
    }

    /**
     * Writes an HTML comment that ends the open ordered list, so that CommonMark does not continue it with the
     * next ordered list item and the viewer shows the number of that item.
     */
    private void writeOrderedListSeparator() throws IOException {
        markdownWriter.write(LIST_SEPARATOR_MD);
        writeContentsSeparator();
    }

    /**
     * Wraps an image relative path as a CommonMark angle-bracket link destination
     * (`<...>`). The bare form `(my paper.png)` is terminated by the first space or
     * unbalanced parenthesis, so paths inheriting filenames with spaces, parens, or
     * brackets break in renderers (#405). The angle-bracket form is the
     * spec-recommended way to embed such paths and lets the on-disk path stay
     * byte-identical to the rendered link, which preserves user intent for both the
     * default `<stem>_images/` directory and any `--image-dir` value.
     *
     * Only `<`, `>`, and `\` are reserved inside the angle-bracket form; escape
     * those with a backslash. Newlines have no representable form in a link
     * destination — replace them with spaces so the destination stays well-formed.
     */
    static String formatMarkdownLinkDestination(String path) {
        if (path == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(path.length() + 2);
        sb.append('<');
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '<' || c == '>' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c == '\n' || c == '\r') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        sb.append('>');
        return sb.toString();
    }

    protected void writeImage(ImageChunk image) {
        String imageString = getImageMarkdown(image);
        if (imageString != null) {
            endOrderedList();
            try {
                markdownWriter.write(imageString);
            } catch (IOException e) {
                LOGGER.log(Level.WARNING, "Unable to write image for markdown output: " + e.getMessage());
            }
        }
    }

    /**
     * Returns the Markdown of the image, or null if its file is not there or cannot be embedded.
     */
    private String getImageMarkdown(ImageChunk image) {
        String absolutePath = getImageFilePath(image.getIndex());
        String relativePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectoryName(), "/", image.getIndex(), imageFormat);

        if (!ImagesUtils.isImageFileExists(absolutePath)) {
            return null;
        }
        String imageSource;
        if (embedImages) {
            File imageFile = new File(absolutePath);
            imageSource = Base64ImageUtils.toDataUri(imageFile, imageFormat);
            if (imageSource == null) {
                LOGGER.log(Level.WARNING, "Failed to convert image to Base64: {0}", absolutePath);
                return null;
            }
        } else {
            imageSource = formatMarkdownLinkDestination(relativePath);
        }
        // No "image N" fallback: PDF/UA forbids false alternatives,
        // and an empty Markdown alt lets screen readers skip the
        // image as a decorative element rather than reading a
        // meaningless synthetic label.
        String altText = (image instanceof EnrichedImageChunk && ((EnrichedImageChunk) image).hasDescription())
                ? ((EnrichedImageChunk) image).sanitizeDescription()
                : "";
        return String.format(MarkdownSyntax.IMAGE_FORMAT, getCorrectMarkdownString(altText), imageSource);
    }

    /**
     * Writes a SemanticPicture with its description as alt text.
     *
     * @param picture The picture to write
     */
    protected void writePicture(SemanticPicture picture) {
        try {
            String absolutePath = getImageFilePath(picture.getPictureIndex());
            String relativePath = String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectoryName(), "/", picture.getPictureIndex(), imageFormat);

            if (ImagesUtils.isImageFileExists(absolutePath)) {
                String imageSource;
                if (embedImages) {
                    File imageFile = new File(absolutePath);
                    imageSource = Base64ImageUtils.toDataUri(imageFile, imageFormat);
                    if (imageSource == null) {
                        LOGGER.log(Level.WARNING, "Failed to convert image to Base64: {0}", absolutePath);
                    }
                } else {
                    imageSource = formatMarkdownLinkDestination(relativePath);
                }
                if (imageSource != null) {
                    String altText = picture.hasDescription()
                            ? picture.sanitizeDescription()
                            : "";
                    String imageString = String.format(MarkdownSyntax.IMAGE_FORMAT, getCorrectMarkdownString(altText), imageSource);
                    endOrderedList();
                    markdownWriter.write(imageString);
                }
            }
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Unable to write picture for markdown output: " + e.getMessage());
        }
    }

    /**
     * Writes a formula in LaTeX format wrapped in $$ delimiters.
     *
     * @param formula The formula to write
     */
    protected void writeFormula(SemanticFormula formula) throws IOException {
        markdownWriter.write(MarkdownSyntax.MATH_BLOCK_START);
        markdownWriter.write(MarkdownSyntax.LINE_BREAK);
        markdownWriter.write(formula.getLatex());
        markdownWriter.write(MarkdownSyntax.LINE_BREAK);
        markdownWriter.write(MarkdownSyntax.MATH_BLOCK_END);
    }

    protected void writeHeaderOrFooter(SemanticHeaderOrFooter headerOrFooter) throws IOException {
        for (IObject content : headerOrFooter.getContents()) {
            if (isSupportedContent(content)) {
                write(content);
                writeContentsSeparator();
            }
        }
    }

    protected void writeList(PDFList list) throws IOException {
        List<String> orderedMarkers = getOrderedListMarkers(list);
        String delimiter = orderedMarkers == null ? null : getOrderedListDelimiter(orderedMarkers.get(0));
        if (delimiter != null && delimiter.equals(openOrderedListDelimiter)) {
            // CommonMark would continue the open ordered list (a list before, or a paragraph that starts with a
            // number) and take its start number, so a comment ends it.
            writeOrderedListSeparator();
        }
        List<ListItem> items = list.getListItems();
        for (int index = 0; index < items.size(); index++) {
            ListItem item = items.get(index);
            if (!isInsideTable()) {
                if (orderedMarkers == null) {
                    endOrderedList();
                }
                markdownWriter.write(orderedMarkers != null ? orderedMarkers.get(index) : MarkdownSyntax.LIST_ITEM);
                markdownWriter.write(MarkdownSyntax.SPACE);
            }
            List<IObject> itemContents = item.getContents();
            SemanticFormField field = getFieldOfItemWithoutText(item);
            String writtenText;
            if (field != null) {
                // The item has no text of its own: its field took the label (#952). The field is the task list
                // item of the list, so it is written in the place of the item text, and the other contents (for
                // example an image of the bullet) follow it.
                writtenText = (field.isChecked() ? TASK_CHECKED : TASK_UNCHECKED) + MarkdownSyntax.SPACE
                    + replaceInlineImages(getCorrectMarkdownString(getFormFieldLabel(field)));
                itemContents = new ArrayList<>(itemContents);
                itemContents.remove(field);
            } else {
                String itemText;
                if (orderedMarkers != null) {
                    itemText = escapeLeadingBlockMarker(stripLeadingWhitespace(getTextWithoutLabel(item)));
                } else if (!isInsideTable() && NumberingStyleNames.UNORDERED.equals(list.getNumberingStyle())) {
                    String textWithoutLabel = getTextWithoutLabel(item);
                    itemText = escapeLeadingBlockMarker(useStructTree ? stripLeadingWhitespace(textWithoutLabel)
                            : textWithoutLabel);
                } else {
                    itemText = endLink(GeneratorUtils.getTextFromLines(item.getLines(), this::appendLine));
                }
                writtenText = replaceInlineImages(getCorrectMarkdownString(itemText));
            }
            markdownWriter.write(writtenText);
            // In a table cell, the cell separates its contents, so a list does not end with a line break of its
            // own: one after its last item, or after the contents of that item, ended the cell with <br>.
            boolean lastInCell = isInsideTable() && index == items.size() - 1;
            boolean hasContents = lastInCell
                ? itemContents.stream().anyMatch(this::isSupportedContent)
                : !itemContents.isEmpty();
            if (!lastInCell || hasContents) {
                writeLineBreak();
            }

            if (hasContents) {
                writeLineBreak();
                // CommonMark keeps a block in the item only when it is indented to the start of the item text.
                // Only the nested lists before the first other block are indented: the list processor can give
                // an item text that is not its own (#876), and an indent would put that text in the item.
                int nestedLists = isInsideTable() ? 0 : countLeadingLists(itemContents);
                if (nestedLists > 0) {
                    String marker = orderedMarkers != null ? orderedMarkers.get(index) : MarkdownSyntax.LIST_ITEM;
                    indentingWriter.indent(getContentColumn(marker, writtenText));
                    try {
                        writeContents(itemContents.subList(0, nestedLists), false);
                    } finally {
                        indentingWriter.outdent();
                    }
                }
                writeContents(itemContents.subList(nestedLists, itemContents.size()), lastInCell);
            }
        }
        if (delimiter != null) {
            openOrderedListDelimiter = delimiter;
            isOpenOrderedListTagged = true;
        }
    }

    /**
     * Returns the delimiter of the ordered list item that the text starts with, as CommonMark reads it at the start
     * of a line, or null.
     */
    private static String getOrderedListDelimiter(String text) {
        Matcher matcher = ORDERED_LIST_ITEM_START.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    /**
     * The Markdown ordered list markers of a tagged list, or {@code null} if the list is written
     * with {@code -} markers. A list is written as a Markdown ordered list only when its
     * {@code /ListNumbering} gives an ordered style and the labels are {@code 1.}, {@code 2.}, ...
     * (or {@code 1)}, ...) without gaps, so that a CommonMark viewer shows the number of each label.
     * Items with nested contents keep the {@code -} marker, because only their nested lists are indented.
     */
    protected List<String> getOrderedListMarkers(PDFList list) {
        String numberingStyle = list.getNumberingStyle();
        if (!useStructTree || isInsideTable() || numberingStyle == null
                || NumberingStyleNames.UNKNOWN.equals(numberingStyle)
                || NumberingStyleNames.UNORDERED.equals(numberingStyle)) {
            return null;
        }
        List<String> markers = new ArrayList<>();
        long expectedNumber = -1;
        String delimiter = null;
        for (ListItem item : list.getListItems()) {
            if (!item.getContents().isEmpty() || item.getLines().isEmpty()) {
                return null;
            }
            String firstLine = item.getFirstLine().getValue();
            int labelEnd = getLabelEnd(item);
            if (labelEnd <= 0 || labelEnd > firstLine.length()) {
                return null;
            }
            Matcher matcher = ORDERED_LABEL.matcher(firstLine.substring(0, labelEnd).trim());
            if (!matcher.matches()) {
                return null;
            }
            long number = Long.parseLong(matcher.group(1));
            if ((expectedNumber >= 0 && number != expectedNumber)
                    || (delimiter != null && !delimiter.equals(matcher.group(2)))) {
                return null;
            }
            delimiter = matcher.group(2);
            expectedNumber = number + 1;
            markers.add(number + delimiter);
        }
        return markers.isEmpty() ? null : markers;
    }

    private static String stripLeadingWhitespace(String text) {
        int start = 0;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        return text.substring(start);
    }

    /**
     * Returns the number of characters of the label at the start of the text of a list item. The label length
     * of the item counts the characters before sanitization. A replacement of the sanitizer keeps the stream
     * infos of the text that it replaced, so it counts as the length of that text. A replacement that starts in
     * the label and ends in the body stays in the item text.
     *
     * @param item The list item
     * @return the number of characters to remove from the start of the item text
     */
    private static int getLabelEnd(ListItem item) {
        int remaining = item.getLabelLength();
        if (remaining <= 0 || item.getLines().isEmpty()) {
            return 0;
        }
        int end = 0;
        for (TextChunk chunk : item.getFirstLine().getTextChunks()) {
            int valueLength = chunk.getValue().length();
            int replacedLength = getReplacedLength(chunk);
            int length = replacedLength < 0 ? valueLength : replacedLength;
            if (length > remaining) {
                return replacedLength < 0 ? end + remaining : end;
            }
            end += valueLength;
            remaining -= length;
            if (remaining == 0) {
                break;
            }
        }
        return end;
    }

    /**
     * Returns the length of the text that a replacement of the sanitizer replaced, or -1 if the chunk is not a
     * replacement. A longer replacement has a stream info for its extra characters. A shorter replacement has
     * stream infos for more characters than its value.
     *
     * @param chunk The text chunk
     * @return the length of the replaced text, or -1
     */
    private static int getReplacedLength(TextChunk chunk) {
        int length = 0;
        boolean hasExtraCharacters = false;
        for (StreamInfo streamInfo : chunk.getStreamInfos()) {
            if (streamInfo.getOperatorIndex() == ContentSanitizer.EXTRA_CHARACTERS_OPERATOR_INDEX) {
                hasExtraCharacters = true;
            } else {
                length += streamInfo.getEndIndex() - streamInfo.getStartIndex();
            }
        }
        return hasExtraCharacters || length > chunk.getValue().length() ? length : -1;
    }

    protected void writeTOC(SemanticTOC toc) throws IOException {
        for (IObject item : toc.getTOCItems()) {
            if (item instanceof SemanticTOC) {
                writeTOC((SemanticTOC)item);
            } else if (item instanceof SemanticTOCI) {
                SemanticTOCI tocItem = (SemanticTOCI)item;
                markdownWriter.write(getCorrectMarkdownString(GeneratorUtils.getTextFromLines(tocItem.getLines(), OutputType.MD)));
                writeLineBreak();

                List<IObject> itemContents = tocItem.getContents();
                if (!itemContents.isEmpty()) {
                    writeLineBreak();
                    writeContents(itemContents, false);
                }
                writeLineBreak();
            }
        }
    }

    protected void writeSemanticTextNode(SemanticTextNode textNode) throws IOException {
        String value = endLink(GeneratorUtils.getTextFromTextNode(textNode, this::appendLine));
        if (StaticContainers.isKeepLineBreaks()) {
            if (textNode instanceof SemanticHeading) {
                value = value.replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
            } else if (isInsideTable()) {
                value = value.replace(MarkdownSyntax.LINE_BREAK, getLineBreak());
            }
        } else if (isInsideTable()) {
            // Always replace line breaks with space in table cells for proper markdown table formatting
            value = value.replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
        }

        String text = replaceInlineImages(getCorrectMarkdownString(value));
        if (!text.isEmpty() || textNode instanceof SemanticHeading) {
            String delimiter = isInsideTable() || textNode instanceof SemanticHeading ? null
                    : getOrderedListDelimiter(text);
            if (delimiter != null && isOpenOrderedListTagged && delimiter.equals(openOrderedListDelimiter)) {
                // A paragraph that starts with a number, as "1. Background", is an ordered list item in
                // CommonMark. After a tagged ordered list, a comment keeps it from taking the next number.
                writeOrderedListSeparator();
            }
            endOrderedList();
            openOrderedListDelimiter = delimiter;
        }
        markdownWriter.write(text);
    }



    protected void writeTable(TableBorder table) throws IOException {
        if (isInsideTable()) {
            writeTableInCell(table);
            return;
        }
        enterTable();
        for (int rowNumber = 0; rowNumber < table.getNumberOfRows(); rowNumber++) {
            TableBorderRow row = table.getRow(rowNumber);
            markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
            for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
                TableBorderCell cell = row.getCell(colNumber);
                if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                    List<IObject> cellContents = cell.getContents();
                    writeContents(cellContents, true);
                } else {
                    writeSpace();
                }
                markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
            }
            markdownWriter.write(MarkdownSyntax.LINE_BREAK);
            //Due to markdown syntax we have to separate column headers
            if (rowNumber == 0) {
                markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
                for (int i = 0; i < table.getNumberOfColumns(); i++) {
                    markdownWriter.write(MarkdownSyntax.TABLE_HEADER_SEPARATOR);
                    markdownWriter.write(MarkdownSyntax.TABLE_COLUMN_SEPARATOR);
                }
                markdownWriter.write(MarkdownSyntax.LINE_BREAK);
            }
        }
        leaveTable();
    }

    /**
     * Writes a table, or a text block, that is in a cell of another table. A row of a Markdown table is one line,
     * so the rows and the separator row of a table in a cell would end the row of the outer table and split its
     * cell. The contents of the cells of the inner table are written instead, in row order, separated as the
     * contents of a cell are.
     *
     * @param table The table in a table cell
     */
    protected void writeTableInCell(TableBorder table) throws IOException {
        enterTable();
        boolean wroteCell = false;
        for (int rowNumber = 0; rowNumber < table.getNumberOfRows(); rowNumber++) {
            TableBorderRow row = table.getRow(rowNumber);
            for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
                TableBorderCell cell = row.getCell(colNumber);
                if (cell.getRowNumber() != rowNumber || cell.getColNumber() != colNumber) {
                    continue;
                }
                // -- only what is written, so no separator follows content that is not --
                List<IObject> cellContents = new ArrayList<>();
                for (IObject content : cell.getContents()) {
                    if (isSupportedContent(content)) {
                        cellContents.add(content);
                    }
                }
                if (cellContents.isEmpty()) {
                    continue;
                }
                if (wroteCell) {
                    writeContentsSeparator();
                }
                writeContents(cellContents, true);
                wroteCell = true;
            }
        }
        if (!wroteCell) {
            writeSpace();
        }
        leaveTable();
    }

    protected void writeContents(List<IObject> contents, boolean isTable) throws IOException {
        boolean wroteAnyContent = false;
        for (IObject content : contents) {
            if (!isSupportedContent(content)) {
                continue;
            }
            // In a table cell, a separator goes only between two written contents. A content that is
            // left out at the end of the cell, such as an image when images are off, left a trailing <br><br>.
            if (isTable && wroteAnyContent) {
                writeContentsSeparator();
            }
            this.write(content);
            if (!isTable) {
                writeContentsSeparator();
            }
            wroteAnyContent = true;
        }
        if (!wroteAnyContent && isTable) {
            writeSpace();
        }
    }

    protected void writeParagraph(SemanticParagraph textNode) throws IOException {
        writeSemanticTextNode(textNode);
    }

    /** Writes a check box or a radio button as a GFM task list item: {@code - [x] label} or {@code - [ ] label}. */
    protected void writeFormField(SemanticFormField field) throws IOException {
        endOrderedList();
        markdownWriter.write(MarkdownSyntax.LIST_ITEM);
        markdownWriter.write(MarkdownSyntax.SPACE);
        markdownWriter.write(field.isChecked() ? TASK_CHECKED : TASK_UNCHECKED);
        markdownWriter.write(MarkdownSyntax.SPACE);
        markdownWriter.write(replaceInlineImages(getCorrectMarkdownString(getFormFieldLabel(field))));
    }

    /** The label of a field on one line. */
    private String getFormFieldLabel(SemanticFormField field) {
        return endLink(GeneratorUtils.getTextFromTextNode(field, this::appendLine))
            .replace(MarkdownSyntax.LINE_BREAK, MarkdownSyntax.SPACE);
    }

    /**
     * The first field of a list item that has no text line, or null (#952). Such an item is in the list only because
     * it holds a field; another content, such as an image of the bullet, can come before the field.
     */
    private static SemanticFormField getFieldOfItemWithoutText(ListItem item) {
        if (!item.getLines().isEmpty()) {
            return null;
        }
        for (IObject content : item.getContents()) {
            if (content instanceof SemanticFormField) {
                return (SemanticFormField) content;
            }
        }
        return null;
    }

    protected void writeHeading(SemanticHeading heading) throws IOException {
        if (!isInsideTable()) {
            // Cap heading level to 1-6 per Markdown specification
            Integer level = heading.getHeadingLevel();
            // An unleveled heading falls back to the least prominent
            // heading instead of unboxing null.
            int headingLevel = level == null ? 6 : Math.min(6, Math.max(1, level));
            for (int i = 0; i < headingLevel; i++) {
                markdownWriter.write(MarkdownSyntax.HEADING_LEVEL);
            }
            markdownWriter.write(MarkdownSyntax.SPACE);
        }
        writeSemanticTextNode(heading);
    }

    protected void enterTable() {
        tableNesting++;
    }

    protected void leaveTable() {
        if (tableNesting > 0) {
            tableNesting--;
        }
    }

    protected boolean isInsideTable() {
        return tableNesting > 0;
    }

    protected String getLineBreak() {
        if (isInsideTable()) {
            return MarkdownSyntax.HTML_LINE_BREAK_TAG;
        } else {
            return MarkdownSyntax.LINE_BREAK;
        }
    }

    protected void writeLineBreak() throws IOException {
        markdownWriter.write(getLineBreak());
    }

    protected void writeSpace() throws IOException {
        markdownWriter.write(MarkdownSyntax.SPACE);
    }

    protected String getCorrectMarkdownString(String value) {
        if (value == null) {
            return "";
        }
        String escaped = value
            .replace("\u0000", "")
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;");
        if (isInsidePipeTable()) {
            escaped = escaped.replace(MarkdownSyntax.TABLE_COLUMN_SEPARATOR, ESCAPED_TABLE_COLUMN_SEPARATOR);
        }
        return escaped;
    }

    /**
     * Whether the text is written in a cell of a GFM pipe table. There a "|" in the text ends the cell, unless it
     * is escaped as "\|": the row gets more cells than the header, and a viewer drops or shifts them.
     */
    protected boolean isInsidePipeTable() {
        return isInsideTable();
    }

    /**
     * Escapes a heading marker or a list marker at the start of a list item text, also after up to three
     * spaces. After "- ", CommonMark reads "# text" as a heading and "1. text" as a nested list; "\# text"
     * and "1\. text" stay text. A space, a tab, a line break, or the end of the text ends the marker. After
     * four spaces, CommonMark reads an indented code block instead.
     */
    protected static String escapeLeadingBlockMarker(String itemText) {
        String escaped = LEADING_HEADING_OR_BULLET_MARKER.matcher(itemText).replaceFirst("$1\\\\");
        return LEADING_ORDERED_LIST_MARKER.matcher(escaped).replaceFirst("$1\\\\");
    }

    /** Appends the text of the line. A link at the end of the line ends there. */
    public static void getTextFromLineForMarkdown(TextLine line, StringBuilder stringBuilder) {
        TextLinks.OpenLink link = new TextLinks.OpenLink();
        getTextFromLineForMarkdown(line, stringBuilder, link);
        closeLink(link, stringBuilder);
    }

    /** Appends the text of the line. A link at its end stays open (see {@link TextLinks.OpenLink}). */
    public static void getTextFromLineForMarkdown(TextLine line, StringBuilder stringBuilder, TextLinks.OpenLink link) {
        for (TextChunk chunk : line.getTextChunks()) {
            appendTextChunk(chunk, 0, chunk.getValue().length(), stringBuilder, link);
        }
    }

    /**
     * Returns the Markdown text of a list item without its label. The label end (getLabelEnd) counts the
     * characters of the text, so the label characters are written without the strikethrough
     * markup before the cut. Markup there would move the cut into the markup (#828).
     */
    private String getTextWithoutLabel(ListItem item) {
        List<TextLine> lines = item.getLines();
        StringBuilder stringBuilder = new StringBuilder();
        int labelLength = getLabelEnd(item);
        int labelCharactersLeft = labelLength;
        List<ImageChunk> images = inlineImagesByLine.getOrDefault(lines.get(0), Collections.emptyList());
        int nextImage = 0;
        for (TextChunk chunk : lines.get(0).getTextChunks()) {
            String value = chunk.getValue();
            int labelEnd = Math.min(labelCharactersLeft, value.length());
            stringBuilder.append(value, 0, labelEnd);
            labelCharactersLeft -= labelEnd;
            if (labelEnd < value.length()) {
                nextImage = appendChunkWithImages(chunk, labelEnd, images, nextImage, stringBuilder);
            }
        }
        appendInlineImages(images, nextImage, stringBuilder);
        // A tagged label on a line of its own (as a "-" above the body) is not text before a line end: a
        // hyphen there would be read as a hyphenation and joined with the body.
        boolean isLabelOnItsOwnLine = useStructTree && labelLength > 0 && stringBuilder.length() == labelLength;
        for (int i = 1; i < lines.size(); i++) {
            if (i > 1 || !isLabelOnItsOwnLine) {
                TextChunkUtils.formatLineEnd(stringBuilder);
            }
            appendLine(lines.get(i), stringBuilder);
        }
        closeLink(openLink, stringBuilder);
        return stringBuilder.substring(labelLength);
    }

    /**
     * Appends the Markdown text of the line, with a stand-in at the place of each image in the line (#642).
     */
    private void appendLine(TextLine line, StringBuilder stringBuilder) {
        List<ImageChunk> images = inlineImagesByLine.get(line);
        if (images == null) {
            getTextFromLineForMarkdown(line, stringBuilder, openLink);
            return;
        }
        int nextImage = 0;
        for (TextChunk chunk : line.getTextChunks()) {
            nextImage = appendChunkWithImages(chunk, 0, images, nextImage, stringBuilder);
        }
        appendInlineImages(images, nextImage, stringBuilder);
    }

    /**
     * Appends the characters of the chunk from {@code start}, with a stand-in before the first character that
     * starts right of the centre of each image that goes in the chunk.
     *
     * @return the index of the next image of the line
     */
    private int appendChunkWithImages(TextChunk chunk, int start, List<ImageChunk> images, int nextImage,
                                      StringBuilder stringBuilder) {
        String value = chunk.getValue();
        while (nextImage < images.size()) {
            int index = getCharacterIndex(chunk, getCenterX(images.get(nextImage)));
            if (index >= value.length()) {
                break;
            }
            if (index > start) {
                appendTextAfterImage(chunk, start, index, stringBuilder);
                start = index;
            }
            appendInlineImage(images.get(nextImage++), stringBuilder);
        }
        if (start < value.length()) {
            appendTextAfterImage(chunk, start, value.length(), stringBuilder);
        }
        return nextImage;
    }

    /**
     * Returns the index of the first character of the chunk that starts at or right of {@code x}, or the length
     * of the value if none does. Without a position for each character, the chunk is one place: 0 if it starts
     * at or right of {@code x}, else the length.
     */
    private static int getCharacterIndex(TextChunk chunk, double x) {
        String value = chunk.getValue();
        List<Double> symbolEnds = chunk.getSymbolEnds();
        if (symbolEnds == null || symbolEnds.size() != value.length() + 1) {
            return chunk.getLeftX() >= x ? 0 : value.length();
        }
        for (int i = 0; i < value.length(); i++) {
            if (symbolEnds.get(i) >= x) {
                return i;
            }
        }
        return value.length();
    }

    /**
     * Appends the characters of the chunk from {@code start} to {@code end}. After a stand-in, one space separates
     * them.
     */
    private void appendTextAfterImage(TextChunk chunk, int start, int end, StringBuilder stringBuilder) {
        if (stringBuilder.length() > 0 && stringBuilder.charAt(stringBuilder.length() - 1) == INLINE_IMAGE) {
            String value = chunk.getValue();
            while (start < end && Character.isWhitespace(value.charAt(start))) {
                start++;
            }
            if (start == end) {
                return;
            }
            stringBuilder.append(MarkdownSyntax.SPACE);
        }
        appendTextChunk(chunk, start, end, stringBuilder, openLink);
    }

    private void appendInlineImages(List<ImageChunk> images, int nextImage, StringBuilder stringBuilder) {
        for (int i = nextImage; i < images.size(); i++) {
            appendInlineImage(images.get(i), stringBuilder);
        }
    }

    /**
     * Appends a stand-in for the image, after one space, and keeps its Markdown for {@link #replaceInlineImages}.
     * An open link ends before the image.
     */
    private void appendInlineImage(ImageChunk image, StringBuilder stringBuilder) {
        String imageString = getImageMarkdown(image);
        if (imageString == null) {
            return;
        }
        closeLink(openLink, stringBuilder);
        if (stringBuilder.length() > 0 && !Character.isWhitespace(stringBuilder.charAt(stringBuilder.length() - 1))) {
            stringBuilder.append(MarkdownSyntax.SPACE);
        }
        stringBuilder.append(INLINE_IMAGE);
        pendingInlineImages.add(imageString);
    }

    /**
     * Puts the Markdown of each image in the place of its stand-in, after the text is escaped. An image whose
     * stand-in is not in the text goes after the text, so that no image is lost.
     */
    private String replaceInlineImages(String value) {
        if (pendingInlineImages.isEmpty()) {
            return value;
        }
        StringBuilder stringBuilder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character == INLINE_IMAGE && !pendingInlineImages.isEmpty()) {
                stringBuilder.append(pendingInlineImages.poll());
            } else {
                stringBuilder.append(character);
            }
        }
        while (!pendingInlineImages.isEmpty()) {
            stringBuilder.append(MarkdownSyntax.SPACE).append(pendingInlineImages.poll());
        }
        return stringBuilder.toString();
    }

    /** Ends the link that the text ends in, if one is open. */
    private String endLink(String text) {
        if (openLink.getUri() == null) {
            return text;
        }
        StringBuilder stringBuilder = new StringBuilder(text);
        closeLink(openLink, stringBuilder);
        return stringBuilder.toString();
    }

    /**
     * Appends the characters of the chunk from {@code start} to {@code end}. The text of a URI link becomes a Markdown
     * link.
     */
    private static void appendTextChunk(TextChunk chunk, int start, int end, StringBuilder stringBuilder,
                                        TextLinks.OpenLink link) {
        for (TextLinks.Part part : TextLinks.split(chunk, start, end)) {
            String text = part.getText();
            if (!link.isContinuedBy(part)) {
                closeLink(link, stringBuilder);
                if (part.getUri() != null) {
                    stringBuilder.append('[');
                    link.setUri(part.getUri());
                }
            }
            if (part.getUri() != null) {
                text = text.replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
            }
            appendText(chunk, text, stringBuilder);
        }
    }

    /** Ends the open link. The whitespace at the end of the text, as a line end, stays after the link. */
    public static void closeLink(TextLinks.OpenLink link, StringBuilder stringBuilder) {
        if (link.getUri() == null) {
            return;
        }
        int textEnd = stringBuilder.length();
        while (textEnd > 0 && Character.isWhitespace(stringBuilder.charAt(textEnd - 1))) {
            textEnd--;
        }
        stringBuilder.insert(textEnd, "](" + formatMarkdownUriDestination(link.getUri()) + ")");
        link.setUri(null);
    }

    /**
     * Writes a URI as a CommonMark link destination without angle brackets: {@link #getCorrectMarkdownString}
     * escapes the angle brackets of the whole text later, and CommonMark reads the entities back in a destination.
     * A backslash escapes each parenthesis and backslash, and spaces and control characters are percent-encoded,
     * so the destination ends at its closing parenthesis.
     */
    static String formatMarkdownUriDestination(String uri) {
        StringBuilder sb = new StringBuilder(uri.length());
        for (int i = 0; i < uri.length(); i++) {
            char c = uri.charAt(i);
            if (c == '(' || c == ')' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c <= ' ' || c == '\u007F') {
                sb.append(String.format("%%%02X", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Appends the text, in strikethrough markup if the chunk is struck through. */
    private static void appendText(TextChunk chunk, String value, StringBuilder stringBuilder) {
        if (chunk.getIsStrikethroughText()) {
            stringBuilder.append(strikethroughTextMD);
        }
        stringBuilder.append(value);
        if (chunk.getIsStrikethroughText()) {
            stringBuilder.append(strikethroughTextMD);
        }
    }

    /**
     * The column where CommonMark starts the content of an item line: after the marker and its space, and after
     * the number of an ordered list that the item text starts with. The item of a tagged list with nested
     * contents keeps its label in the text ("- 1. text"), and CommonMark reads that label as a nested list.
     */
    private static int getContentColumn(String marker, String text) {
        int column = marker.length() + MarkdownSyntax.SPACE.length();
        Matcher matcher = ORDERED_LIST_ITEM_START.matcher(text);
        if (matcher.find()) {
            int end = matcher.end(1);
            int spaces = 0;
            while (end + spaces < text.length() && text.charAt(end + spaces) == ' ') {
                spaces++;
            }
            // CommonMark: 1 to 4 spaces after a marker start the content; more spaces start an indented block.
            column += end + (spaces == 0 || spaces > 4 ? 1 : spaces);
        }
        return column;
    }

    /** The number of the contents at the start of an item that are lists, not counting contents that write nothing. */
    private int countLeadingLists(List<IObject> contents) {
        int count = 0;
        while (count < contents.size()
                && (contents.get(count) instanceof PDFList || writesNothing(contents.get(count)))) {
            count++;
        }
        return count;
    }

    /** Whether the content writes nothing: it is not supported, or it is an image without an image file. */
    private boolean writesNothing(IObject content) {
        if (!isSupportedContent(content)) {
            return true;
        }
        if (content instanceof SemanticPicture) {
            return !ImagesUtils.isImageFileExists(getImageFilePath(((SemanticPicture) content).getPictureIndex()));
        }
        if (content instanceof ImageChunk) {
            return !ImagesUtils.isImageFileExists(getImageFilePath(((ImageChunk) content).getIndex()));
        }
        return false;
    }

    private String getImageFilePath(Integer index) {
        return String.format(MarkdownSyntax.IMAGE_FILE_NAME_FORMAT, StaticLayoutContainers.getImagesDirectory(),
                File.separator, index, imageFormat);
    }

    @Override
    public void close() throws IOException {
        if (markdownWriter != null) {
            markdownWriter.close();
        }
    }

    /**
     * A writer that starts each line with the current indentation (#880). An empty line gets no indentation, so
     * the output has no spaces at the end of a line.
     */
    private static final class IndentingWriter extends java.io.Writer {
        private final java.io.Writer writer;
        private final Deque<Integer> widths = new ArrayDeque<>();
        private String indentation = "";
        private boolean atLineStart = true;

        IndentingWriter(java.io.Writer writer) {
            this.writer = writer;
        }

        void indent(int width) {
            widths.push(width);
            indentation += " ".repeat(width);
        }

        void outdent() {
            indentation = indentation.substring(0, indentation.length() - widths.pop());
        }

        @Override
        public void write(char[] buffer, int offset, int length) throws IOException {
            int start = offset;
            for (int i = offset; i < offset + length; i++) {
                char character = buffer[i];
                if (atLineStart && character != '\n' && !indentation.isEmpty()) {
                    writer.write(buffer, start, i - start);
                    writer.write(indentation);
                    start = i;
                }
                atLineStart = character == '\n';
            }
            writer.write(buffer, start, offset + length - start);
        }

        @Override
        public void flush() throws IOException {
            writer.flush();
        }

        @Override
        public void close() throws IOException {
            writer.close();
        }
    }
}
