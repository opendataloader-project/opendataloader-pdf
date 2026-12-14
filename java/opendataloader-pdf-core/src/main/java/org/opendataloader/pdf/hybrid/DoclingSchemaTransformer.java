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
package org.opendataloader.pdf.hybrid;

import com.fasterxml.jackson.databind.JsonNode;
import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.opendataloader.pdf.entities.TableCellTextChunk;
import org.opendataloader.pdf.hybrid.HybridClient.HybridResponse;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticHeading;
import org.verapdf.wcag.algorithms.entities.SemanticParagraph;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Transforms Docling JSON output to OpenDataLoader IObject hierarchy.
 *
 * <p>This transformer handles the DoclingDocument JSON format and converts
 * its elements (texts, tables, pictures) to the equivalent IObject types
 * used by OpenDataLoader's downstream processors and generators.
 *
 * <h2>Schema Mapping</h2>
 * <ul>
 *   <li>texts (label: text) → SemanticParagraph</li>
 *   <li>texts (label: section_header) → SemanticHeading</li>
 *   <li>texts (label: caption, footnote) → SemanticParagraph</li>
 *   <li>texts (label: page_header, page_footer) → SemanticParagraph in its own SemanticHeaderOrFooter</li>
 *   <li>tables → TableBorder with rows and cells</li>
 *   <li>pictures → SemanticPicture (with optional description)</li>
 * </ul>
 *
 * <h2>Coordinate System</h2>
 * <p>Both Docling and OpenDataLoader use BOTTOMLEFT origin. Docling provides
 * bbox as {l, t, r, b} while OpenDataLoader uses [left, bottom, right, top].
 * When Docling uses TOPLEFT origin, coordinates are converted appropriately.
 *
 * <h2>Thread Safety</h2>
 * <p>This class is NOT thread-safe. The {@code transform()} method updates
 * internal state (pictureIndex) during each call. Concurrent calls
 * to transform() on the same instance may produce incorrect results.
 * Use separate instances for concurrent transformations.
 */
public class DoclingSchemaTransformer implements HybridSchemaTransformer {

    private static final Logger LOGGER = Logger.getLogger(DoclingSchemaTransformer.class.getCanonicalName());

    private static final String BACKEND_TYPE = "docling-fast";

    // Picture index counter — accumulates across transform() calls on the same instance
    // to ensure document-unique indices when processing chunked responses (#352).
    private int pictureIndex;

    // Docling text labels
    private static final String LABEL_TEXT = "text";
    private static final String LABEL_SECTION_HEADER = "section_header";
    private static final String LABEL_CAPTION = "caption";
    private static final String LABEL_FOOTNOTE = "footnote";
    private static final String LABEL_PAGE_HEADER = "page_header";
    private static final String LABEL_PAGE_FOOTER = "page_footer";
    private static final String LABEL_LIST_ITEM = "list_item";
    private static final String LABEL_FORMULA = "formula";

    // Docling section_header depth, carried as a top-level field on the text node
    private static final String FIELD_LEVEL = "level";
    private static final int DEFAULT_HEADING_LEVEL = 1;
    private static final int MIN_HEADING_LEVEL = 1;
    // Markdown stops at H6, so deeper levels are clamped rather than emitted
    private static final int MAX_HEADING_LEVEL = 6;

    // Docling coordinate origins
    private static final String COORD_ORIGIN_BOTTOMLEFT = "BOTTOMLEFT";
    private static final String COORD_ORIGIN_TOPLEFT = "TOPLEFT";

    @Override
    public String getBackendType() {
        return BACKEND_TYPE;
    }

