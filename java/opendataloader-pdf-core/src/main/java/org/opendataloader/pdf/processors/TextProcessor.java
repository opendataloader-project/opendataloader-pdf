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

import org.verapdf.gf.model.factory.chunks.ChunkParser;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ChunksMergeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.TextChunkUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

public class TextProcessor {

    private static final Logger LOGGER = Logger.getLogger(TextProcessor.class.getName());

    private static final double MIN_TEXT_INTERSECTION_PERCENT = 0.5;
    private static final double OVERPRINTED_GLYPH_FONT_SIZE_EPSILON = 0.1;
    private static final double OVERPRINTED_GLYPH_WIDTH_EPSILON = 0.5;
    private static final int MAX_GLYPHS_IN_CELL = 16;
    private static final double MAX_TOP_DECORATION_IMAGE_EPSILON = 0.3;
    private static final double MAX_BOTTOM_DECORATION_IMAGE_EPSILON = 0.1;
    private static final double MAX_LEFT_DECORATION_IMAGE_EPSILON = 0.1;
    private static final double MAX_RIGHT_DECORATION_IMAGE_EPSILON = 1.5;
    private static final double NEIGHBORS_TEXT_CHUNKS_EPSILON = 0.1;
    private static final double TEXT_MIN_HEIGHT = 1;
    private static final double TEXT_MIN_FONT_SIZE = 5;

    public static void replaceUndefinedCharacters(List<IObject> contents, String replacementCharacterString) {
        if (ChunkParser.REPLACEMENT_CHARACTER_STRING.equals(replacementCharacterString)) {
            return;
        }
        for (IObject object : contents) {
            if (object instanceof TextChunk) {
                TextChunk textChunk = ((TextChunk) object);
                if (textChunk.getValue().contains(ChunkParser.REPLACEMENT_CHARACTER_STRING)) {
                    textChunk.setValue(textChunk.getValue().replace(ChunkParser.REPLACEMENT_CHARACTER_STRING, replacementCharacterString));
                }
            }
        }
    }

    public static double measureReplacementCharRatio(List<IObject> contents) {
        char replacementChar = ChunkParser.REPLACEMENT_CHARACTER_STRING.charAt(0);
        int totalChars = 0;
        int replacementChars = 0;
        for (IObject object : contents) {
            if (object instanceof TextChunk) {
                String value = ((TextChunk) object).getValue();
                totalChars += value.length();
                for (int i = 0; i < value.length(); i++) {
                    if (value.charAt(i) == replacementChar) {
                        replacementChars++;
                    }
                }
            }
        }
        if (totalChars == 0) {
            return 0.0;
        }
        return (double) replacementChars / totalChars;
    }

    public static void filterTinyText(List<IObject> contents) {
        for (int i = 0; i < contents.size(); i++) {
            IObject object = contents.get(i);
            if (object instanceof TextChunk) {
                TextChunk textChunk = ((TextChunk) object);
                if (textChunk.getBoundingBox().getHeight() <= TEXT_MIN_HEIGHT &&
                    textChunk.getFontSize() <= TEXT_MIN_FONT_SIZE) {
                    contents.set(i, null);
                    if (textChunk.getBoundingBox().getHeight() == 0 || textChunk.getFontSize() == 0) {
                        LOGGER.log(Level.WARNING, "Text with zero height or zero font size on page {0} has been filtered out", textChunk.getPageNumber());
                    }
                }
            }
        }
    }

    public static void trimTextChunksWhiteSpaces(List<IObject> contents) {
        for (int i = 0; i < contents.size(); i++) {
            IObject object = contents.get(i);
            if (object instanceof TextChunk) {
                contents.set(i, ChunksMergeUtils.getTrimTextChunk((TextChunk) object));
            }
        }
    }

