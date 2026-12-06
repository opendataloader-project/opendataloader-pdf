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
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A table cell whose last content is not written, such as an image when images are off, ended with the
 * separator of the content before it: {@code |Press release<br><br>|}. Press releases put a logo after the
 * word in the box at the top of the first page.
 */
class TableCellSeparatorTest {

    @BeforeAll
    static void initStaticContainers() {
        StaticContainers.updateContainers(null);
    }

    @Test
    void contentLeftOutAtTheEndOfACellLeavesNoLineBreak() throws IOException {
        assertEquals("|Press release|\n|---|\n", writeOneCellTable(paragraph("Press release"), image()));
    }

    @Test
    void contentLeftOutAtTheStartOfACellLeavesNoLineBreak() throws IOException {
        assertEquals("|Press release|\n|---|\n", writeOneCellTable(image(), paragraph("Press release")));
    }

    @Test
    void contentsThatAreWrittenAreStillSeparated() throws IOException {
        assertEquals("|First<br><br>Second|\n|---|\n",
            writeOneCellTable(paragraph("First"), image(), paragraph("Second"), image()));
    }

    private static String writeOneCellTable(IObject... contents) throws IOException {
        TableBorderRow row = new TableBorderRow(0, 1, null);
        TableBorderCell cell = new TableBorderCell(0, 0, 1, 1, null);
        for (IObject content : contents) {
            cell.addContentObject(content);
        }
        row.getCells()[0] = cell;
        StringWriter out = new StringWriter();
        // This constructor writes no images, as with --image-output off.
        new MarkdownGenerator(out, new Config()).writeTable(new TableBorder(null, new TableBorderRow[]{row}, 1, 1));
        return out.toString();
    }

    private static SemanticParagraph paragraph(String text) {
        TextColumn column = new TextColumn(new TextLine(new TextChunk(text)));
        return new SemanticParagraph(new BoundingBox(null, 0, 0, 100, 10), List.of(column));
    }

    private static ImageChunk image() {
        return new ImageChunk(new BoundingBox(0, 0, 0, 10, 10));
    }
}
