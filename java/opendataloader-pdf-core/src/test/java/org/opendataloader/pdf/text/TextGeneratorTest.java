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

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * #767: a ToUnicode entry of {@code <0000>} gives a null character (U+0000) in the text of a chunk.
 * The Markdown, HTML, and JSON writers leave it out. The text writer wrote a space for it, so the word
 * before a line break got two spaces ("the IT  department").
 */
class TextGeneratorTest {

    @BeforeAll
    static void initStaticContainers() {
        StaticContainers.updateContainers(null);
    }

    @Test
    void nullCharacterBeforeASpaceLeavesOneSpace() {
        assertEquals("the IT department", write(paragraph("the IT\u0000 department")).trim(),
            "the text output has two spaces where the null character was");
    }

    @Test
    void nullCharacterInAWordIsLeftOutAsInTheOtherWriters() {
        assertEquals("AIagents", write(paragraph("AI\u0000agents")).trim(),
            "the text output has a space where the null character was; Markdown, HTML, and JSON leave it out");
    }

    @Test
    void nullCharacterInATableCellIsLeftOut() {
        assertEquals("email\tGDPR", write(table("e\u0000mail", "GDPR")).trim(),
            "the table cell has a space where the null character was");
    }

    @Test
    void textWithoutANullCharacterDoesNotChange() {
        assertEquals("the IT department", write(paragraph("the IT department")).trim());
        assertEquals("e-mail\tGDPR", write(table("e-mail", "GDPR")).trim());
    }

    /**
     * A list in a table cell: the text of each item is in its lines, not in its contents. The text writer
     * wrote only the contents, so a boxed list of paragraphs lost all but the notes nested under its items.
     */
    @Test
    void listItemsInATableCellKeepTheirText() {
        ListItem first = listItem("(1) first case");
        first.getContents().add(paragraph("* a note under the first case"));
        ListItem second = listItem("(2) second case");
        PDFList list = new PDFList();
        list.add(first);
        list.add(second);
        TableBorderRow row = new TableBorderRow(0, 1, null);
        TableBorderCell cell = new TableBorderCell(0, 0, 1, 1, null);
        cell.addContentObject(list);
        row.getCells()[0] = cell;

        assertEquals("(1) first case * a note under the first case (2) second case",
            write(new TableBorder(null, new TableBorderRow[]{row}, 1, 1)).trim(),
            "the text of the list items in the cell is missing");
    }

    /**
     * #968: a cell that spans rows or columns is at every position it covers. The text writer wrote it at each
     * of them, so a department cell that spans two contact rows was written on both. The Markdown and HTML
     * writers write it once, where it starts.
     */
    @Test
    void cellSpanningRowsIsWrittenOnlyOnItsFirstRow() {
        TableBorderCell department = cell(0, 0, 2, 1, "Press Office");
        TableBorderRow first = new TableBorderRow(0, 2, null);
        first.getCells()[0] = department;
        first.getCells()[1] = cell(0, 1, 1, 1, "Kim 02-123-4567");
        TableBorderRow second = new TableBorderRow(1, 2, null);
        second.getCells()[0] = department;
        second.getCells()[1] = cell(1, 1, 1, 1, "Lee 02-123-4568");
        TableBorder table = new TableBorder(null, new TableBorderRow[]{first, second}, 2, 2);

        assertEquals("Press Office\tKim 02-123-4567" + System.lineSeparator() + "Lee 02-123-4568",
            write(table).trim(), "the cell that spans two rows is written on both rows");
    }

    @Test
    void cellSpanningColumnsIsWrittenOnce() {
        TableBorderCell title = cell(0, 0, 1, 2, "Contacts");
        TableBorderRow row = new TableBorderRow(0, 2, null);
        row.getCells()[0] = title;
        row.getCells()[1] = title;

        assertEquals("Contacts", write(new TableBorder(null, new TableBorderRow[]{row}, 1, 2)).trim(),
            "the cell that spans two columns is written twice in its row");
    }

    @Test
    void cellSpanningRowsInATableInACellIsWrittenOnce() {
        TableBorderCell department = cell(0, 0, 2, 1, "Press Office");
        TableBorderRow first = new TableBorderRow(0, 2, null);
        first.getCells()[0] = department;
        first.getCells()[1] = cell(0, 1, 1, 1, "Kim");
        TableBorderRow second = new TableBorderRow(1, 2, null);
        second.getCells()[0] = department;
        second.getCells()[1] = cell(1, 1, 1, 1, "Lee");
        TableBorder inner = new TableBorder(null, new TableBorderRow[]{first, second}, 2, 2);
        TableBorderRow outerRow = new TableBorderRow(0, 1, null);
        TableBorderCell outerCell = new TableBorderCell(0, 0, 1, 1, null);
        outerCell.addContentObject(inner);
        outerRow.getCells()[0] = outerCell;

        assertEquals("Press Office Kim Lee",
            write(new TableBorder(null, new TableBorderRow[]{outerRow}, 1, 1)).trim(),
            "the cell that spans two rows of the inner table is written twice");
    }

    private static String write(IObject content) {
        StringWriter out = new StringWriter();
        new TextGenerator(out, new Config()).writeToText(List.of(List.of(content)));
        return out.toString();
    }

    private static SemanticParagraph paragraph(String text) {
        TextColumn column = new TextColumn(new TextLine(new TextChunk(text)));
        return new SemanticParagraph(new BoundingBox(null, 0, 0, 100, 10), List.of(column));
    }

    private static ListItem listItem(String text) {
        BoundingBox box = new BoundingBox(0, 10.0, 10.0, 200.0, 22.0);
        ListItem item = new ListItem(box, 1L);
        TextChunk chunk = new TextChunk(box, text, 12.0, 12.0);
        chunk.adjustSymbolEndsToBoundingBox(null);
        item.add(new TextLine(chunk));
        item.setLabelLength(3);
        return item;
    }

    private static TableBorderCell cell(int row, int col, int rowSpan, int colSpan, String text) {
        TableBorderCell cell = new TableBorderCell(row, col, rowSpan, colSpan, null);
        cell.addContentObject(paragraph(text));
        return cell;
    }

    private static TableBorder table(String... cells) {
        TableBorderRow row = new TableBorderRow(0, cells.length, null);
        for (int c = 0; c < cells.length; c++) {
            TableBorderCell cell = new TableBorderCell(0, c, 1, 1, null);
            cell.addContentObject(paragraph(cells[c]));
            row.getCells()[c] = cell;
        }
        return new TableBorder(null, new TableBorderRow[]{row}, 1, cells.length);
    }
}