    public static void mergeCloseTextChunks(List<IObject> contents) {
        for (int i = 0; i < contents.size() - 1; i++) {
            IObject object = contents.get(i);
            IObject nextObject = contents.get(i + 1);
            if (object instanceof TextChunk && nextObject instanceof TextChunk) {
                TextChunk textChunk = (TextChunk) object;
                TextChunk nextTextChunk = (TextChunk) nextObject;
                if (TextChunkUtils.areTextChunksHaveSameStyle(textChunk, nextTextChunk) &&
                    TextChunkUtils.areTextChunksHaveSameBaseLine(textChunk, nextTextChunk) &&
                    areNeighborsTextChunks(textChunk, nextTextChunk)) {
                    contents.set(i, null);
                    contents.set(i + 1, TextChunkUtils.unionTextChunks(textChunk, nextTextChunk));
                }
            }
        }
    }

    public static void removeSameTextChunks(List<IObject> contents) {
        DocumentProcessor.setIndexesForContentsList(contents);
        List<IObject> sortedTextChunks = contents.stream().filter(c -> c instanceof TextChunk).sorted(
                Comparator.comparing(x -> ((TextChunk) x).getValue())).collect(Collectors.toList());
        TextChunk lastTextChunk = null;
        for (IObject object : sortedTextChunks) {
            if (object instanceof TextChunk) {
                TextChunk currentTextChunk = (TextChunk) object;
                if (lastTextChunk != null && areSameTextChunks(lastTextChunk, currentTextChunk)) {
                    contents.set(lastTextChunk.getIndex(), null);
                }
                lastTextChunk = currentTextChunk;
            }
        }
        removeOverprintedGlyphs(contents);
    }

    /**
     * Removes each glyph that the same character, in the same font and font size, draws again later at almost the
     * same place. Some PDFs draw the glyphs of a text again, a small distance away, to make the text look bold. When
     * they put the copies in other groups of glyphs, no two text chunks are the same. The copy that is drawn last
     * stays, because it is on top of the others. A text chunk that loses some of its glyphs is cut into the parts
     * that stay.
     *
     * <p>The comparison uses the end of each glyph: after a move back in a text array, the start of a glyph is the
     * end of the glyph before it.
     */
    private static void removeOverprintedGlyphs(List<IObject> contents) {
        Map<String, List<Glyph>> laterGlyphs = new HashMap<>();
        List<IObject> result = new ArrayList<>(contents.size());
        for (int objectIndex = contents.size() - 1; objectIndex >= 0; objectIndex--) {
            IObject object = contents.get(objectIndex);
            if (!(object instanceof TextChunk) || !hasGlyphCoordinates((TextChunk) object)) {
                result.add(object);
                continue;
            }
            TextChunk textChunk = (TextChunk) object;
            int partEnd = textChunk.getValue().length();
            for (int index = partEnd - 1; index >= 0; index--) {
                Glyph glyph = new Glyph(textChunk, index);
                if (glyph.isDrawnAgainIn(laterGlyphs)) {
                    if (index + 1 < partEnd) {
                        result.add(TextChunk.getTextChunk(textChunk, index + 1, partEnd));
                    }
                    partEnd = index;
                } else {
                    glyph.addTo(laterGlyphs);
                }
            }
            if (partEnd > 0) {
                result.add(TextChunk.getTextChunk(textChunk, 0, partEnd));
            }
        }
        Collections.reverse(result);
        contents.clear();
        contents.addAll(result);
    }

    private static boolean hasGlyphCoordinates(TextChunk textChunk) {
        List<Double> symbolEnds = textChunk.getSymbolEnds();
        return textChunk.isLeftRightHorizontalText() && textChunk.getFontSize() > 0 && symbolEnds != null &&
                symbolEnds.size() == textChunk.getValue().length() + 1;
    }

    /**
     * A glyph of a text chunk. The glyphs that were drawn are kept in cells, by the character, the font, the font
     * size, and the end and the baseline of the glyph in steps of 0.1 of the font size. Thus a glyph is compared only
     * with the glyphs in its cell and in the cells next to it, and a cell keeps a limited number of glyphs.
     */
    private static final class Glyph {
        private final String key;
        private final double cellSize;
        private final double baseLine;
        private final double width;
        private final double end;
        private final long cellX;
        private final long cellY;

