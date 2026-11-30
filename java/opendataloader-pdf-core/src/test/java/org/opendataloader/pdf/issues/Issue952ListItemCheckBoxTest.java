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
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.processors.DocumentProcessor;
import org.opendataloader.pdf.testsupport.TestSamples;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #952: with {@code --use-struct-tree}, a list item that has a {@code Form} child with
 * {@code PrintField} attributes did not come out at all: not its field, and not its text. A browser
 * makes this structure for each list item with a check box or a radio button: {@code LI} with a
 * {@code Lbl} (a drawn bullet), the {@code Form} element (the drawn control), and the label as a
 * {@code NonStruct} element. The field takes the label (#929), so the item had no text line, and the
 * list left it out.
 *
 * <p>The samples are synthetic tagged PDFs with the structure and the measurements of a page that a
 * browser prints (an A4 page, 10.5 pt text, a 10.5 pt box, 12 pt between the items). The expected
 * output: each list item comes out, with the state of its field and its label once. In Markdown the
 * item is a task list item of the list, as #929 writes a field.
 *
 * <p>The samples and the outputs stay in {@code target/test-samples/issue-952-*}.
 */
class Issue952ListItemCheckBoxTest {

    private static final float FONT_SIZE = 10.5f;
    private static final float CONTROL_SIZE = 10.5f;
    private static final float ITEM_PITCH = 12;
    private static final float FIRST_BASELINE = 757.92f;
    private static final float CONTROL_DROP = 2.25f;
    private static final float BULLET_X = 51;
    private static final float CONTROL_LEFT = 64.5f;
    private static final float FIELD_LABEL_LEFT = 79.5f;
    private static final float TEXT_LEFT = 60;
    private static final String PRINT_FIELD = PDPrintFieldAttributeObject.OWNER_PRINT_FIELD;

    @Test
    void listItemsWithACheckBoxComeOutInTheMarkdown() throws IOException {
        Output output = convert("issue-952-check-boxes-md", page -> writeList(page, PDPrintFieldAttributeObject.ROLE_CB));

        assertThat(output.markdownLines()).as("Markdown lines of the list, in order").containsExactly(
            "- [x] Item 1",
            "- [ ] Item 2",
            "- Item 3");
    }

    @Test
    void listItemsWithACheckBoxComeOutInTheJson() throws IOException {
        Output output = convert("issue-952-check-boxes-json", page -> writeList(page, PDPrintFieldAttributeObject.ROLE_CB));

        assertThat(listItems(output.json)).as("list items in the JSON: text, then each form field").containsExactly(
            "Item 1 | check box on Item 1",
            "Item 2 | check box off Item 2",
            "Item 3 |");
    }

    @Test
    void listItemsWithACheckBoxKeepTheirLabelInHtmlAndText() throws IOException {
        Output output = convert("issue-952-check-boxes-html", page -> writeList(page, PDPrintFieldAttributeObject.ROLE_CB));

        List<String> items = new ArrayList<>();
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("<li[^>]*>(.*?)</li>", java.util.regex.Pattern.DOTALL)
            .matcher(output.html);
        while (matcher.find()) {
            items.add(matcher.group(1).replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim());
        }
        assertThat(items).as("text of each HTML list item").containsExactly("Item 1", "Item 2", "Item 3");
        assertThat(output.textLines()).as("lines of the text output").containsSubsequence("Item 1", "Item 2", "Item 3");
    }

    @Test
    void listItemsWithARadioButtonComeOutInTheMarkdown() throws IOException {
        Output output = convert("issue-952-radio-buttons-md", page -> writeList(page, PDPrintFieldAttributeObject.ROLE_RB));

        assertThat(output.markdownLines()).as("Markdown lines of a list with radio buttons, in order").containsExactly(
            "- [x] Item 1",
            "- [ ] Item 2",
            "- Item 3");
    }

    @Test
    void listItemsWithAnImageBulletAndACheckBoxComeOut() throws IOException {
        Output output = convert("issue-952-image-bullets",
            page -> writeList(page, PDPrintFieldAttributeObject.ROLE_CB, true));

        assertThat(output.markdownLines()).as("Markdown lines of a list with image bullets, in order")
            .containsSubsequence("- [x] Item 1", "- [ ] Item 2", "- Item 3");
        assertThat(listItems(output.json)).as("list items in the JSON of a list with image bullets").containsExactly(
            "Item 1 | check box on Item 1",
            "Item 2 | check box off Item 2",
            "Item 3 |");
    }

    @Test
    void aListWithoutFieldsKeepsItsOutput() throws IOException {
        Output output = convert("issue-952-plain-list", Issue952ListItemCheckBoxTest::writePlainList);

        assertThat(output.markdownLines()).as("Markdown lines of a list without fields").containsExactly(
            "- Item 1",
            "- Item 2");
    }

    // ---------------------------------------------------------------- samples

    @FunctionalInterface
    private interface Sample {
        void write(TaggedPage page) throws IOException;
    }

    /** A bulleted list: two items with a field (the first is on), then an item with text only. */
    private static void writeList(TaggedPage page, String role) throws IOException {
        writeList(page, role, false);
    }

    /**
     * The list of {@link #writeList(TaggedPage, String)}; with {@code imageBullets}, each bullet is a small image, so
     * the bullet comes before the field in the contents of the item.
     */
    private static void writeList(TaggedPage page, String role, boolean imageBullets) throws IOException {
        PDStructureElement list = page.list();
        float baseline = FIRST_BASELINE;
        String[][] fields = {{"Item 1", "on"}, {"Item 2", null}};
        for (String[] field : fields) {
            PDStructureElement item = page.element(StandardStructureTypes.LI, list);
            page.bullet(page.element(StandardStructureTypes.LBL, item), baseline, imageBullets);
            PDStructureElement form = page.element(StandardStructureTypes.FORM, item);
            form.getCOSObject().setItem(COSName.A, splitAttributes(role, field[1], field[0]));
            page.control(form, baseline - CONTROL_DROP, PDPrintFieldAttributeObject.ROLE_RB.equals(role), field[1] != null);
            page.text(page.element("NonStruct", item), FIELD_LABEL_LEFT, baseline, field[0]);
            baseline -= ITEM_PITCH;
        }
        PDStructureElement item = page.element(StandardStructureTypes.LI, list);
        page.bullet(page.element(StandardStructureTypes.LBL, item), baseline, imageBullets);
        page.text(page.element("NonStruct", item), TEXT_LEFT, baseline, "Item 3");
    }

    /** A bulleted list of two items with text only. */
    private static void writePlainList(TaggedPage page) throws IOException {
        PDStructureElement list = page.list();
        float baseline = FIRST_BASELINE;
        for (String text : new String[]{"Item 1", "Item 2"}) {
            PDStructureElement item = page.element(StandardStructureTypes.LI, list);
            page.bullet(page.element(StandardStructureTypes.LBL, item), baseline);
            page.text(page.element("NonStruct", item), TEXT_LEFT, baseline, text);
            baseline -= ITEM_PITCH;
        }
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

        /** An {@code L} element with {@code ListNumbering Disc}, as a browser writes a bulleted list. */
        PDStructureElement list() {
            PDStructureElement list = element(StandardStructureTypes.L, root);
            COSDictionary attribute = new COSDictionary();
            attribute.setName(COSName.O, "List");
            attribute.setName(COSName.getPDFName("ListNumbering"), "Disc");
            list.getCOSObject().setItem(COSName.A, attribute);
            return list;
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

        /** A drawn bullet: a filled disc, no text. */
        void bullet(PDStructureElement element, float baseline) throws IOException {
            bullet(element, baseline, false);
        }

        /** A bullet: a filled disc, or a small image of a disc. No text. */
        void bullet(PDStructureElement element, float baseline, boolean image) throws IOException {
            if (image) {
                BufferedImage disc = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
                for (int x = 0; x < 8; x++) {
                    for (int y = 0; y < 8; y++) {
                        boolean inside = (x - 3.5) * (x - 3.5) + (y - 3.5) * (y - 3.5) <= 12;
                        disc.setRGB(x, y, inside ? Color.BLACK.getRGB() : Color.WHITE.getRGB());
                    }
                }
                PDImageXObject xObject = LosslessFactory.createFromImage(document, disc);
                begin(element);
                content.drawImage(xObject, BULLET_X - 2.6f, baseline + 0.4f, 5.2f, 5.2f);
                content.endMarkedContent();
                return;
            }
            begin(element);
            circle(BULLET_X, baseline + 3, 2.6f);
            content.fill();
            content.endMarkedContent();
        }

        /** A box (with a tick if on) or a circle (with a dot if on). */
        void control(PDStructureElement element, float bottom, boolean radio, boolean on) throws IOException {
            begin(element);
            content.setLineWidth(1);
            if (radio) {
                float radius = CONTROL_SIZE / 2;
                circle(CONTROL_LEFT + radius, bottom + radius, radius);
                content.stroke();
                if (on) {
                    circle(CONTROL_LEFT + radius, bottom + radius, radius / 2);
                    content.fill();
                }
            } else {
                content.addRect(CONTROL_LEFT, bottom, CONTROL_SIZE, CONTROL_SIZE);
                content.stroke();
                if (on) {
                    content.moveTo(CONTROL_LEFT + 2, bottom + 5);
                    content.lineTo(CONTROL_LEFT + 4.2f, bottom + 2.6f);
                    content.lineTo(CONTROL_LEFT + 8.4f, bottom + 8);
                    content.stroke();
                }
            }
            content.endMarkedContent();
        }

        private void circle(float centerX, float centerY, float radius) throws IOException {
            float k = 0.5523f * radius;
            content.moveTo(centerX + radius, centerY);
            content.curveTo(centerX + radius, centerY + k, centerX + k, centerY + radius, centerX, centerY + radius);
            content.curveTo(centerX - k, centerY + radius, centerX - radius, centerY + k, centerX - radius, centerY);
            content.curveTo(centerX - radius, centerY - k, centerX - k, centerY - radius, centerX, centerY - radius);
            content.curveTo(centerX + k, centerY - radius, centerX + radius, centerY - k, centerX + radius, centerY);
            content.closePath();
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
        private final String html;
        private final String text;

        Output(JsonNode json, String markdown, String html, String text) {
            this.json = json;
            this.markdown = markdown;
            this.html = html;
            this.text = text;
        }

        List<String> markdownLines() {
            return lines(markdown);
        }

        List<String> textLines() {
            return lines(text);
        }

        private static List<String> lines(String value) {
            return value.lines().map(String::trim).filter(line -> !line.isEmpty()).collect(Collectors.toList());
        }
    }

    private static Output convert(String name, Sample sample) throws IOException {
        Path directory = TestSamples.emptyDirectory(name);
        Path pdf = directory.resolve(name + ".pdf");
        try (TaggedPage page = new TaggedPage()) {
            sample.write(page);
            page.save(pdf);
        }
        Config config = new Config();
        config.setOutputFolder(directory.toString());
        config.setGenerateJSON(true);
        config.setGenerateMarkdown(true);
        config.setGenerateHtml(true);
        config.setGenerateText(true);
        config.setUseStructTree(true);
        DocumentProcessor.processFile(pdf.toString(), config);
        JsonNode json = new ObjectMapper().readTree(directory.resolve(name + ".json").toFile());
        String markdown = Files.readString(directory.resolve(name + ".md"), StandardCharsets.UTF_8);
        String html = Files.readString(directory.resolve(name + ".html"), StandardCharsets.UTF_8);
        String text = Files.readString(directory.resolve(name + ".txt"), StandardCharsets.UTF_8);
        return new Output(json, markdown, html, text);
    }

    /**
     * Each list item of the JSON as {@code <its own text, or else the text of its form field> | <each form field
     * as role, state, label>}.
     */
    private static List<String> listItems(JsonNode json) {
        List<String> items = new ArrayList<>();
        for (JsonNode node : json.findParents("type")) {
            if (!"list item".equals(node.path("type").asText())) {
                continue;
            }
            List<String> fields = new ArrayList<>();
            String label = node.path("content").asText().trim();
            for (JsonNode kid : node.path("kids")) {
                if ("form field".equals(kid.path("type").asText())) {
                    fields.add(kid.path("field role").asText() + " " + kid.path("checked").asText() + " "
                        + kid.path("content").asText());
                    if (label.isEmpty()) {
                        label = kid.path("content").asText().trim();
                    }
                }
            }
            items.add((label + " | " + String.join(", ", fields)).trim());
        }
        return items;
    }
}
