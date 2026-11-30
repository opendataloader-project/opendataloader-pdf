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
package org.opendataloader.pdf.processors;

import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.EnrichedImageChunk;
import org.opendataloader.pdf.entities.SemanticFootnote;
import org.opendataloader.pdf.entities.SemanticFormField;
import org.verapdf.as.ASAtom;
import org.verapdf.cos.COSObjType;
import org.verapdf.cos.COSObject;
import org.verapdf.gf.model.impl.sa.GFSANode;
import org.verapdf.gf.model.impl.sa.structelems.GFSAL;
import org.verapdf.tools.AttributeHelper;
import org.verapdf.tools.StaticResources;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextBlock;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.geometry.MultiBoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.consumers.TableChecker;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.NumberingStyleNames;

import java.util.*;

public class TaggedDocumentProcessor {

    private static List<List<IObject>> contents;
    private static Stack<List<IObject>> contentsStack = new Stack<>();
    private static Set<Integer> pagesToProcess;
    private static boolean ignoreArtifacts = false;
    /** The elements that are the label of a form field, so they are not also a paragraph (#929). */
    private static final Set<INode> formFieldLabels = Collections.newSetFromMap(new IdentityHashMap<>());
    /** The next sibling of each child of the parents that have a form field, so each parent is read once. */
    private static final Map<INode, INode> nextSiblings = new IdentityHashMap<>();
    private static final Set<INode> parentsWithNextSiblings = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final ASAtom PRINT_FIELD = ASAtom.getASAtom(AttributeHelper.PRINT_FIELD);
    private static final ASAtom ROLE = ASAtom.getASAtom("Role");
    private static final ASAtom CHECKED = ASAtom.getASAtom("checked");
    /** The PDF 2.0 spelling of {@code checked}. */
    private static final ASAtom CHECKED_PDF_2_0 = ASAtom.getASAtom("Checked");
    private static final ASAtom DESC = ASAtom.getASAtom("Desc");

    public static List<List<IObject>> processDocument(String inputPdfName, Config config, Set<Integer> pages) {
        pagesToProcess = pages;
        contentsStack.clear();
        formFieldLabels.clear();
        nextSiblings.clear();
        parentsWithNextSiblings.clear();
        contents = new ArrayList<>();
        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            contents.add(new ArrayList<>());
        }
        ITree tree = StaticContainers.getDocument().getTree();
        processStructElem(tree.getRoot(), null);
        if (!ignoreArtifacts) {
            List<List<IObject>> artifacts = collectArtifacts(totalPages);
            for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                if (!shouldProcessPage(pageNumber)) {
                    continue;
                }
                artifacts.set(pageNumber, TextLineProcessor.processTextLines(artifacts.get(pageNumber)));
            }