        private Glyph(TextChunk textChunk, int index) {
            this.key = textChunk.getValue().charAt(index) + "\u0000" + textChunk.getFontName() + "\u0000" +
                    textChunk.getFontSize();
            this.cellSize = OVERPRINTED_GLYPH_FONT_SIZE_EPSILON * textChunk.getFontSize();
            this.baseLine = textChunk.getBaseLine();
            this.end = textChunk.getSymbolEndCoordinate(index);
            this.width = Math.abs(end - textChunk.getSymbolStartCoordinate(index));
            this.cellX = (long) Math.floor(end / cellSize);
            this.cellY = (long) Math.floor(baseLine / cellSize);
        }

        private boolean isDrawnAgainIn(Map<String, List<Glyph>> drawnGlyphs) {
            for (long x = cellX - 1; x <= cellX + 1; x++) {
                for (long y = cellY - 1; y <= cellY + 1; y++) {
                    for (Glyph other : drawnGlyphs.getOrDefault(getCellKey(x, y), Collections.emptyList())) {
                        if (isAtPlaceOf(other)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private void addTo(Map<String, List<Glyph>> drawnGlyphs) {
            List<Glyph> cell = drawnGlyphs.computeIfAbsent(getCellKey(cellX, cellY), cellKey -> new ArrayList<>());
            if (cell.size() < MAX_GLYPHS_IN_CELL) {
                cell.add(this);
            }
        }

        private String getCellKey(long x, long y) {
            return key + "\u0000" + x + "\u0000" + y;
        }

        /** Whether this glyph is at the place of the other glyph: its baseline and its end are almost the same. */
        private boolean isAtPlaceOf(Glyph other) {
            double epsilon = Math.min(cellSize, OVERPRINTED_GLYPH_WIDTH_EPSILON * Math.max(width, other.width));
            return NodeUtils.areCloseNumbers(baseLine, other.baseLine, epsilon) &&
                    NodeUtils.areCloseNumbers(end, other.end, epsilon);
        }
    }

    public static boolean areSameTextChunks(TextChunk firstTextChunk, TextChunk secondTextChunk) {
        return Objects.equals(firstTextChunk.getValue(), secondTextChunk.getValue()) &&
                NodeUtils.areCloseNumbers(firstTextChunk.getWidth(), secondTextChunk.getWidth()) &&
                NodeUtils.areCloseNumbers(firstTextChunk.getHeight(), secondTextChunk.getHeight()) &&
                firstTextChunk.getBoundingBox().getIntersectionPercent(secondTextChunk.getBoundingBox()) > MIN_TEXT_INTERSECTION_PERCENT;
    }

    public static void removeTextDecorationImages(List<IObject> contents) {
        TextChunk lastTextChunk = null;
        for (int index = 0; index < contents.size(); index++) {
            IObject object = contents.get(index);
            if (object instanceof TextChunk) {
                lastTextChunk = (TextChunk) object;
            } else if (object instanceof ImageChunk && lastTextChunk != null &&
                    isTextChunkDecorationImage((ImageChunk) object, lastTextChunk)) {
                contents.set(index, null);
            }
        }
    }

    public static boolean isTextChunkDecorationImage(ImageChunk imageChunk, TextChunk textChunk) {
        return NodeUtils.areCloseNumbers(imageChunk.getTopY(), textChunk.getTopY(), MAX_TOP_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) &&
                NodeUtils.areCloseNumbers(imageChunk.getBottomY(), textChunk.getBottomY(), MAX_BOTTOM_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) &&
                (NodeUtils.areCloseNumbers(imageChunk.getLeftX(), textChunk.getLeftX(), MAX_LEFT_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) || imageChunk.getLeftX() > textChunk.getLeftX()) &&
                (NodeUtils.areCloseNumbers(imageChunk.getRightX(), textChunk.getRightX(), MAX_RIGHT_DECORATION_IMAGE_EPSILON * textChunk.getHeight()) || imageChunk.getRightX() < textChunk.getRightX());
    }

    private static boolean areNeighborsTextChunks(TextChunk firstTextChunk, TextChunk secondTextChunk) {
        return NodeUtils.areCloseNumbers(firstTextChunk.getTextEnd(), secondTextChunk.getTextStart(),
            NEIGHBORS_TEXT_CHUNKS_EPSILON * firstTextChunk.getBoundingBox().getHeight());
    }
}