    @Override
    public List<List<IObject>> transform(HybridResponse response, Map<Integer, Double> pageHeights) {
        JsonNode json = response.getJson();
        if (json == null) {
            LOGGER.log(Level.WARNING, "HybridResponse JSON is null, returning empty result");
            return Collections.emptyList();
        }

        // Note: pictureIndex is NOT reset here — it must accumulate across
        // multiple transform() calls when processing chunked responses (#352).
        // Each transformer instance starts with pictureIndex=0 (field default),
        // so single-call usage is unaffected.

        // Determine number of pages from page info or content
        int numPages = determinePageCount(json, pageHeights);

        // Initialize result list
        List<List<IObject>> result = new ArrayList<>(numPages);
        for (int i = 0; i < numPages; i++) {
            result.add(new ArrayList<>());
        }

        // Transform texts
        JsonNode texts = json.get("texts");
        if (texts != null && texts.isArray()) {
            for (JsonNode textNode : texts) {
                transformText(textNode, result, pageHeights);
            }
        }

        // Transform tables
        JsonNode tables = json.get("tables");
        if (tables != null && tables.isArray()) {
            for (JsonNode tableNode : tables) {
                transformTable(tableNode, result, pageHeights);
            }
        }

        // Transform pictures
        JsonNode pictures = json.get("pictures");
        if (pictures != null && pictures.isArray()) {
            for (JsonNode pictureNode : pictures) {
                transformPicture(pictureNode, result, pageHeights);
            }
        }

        // Sort each page's contents by reading order (top to bottom, left to right)
        for (List<IObject> pageContents : result) {
            sortByReadingOrder(pageContents);
        }

        return result;
    }

    @Override
    public List<IObject> transformPage(int pageNumber, JsonNode pageContent, double pageHeight) {
        Map<Integer, Double> pageHeights = new HashMap<>();
        pageHeights.put(pageNumber, pageHeight);

        // Create a wrapper response with just this page's content
        HybridResponse singlePageResponse = new HybridResponse("", pageContent, Collections.emptyMap());
        List<List<IObject>> result = transform(singlePageResponse, pageHeights);

        if (result.isEmpty()) {
            return Collections.emptyList();
        }

        // Find the page in the result
        int pageIndex = pageNumber - 1;
        if (pageIndex >= 0 && pageIndex < result.size()) {
            return result.get(pageIndex);
        }

        return Collections.emptyList();
    }

    /**
     * Determines the number of pages from the JSON response.
     */
    private int determinePageCount(JsonNode json, Map<Integer, Double> pageHeights) {
        // First check pageHeights if provided
        if (pageHeights != null && !pageHeights.isEmpty()) {
            return pageHeights.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
        }

        // Check pages array in JSON
        JsonNode pages = json.get("pages");
        if (pages != null && pages.isArray()) {
            return pages.size();
        }

        // Check page_dimensions or similar
        JsonNode pageDimensions = json.get("page_dimensions");
        if (pageDimensions != null && pageDimensions.isObject()) {
            int maxPage = 0;
            Iterator<String> fieldNames = pageDimensions.fieldNames();
            while (fieldNames.hasNext()) {
                try {
                    int pageNum = Integer.parseInt(fieldNames.next());
                    maxPage = Math.max(maxPage, pageNum);
                } catch (NumberFormatException e) {
                    // ignore
                }
            }
            return maxPage;
        }

        // Default to scanning content
        return scanContentForPageCount(json);
    }

    /**
     * Scans content elements to determine page count.
     */
    private int scanContentForPageCount(JsonNode json) {
        int maxPage = 0;

        JsonNode texts = json.get("texts");
        if (texts != null && texts.isArray()) {
            for (JsonNode text : texts) {
                maxPage = Math.max(maxPage, getPageNumberFromProv(text));
            }
        }

        JsonNode tables = json.get("tables");
        if (tables != null && tables.isArray()) {
            for (JsonNode table : tables) {
                maxPage = Math.max(maxPage, getPageNumberFromProv(table));
            }
        }

        return maxPage;
    }

    /**
     * Extracts page number from provenance info.
     */
    private int getPageNumberFromProv(JsonNode node) {
        JsonNode prov = node.get("prov");
        if (prov != null && prov.isArray() && prov.size() > 0) {
            JsonNode firstProv = prov.get(0);
            JsonNode pageNo = firstProv.get("page_no");
            if (pageNo != null && pageNo.isInt()) {
                return pageNo.asInt();
            }
        }
        return 0;
    }

