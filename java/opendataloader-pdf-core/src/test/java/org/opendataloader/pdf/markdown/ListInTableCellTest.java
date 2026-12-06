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

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A list in a table cell wrote a line break after its last item, so a cell that ends with a list ended with
 * {@code <br>}, and a content after the list in the cell came after three {@code <br>}.
 */
class ListInTableCellTest {

    @BeforeAll
    static void initStaticContainers() {
        StaticContainers.updateContainers(null);
    }

    @Test
    void listThatEndsACellLeavesNoLineBreakAtTheEnd() throws IOException {
        assertEquals("|- first<br>- second|\n|---|\n", writeOneCellTable(list(item("- first"), item("- second"))));
    }

    @Test
    void contentAfterAListIsSeparatedOnce() throws IOException {
        assertEquals("|- first<br>- second<br><br>after|\n|---|\n",
            writeOneCellTable(list(item("- first"), item("- second")), paragraph("after")));
    }

    @Test
    void contentsOfTheLastItemEndTheCell() throws IOException {
        ListItem second = item("- second");
        second.getContents().add(paragraph("note"));
        assertEquals("|- first<br>- second<br><br>note|\n|---|\n", writeOneCellTable(list(item("- first"), second)));
    }

    private static String writeOneCellTable(IObject... contents) throws IOException {
        TableBorderRow row = new TableBorderRow(0, 1, null);
        TableBorderCell cell = new TableBorderCell(0, 0, 1, 1, null);
        for (IObject content : contents) {
            cell.addContentObject(content);
        }
        row.getCells()[0] = cell;
        StringWriter out = new StringWriter();
        new MarkdownGenerator(out, new Config()).writeTable(new TableBorder(null, new TableBorderRow[]{row}, 1, 1));
        return out.toString();
    }

    private static PDFList list(ListItem... items) {
        PDFList list = new PDFList();
        for (ListItem item : items) {
            list.add(item);
        }
        return list;
    }

    private static ListItem item(String text) {
        BoundingBox box = new BoundingBox(0, 10.0, 10.0, 200.0, 22.0);
        ListItem item = new ListItem(box, 1L);
        TextChunk chunk = new TextChunk(box, text, 12.0, 12.0);
        chunk.adjustSymbolEndsToBoundingBox(null);
        item.add(new TextLine(chunk));
        item.setLabelLength(1);
        return item;
    }

    private static SemanticParagraph paragraph(String text) {
        TextColumn column = new TextColumn(new TextLine(new TextChunk(text)));
        return new SemanticParagraph(new BoundingBox(null, 0, 0, 100, 10), List.of(column));
    }
}
