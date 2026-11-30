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
import org.opendataloader.pdf.api.cli.CLIOptions;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.testsupport.TestSamples;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #955: in tag mode ({@code --use-struct-tree}), the default reading order sorted the content again
 * after the structure tree. The option says that tag mode uses the structure tree for the reading order.
 * On a page that a browser prints, a line has text, a check box, text, a check box, and text (#950). The
 * box of each field is a little higher at the top than the box of the text before it, so the sort put
 * the fields of a line before the text that comes first in the structure tree.
 *
 * <p>The samples are synthetic tagged PDFs with the structure and the measurements of that page: an A4
 * page, 10.5 pt text, 21.75 pt between the lines, and a stroked box that holds the text box of its line,
 * 0.33 pt lower at the bottom and 0.67 pt higher at the top. The expected output: without a reading order
 * on the command line, the content comes in the order of the structure tree; {@code --reading-order xycut}
 * still sorts it; a header comes before the body of its page and a footer after it.
 *
 * <p>The samples and the outputs stay in {@code target/test-samples/issue-955-*}.
 */
class Issue955StructTreeReadingOrderTest {

    private static final float FONT_SIZE = 10.5f;
    private static final float LINE_PITCH = 21.75f;
    private static final float FIRST_BASELINE = 802.17f;
    /** The box of the control, stroked with 1 pt: from 2.69 pt below the baseline to 10.46 pt above it. */
    private static final float CONTROL_SIZE = 12.15f;
    private static final float CONTROL_DROP = 2.19f;
    private static final String PRINT_FIELD = PDPrintFieldAttributeObject.OWNER_PRINT_FIELD;

    private static final float TEXT_BEFORE = 30;
    private static final float FIRST_CONTROL = 37.5f;
    private static final float FIRST_LABEL = 52.42f;
    private static final float SECOND_CONTROL = 135.9f;
    private static final float SECOND_LABEL = 150.75f;

    private static final List<String> TREE_ORDER = List.of(
        "paragraph|I", "form field|agree on this or I", "form field|disagree on this",
        "paragraph|I", "form field|agree on this or I", "form field|disagree on this");

    @Test
    void theDefaultReadingOrderKeepsTheOrderOfTheStructureTreeInTheJson() throws IOException {
        Output output = convert("issue-955-default-json", Issue955StructTreeReadingOrderTest::writeTwoLines, null, false);

        assertThat(topLevelElements(output.json)).as("top-level elements in the JSON with the default reading order")
            .containsExactlyElementsOf(TREE_ORDER);
    }

    @Test
    void theDefaultReadingOrderKeepsTheOrderOfTheStructureTreeInTheMarkdown() throws IOException {
        Output output = convert("issue-955-default-md", Issue955StructTreeReadingOrderTest::writeTwoLines, null, false);

        assertThat(output.markdownLines()).as("Markdown lines with the default reading order").containsExactly(
            "I",
            "- [x] agree on this or I",
            "- [ ] disagree on this",
            "I",
            "- [ ] agree on this or I",
            "- [x] disagree on this");
    }

    /** The order that the sort gives on main: the option keeps it. */
    @Test
    void anExplicitXycutStillSortsTheContent() throws IOException {
        Output output = convert("issue-955-explicit-xycut", Issue955StructTreeReadingOrderTest::writeTwoLines,
            Config.READING_ORDER_XYCUT, false);

        assertThat(topLevelElements(output.json)).as("top-level elements with --reading-order xycut")
            .containsExactly(
                "form field|agree on this or I", "form field|disagree on this", "paragraph|I",
                "form field|agree on this or I", "form field|disagree on this", "paragraph|I");
    }

    /** The help of --reading-order (and options.json, from which the wrappers are generated) says the new default. */
    @Test
    void theReadingOrderOptionSaysThatTagModeKeepsTheOrderOfTheStructureTree() throws IOException {
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        CLIOptions.exportOptionsAsJson(new PrintStream(exported, true, StandardCharsets.UTF_8));
        String description = "";
        for (JsonNode option : new ObjectMapper().readTree(exported.toString(StandardCharsets.UTF_8)).path("options")) {
            if ("reading-order".equals(option.path("name").asText())) {
                description = option.path("description").asText();
            }
        }
        assertThat(description).as("help text of --reading-order").contains("--use-struct-tree", "structure tree");
    }

    @Test
    void aHeaderComesBeforeAndAFooterAfterTheBodyOfItsPage() throws IOException {
        Output output = convert("issue-955-header-footer", Issue955StructTreeReadingOrderTest::writePagesWithHeaderAndFooter,
            null, true);

        List<String> types = new ArrayList<>();
        for (JsonNode node : output.json.path("kids")) {
            types.add(node.path("page number").asInt() + " " + node.path("type").asText());
        }
        assertThat(types).as("elements of each page with --include-header-footer").containsExactly(
            "1 header", "1 paragraph", "1 footer",
            "2 header", "2 paragraph", "2 footer",
            "3 header", "3 paragraph", "3 footer");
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

    /**
     * Three pages, each with a pagination header artifact at the top, one paragraph of the tree, and a
     * pagination footer artifact at the bottom. The artifacts are drawn after the paragraph, as some producers
     * write them.
     */
    private static void writePagesWithHeaderAndFooter(Path pdf) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDStructureTreeRoot treeRoot = new PDStructureTreeRoot();
            document.getDocumentCatalog().setStructureTreeRoot(treeRoot);
            PDMarkInfo markInfo = new PDMarkInfo();
            markInfo.setMarked(true);
            document.getDocumentCatalog().setMarkInfo(markInfo);
            PDStructureElement root = new PDStructureElement(StandardStructureTypes.DOCUMENT, treeRoot);
            treeRoot.appendKid(root);
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            COSArray nums = new COSArray();
            for (int index = 0; index < 3; index++) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                page.setStructParents(index);
                PDStructureElement paragraph = new PDStructureElement(StandardStructureTypes.P, root);
                root.appendKid(paragraph);
                paragraph.setPage(page);
                paragraph.getCOSObject().setInt(COSName.K, 0);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    COSDictionary properties = new COSDictionary();
                    properties.setInt(COSName.MCID, 0);
                    content.beginMarkedContent(COSName.P, PDPropertyList.create(properties));
                    showText(content, font, 72, 600, "Body text of page " + (index + 1) + " in the structure tree.");
                    content.endMarkedContent();
                    artifact(content, font, "Header", 790, "Report of the office");
                    artifact(content, font, "Footer", 40, "Page " + (index + 1));
                }
                COSArray parents = new COSArray();
                parents.add(paragraph);
                nums.add(COSInteger.get(index));
                nums.add(parents);
            }
            COSDictionary parentTree = new COSDictionary();
            parentTree.setItem(COSName.NUMS, nums);
            treeRoot.getCOSObject().setItem(COSName.PARENT_TREE, parentTree);
            treeRoot.getCOSObject().setInt(COSName.PARENT_TREE_NEXT_KEY, 3);
            document.save(pdf.toFile());
        }
    }

    private static void artifact(PDPageContentStream content, PDType1Font font, String subtype, float y, String text)
            throws IOException {
        COSDictionary properties = new COSDictionary();
        properties.setName(COSName.TYPE, "Pagination");
        properties.setName(COSName.SUBTYPE, subtype);
        content.beginMarkedContent(COSName.ARTIFACT, PDPropertyList.create(properties));
        showText(content, font, 72, y, text);
        content.endMarkedContent();
    }

    private static void showText(PDPageContentStream content, PDType1Font font, float x, float y, String text)
            throws IOException {
        content.beginText();
        content.setFont(font, FONT_SIZE);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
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

        /** A box with a tick if on, stroked with 1 pt. */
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

    /** Converts the sample in tag mode; {@code readingOrder} null keeps the default, as without the option. */
    private static Output convert(String name, Sample sample, String readingOrder, boolean includeHeaderFooter)
            throws IOException {
        Path directory = TestSamples.emptyDirectory(name);
        Path pdf = directory.resolve(name + ".pdf");
        sample.write(pdf);
        Config config = new Config();
        config.setOutputFolder(directory.toString());
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        config.setUseStructTree(true);
        if (readingOrder != null) {
            config.setReadingOrder(readingOrder);
        }
        config.setIncludeHeaderFooter(includeHeaderFooter);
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