    /**
     * Transforms a Docling text element to an IObject.
     */
    private void transformText(JsonNode textNode, List<List<IObject>> result, Map<Integer, Double> pageHeights) {
        String label = getTextValue(textNode, "label");

        // Get provenance for position info
        JsonNode prov = textNode.get("prov");
        if (prov == null || !prov.isArray() || prov.size() == 0) {
            LOGGER.log(Level.FINE, "Text element missing provenance, skipping");
            return;
        }

        JsonNode firstProv = prov.get(0);
        int pageNo = firstProv.has("page_no") ? firstProv.get("page_no").asInt() : 1;
        int pageIndex = pageNo - 1;

        // Ensure result list is large enough
        while (result.size() <= pageIndex) {
            result.add(new ArrayList<>());
        }

        // Get bounding box
        BoundingBox bbox = extractBoundingBox(firstProv.get("bbox"), pageIndex, pageHeights.get(pageNo));

        // Get text content
        String text = getTextValue(textNode, "text");
        boolean fromOrig = text == null || text.isEmpty();
        if (fromOrig) {
            text = getTextValue(textNode, "orig");
        }
        text = restoreListItemMarker(label, textNode, text, fromOrig);

        // Create appropriate IObject based on label
        IObject object;
        if (LABEL_SECTION_HEADER.equals(label)) {
            object = createHeading(text, bbox, textNode);
        } else if (LABEL_FORMULA.equals(label)) {
            object = createFormula(text, bbox);
        } else {
            object = createParagraph(text, bbox);
        }

        if (LABEL_PAGE_HEADER.equals(label)) {
            result.get(pageIndex).add(createHeaderOrFooter(SemanticType.HEADER, object));
        } else if (LABEL_PAGE_FOOTER.equals(label)) {
            result.get(pageIndex).add(createHeaderOrFooter(SemanticType.FOOTER, object));
        } else {
            result.get(pageIndex).add(object);
        }
    }

    /**
     * Restores the enumerator Docling split out of a list item's text.
     *
     * <p>Docling moves a recognised marker ("1.", "a)") from {@code text} into
     * {@code marker}; reading {@code text} alone drops it (#987). Only enumerated
     * markers are prefixed back: bullet markers are left to the downstream list
     * handling so they are not duplicated.
     */
    private String restoreListItemMarker(String label, JsonNode textNode, String text, boolean fromOrig) {
        if (!LABEL_LIST_ITEM.equals(label) || text == null) {
            return text;
        }
        JsonNode enumerated = textNode.get("enumerated");
        if (enumerated == null || !enumerated.asBoolean(false)) {
            return text;
        }
        String marker = getTextValue(textNode, "marker");
        if (marker == null || marker.trim().isEmpty()) {
            return text;
        }
        marker = marker.trim();
        String trimmed = trimSpaceChars(text);
        if (startsWithMarker(trimmed, marker)
                && (fromOrig || !origStartsWithTwoMarkers(textNode, marker))) {
            return text;
        }
        return marker + " " + text;
    }

    private boolean startsWithMarker(String text, String marker) {
        if (text.equals(marker)) {
            return true;
        }
        if (!text.startsWith(marker)) {
            return false;
        }
        char boundary = text.charAt(marker.length());
        return Character.isWhitespace(boundary) || Character.isSpaceChar(boundary);
    }

    private String trimSpaceChars(String text) {
        return text.replace('\u00A0', ' ').replace('\u202F', ' ').trim();
    }

    private boolean origStartsWithTwoMarkers(JsonNode textNode, String marker) {
        String orig = getTextValue(textNode, "orig");
        if (orig == null || !startsWithMarker(trimSpaceChars(orig), marker)) {
            return false;
        }
        String rest = trimSpaceChars(orig).substring(marker.length());
        int i = 0;
        while (i < rest.length()
                && (Character.isWhitespace(rest.charAt(i)) || Character.isSpaceChar(rest.charAt(i)))) {
            i++;
        }
        return startsWithMarker(rest.substring(i), marker);
    }

