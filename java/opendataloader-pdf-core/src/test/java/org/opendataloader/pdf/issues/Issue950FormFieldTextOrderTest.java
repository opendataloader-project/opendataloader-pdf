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
package org.opendataloader.pdf.issues;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDMarkInfo;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureElement;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureNode;
import org.apache.pdfbox.pdmodel.documentinterchange.logicalstructure.PDStructureTreeRoot;
import org.apache.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList;
import org.apache.pdfbox.pdmodel.documentinterchange.taggedpdf.PDPrintFieldAttributeObject;
import org.apache.pdfbox.pdmodel.documentinterchange.taggedpdf.StandardStructureTypes;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.testsupport.TestSamples;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #950: with {@code --use-struct-tree}, a line of text with check boxes in it lost the order of
 * its text. The line is a {@code NonStruct} element: text, a {@code Form} element with
 * {@code PrintField} attributes, text, a second {@code Form} element, text. Each field takes the text
 * after it as its label (#929). The text before the first field left its line, joined the same text
 * of the next line, and came out after the fields of the first line.
 *
 * <p>The samples are synthetic tagged PDFs with the structure and the measurements of a page that a
 * browser prints (an A4 page, 10.5 pt text, a 10.5 pt box, 21.75 pt between the lines). The expected
 * output is the text in the order of the structure tree: the text before a field is a paragraph
 * before that field, and the text of one line does not join the text of another line across a field.
 *
 * <p>The samples and the outputs stay in {@code target/test-samples/issue-950-*}.
 */
class Issue950FormFieldTextOrderTest {

    private static final float FONT_SIZE = 10.5f;
    private static final float CONTROL_SIZE = 10.5f;
    private static final float LINE_PITCH = 21.75f;
    private static final float FIRST_BASELINE = 802.17f;
    /** The bottom of a control below the baseline of the text of its line, as on the printed page. */
    private static final float CONTROL_DROP = 2.25f;
    private static final String PRINT_FIELD = PDPrintFieldAttributeObject.OWNER_PRINT_FIELD;

    /** The x of each part of a line: text, a field, text, a field, text. */
    private static final float TEXT_BEFORE = 30;
    private static final float FIRST_CONTROL = 37.5f;
    private static final float FIRST_LABEL = 52.42f;
    private static final float SECOND_CONTROL = 135.9f;
    private static final float SECOND_LABEL = 150.75f;

    @Test
    void textBeforeAFieldKeepsItsPlaceInTheJson() throws IOException {
        Output output = convert("issue-950-two-lines-json", Issue950FormFieldTextOrderTest::writeTwoLines);

        assertThat(topLevelElements(output.json)).as("top-level elements in the JSON, in order").containsExactly(
            "paragraph|I",
            "form field|agree on this or I",
            "form field|disagree on this",
            "paragraph|I",
            "form field|agree on this or I",
            "form field|disagree on this");
    }

    @Test
    void textBeforeAFieldKeepsItsPlaceInTheMarkdown() throws IOException {
        Output output = convert("issue-950-two-lines-md", Issue950FormFieldTextOrderTest::writeTwoLines);

        assertThat(output.markdownLines()).as("Markdown lines, in order").containsExactly(
            "I",
            "- [x] agree on this or I",
            "- [ ] disagree on this",
            "I",
            "- [ ] agree on this or I",
            "- [x] disagree on this");
    }

    @Test
    void textOnEachSideOfAFieldInAParagraphKeepsItsPlaceInTheJson() throws IOException {
        Output output = convert("issue-950-field-in-p-json", Issue950FormFieldTextOrderTest::writeFieldInParagraph);

        assertThat(topLevelElements(output.json)).as("elements of a P with a field, in order").containsExactly(
            "paragraph|Text before",
            "form field|agree on this",
            "paragraph|text after");
    }

    @Test
    void textOnEachSideOfAFieldInAParagraphKeepsItsPlaceInTheMarkdown() throws IOException {
        Output output = convert("issue-950-field-in-p-md", Issue950FormFieldTextOrderTest::writeFieldInParagraph);

        assertThat(output.markdownLines()).as("Markdown lines of a P with a field, in order").containsExactly(
            "Text before",
            "- [x] agree on this",
            "text after");
    }

    @Test
    void oneLineKeepsTheTextBeforeItsField() throws IOException {
        Output output = convert("issue-950-one-line", Issue950FormFieldTextOrderTest::writeOneLine);

        assertThat(topLevelElements(output.json)).as("top-level elements of one line, in order").containsExactly(
            "paragraph|I",
            "form field|agree on this or I",
            "form field|disagree on this");
    }

    @Test
    void linesWithoutAFieldBetweenThemStayOneParagraph() throws IOException {
        Output output = convert("issue-950-paragraph-before-field",
            Issue950FormFieldTextOrderTest::writeParagraphBeforeField);

        assertThat(topLevelElements(output.json)).as("top-level elements, in order").containsExactly(
            "paragraph|The first line of the text and the second line of the text",
            "form field|agree on this");
    }

    // ---------------------------------------------------------------- samples

    @FunctionalInterface
    private interface Sample {
        void write(Path pdf) throws IOException;
    }

    /** Two lines, each a NonStruct element: text, a check box, text, a check box, text. */
    private static void writeTwoLines(Path pdf) throws IOException {
        try (TaggedPage page = new TaggedPage()) {
            line(page, FIRST_BASELINE, "on", "Agree", null, "Disagree");
            line(page, FIRST_BASELINE - LINE_PITCH, null, "Agree 2", "on", "Disagree 2");
            page.save(pdf);
        }
    }

    /** The first line of {@link #writeTwoLines(Path)} alone. */
    private static void writeOneLine(Path pdf) throws IOException {
        try (TaggedPage page = new TaggedPage()) {
            line(page, FIRST_BASELINE, "on", "Agree", null, "Disagree");
            page.save(pdf);
        }
    }

    /**
     * Two lines of text, each a NonStruct element, 12.6 pt apart, then a line with a check box at its
     * start: the two lines are one paragraph, as without the field.
     */
    private static void writeParagraphBeforeField(Path pdf) throws IOException {
        try (TaggedPage page = new TaggedPage()) {
            page.text(page.element("NonStruct", page.root), TEXT_BEFORE, FIRST_BASELINE,
                "The first line of the text and");
            page.text(page.element("NonStruct", page.root), TEXT_BEFORE, FIRST_BASELINE - 12.6f,
                "the second line of the text");
            PDStructureElement row = page.element("NonStruct", page.root);
            float baseline = FIRST_BASELINE - 12.6f - LINE_PITCH;
            PDStructureElement form = page.element(StandardStructureTypes.FORM, row);
            form.getCOSObject().setItem(COSName.A, splitAttributes(PDPrintFieldAttributeObject.ROLE_CB, "on", "Agree"));
            page.control(form, TEXT_BEFORE, baseline - CONTROL_DROP, true);
            page.text(page.element("NonStruct", row), TEXT_BEFORE + FIRST_LABEL - FIRST_CONTROL, baseline,
                "agree on this");
            page.save(pdf);
        }
    }

    /**
     * One line in a {@code P} element: text, a check box, its label, and more text, each a NonStruct
     * element of the {@code P}.
     */
    private static void writeFieldInParagraph(Path pdf) throws IOException {
        try (TaggedPage page = new TaggedPage()) {
            PDStructureElement paragraph = page.element(StandardStructureTypes.P, page.root);
            page.text(page.element("NonStruct", paragraph), TEXT_BEFORE, FIRST_BASELINE, "Text before");
            float control = 88;
            PDStructureElement form = page.element(StandardStructureTypes.FORM, paragraph);
            form.getCOSObject().setItem(COSName.A, splitAttributes(PDPrintFieldAttributeObject.ROLE_CB, "on", "Agree"));
            page.control(form, control, FIRST_BASELINE - CONTROL_DROP, true);
            float label = control + FIRST_LABEL - FIRST_CONTROL;
            page.text(page.element("NonStruct", paragraph), label, FIRST_BASELINE, "agree on this");
            page.text(page.element("NonStruct", paragraph), label + 70, FIRST_BASELINE, "text after");
            page.save(pdf);
        }
    }

    private static void line(TaggedPage page, float baseline, String firstChecked, String firstDesc,
                             String secondChecked, String secondDesc) throws IOException {
        PDStructureElement line = page.element("NonStruct", page.root);
        page.text(page.element("NonStruct", line), TEXT_BEFORE, baseline, "I");
        PDStructureElement first = page.element(StandardStructureTypes.FORM, line);
        first.getCOSObject().setItem(COSName.A,
            splitAttributes(PDPrintFieldAttributeObject.ROLE_CB, firstChecked, firstDesc));
        page.control(first, FIRST_CONTROL, baseline - CONTROL_DROP, firstChecked != null);
        page.text(page.element("NonStruct", line), FIRST_LABEL, baseline, "agree on this or I");
        PDStructureElement second = page.element(StandardStructureTypes.FORM, line);
        second.getCOSObject().setItem(COSName.A,
            splitAttributes(PDPrintFieldAttributeObject.ROLE_CB, secondChecked, secondDesc));
        page.control(second, SECOND_CONTROL, baseline - CONTROL_DROP, secondChecked != null);
        page.text(page.element("NonStruct", line), SECOND_LABEL, baseline, "disagree on this");
    }

    /** The PrintField attributes as a browser writes them: one attribute dictionary for each key. */
    private static COSArray splitAttributes(String role, String checked, String desc) {
        COSArray attributes = new COSArray();
        COSDictionary roleAttribute = new COSDictionary();
        roleAttribute.setName(COSName.O, PRINT_FIELD);
        roleAttribute.setName(COSName.getPDFName("Role"), role);
        attributes.add(roleAttribute);
        if (checked != null) {
            COSDictionary checkedAttribute = new COSDictionary();
            checkedAttribute.setName(COSName.O, PRINT_FIELD);
            checkedAttribute.setName(COSName.getPDFName("checked"), checked);
            attributes.add(checkedAttribute);
        }
        COSDictionary descAttribute = new COSDictionary();
        descAttribute.setName(COSName.O, PRINT_FIELD);
        descAttribute.setString(COSName.getPDFName("Desc"), desc);
        attributes.add(descAttribute);
        return attributes;
    }

    /** A one-page tagged A4 PDF under a {@code Document} element; each drawing is a marked-content sequence. */
    private static final class TaggedPage implements AutoCloseable {
        private final PDDocument document = new PDDocument();
        private final PDPage page = new PDPage(PDRectangle.A4);
        private final PDStructureTreeRoot treeRoot = new PDStructureTreeRoot();
        private final PDStructureElement root;
        private final COSArray parents = new COSArray();
        private final PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        private final PDPageContentStream content;

        TaggedPage() throws IOException {
            document.addPage(page);
            page.setStructParents(0);
            document.getDocumentCatalog().setStructureTreeRoot(treeRoot);
            PDMarkInfo markInfo = new PDMarkInfo();
            markInfo.setMarked(true);
            document.getDocumentCatalog().setMarkInfo(markInfo);
            root = new PDStructureElement(StandardStructureTypes.DOCUMENT, treeRoot);
            treeRoot.appendKid(root);
            content = new PDPageContentStream(document, page);
        }

        PDStructureElement element(String type, PDStructureNode parent) {
            PDStructureElement element = new PDStructureElement(type, parent);
            parent.appendKid(element);
            return element;
        }

        void text(PDStructureElement element, float x, float baseline, String text) throws IOException {
            begin(element);
            content.beginText();
            content.setFont(font, FONT_SIZE);
            content.newLineAtOffset(x, baseline);
            content.showText(text);
            content.endText();
            content.endMarkedContent();
        }

        /** A box with a tick if on. */
        void control(PDStructureElement element, float left, float bottom, boolean on) throws IOException {
            begin(element);
            content.setLineWidth(1);
            content.addRect(left, bottom, CONTROL_SIZE, CONTROL_SIZE);
            content.stroke();
            if (on) {
                content.moveTo(left + 2, bottom + 5);
                content.lineTo(left + 4.2f, bottom + 2.6f);
                content.lineTo(left + 8.4f, bottom + 8);
                content.stroke();
            }
            content.endMarkedContent();
        }

        private void begin(PDStructureElement element) throws IOException {
            int mcid = parents.size();
            COSDictionary properties = new COSDictionary();
            properties.setInt(COSName.MCID, mcid);
            content.beginMarkedContent(COSName.getPDFName(element.getStructureType()), PDPropertyList.create(properties));
            element.setPage(page);
            COSBase kids = element.getCOSObject().getDictionaryObject(COSName.K);
            if (kids == null) {
                element.getCOSObject().setInt(COSName.K, mcid);
            } else if (kids instanceof COSArray) {
                ((COSArray) kids).add(COSInteger.get(mcid));
            } else {
                COSArray array = new COSArray();
                array.add(kids);
                array.add(COSInteger.get(mcid));
                element.getCOSObject().setItem(COSName.K, array);
            }
            parents.add(element);
        }

        void save(Path pdf) throws IOException {
            content.close();
            COSArray nums = new COSArray();
            nums.add(COSInteger.get(0));
            nums.add(parents);
            COSDictionary parentTree = new COSDictionary();
            parentTree.setItem(COSName.NUMS, nums);
            treeRoot.getCOSObject().setItem(COSName.PARENT_TREE, parentTree);
            treeRoot.getCOSObject().setInt(COSName.PARENT_TREE_NEXT_KEY, 1);
            document.save(pdf.toFile());
        }

        @Override
        public void close() throws IOException {
            document.close();
        }
    }

    // ---------------------------------------------------------------- conversion

    private static final class Output {
        private final JsonNode json;
        private final String markdown;

        Output(JsonNode json, String markdown) {
            this.json = json;
            this.markdown = markdown;
        }

        List<String> markdownLines() {
            return markdown.lines().map(String::trim).filter(line -> !line.isEmpty()).collect(Collectors.toList());
        }
    }

    private static Output convert(String name, Sample sample) throws IOException {
        Path directory = TestSamples.emptyDirectory(name);
        Path pdf = directory.resolve(name + ".pdf");
        sample.write(pdf);
        Config config = new Config();
        config.setOutputFolder(directory.toString());
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        config.setUseStructTree(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        JsonNode json = new ObjectMapper().readTree(directory.resolve(name + ".json").toFile());
        String markdown = Files.readString(directory.resolve(name + ".md"), StandardCharsets.UTF_8);
        return new Output(json, markdown);
    }

    /** Each element of the page as {@code type|content}, in the order of the JSON. */
    private static List<String> topLevelElements(JsonNode json) {
        List<String> elements = new ArrayList<>();
        for (JsonNode node : json.path("kids")) {
            elements.add(node.path("type").asText() + "|" + node.path("content").asText());
        }
        return elements;
    }
}