            HeaderFooterProcessor.processHeadersAndFooters(artifacts, true);
            for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                if (!shouldProcessPage(pageNumber)) {
                    continue;
                }
                contents.get(pageNumber).addAll(withoutArtifactText(artifacts.get(pageNumber), pageNumber));
            }
        }
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            if (!shouldProcessPage(pageNumber)) {
                continue;
            }
            List<IObject> pageContents = processPageText(contents.get(pageNumber));
            if (!config.isReadingOrderSet()) {
                pageContents = withHeadersFirstAndFootersLast(pageContents);
            }
            contents.set(pageNumber, pageContents);
            DocumentProcessor.setIDs(contents.get(pageNumber));
        }
        return contents;
    }

    /**
     * Makes the lines and the paragraphs of the text of a page. A form field ends the text before it (#950): the
     * paragraph detection reads only the text lines, so the text before a field would join the text after it, across
     * the field. The text on each side of a field makes its own lines and paragraphs, in the order of the structure
     * tree. A page without a form field keeps its output.
     */
    private static List<IObject> processPageText(List<IObject> pageContents) {
        List<IObject> result = new ArrayList<>();
        List<IObject> text = new ArrayList<>();
        for (IObject content : pageContents) {
            if (content instanceof SemanticFormField) {
                result.addAll(processTextBetweenFields(text));
                text = new ArrayList<>();
                result.add(content);
            } else {
                text.add(content);
            }
        }
        result.addAll(processTextBetweenFields(text));
        return result;
    }

    /**
     * Puts the headers of a page at its start and its footers at its end (#955). They are artifacts outside the
     * structure tree, so the page adds them after its tagged content, and the content keeps the order of the tree
     * when no reading order is set. The other content outside the tree stays at the end of the page. With a reading
     * order, the order of the page is the one of earlier versions.
     */
    private static List<IObject> withHeadersFirstAndFootersLast(List<IObject> pageContents) {
        List<IObject> headers = new ArrayList<>();
        List<IObject> footers = new ArrayList<>();
        List<IObject> body = new ArrayList<>();
        for (IObject content : pageContents) {
            if (content instanceof SemanticHeaderOrFooter) {
                if (((SemanticHeaderOrFooter) content).getSemanticType() == SemanticType.HEADER) {
                    headers.add(content);
                } else {
                    footers.add(content);
                }
            } else {
                body.add(content);
            }
        }
        if (headers.isEmpty() && footers.isEmpty()) {
            return pageContents;
        }
        List<IObject> result = new ArrayList<>(headers);
        result.addAll(body);
        result.addAll(footers);
        return result;
    }

    private static List<IObject> processTextBetweenFields(List<IObject> contents) {
        if (contents.isEmpty()) {
            return contents;
        }
        return ParagraphProcessor.processParagraphs(TextLineProcessor.processTextLines(contents));
    }

    private static List<List<IObject>> collectArtifacts(int totalPages) {
        List<List<IObject>> artifacts = new ArrayList<>();
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            artifacts.add(new ArrayList<>());
            if (!shouldProcessPage(pageNumber)) {
                continue;
            }
            for (IObject content : StaticContainers.getDocument().getArtifacts(pageNumber)) {
                if (content instanceof ImageChunk) {
                    artifacts.get(pageNumber).add(content);
                } else if (content instanceof TextChunk) {
                    TextChunk textChunk = (TextChunk) content;
                    if (!textChunk.isWhiteSpaceChunk() && !textChunk.isEmpty()) {
                        artifacts.get(pageNumber).add(content);
                    }
                }
            }
        }
        return artifacts;
    }

    /**
     * Removes the text lines that an {@code /Artifact} marked-content sequence painted (#801).
     * The content outside the structure tree also contains untagged text, and that text stays.
     * A header or footer stays, so --include-header-footer can show it.
     */
    private static List<IObject> withoutArtifactText(List<IObject> pageArtifacts, int pageNumber) {
        ArtifactOperators operators = null;
        List<IObject> result = new ArrayList<>(pageArtifacts.size());
        for (IObject content : pageArtifacts) {
            if (content instanceof TextLine) {
                if (operators == null) {
                    operators = ArtifactOperators.of(StaticResources.getDocument().getPage(pageNumber));
                }
                if (isArtifactText((TextLine) content, operators)) {
                    continue;
                }
            }
            result.add(content);
        }
        return result;
    }

    /** True if each chunk with text is an artifact. A space that the line processor added has no operator. */
    private static boolean isArtifactText(TextLine line, ArtifactOperators operators) {
        boolean hasText = false;
        for (TextChunk chunk : line.getTextChunks()) {
            if (chunk.isWhiteSpaceChunk() || chunk.isEmpty()) {
                continue;
            }
            if (!operators.isArtifact(chunk)) {
                return false;
            }
            hasText = true;
        }
        return hasText;
    }

    /**
     * Checks if a page should be processed based on the filter.
     *
     * @param pageNumber 0-indexed page number
     * @return true if the page should be processed
     */
    private static boolean shouldProcessPage(int pageNumber) {
        return pagesToProcess == null || pagesToProcess.contains(pageNumber);
    }

    private static void processStructElem(INode node, INode parent) {
        if (formFieldLabels.contains(node)) {
            return;
        }
        if (node instanceof SemanticFigure) {
            processImage((SemanticFigure) node, parent);
            return;
        }
        if (node instanceof SemanticSpan) {
            processTextChunk((SemanticSpan) node);
        }
        if (node.getInitialSemanticType() == null) {
            for (INode child : node.getChildren()) {
                processStructElem(child, node);
            }
            return;
        }
        switch (node.getInitialSemanticType()) {
            case CAPTION:
                processCaption(node);
                break;
            case HEADING:
            case TITLE:
                processHeading(node);
                break;
            case LIST:
                processList(node);
                break;
            case NUMBER_HEADING:
                processNumberedHeading(node);
                break;
            case PARAGRAPH:
                processParagraph(node);
                break;
            case TABLE:
                processTable(node);
                break;
            case TABLE_OF_CONTENT:
                addObjectToContent(processTOC(node));
                break;
            case NOTE:
            case FENOTE:
                processFootnote(node);
                break;
            case FORM:
                if (!processFormField(node, parent)) {
                    for (INode child : node.getChildren()) {
                        processStructElem(child, node);
                    }
                }
                break;
            default:
                for (INode child : node.getChildren()) {
                    processStructElem(child, node);
                }
        }
    }

    private static void addObjectToContent(IObject object) {
        Integer pageNumber = object.getPageNumber();
        if (pageNumber != null && shouldProcessPage(pageNumber)) {
            if (!(object instanceof TextChunk) && object.getRecognizedStructureId() == null) {
                object.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
            }
            if (contentsStack.isEmpty()) {
                contents.get(pageNumber).add(object);
            } else {
                contentsStack.peek().add(object);
            }
        }
    }

    /**
     * Adds a {@code P} element. A form field in it ends the text before it, as on the page (#950): the text on each
     * side of the field is a paragraph of its own, in the order of the structure tree.
     */
    private static void processParagraph(INode paragraph) {
        List<IObject> contents = new ArrayList<>();
        processChildContents(paragraph, contents);
        List<IObject> text = new ArrayList<>();
        for (IObject content : contents) {
            if (content instanceof SemanticFormField) {
                addObjectToContent(createParagraph(text));
                text = new ArrayList<>();
                addObjectToContent(content);
            } else {
                text.add(content);
            }
        }
        addObjectToContent(createParagraph(text));
    }

    private static SemanticParagraph createParagraph(INode paragraph) {
        List<IObject> contents = new ArrayList<>();
        processChildContents(paragraph, contents);
        return createParagraph(contents);
    }

    private static SemanticParagraph createParagraph(List<IObject> contents) {
        contents = TextLineProcessor.processTextLines(contents);
        TextBlock textBlock = new TextBlock(new MultiBoundingBox());
        for (IObject content : contents) {
            if (content instanceof TextLine) {
                textBlock.add((TextLine)content);
            } else {
                addObjectToContent(content);
            }
        }
        return ParagraphProcessor.createParagraphFromTextBlock(textBlock);
    }

    /**
     * Adds a check box or a radio button: a {@code Form} element with a {@code PrintField} role
     * {@code cb} or {@code rb} (#929). The label is the text in the element; else the next element in
     * the same parent, if its text is on the line of the drawn control; else the {@code Desc} attribute.
     *
     * @return false for another {@code Form} element, which keeps its output
     */
    private static boolean processFormField(INode node, INode parent) {
        String[] printField = getPrintField(node);
        if (printField == null) {
            return false;
        }
        String role = printField[0];
        String checked = printField[1];
        String description = printField[2];
        BoundingBox control = getBoundingBox(node, SemanticFigure.class);
        BoundingBox place = control != null ? control : getBoundingBox(node, SemanticSpan.class);
        if (place == null) {
            return false;
        }
        List<IObject> labelContents = new ArrayList<>();
        processChildContents(node, labelContents);
        SemanticParagraph label = createLabel(labelContents);
        boolean labelOnPage = true;
        if (label == null) {
            INode next = getNextSibling(node, parent);
            if (next != null && control != null && hasTextLineOnLineOf(next, control)) {
                formFieldLabels.add(next);
                label = createLabel(getLabelContents(next));
            }
        }
        if (label == null) {
            TextChunk chunk = new TextChunk(new BoundingBox(place), description != null ? description : "",
                place.getHeight(), place.getBottomY());
            chunk.adjustSymbolEndsToBoundingBox(null);
            TextBlock textBlock = new TextBlock(new MultiBoundingBox());
            textBlock.add(new TextLine(chunk));
            label = ParagraphProcessor.createParagraphFromTextBlock(textBlock);
            labelOnPage = false;
        }
        SemanticFormField field = new SemanticFormField(label, role, checked, description, labelOnPage);
        if (control != null && Objects.equals(control.getPageNumber(), field.getPageNumber())) {
            field.getBoundingBox().union(control);
        }
        addObjectToContent(field);
        return true;
    }

    /**
     * Reads the {@code PrintField} attributes of the element: its role, its checked state, and its
     * {@code Desc}. An attribute dictionary can hold one key or all keys. A missing checked state is
     * {@code off}.
     *
     * @return the role, the checked state, and the description (or null), or null if the role is not
     *     {@code cb} or {@code rb}
     */
    private static String[] getPrintField(INode node) {
        if (!(node instanceof GFSANode)) {
            return null;
        }
        COSObject attributes = ((GFSANode) node).getStructElem().getStructElemDictionary().getObject().getKey(ASAtom.A);
        List<COSObject> dictionaries = new ArrayList<>();
        if (attributes != null && attributes.getType() == COSObjType.COS_ARRAY) {
            for (int i = 0; i < attributes.size(); i++) {
                dictionaries.add(attributes.at(i));
            }
        } else if (attributes != null) {
            dictionaries.add(attributes);
        }
        String role = null;
        String checked = null;
        String checkedPdf20 = null;
        String description = null;
        for (COSObject dictionary : dictionaries) {
            if (dictionary == null || dictionary.getType() != COSObjType.COS_DICT
                    || !PRINT_FIELD.equals(dictionary.getNameKey(ASAtom.O))) {
                continue;
            }
            role = getTextValue(dictionary, ROLE, role);
            checked = getTextValue(dictionary, CHECKED, checked);
            checkedPdf20 = getTextValue(dictionary, CHECKED_PDF_2_0, checkedPdf20);
            description = getTextValue(dictionary, DESC, description);
        }
        String fieldRole = "cb".equals(role) ? SemanticFormField.CHECK_BOX
            : "rb".equals(role) ? SemanticFormField.RADIO_BUTTON : null;
        if (fieldRole == null) {
            return null;
        }
        String state = checkedPdf20 != null ? checkedPdf20 : checked;
        if (!SemanticFormField.ON.equals(state) && !SemanticFormField.NEUTRAL.equals(state)) {
            state = SemanticFormField.OFF;
        }
        return new String[]{fieldRole, state, description};
    }

    /** The value of a name or a text string key, or the given value if the key is missing. */
    private static String getTextValue(COSObject dictionary, ASAtom key, String missing) {
        COSObject value = dictionary.getKey(key);
        if (value == null || value.empty()) {
            return missing;
        }
        if (value.getType() == COSObjType.COS_NAME) {
            return value.getName().getValue();
        }
        return value.getType() == COSObjType.COS_STRING ? value.getString() : missing;
    }

    /** The union of the boxes of the element and its descendants of the given kind, or null. */
    private static BoundingBox getBoundingBox(INode node, Class<? extends INode> kind) {
        BoundingBox box = null;
        if (kind.isInstance(node)) {
            box = new BoundingBox(node.getBoundingBox());
        }
        for (INode child : node.getChildren()) {
            BoundingBox childBox = getBoundingBox(child, kind);
            if (childBox == null) {
                continue;
            }
            if (box == null) {
                box = childBox;
            } else if (Objects.equals(box.getPageNumber(), childBox.getPageNumber())) {
                box.union(childBox);
            }
        }
        return box;
    }

    /**
     * True if a text line of the element is on the line of the control. Each line is checked alone: the
     * lines above and below the control of a paragraph do not make it the label.
     */
    private static boolean hasTextLineOnLineOf(INode node, BoundingBox control) {
        if (node instanceof SemanticSpan) {
            for (TextColumn column : ((SemanticSpan) node).getColumns()) {
                for (TextLine line : column.getLines()) {
                    if (isOnLineOf(line.getBoundingBox(), control)) {
                        return true;
                    }
                }
            }
        }
        for (INode child : node.getChildren()) {
            if (hasTextLineOnLineOf(child, control)) {
                return true;
            }
        }
        return false;
    }

    /** True if the text is on the page of the control and covers half of the height of the lower of the two. */
    private static boolean isOnLineOf(BoundingBox text, BoundingBox control) {
        if (text == null || !Objects.equals(text.getPageNumber(), control.getPageNumber())) {
            return false;
        }
        double overlap = Math.min(text.getTopY(), control.getTopY()) - Math.max(text.getBottomY(), control.getBottomY());
        return overlap > 0 && overlap >= 0.5 * Math.min(text.getHeight(), control.getHeight());
    }

    /** The next element in the same parent if it is a text element (no type, {@code Span}, or {@code P}), or null. */
    private static INode getNextSibling(INode node, INode parent) {
        if (parent == null) {
            return null;
        }
        if (parentsWithNextSiblings.add(parent)) {
            List<INode> siblings = parent.getChildren();
            for (int i = 0; i < siblings.size() - 1; i++) {
                nextSiblings.put(siblings.get(i), siblings.get(i + 1));
            }
        }
        INode next = nextSiblings.get(node);
        if (next == null) {
            return null;
        }
        SemanticType type = next.getInitialSemanticType();
        return type == null || type == SemanticType.SPAN || type == SemanticType.PARAGRAPH ? next : null;
    }

    private static List<IObject> getLabelContents(INode label) {
        if (label instanceof SemanticSpan) {
            List<IObject> contents = new ArrayList<>();
            contents.add(((SemanticSpan) label).getColumns().get(0).getFirstLine().getFirstTextChunk());
            return contents;
        }
        return getContents(label);
    }

    /** A paragraph of the text lines of the contents, or null if they have no text. The other contents go to the page. */
    private static SemanticParagraph createLabel(List<IObject> contents) {
        TextBlock textBlock = new TextBlock(new MultiBoundingBox());
        for (IObject content : TextLineProcessor.processTextLines(contents)) {
            if (content instanceof TextLine) {
                textBlock.add((TextLine) content);
            } else {
                addObjectToContent(content);
            }
        }
        boolean hasText = false;
        for (TextLine line : textBlock.getLines()) {
            hasText |= !line.getValue().isBlank();
        }
        if (!hasText) {
            return null;
        }
        return ParagraphProcessor.createParagraphFromTextBlock(textBlock);
    }

    private static void processHeading(INode node) {
        SemanticHeading heading = new SemanticHeading(createParagraph(node));
        heading.setHeadingLevel(1);//update
        addObjectToContent(heading);
    }

    private static void processFootnote(INode node) {
        SemanticFootnote footnote = new SemanticFootnote(createParagraph(node));
        addObjectToContent(footnote);
    }

    private static void processNumberedHeading(INode node) {
        SemanticHeading heading = new SemanticHeading(createParagraph(node));
        GFSANode gfsaNode = (GFSANode) node;
        String headingLevel = gfsaNode.getStructElem().getstandardType();
        heading.setHeadingLevel(Integer.parseInt(headingLevel.substring(1)));
        addObjectToContent(heading);
    }

    private static void processList(INode node) {
        PDFList list = new PDFList();
        GFSAL gfsal = (GFSAL) ((GFSANode) node).getStructElem();
        String listNumbering = AttributeHelper.getListNumbering(gfsal.getStructElemDictionary().getObject());
        list.setNumberingStyle(ListProcessor.getNumberingStyle(ASAtom.getASAtom(listNumbering)));
        list.setBoundingBox(new MultiBoundingBox());
        for (INode child : node.getChildren()) {
            if (child.getInitialSemanticType() == SemanticType.LIST) {
                processList(child);
            } else if (child.getInitialSemanticType() == SemanticType.LIST_ITEM) {
                ListItem listItem = processListItem(child);
                if (listItem.getPageNumber() != null) {
                    list.add(listItem);
                }
            } else {
                processStructElem(child, node);
            }
        }
        if (list.getNumberingStyle() == null || NumberingStyleNames.UNKNOWN.equals(list.getNumberingStyle())) {
            if (hasSameLabelOnEachItem(list)) {
                list.setNumberingStyle(NumberingStyleNames.UNORDERED);
            }
        }
        addObjectToContent(list);
    }

    /**
     * Whether a list has two or more items and each item has the same {@code Lbl}. Without
     * {@code /ListNumbering} such a label is a bullet: producers can omit the attribute (Chrome
     * does so for CSS-drawn markers). Labels that differ from item to item are content, and so
     * are labels with a letter or digit.
     */
    private static boolean hasSameLabelOnEachItem(PDFList list) {
        if (list.getListItems().size() < 2) {
            return false;
        }
        String firstLabel = null;
        for (ListItem item : list.getListItems()) {
            int labelLength = item.getLabelLength();
            if (labelLength <= 0 || item.getLines().isEmpty()) {
                return false;
            }
            String firstLine = item.getFirstLine().getValue();
            if (labelLength > firstLine.length()) {
                return false;
            }
            String label = firstLine.substring(0, labelLength).trim();
            if (label.isEmpty() || label.codePoints().anyMatch(Character::isLetterOrDigit)
                    || (firstLabel != null && !firstLabel.equals(label))) {
                return false;
            }
            firstLabel = label;
        }
        return true;
    }

    private static ListItem processListItem(INode node) {
        ListItem listItem = new ListItem(new MultiBoundingBox(), null);
        List<IObject> contents = new ArrayList<>();
        listItem.setLabelLength(calculateLabelLength(node));
        processChildContents(node, contents);
        contents = TextLineProcessor.processTextLines(contents);
        for (IObject content : contents) {
            if (content instanceof TextLine) {
                listItem.add((TextLine)content);
            } else {
                listItem.getContents().add(content);
            }
        }
        if (listItem.getLines().isEmpty()) {
            // A field takes the text after it as its label (#929), so an item with a field can have no text
            // line (#952). The item takes the box of its field, so that the list keeps it.
            for (IObject content : listItem.getContents()) {
                if (content instanceof SemanticFormField) {
                    listItem.getBoundingBox().union(content.getBoundingBox());
                }
            }
        }
        return listItem;
    }

    private static int calculateLabelLength(INode listItem) {
        List<INode> children = listItem.getChildren();
        if (!children.isEmpty()) {
            INode firstChild = children.get(0);
            if (firstChild.getInitialSemanticType() == SemanticType.LIST_LABEL) {
                return getTextChunksLength(firstChild);
            }
        }
        return 0;
    }

    /**
     * Returns the number of characters of the text chunks of a node. A whitespace chunk does not count:
     * TextLineProcessor drops it from the line, so counting it would put the label end inside the body.
     */
    private static int getTextChunksLength(INode node) {
        int result = 0;
        for (INode child : node.getChildren()) {
            if (child instanceof SemanticSpan) {
                TextChunk chunk = ((SemanticSpan)child).getColumns().get(0).getFirstLine().getFirstTextChunk();
                if (!chunk.isWhiteSpaceChunk()) {
                    result += chunk.getValue().length();
                }
            } else {
                result += getTextChunksLength(child);
            }
        }
        return result;
    }

    private static void processTable(INode tableNode) {
        List<INode> tableRows = processTableRows(tableNode);
        if (tableRows.isEmpty()) {
            return;
        }
        int numberOfRows = tableRows.size();
        int numberOfColumns = TableChecker.getNumberOfColumns(tableRows.get(0));
        List<List<TableBorderCell>> table = new ArrayList<>(numberOfRows);
        for (int rowNumber = 0; rowNumber < numberOfRows; rowNumber++) {
            addTableRow(numberOfColumns, table);
        }
        BoundingBox tableBoundingBox = new MultiBoundingBox();
        for (int rowNumber = 0; rowNumber < tableRows.size(); rowNumber++) {
            int columnNumber = 0;
            for (INode elem : tableRows.get(rowNumber).getChildren()) {
                SemanticType type = elem.getInitialSemanticType();
                if (SemanticType.TABLE_CELL != type && SemanticType.TABLE_HEADER != type) {
                    continue;
                }
                while (columnNumber < numberOfColumns && table.get(rowNumber).get(columnNumber) != null) {
                    ++columnNumber;
                }
                TableBorderCell cell = new TableBorderCell(elem, rowNumber, columnNumber);
                cell.setSemanticType(type);
                processTableCell(cell, elem);
                tableBoundingBox.union(cell.getBoundingBox());
                for (int i = 0; i < cell.getRowSpan(); i++) {
                    if (rowNumber + i >= numberOfRows) {
                        numberOfRows++;
                        addTableRow(numberOfColumns, table);
                    }
                    for (int j = 0; j < cell.getColSpan(); j++) {
                        if (columnNumber + j >= numberOfColumns) {
                            addTableColumn(table);
                            numberOfColumns++;
                        }
                        table.get(rowNumber + i).set(columnNumber + j, cell);
                    }
                }
                columnNumber += cell.getColSpan();
            }
        }
        if (tableBoundingBox.isEmpty()) {
            //empty table
            return;
        }
        TableBorder tableBorder = new TableBorder(tableBoundingBox, createRowsForTable(table, numberOfRows, numberOfColumns),
            numberOfRows, numberOfColumns);
        tableBorder.setRecognizedStructureId(null);
        setBoundingBoxesForTableRowsAndTableCells(tableBorder);
        addObjectToContent(tableBorder);
    }

    private static List<INode> processTableRows(INode table) {
        List<INode> listTR = new LinkedList<>();
        for (INode elem : table.getChildren()) {
            SemanticType type = elem.getInitialSemanticType();
            if (SemanticType.TABLE_ROW == type) {
                listTR.add(elem);
                processTableRowsChildren(elem);
            } else if (SemanticType.TABLE_FOOTER == type || SemanticType.TABLE_BODY == type ||
                SemanticType.TABLE_HEADERS == type) {
                for (INode child : elem.getChildren()) {
                    if (SemanticType.TABLE_ROW == child.getInitialSemanticType()) {
                        listTR.add(child);
                        processTableRowsChildren(child);
                    } else {
                        processStructElem(child, elem);
                    }
                }
            } else {
                processStructElem(elem, table);
            }
        }
        return listTR;
    }

    private static void processTableRowsChildren(INode tableRow) {
        for (INode tableCell : tableRow.getChildren()) {
            SemanticType tableCellType = tableCell.getInitialSemanticType();
            if (SemanticType.TABLE_CELL != tableCellType && SemanticType.TABLE_HEADER != tableCellType) {
                processStructElem(tableCell, tableRow);
            }
        }
    }

    private static void addTableRow(int numberOfColumns, List<List<TableBorderCell>> table) {
        List<TableBorderCell> row = new ArrayList<>(numberOfColumns);
        table.add(row);
        for (int columnNumber = 0; columnNumber < numberOfColumns; columnNumber++) {
            row.add(null);
        }
    }

    private static void addTableColumn(List<List<TableBorderCell>> table) {
        for (List<TableBorderCell> tableBorderCells : table) {
            tableBorderCells.add(null);
        }
    }

    private static void processTableCell(TableBorderCell cell, INode elem) {
        List<IObject> rawContents = new ArrayList<>();
        processChildContents(elem, rawContents);
        List<IObject> processed = TextLineProcessor.processTextLines(rawContents);
        TextBlock textBlock = new TextBlock(new MultiBoundingBox());
        for (IObject content : processed) {
            if (content instanceof TextLine) {
                textBlock.add((TextLine) content);
            } else {
                cell.getContents().add(content);
            }
        }
        if (!textBlock.isEmpty()) {
            SemanticParagraph newParagraph = ParagraphProcessor.createParagraphFromTextBlock(textBlock);
            newParagraph.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
            cell.getContents().add(newParagraph);
        }
        BoundingBox cellBoundingBox = new MultiBoundingBox();
        for (IObject content : cell.getContents()) {
            cellBoundingBox.union(content.getBoundingBox());
        }
        cell.setBoundingBox(cellBoundingBox);
    }

    private static void processChildContents(INode elem, List<IObject> contents) {
        contentsStack.add(contents);
        for (INode childChild : elem.getChildren()) {
            processStructElem(childChild, elem);
        }
        contentsStack.pop();
    }

    private static TableBorderRow[] createRowsForTable(List<List<TableBorderCell>> table, int numberOfRows, int numberOfColumns) {
        TableBorderRow[] rows = new TableBorderRow[numberOfRows];
        for (int rowNumber = 0; rowNumber < numberOfRows; rowNumber++) {
            rows[rowNumber] = new TableBorderRow(rowNumber, numberOfColumns, null);
        }
        for (int rowNumber = 0; rowNumber < numberOfRows; rowNumber++) {
            for (int colNumber = 0; colNumber < numberOfColumns; colNumber++) {
                rows[rowNumber].getCells()[colNumber] = table.get(rowNumber).get(colNumber);
                if (rows[rowNumber].getCell(colNumber) == null) {
                    TableBorderCell cell = new TableBorderCell(rowNumber, colNumber, 1, 1, 0L);
                    cell.setSemanticType(SemanticType.TABLE_CELL);
                    rows[rowNumber].getCells()[colNumber] = cell;
                }
            }
        }
        return rows;
    }

    private static void setBoundingBoxesForTableRowsAndTableCells(TableBorder tableBorder) {
        BoundingBox boundingBox = new BoundingBox(tableBorder.getPageNumber(),
            tableBorder.getTopY(), tableBorder.getLeftX(), tableBorder.getTopY(), tableBorder.getLeftX());
        for (int rowNumber = 0; rowNumber < tableBorder.getNumberOfRows(); rowNumber++) {
            BoundingBox rowBoundingBox = new MultiBoundingBox();
            for (int colNumber = 0; colNumber < tableBorder.getNumberOfColumns(); colNumber++) {
                TableBorderCell cell = tableBorder.getCell(rowNumber, colNumber);
                if (cell.getColNumber() == colNumber && cell.getRowNumber() == rowNumber) {
                    if (cell.getBoundingBox().isEmpty()) {
                        cell.setBoundingBox(boundingBox);
                    } else {
                        rowBoundingBox.union(tableBorder.getCell(rowNumber, colNumber).getBoundingBox());
                    }
                }
            }
            tableBorder.getRow(rowNumber).setBoundingBox(rowBoundingBox.isEmpty() ? boundingBox : rowBoundingBox);
        }
        for (int rowNumber = 0; rowNumber < tableBorder.getNumberOfRows(); rowNumber++) {
            for (int columnNumber = 0; columnNumber < tableBorder.getNumberOfColumns(); columnNumber++) {
                TableBorderCell cell = tableBorder.getCell(rowNumber, columnNumber);
                if (cell.getRowNumber() == rowNumber && cell.getColNumber() == columnNumber && cell.getBoundingBox().isEmpty()) {
                    cell.setBoundingBox(boundingBox);
                }
            }
        }
    }

    private static void processCaption(INode node) {
        SemanticCaption caption = new SemanticCaption(createParagraph(node));
        addObjectToContent(caption);
    }

    private static SemanticTOC processTOC(INode node) {
        SemanticTOC toc = new SemanticTOC();
        toc.setBoundingBox(new MultiBoundingBox());
        for (INode child : node.getChildren()) {
            if (child.getInitialSemanticType() == SemanticType.TABLE_OF_CONTENT) {
                toc.add(processTOC(child));
            } else if (child.getInitialSemanticType() == SemanticType.TABLE_OF_CONTENT_ITEM) {
                SemanticTOCI tocItem = processTOCItem(child);
                if (tocItem.getPageNumber() != null) {
                    toc.add(tocItem);
                }
            } else {
                processStructElem(child, node);
            }
        }
        return toc;
    }

    private static SemanticTOCI processTOCItem(INode node) {
        SemanticTOCI tocItem = new SemanticTOCI(new MultiBoundingBox(), null);
        List<IObject> contents = new ArrayList<>();
        processChildContents(node, contents);
        contents = TextLineProcessor.processTextLines(contents);
        for (IObject content : contents) {
            if (content instanceof TextLine) {
                tocItem.add((TextLine)content);
            } else {
                tocItem.getContents().add(content);
            }
        }
        return tocItem;
    }

    private static void processImage(SemanticFigure image, INode parent) {
        GFSANode parentNode = (GFSANode) parent;
        List<ImageChunk> images = image.getImages();
        if (!images.isEmpty()) {
            String alt = parentNode.getStructElem().getStructElemDictionary().getAlternateDescription();
            ImageChunk imageChunk = images.get(0);
            addObjectToContent(alt == null ? imageChunk : new EnrichedImageChunk(imageChunk, alt));
        }
    }

    private static void processTextChunk(SemanticSpan semanticSpan) {
        addObjectToContent(semanticSpan.getColumns().get(0).getFirstLine().getFirstTextChunk());
    }

    private static List<IObject> getContents(INode node) {
        List<IObject> result = new ArrayList<>();
        for (INode child : node.getChildren()) {
            if (child instanceof SemanticSpan) {
                result.add(((SemanticSpan)child).getColumns().get(0).getFirstLine().getFirstTextChunk());
            } else if (child instanceof SemanticFigure) {
                processImage((SemanticFigure)child, node);
            } else {
                result.addAll(getContents(child));
            }
        }
        return result;
    }

    public static void setIgnoreArtifacts(boolean ignoreArtifacts) {
        TaggedDocumentProcessor.ignoreArtifacts = ignoreArtifacts;
    }
}