    /**
     * Puts a page header or footer text (furniture) in a header or footer element.
     *
     * <p>The writers show header and footer elements only with --include-header-footer.
     * Dropping the text here left that option nothing to show (#623). Each text gets its own
     * element: one box around texts at separate places (a top line and a stamp in the margin)
     * can cover the body columns and stop the reading order from splitting them.
     */
    private SemanticHeaderOrFooter createHeaderOrFooter(SemanticType type, IObject object) {
        SemanticHeaderOrFooter headerOrFooter = new SemanticHeaderOrFooter(type);
        headerOrFooter.addContents(Collections.singletonList(object));
        return headerOrFooter;
    }

    /**
     * Creates a SemanticHeading from Docling section_header.
     */
    private SemanticHeading createHeading(String text, BoundingBox bbox, JsonNode textNode) {
        // Docling carries the depth as a top-level `level` on the text node. It is
        // 1 for every heading unless the server runs with --heading-hierarchy, which
        // infers the depth from the PDF outline, section numbering or visual style.
        // Reading a nested `meta.level` instead left every heading at 1 (#441).
        int level = DEFAULT_HEADING_LEVEL;
        JsonNode levelNode = textNode.get(FIELD_LEVEL);
        // isInt() alone would reject a value docling could widen to later — 2.0 or
        // "2" — and drop it back to 1, which is the flat hierarchy this fixes.
        if (levelNode != null && levelNode.canConvertToInt()) {
            // Docling caps its own inference at 6 but allows 1..100 in the schema,
            // and Markdown has no heading past H6.
            level = Math.min(Math.max(levelNode.asInt(DEFAULT_HEADING_LEVEL), MIN_HEADING_LEVEL),
                MAX_HEADING_LEVEL);
        }

        // Create a text chunk and wrap in TextLine
        TextChunk textChunk = new TextChunk(bbox, text, 12.0, 12.0);
        textChunk.adjustSymbolEndsToBoundingBox(null);
        TextLine textLine = new TextLine(textChunk);

        // Create heading using default constructor and add content
        SemanticHeading heading = new SemanticHeading();
        heading.add(textLine);
        heading.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
        heading.setHeadingLevel(level);

        return heading;
    }

    /**
     * Creates a SemanticParagraph from Docling text element.
     */
    private SemanticParagraph createParagraph(String text, BoundingBox bbox) {
        TextChunk textChunk = new TextChunk(bbox, text, 12.0, 12.0);
        textChunk.adjustSymbolEndsToBoundingBox(null);
        return createParagraph(textChunk);
    }

    /**
     * Creates a SemanticParagraph around a ready-made chunk, so a subclass such as
     * {@link TableCellTextChunk} reaches the paragraph unchanged.
     *
     * @param textChunk the chunk to wrap
     * @return the paragraph holding it as its only line
     */
    private SemanticParagraph createParagraph(TextChunk textChunk) {
        TextLine textLine = new TextLine(textChunk);

        // Create paragraph using default constructor and add content
        SemanticParagraph paragraph = new SemanticParagraph();
        paragraph.add(textLine);
        paragraph.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());

