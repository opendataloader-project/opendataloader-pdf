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

import org.junit.jupiter.api.Test;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;

public class GeneratorUtilsTest {

    @Test
    public void testGetTextFromLines_emptyListReturnsEmptyString() {
        assertEquals("", GeneratorUtils.getTextFromLines(Collections.emptyList(), OutputType.MD));
        assertEquals("", GeneratorUtils.getTextFromLines(Collections.emptyList(), (line, sb) -> sb.append(line.getValue())));
    }

    @Test
    public void testGetTextFromTextNode_emptyColumnsAndEmptyBlocksReturnEmptyString() {
        SemanticTextNode emptyNode = new SemanticParagraph();
        assertEquals("", GeneratorUtils.getTextFromTextNode(emptyNode, OutputType.HTML));

        SemanticTextNode nodeWithEmptyColumn = new SemanticParagraph();
        nodeWithEmptyColumn.getColumns().add(new TextColumn());
        assertEquals("", GeneratorUtils.getTextFromTextNode(nodeWithEmptyColumn, OutputType.MD));

        SemanticTextNode nodeWithMultipleEmptyBlocks = new SemanticParagraph();
        TextColumn columnWithEmptyBlocks = new TextColumn();
        columnWithEmptyBlocks.getBlocks().add(new TextBlock());
        columnWithEmptyBlocks.getBlocks().add(new TextBlock());
        nodeWithMultipleEmptyBlocks.getColumns().add(columnWithEmptyBlocks);
        assertEquals("", GeneratorUtils.getTextFromTextNode(nodeWithMultipleEmptyBlocks, OutputType.MD));
    }
}
