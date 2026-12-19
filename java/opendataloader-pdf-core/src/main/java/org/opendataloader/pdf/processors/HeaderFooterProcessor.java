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

import org.opendataloader.pdf.containers.StaticLayoutContainers;
import org.verapdf.wcag.algorithms.entities.INode;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.enums.SemanticType;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListInterval;
import org.verapdf.wcag.algorithms.entities.lists.ListIntervalsCollection;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemInfo;
import org.verapdf.wcag.algorithms.entities.lists.info.ListItemTextInfo;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.ListLabelsUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.NodeUtils;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.listLabelsDetection.*;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Processor for detecting and extracting headers and footers from PDF documents.
 * Identifies repeating content at the top and bottom of pages.
 */
public class HeaderFooterProcessor {

    /**
     * Processes document contents to detect headers and footers.
     *
     * @param contents the document contents organized by page
     * @param isTagged whether the document is tagged
     */
    public static void processHeadersAndFooters(List<List<IObject>> contents, boolean isTagged) {
        DocumentProcessor.setIndexesForDocumentContents(contents);
        List<List<IObject>> sortedContents = new ArrayList<>();
        for (List<IObject> content : contents) {
            sortedContents.add(DocumentProcessor.sortPageContents(content));
        }
        List<List<IObject>> filteredSortedContents = new ArrayList<>();
        // A header or footer that the hybrid backend gave (#623) is not a candidate:
        // it would become a header in a header.
        for (List<IObject> content : sortedContents) {
            filteredSortedContents.add(content.stream().filter(c -> !(c instanceof LineChunk) && !(c instanceof LineArtChunk)
                    && !(c instanceof SemanticHeaderOrFooter)).collect(Collectors.toList()));
        }
        List<SemanticHeaderOrFooter> footers = getHeadersOrFooters(filteredSortedContents, false);
        List<SemanticHeaderOrFooter> headers = getHeadersOrFooters(filteredSortedContents, true);
        for (int pageNumber = 0; pageNumber < contents.size(); pageNumber++) {
            contents.set(pageNumber, updatePageContents(contents.get(pageNumber), headers.get(pageNumber), footers.get(pageNumber)));
        }
        if (!isTagged) {
            processHeadersOrFootersContents(footers);
            processHeadersOrFootersContents(headers);
        }
    }

    private static void processHeadersOrFootersContents(List<SemanticHeaderOrFooter> headersOrFooters) {
        for (SemanticHeaderOrFooter headerOrFooter : headersOrFooters) {
            if (headerOrFooter != null) {
                headerOrFooter.setContents(processHeaderOrFooterContent(headerOrFooter.getContents()));
            }
        }
    }

    private static List<IObject> updatePageContents(List<IObject> pageContents, SemanticHeaderOrFooter header, SemanticHeaderOrFooter footer) {
        SortedSet<Integer> headerAndFooterIndexes = new TreeSet<>();
        headerAndFooterIndexes.addAll(getHeaderOrFooterContentsIndexes(header));
        headerAndFooterIndexes.addAll(getHeaderOrFooterContentsIndexes(footer));
        if (headerAndFooterIndexes.isEmpty()) {
            return pageContents;
        }
        List<IObject> result = new ArrayList<>();
        if (header != null) {
            result.add(header);
        }
        Iterator<Integer> iterator = headerAndFooterIndexes.iterator();
        int nextHeaderOrFooterIndex = iterator.hasNext() ? iterator.next() : pageContents.size();
        for (int index = 0; index < pageContents.size(); index++) {
            if (index < nextHeaderOrFooterIndex) {
                result.add(pageContents.get(index));
            } else {
                nextHeaderOrFooterIndex = iterator.hasNext() ? iterator.next() : pageContents.size();
            }
        }
        if (footer != null) {
            result.add(footer);
        }
        return result;
    }

    private static Set<Integer> getHeaderOrFooterContentsIndexes(SemanticHeaderOrFooter header) {
        if (header == null) {
            return Collections.emptySet();
        }
        SortedSet<Integer> set = new TreeSet<>();
        for (IObject content : header.getContents()) {
            set.add(content.getIndex());
        }
        return set;
    }