        return paragraph;
    }

    /**
     * Creates a SemanticFormula from Docling formula element.
     *
     * @param latex The LaTeX representation of the formula
     * @param bbox  The bounding box
     * @return A SemanticFormula object
     */
    private SemanticFormula createFormula(String latex, BoundingBox bbox) {
        SemanticFormula formula = new SemanticFormula(bbox, latex);
        formula.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
        return formula;
    }

    /**
     * Transforms a Docling picture element to a SemanticPicture.
     */
    private void transformPicture(JsonNode pictureNode, List<List<IObject>> result, Map<Integer, Double> pageHeights) {
        // Get provenance for position info
        JsonNode prov = pictureNode.get("prov");
        if (prov == null || !prov.isArray() || prov.size() == 0) {
            LOGGER.log(Level.FINE, "Picture element missing provenance, skipping");
            return;
        }

        JsonNode firstProv = prov.get(0);
        int pageNo = firstProv.has("page_no") ? firstProv.get("page_no").asInt() : 1;
        int pageIndex = pageNo - 1;

        // Ensure result list is large enough
        while (result.size() <= pageIndex) {
            result.add(new ArrayList<>());
        }

        // Get bounding box
        BoundingBox bbox = extractBoundingBox(firstProv.get("bbox"), pageIndex, pageHeights.get(pageNo));

        String description = extractPictureDescription(pictureNode);

        // Create SemanticPicture with description
        SemanticPicture picture = new SemanticPicture(bbox, ++pictureIndex, description);
        picture.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());

        result.get(pageIndex).add(picture);
    }

    /**
     * Reads the description from {@code meta.description}, falling back to the legacy
     * {@code annotations} entry.
     *
     * <p>Docling writes the text to {@code meta.description} always and to the
     * {@code annotations} array while that field survives; the array is marked for removal.
     *
     * <p>docling-core's own readers never need the fallback, because loading a document
     * promotes a legacy description into {@code meta.description} first. This parser reads the
     * JSON directly and skips that step, so the fallback is where it does the same promotion --
     * per field, since a {@code meta} node can carry a classification and no description.
     *
     * @param pictureNode The picture JSON node
     * @return The description text, or null if not available
     */
    private String extractPictureDescription(JsonNode pictureNode) {
        JsonNode meta = pictureNode.get("meta");
        if (meta != null) {
            JsonNode descriptionField = meta.get("description");
            String description = getTextValue(descriptionField, "text");
            // Docling writes both locations, so an empty one here leaves the array as the only
            // place a real description could be.
            if (description != null && !description.isEmpty()) {
                return description;
            }
        }
        JsonNode annotations = pictureNode.get("annotations");
        if (annotations != null && annotations.isArray()) {
            for (JsonNode annotation : annotations) {
                String kind = getTextValue(annotation, "kind");
                if ("description".equals(kind)) {
                    return getTextValue(annotation, "text");
                }
            }
        }
        return null;
    }

    /**
     * Transforms a Docling table element to a TableBorder.
     */
    private void transformTable(JsonNode tableNode, List<List<IObject>> result, Map<Integer, Double> pageHeights) {
        // Get provenance for position info
        JsonNode prov = tableNode.get("prov");
        if (prov == null || !prov.isArray() || prov.size() == 0) {
            LOGGER.log(Level.FINE, "Table element missing provenance, skipping");
            return;
        }

        JsonNode firstProv = prov.get(0);
        int pageNo = firstProv.has("page_no") ? firstProv.get("page_no").asInt() : 1;
        int pageIndex = pageNo - 1;

        // Ensure result list is large enough
        while (result.size() <= pageIndex) {
            result.add(new ArrayList<>());
        }

        // Get table data
        JsonNode data = tableNode.get("data");
        if (data == null) {
            LOGGER.log(Level.FINE, "Table element missing data, skipping");
            return;
        }

        // Get grid dimensions
        JsonNode gridNode = data.get("grid");
        if (gridNode == null || !gridNode.isArray()) {
            LOGGER.log(Level.FINE, "Table missing grid data, skipping");
            return;
        }

        int numRows = gridNode.size();
        int numCols = 0;
        if (numRows > 0 && gridNode.get(0).isArray()) {
            numCols = gridNode.get(0).size();
        }

        if (numRows == 0 || numCols == 0) {
            return;
        }

        // Get table bounding box
        BoundingBox tableBbox = extractBoundingBox(firstProv.get("bbox"), pageIndex, pageHeights.get(pageNo));

        // Create TableBorder
        TableBorder table = new TableBorder(numRows, numCols);
        table.setBoundingBox(tableBbox);
        table.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());

        // Get table cells from data
        JsonNode tableCells = data.get("table_cells");
        Map<String, JsonNode> cellMap = new HashMap<>();
        if (tableCells != null && tableCells.isArray()) {
            for (JsonNode cell : tableCells) {
                int startRow = cell.has("start_row_offset_idx") ? cell.get("start_row_offset_idx").asInt() : 0;
                int startCol = cell.has("start_col_offset_idx") ? cell.get("start_col_offset_idx").asInt() : 0;
                String key = startRow + "," + startCol;
                cellMap.put(key, cell);
            }
        }

        // Build table structure
        double rowHeight = (tableBbox.getTopY() - tableBbox.getBottomY()) / numRows;
        double colWidth = (tableBbox.getRightX() - tableBbox.getLeftX()) / numCols;

        for (int row = 0; row < numRows; row++) {
            TableBorderRow borderRow = new TableBorderRow(row, numCols, 0L);
            double rowTop = tableBbox.getTopY() - (row * rowHeight);
            double rowBottom = rowTop - rowHeight;
            borderRow.setBoundingBox(new BoundingBox(pageIndex, tableBbox.getLeftX(), rowBottom, tableBbox.getRightX(), rowTop));
            table.getRows()[row] = borderRow;
        }

        for (int row = 0; row < numRows; row++) {
            for (int col = 0; col < numCols; col++) {
                // Slot already covered by a spanning cell from an earlier
                // iteration — do not overwrite with a fresh placeholder.
                if (table.getRows()[row].getCells()[col] != null) continue;

                String key = row + "," + col;
                JsonNode cellNode = cellMap.get(key);

                int rowSpan = 1;
                int colSpan = 1;
                String cellText = "";

                if (cellNode != null) {
                    rowSpan = cellNode.has("row_span") ? cellNode.get("row_span").asInt(1) : 1;
                    colSpan = cellNode.has("col_span") ? cellNode.get("col_span").asInt(1) : 1;
                    cellText = getTextValue(cellNode, "text");
                    if (cellText == null) {
                        cellText = "";
                    }
                }

                // Clamp spans to the declared table bounds. Docling occasionally
                // emits col_span/row_span values that, combined with the start
                // index, run past the table; let the spanning area be exactly
                // what stays inside the grid. Math.max(1, ...) defends against
                // malformed zero or negative span values that would otherwise
                // leave the slot unfilled.
                int effectiveColSpan = Math.max(1, Math.min(colSpan, numCols - col));
                int effectiveRowSpan = Math.max(1, Math.min(rowSpan, numRows - row));

                TableBorderCell cell = new TableBorderCell(row, col, effectiveRowSpan, effectiveColSpan, 0L);
                cell.setSemanticType(row == 0 ? SemanticType.TABLE_HEADER : SemanticType.TABLE_CELL);
                double cellLeft = tableBbox.getLeftX() + (col * colWidth);
                double cellRight = cellLeft + (effectiveColSpan * colWidth);
                double cellTop = tableBbox.getTopY() - (row * rowHeight);
                double cellBottom = cellTop - (effectiveRowSpan * rowHeight);
                cell.setBoundingBox(new BoundingBox(pageIndex, cellLeft, cellBottom, cellRight, cellTop));

                if (!cellText.isEmpty()) {
                    BoundingBox textBox = cellTextBox(cellNode, pageIndex, pageHeights.get(pageNo), cell.getBoundingBox());
                    SemanticParagraph content = createParagraph(
                        new TableCellTextChunk(cell.getBoundingBox(), cellText, textBox));
                    cell.addContentObject(content);
                }

                // Mark every slot covered by this cell's span with the same
                // instance, so the writers, which write a cell only where it
                // starts, skip the duplicates. Without this Docling produces
                // redundant 1x1 placeholders next to spanning cells, and a row
                // has more cells than the table has columns.
                for (int r = row; r < row + effectiveRowSpan; r++) {
                    for (int c = col; c < col + effectiveColSpan; c++) {
                        table.getRows()[r].getCells()[c] = cell;
                    }
                }
            }
        }

        result.get(pageIndex).add(table);
    }

    /**
     * Extracts a BoundingBox from Docling bbox JSON.
     *
     * @param bboxNode   The bbox JSON node with l, t, r, b, coord_origin fields
     * @param pageIndex  The 0-indexed page number
     * @param pageHeight The page height for coordinate transformation
     * @return A BoundingBox in OpenDataLoader format
     */
    private BoundingBox extractBoundingBox(JsonNode bboxNode, int pageIndex, Double pageHeight) {
        if (bboxNode == null) {
            return new BoundingBox(pageIndex, 0, 0, 0, 0);
        }

        double l = bboxNode.has("l") ? bboxNode.get("l").asDouble() : 0;
        double t = bboxNode.has("t") ? bboxNode.get("t").asDouble() : 0;
        double r = bboxNode.has("r") ? bboxNode.get("r").asDouble() : 0;
        double b = bboxNode.has("b") ? bboxNode.get("b").asDouble() : 0;

        String coordOrigin = bboxNode.has("coord_origin") ?
            bboxNode.get("coord_origin").asText() : COORD_ORIGIN_BOTTOMLEFT;

        double left, bottom, right, top;

        if (COORD_ORIGIN_TOPLEFT.equals(coordOrigin) && pageHeight != null) {
            // Convert from TOPLEFT to BOTTOMLEFT
            // In TOPLEFT: t is distance from top, b is distance from top (t < b since t is higher)
            // In BOTTOMLEFT: bottom is distance from bottom, top is distance from bottom
            left = l;
            right = r;
            top = pageHeight - t;  // t was distance from top
            bottom = pageHeight - b;  // b was distance from top
        } else {
            // BOTTOMLEFT origin - Docling uses {l, t, r, b} where t=top, b=bottom
            left = l;
            bottom = b;
            right = r;
            top = t;
        }

        return new BoundingBox(pageIndex, left, bottom, right, top);
    }

    /**
     * The box Docling gave a cell's own text. The even-split box of the cell can lie over empty
     * space when the text is drawn at the edge of a wide column, so the matching of the extracted
     * words to the cells needs this box.
     *
     * @param cellNode   the Docling table cell, may be null
     * @param pageIndex  zero-based page index
     * @param pageHeight height of the page in points, used to flip a top-left box; may be null
     * @param gridBox    the cell's even-split box, used when Docling gave no usable box
     * @return the box Docling gave the text, or {@code gridBox}
     */
    private BoundingBox cellTextBox(JsonNode cellNode, int pageIndex, Double pageHeight, BoundingBox gridBox) {
        JsonNode bboxNode = cellNode == null ? null : cellNode.get("bbox");
        if (bboxNode == null || !bboxNode.isObject()) {
            return gridBox;
        }
        BoundingBox box = extractBoundingBox(bboxNode, pageIndex, pageHeight);
        boolean usable = box.getRightX() > box.getLeftX() && box.getTopY() > box.getBottomY();
        return usable ? box : gridBox;
    }

    /**
     * Gets a text value from a JSON node.
     */
    private String getTextValue(JsonNode node, String fieldName) {
        if (node != null && node.has(fieldName)) {
            JsonNode field = node.get(fieldName);
            if (field.isTextual()) {
                return field.asText();
            }
        }
        return null;
    }

    /**
     * Sorts page contents by reading order (top to bottom, left to right).
     */
    private void sortByReadingOrder(List<IObject> contents) {
        contents.sort(new Comparator<IObject>() {
            @Override
            public int compare(IObject o1, IObject o2) {
                // Sort by top Y (descending - higher on page first)
                double topDiff = o2.getTopY() - o1.getTopY();
                if (Math.abs(topDiff) > 5.0) {  // Use tolerance for same-line detection
                    return topDiff > 0 ? 1 : -1;
                }
                // Same line, sort by left X (ascending)
                return Double.compare(o1.getLeftX(), o2.getLeftX());
            }
        });
    }
}