    private static List<SemanticHeaderOrFooter> getHeadersOrFooters(List<List<IObject>> sortedContents, boolean isHeaderDetection) {
        List<SemanticHeaderOrFooter> headersOrFooters = new ArrayList<>(sortedContents.size());
        List<Integer> numberOfHeaderOrFooterContentsForEachPage = getNumberOfHeaderOrFooterContentsForEachPage(sortedContents, isHeaderDetection);
        for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
            Integer currentIndex = numberOfHeaderOrFooterContentsForEachPage.get(pageNumber);
            if (currentIndex == 0) {
                headersOrFooters.add(null);
                continue;
            }
            List<IObject> pageContents = sortedContents.get(pageNumber);
            List<IObject> headerContents = filterHeaderOrFooterContents(isHeaderDetection ? pageContents.subList(0, currentIndex) :
                    pageContents.subList(pageContents.size() - currentIndex, pageContents.size()), pageNumber, isHeaderDetection);
            if (headerContents.isEmpty()) {
                headersOrFooters.add(null);
                continue;
            }
            SemanticHeaderOrFooter semanticHeaderOrFooter = new SemanticHeaderOrFooter(isHeaderDetection ? SemanticType.HEADER : SemanticType.FOOTER);
            semanticHeaderOrFooter.addContents(headerContents);
            headersOrFooters.add(semanticHeaderOrFooter);
        }
        return headersOrFooters;
    }

    private static List<IObject> processHeaderOrFooterContent(List<IObject> contents) {
        List<IObject> newContents = ParagraphProcessor.processParagraphs(contents);
        newContents = ListProcessor.processListsFromTextNodes(newContents);
        HeadingProcessor.processHeadings(newContents, false);
        CaptionProcessor.processCaptions(newContents);
        return newContents;
    }

    /**
     * Maximum vertical gap (in points) allowed between consecutive footer/header elements.
     * If a candidate element is farther than this from the previously accepted element,
     * it is not included in the header/footer region. This prevents body text that happens
     * to repeat across pages from being absorbed into the footer.
     */
    private static final double MAX_HEADER_FOOTER_GAP = 30.0;

    private static List<Integer> getNumberOfHeaderOrFooterContentsForEachPage(List<List<IObject>> sortedContents, boolean isHeaderDetection) {
        List<Integer> numberOfHeaderOrFooterContentsForEachPage = new ArrayList<>(sortedContents.size());
        for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
            numberOfHeaderOrFooterContentsForEachPage.add(0);
        }
        int currentIndex = 0;
        while (true) {
            List<IObject> contents = new ArrayList<>(sortedContents.size());
            for (int pageNumber = 0; pageNumber < sortedContents.size(); pageNumber++) {
                if (numberOfHeaderOrFooterContentsForEachPage.get(pageNumber) != currentIndex) {
                    contents.add(null);
                    continue;
                }
                List<IObject> pageContents = sortedContents.get(pageNumber);
                int index = isHeaderDetection ? currentIndex : pageContents.size() - 1 - currentIndex;
                if (index >= 0 && index < pageContents.size()) {
                    IObject candidate = pageContents.get(index);
                    if (currentIndex > 0 && !isAdjacentToExistingHeaderOrFooter(
                            pageContents, currentIndex, isHeaderDetection, candidate)) {
                        contents.add(null);
                    } else {
                        contents.add(candidate);
                    }
                } else {
                    contents.add(null);
                }
            }
            Set<Integer> newIndexes = getIndexesOfHeaderOrFootersContents(contents);
            if (newIndexes.isEmpty()) {
                break;
            }
            for (Integer newIndex : newIndexes) {
                numberOfHeaderOrFooterContentsForEachPage.set(newIndex, currentIndex + 1);
            }
            currentIndex++;
        }
        return numberOfHeaderOrFooterContentsForEachPage;
    }

    private static boolean isAdjacentToExistingHeaderOrFooter(
            List<IObject> pageContents, int currentIndex, boolean isHeaderDetection, IObject candidate) {
        int previousIndex = isHeaderDetection ? currentIndex - 1 : pageContents.size() - currentIndex;
        if (previousIndex < 0 || previousIndex >= pageContents.size()) {
            return true;
        }
        IObject previousElement = pageContents.get(previousIndex);
        double gap;
        if (isHeaderDetection) {
            gap = previousElement.getBottomY() - candidate.getTopY();
        } else {
            gap = candidate.getBottomY() - previousElement.getTopY();
        }
        return gap <= MAX_HEADER_FOOTER_GAP;
    }

    private static Set<Integer> getIndexesOfHeaderOrFootersContents(List<IObject> contents) {
        Set<Integer> result = new HashSet<>(contents.size());
        for (int pageNumber = 0; pageNumber < contents.size() - 1; pageNumber++) {
            IObject currentObject = contents.get(pageNumber);
            IObject nextObject = contents.get(pageNumber + 1);
            if (currentObject != null && nextObject != null) {
                if (arePossibleHeadersOrFooters(currentObject, nextObject, 1)) {
                    result.add(pageNumber);
                    result.add(pageNumber + 1);
                }
            }
        }
        //2-page style
        for (int pageNumber = 0; pageNumber < contents.size() - 2; pageNumber++) {
            IObject currentObject = contents.get(pageNumber);
            IObject nextObject = contents.get(pageNumber + 2);
            if (currentObject != null && nextObject != null) {
                if (arePossibleHeadersOrFooters(currentObject, nextObject, 2)) {
                    result.add(pageNumber);
                    result.add(pageNumber + 2);
                }
            }
        }
        return result;
    }

    /**
     * Checks if a content object is a header or footer.
     *
     * @param content the content object to check
     * @return true if the content is a header or footer, false otherwise
     */
    public static boolean isHeaderOrFooter(IObject content) {
        if (content instanceof INode) {
            INode node = (INode) content;
            if (node.getSemanticType() == SemanticType.HEADER || node.getSemanticType() == SemanticType.FOOTER) {
                return true;
            }
        }
        return false;
    }

    private static List<IObject> filterHeaderOrFooterContents(List<IObject> contents, int pageNumber, boolean isHeaderDetection) {
        BoundingBox boundingBox = DocumentProcessor.getPageBoundingBox(pageNumber);
        if (boundingBox == null) {
            return contents;
        }
        List<IObject> result = new ArrayList<>();
        for (IObject content : contents) {
            if (isHeaderDetection) {
                if (content.getBottomY() < boundingBox.getHeight() * 2 / 3) {
                    continue;
                }
            } else {
                if (content.getTopY() > boundingBox.getHeight() / 3) {
                    continue;
                }
            }
            result.add(content);
        }
        return result;
    }

    private static boolean arePossibleHeadersOrFooters(IObject object1, IObject object2, int increment) {
        if (object1 instanceof SemanticTextNode && object2 instanceof SemanticTextNode) {
            SemanticTextNode textNode1 = (SemanticTextNode) object1;
            SemanticTextNode textNode2 = (SemanticTextNode) object2;
            if (!BoundingBox.areOverlapsBoundingBoxesExcludingPages(object1.getBoundingBox(), object2.getBoundingBox())) {
                return false;
            }
            if (!NodeUtils.areCloseNumbers(textNode1.getFontSize(), textNode2.getFontSize())) {
                return false;
            }
            if (Objects.equals(textNode1.getValue(), textNode2.getValue())) {
                return true;
            }
            List<SemanticTextNode> textNodes = new ArrayList<>(2);
            textNodes.add(textNode1);
            textNodes.add(textNode2);
            if (getHeadersOrFootersIntervals(textNodes, increment).size() == 1
                    && differOnlyInNumbersAndOneWord(textNode1.getValue(), textNode2.getValue())) {
                return true;
            }
        } else if (object1 instanceof TextLine && object2 instanceof TextLine) {
            TextLine line1 = (TextLine) object1;
            TextLine line2 = (TextLine) object2;
            SemanticTextNode textNode1 = new SemanticTextNode();
            textNode1.add(line1);
            SemanticTextNode textNode2 = new SemanticTextNode();
            textNode2.add(line2);
            return arePossibleHeadersOrFooters(textNode1, textNode2, increment);
        } else {
            if (BoundingBox.areSameBoundingBoxesExcludingPages(object1.getBoundingBox(), object2.getBoundingBox())) {
                return true;
            }
        }
        return false;
    }

    /**
     * A running header or footer repeats the same words on every page and changes only its numbers
     * ("Page 3", "Page 4", "Chapter 1 Page 1", "Chapter 2 Page 2"), and perhaps one word of a title.
     * Two body paragraphs that start with the same word ("Section 6: ...", "Section 7: ...") are not.
     * Texts with a different number of words, or with two or more changed words that have no digit on
     * both sides, do not match.
     */
    private static boolean differOnlyInNumbersAndOneWord(String text1, String text2) {
        String[] words1 = text1.trim().split("\\s+");
        String[] words2 = text2.trim().split("\\s+");
        if (words1.length != words2.length) {
            return false;
        }
        int otherChangedWords = 0;
        for (int i = 0; i < words1.length; i++) {
            if (!words1[i].equals(words2[i]) && !isChangedNumber(words1[i], words2[i])) {
                otherChangedWords++;
            }
        }
        return otherChangedWords <= 1;
    }

    /** A word that changed and has a digit on both sides: "3" to "4", "v2" to "v3". */
    private static boolean isChangedNumber(String word1, String word2) {
        return containsDigit(word1) && containsDigit(word2);
    }

    private static boolean containsDigit(String word) {
        return word.chars().anyMatch(Character::isDigit);
    }

    private static Set<ListInterval> getHeadersOrFootersIntervals(List<SemanticTextNode> textNodes, int increment) {
        List<ListItemTextInfo> textChildrenInfo = new ArrayList<>(textNodes.size());
        for (int i = 0; i < textNodes.size(); i++) {
            SemanticTextNode textNode = textNodes.get(i);
            TextLine line = textNode.getFirstNonSpaceLine();
            if (line == null) {
                // Every line of the node is empty or space-only, so there is no
                // label to match a header or footer numbering against. Skipping
                // leaves fewer than two entries, so no interval is produced and
                // the pair is rejected -- the correct answer for a node with no
                // visible text.
                continue;
            }
            TextLine secondLine = textNode.getNonSpaceLine(1);
            textChildrenInfo.add(new ListItemTextInfo(i, textNode.getSemanticType(),
                    line, line.getValue().trim(), secondLine == null));
        }
        Set<ListInterval> intervals = getHeadersOfFooterIntervals(textChildrenInfo, increment);
        return intervals;
    }

    private static Set<ListInterval> getHeadersOfFooterIntervals(List<ListItemTextInfo> itemsInfo, int increment) {
        ListIntervalsCollection listIntervals = new ListIntervalsCollection();
        listIntervals.putAll((new AlfaLettersListLabelsDetectionAlgorithm1(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new AlfaLettersListLabelsDetectionAlgorithm2(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new KoreanLettersListLabelsDetectionAlgorithm(increment)).getItemsIntervals(itemsInfo));
        listIntervals.putAll((new RomanNumbersListLabelsDetectionAlgorithm(increment)).getItemsIntervals(itemsInfo));
        ArabicNumbersListLabelsDetectionAlgorithm arabicNumbersListLabelsDetectionAlgorithm = new ArabicNumbersListLabelsDetectionAlgorithm(increment);
        arabicNumbersListLabelsDetectionAlgorithm.setHeaderOrFooterDetection(true);
        listIntervals.putAll((arabicNumbersListLabelsDetectionAlgorithm).getItemsIntervals(itemsInfo));
        ListIntervalsCollection correctIntervals = new ListIntervalsCollection(getEqualsItems(itemsInfo));
        for (ListInterval listInterval : listIntervals.getSet()) {
            List<String> labels = new LinkedList<>();
            for (ListItemInfo info : listInterval.getListItemsInfos()) {
                labels.add(((ListItemTextInfo) info).getListItem());
            }
            if (ListLabelsUtils.isListLabels(labels, increment)) {
                correctIntervals.put(listInterval);
            }
        }
        return correctIntervals.getSet();
    }

    private static Set<ListInterval> getEqualsItems(List<ListItemTextInfo> itemsInfo) {
        Set<ListInterval> listIntervals = new HashSet<>();
        String value = null;
        ListInterval interval = new ListInterval();
        for (ListItemTextInfo info : itemsInfo) {
            if (!Objects.equals(info.getListItem(), value)) {
                if (interval.getNumberOfListItems() > 1) {
                    listIntervals.add(interval);
                }
                value = info.getListItem();
                interval = new ListInterval();
            }
            interval.getListItemsInfos().add(info);
        }
        if (interval.getNumberOfListItems() > 1) {
            listIntervals.add(interval);
        }
        return listIntervals;
    }
}
