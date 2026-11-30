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
import org.opendataloader.pdf.hybrid.ElementMetadata;
import org.opendataloader.pdf.processors.readingorder.XYCutPlusPlusSorter;
import org.opendataloader.pdf.json.JsonWriter;
import org.opendataloader.pdf.markdown.MarkdownGenerator;
import org.opendataloader.pdf.markdown.MarkdownGeneratorFactory;
import org.opendataloader.pdf.markdown.MarkdownSyntax;
import org.opendataloader.pdf.html.HtmlGenerator;
import org.opendataloader.pdf.html.HtmlGeneratorFactory;
import org.opendataloader.pdf.pdf.PDFWriter;
import org.opendataloader.pdf.api.Config;
import org.opendataloader.pdf.text.TextGenerator;
import org.opendataloader.pdf.utils.ContentSanitizer;
import org.opendataloader.pdf.utils.ExtractedText;
import org.opendataloader.pdf.utils.FileUtils;
import org.opendataloader.pdf.utils.ImagesUtils;
import org.opendataloader.pdf.utils.TextLinks;
import org.opendataloader.pdf.utils.TextNodeUtils;
import org.verapdf.as.ASAtom;
import org.verapdf.containers.StaticCoreContainers;
import org.verapdf.cos.COSDictionary;
import org.verapdf.cos.COSObjType;
import org.verapdf.cos.COSObject;
import org.verapdf.cos.COSTrailer;
import org.verapdf.exceptions.InvalidPasswordException;
import org.verapdf.gf.model.impl.containers.StaticStorages;
import org.verapdf.gf.model.impl.cos.GFCosInfo;
import org.verapdf.gf.model.impl.sa.GFSAPDFDocument;
import org.verapdf.parser.PDFFlavour;
import org.verapdf.pd.PDDocument;
import org.verapdf.pd.structure.PDStructTreeRoot;
import org.verapdf.tools.StaticResources;
import org.verapdf.wcag.algorithms.entities.*;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.tables.TableBordersCollection;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.semanticalgorithms.consumers.LinesPreprocessingConsumer;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;
import org.verapdf.xmp.containers.StaticXmpCoreContainers;

import org.opendataloader.pdf.exceptions.InvalidPdfFileException;
import org.opendataloader.pdf.exceptions.TempDirectoryNotWritableException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Main processor for PDF document analysis and output generation.
 * Coordinates the extraction, processing, and generation of various output formats.
 */
public class DocumentProcessor {
    private static final Logger LOGGER = Logger.getLogger(DocumentProcessor.class.getCanonicalName());

    /**
     * Releases PDF resources to prevent file locks and memory leaks.
     * - Closes PDDocument to free OS file handles (required for file deletion)
     * - Clears static containers to remove lingering references
     * Should always be called in a finally block.
     */
    private static void closePdfResources() {
        clearCleanupStep("PDDocument", () -> {
            PDDocument document = StaticResources.getDocument();
            if (document != null) {
                document.close();
            }
        });
        clearCleanupStep("ImagesUtils", StaticContainers::closeImagesUtils);

        clearCleanupStep("StaticResources", StaticResources::clear);
        clearCleanupStep("StaticContainers", () -> StaticContainers.updateContainers(null));
        clearCleanupStep(
            "GFStaticContainers",
            org.verapdf.gf.model.impl.containers.StaticContainers::clearAllContainers
        );
        clearCleanupStep("StaticLayoutContainers", StaticLayoutContainers::clearContainers);
        clearCleanupStep("StaticStorages", StaticStorages::clearAllContainers);
        clearCleanupStep("StaticCoreContainers", StaticCoreContainers::clearAllContainers);
        clearCleanupStep("StaticXmpCoreContainers", StaticXmpCoreContainers::clearAllContainers);
    }

    /**
     * Releases the PDF resources of one extraction (see {@link ExtractionResult#close()}).
     *
     * <p>While the static containers hold another document, a later extraction owns them. Then
     * this method only closes the document, on a new thread, and does not clear the static
     * containers. veraPDF {@code PDDocument.close()} also clears {@code StaticResources}, so
     * closing the earlier document on this thread would break the later one.
     *
     * @param document the document of the extraction; a second close does not close the file again
     */
    static void closePdfResources(PDDocument document) {
        if (anotherDocumentIsCurrent(document)) {
            if (document != null) {
                closeOnNewThread(document);
            }
            return;
        }
        if (document != null) {
            clearCleanupStep("PDDocument", document::close);
        }
        closePdfResources();
    }

    /**
     * Closes the document of a tagging result. This method is internal: it is public only so that
     * {@link org.opendataloader.pdf.api.TaggingResult#close()} can call it, and callers close a
     * tagging result with that method instead.
     *
     * <p>If another document is current on this thread, the document is closed on a new thread,
     * so the current document keeps its {@code StaticResources}. A failure of that close is logged
     * with its exception. Otherwise the document is closed on this thread, a failure reaches the
     * caller, and veraPDF {@code PDDocument.close()} also clears the {@code StaticResources} of
     * this thread. In both cases the other static containers, such as {@code StaticContainers},
     * are not cleared.
     *
     * @param document the document to close; {@code null} does nothing, and a second close does
     *                 not close the file again
     */
    public static void closeDocument(PDDocument document) {
        if (document == null) {
            return;
        }
        if (anotherDocumentIsCurrent(document)) {
            closeOnNewThread(document);
        } else {
            document.close();
        }
    }

    private static boolean anotherDocumentIsCurrent(PDDocument document) {
        PDDocument current = StaticResources.getDocument();
        return current != null && current != document;
    }

    /**
     * Closes the document on a new thread and waits until it is closed. {@code StaticResources}
     * is thread-local, so the {@code StaticResources.clear()} of veraPDF {@code PDDocument.close()}
     * clears the empty containers of the new thread, not the containers of the calling thread.
     *
     * <p>An interrupt does not stop the wait, so the close has finished when this method returns.
     * The interrupt status of the calling thread is then set again.
     */
    private static void closeOnNewThread(PDDocument document) {
        Thread closer = new Thread(() -> clearCleanupStep("PDDocument", document::close),
            "opendataloader-pdf-close");
        closer.start();
        boolean interrupted = false;
        while (closer.isAlive()) {
            try {
                closer.join();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Executes a cleanup step safely without interrupting subsequent steps.
     *
     * Each cleanup action is isolated so that a failure in one step
     * does not prevent the remaining cleanup operations from running.
     * Errors are logged for debugging purposes.
     */
    private static void clearCleanupStep(String name, Runnable cleanup) {
        try {
            cleanup.run();
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Error clearing " + name, e);
        }
    }

    /**
     * Processes a PDF file and generates the configured outputs.
     *
     * @param inputPdfName the path to the input PDF file
     * @param config the configuration settings
     * @throws IOException if unable to process the file
     */
    public static void processFile(String inputPdfName, Config config) throws IOException {
        processFileWithResult(inputPdfName, config);
    }

    /**
     * Processes a PDF file and returns a {@link ProcessingResult} containing
     * metadata collected during processing (e.g., hybrid server timings).
     *
     * @param inputPdfName the path to the input PDF file
     * @param config the configuration settings
     * @return processing result with optional metadata
     * @throws IOException if unable to process the file
     */
    public static ProcessingResult processFileWithResult(String inputPdfName, Config config) throws IOException {
        try {
            // Phase 1: Extract
            ExtractionResult extraction = extractContents(inputPdfName, config);

            // Phase 2: Output (JSON/MD/HTML/PDF/Text)
            long t0 = System.nanoTime();
            generateOutputs(inputPdfName, extraction.getContents(), config, extraction.getElementMetadata());
            long outputNs = System.nanoTime() - t0;

            return new ProcessingResult(extraction.getHybridTimings(), extraction.getExtractionNs(), outputNs);
        } finally {
            // Always release resources, even if processing threw. closePdfResources
            // logs and swallows per-step failures so cleanup cannot mask the original
            // processing exception.
            closePdfResources();
        }
    }

    /**
     * Run the extraction pipeline only (preprocessing + content extraction + sanitization).
     * Does not generate any output files. The returned {@link ExtractionResult} can be
     * passed to {@link org.opendataloader.pdf.api.AutoTagger} or used to generate
     * specific output formats.
     *
     * <p>Structured processing (headings, lists, tables, captions) is always enabled
     * because auto-tagging and all structured output formats depend on it.
     *
     * <p>The returned result keeps the PDF document open. Close it after its last use,
     * for example with try-with-resources. If this method throws after it opened the document,
     * it releases the document itself, because the caller gets no result to close.
     *
     * @param inputPdfName path to the input PDF file
     * @param config       configuration
     * @return extraction result with contents and timing metadata
     */
    public static ExtractionResult extractContents(String inputPdfName, Config config) throws IOException {
        PDDocument previous = StaticResources.getDocument();
        try {
            return extract(inputPdfName, config);
        } catch (Throwable failure) {
            // Release only the document of this call. If the input fails before preprocessing
            // opens it, the static containers still hold the document of an earlier extraction.
            PDDocument opened = StaticResources.getDocument();
            if (opened != null && opened != previous) {
                closePdfResources(opened);
            }
            throw failure;
        }
    }

    private static ExtractionResult extract(String inputPdfName, Config config) throws IOException {
        long t0 = System.nanoTime();
        preprocessing(inputPdfName, config);
        calculateDocumentInfo();
        Set<Integer> pagesToProcess = getValidPageNumbers(config);
        List<List<IObject>> contents;
        if (StaticLayoutContainers.isUseStructTree()) {
            if (config.isHybridEnabled()) {
                // Counterpart to the "no structure tree" warning emitted in preprocessing():
                // here the struct-tree path wins, so the hybrid backend is never called.
                // Warn at this branch (where precedence is resolved) instead of silently
                // dropping the hybrid request (#633).
                LOGGER.log(Level.WARNING, "Both --use-struct-tree and --hybrid were set on a tagged PDF. "
                    + "The structure tree takes precedence, so the hybrid backend was NOT called. "
                    + "A well-tagged PDF already carries reading order and structure; "
                    + "drop --use-struct-tree if you want the hybrid backend instead.");
            }
            warnIfHiddenTextFilterIgnored(config, "--use-struct-tree");
            contents = TaggedDocumentProcessor.processDocument(inputPdfName, config, pagesToProcess);
        } else if (config.isHybridEnabled()) {
            warnIfHiddenTextFilterIgnored(config, "--hybrid");
            contents = HybridDocumentProcessor.processDocument(inputPdfName, config, pagesToProcess);
        } else {
            contents = processDocument(inputPdfName, config, pagesToProcess);
            warnIfNoText(inputPdfName, contents, config, pagesToProcess);
        }
        sortContents(contents, config);
        ContentSanitizer contentSanitizer = new ContentSanitizer(config.getFilterConfig().getFilterRules(),
            config.getFilterConfig().isFilterSensitiveData());
        contentSanitizer.sanitizeContents(contents);
        long extractionNs = System.nanoTime() - t0;

        // Re-key metadata by actual IObject IDs in contents.
        // After enrichment, IObject recognizedStructureIds may differ from transformer-assigned IDs.
        // Match metadata to IObjects by bbox proximity.
        Map<Long, ElementMetadata> rawMetadata = HybridDocumentProcessor.getLastElementMetadata();
        Map<Long, ElementMetadata> remappedMetadata = remapMetadataToContents(rawMetadata, contents);

        return new ExtractionResult(contents, extractionNs, HybridDocumentProcessor.getLastHybridTimings(),
            remappedMetadata, StaticResources.getDocument());
    }

    /**
     * The contrast-based hidden-text filter runs in the native pipeline only (see
     * {@link #processDocument}). Say so when {@code --filter-hidden-text on} meets a mode
     * that skips it, instead of dropping the option silently.
     */
    private static void warnIfHiddenTextFilterIgnored(Config config, String mode) {
        if (config.getFilterConfig().isFilterHiddenText()) {
            LOGGER.log(Level.WARNING, "--filter-hidden-text applies to the native Java pipeline only; "
                + "ignored with {0}.", mode);
        }
    }

    /**
     * A scanned or image-only PDF gives no text in local mode, and the output then holds only
     * images. Log one warning for the document, so that the caller can route it to OCR (#548).
     * Not done for an empty page selection, which getValidPageNumbers already reports.
     */
    private static void warnIfNoText(String inputPdfName, List<List<IObject>> contents, Config config,
                                     Set<Integer> pagesToProcess) {
        if (pagesToProcess != null && pagesToProcess.isEmpty()) {
            return;
        }
        if (!ExtractedText.isPresent(contents, config.isIncludeHeaderFooter())) {
            LOGGER.log(Level.WARNING, "No text was extracted from '" + displayName(inputPdfName)
                + "'. It may be a scanned or image-only PDF. To extract its text with OCR, use hybrid mode (--hybrid).");
        }
    }

    /**
     * Validates and filters page numbers from config against actual document pages.
     * Logs warnings for pages that don't exist in the document.
     *
     * @param config the configuration containing page selection
     * @return Set of valid 0-indexed page numbers to process, or null for all pages
     */
    private static Set<Integer> getValidPageNumbers(Config config) {
        List<Integer> requestedPages = config.getPageNumbers();
        if (requestedPages.isEmpty()) {
            return null; // null means process all pages
        }

        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        Set<Integer> validPages = new LinkedHashSet<>();
        List<Integer> invalidPages = new ArrayList<>();

        for (Integer page : requestedPages) {
            int zeroIndexed = page - 1; // Convert 1-based to 0-based
            if (zeroIndexed >= 0 && zeroIndexed < totalPages) {
                validPages.add(zeroIndexed);
            } else {
                invalidPages.add(page);
            }
        }

        if (!invalidPages.isEmpty()) {
            LOGGER.log(Level.WARNING,
                "Requested pages {0} do not exist in document (total pages: {1}). Processing only existing pages: {2}",
                new Object[]{invalidPages, totalPages,
                    validPages.stream().map(p -> p + 1).collect(Collectors.toList())});
        }

        if (validPages.isEmpty()) {
            LOGGER.log(Level.WARNING,
                "No valid pages to process. Document has {0} pages but requested: {1}",
                new Object[]{totalPages, requestedPages});
        }

        return validPages;
    }

    @SuppressWarnings("unchecked")
    private static List<List<IObject>> processDocument(String inputPdfName, Config config, Set<Integer> pagesToProcess) throws IOException {
        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        List<List<IObject>> contents = new ArrayList<>(Collections.nCopies(totalPages, null));

        // Capture ALL ThreadLocal state from main thread for propagation to workers
        final var document = StaticContainers.getDocument();
        final var pdDocument = StaticResources.getDocument();
        final var tableBordersCollection = StaticContainers.getTableBordersCollection();
        final var accumulatedNodeMapper = StaticContainers.getAccumulatedNodeMapper();
        final var objectKeyMapper = StaticContainers.getObjectKeyMapper();
        final var linesCollection = StaticContainers.getLinesCollection();
        final boolean keepLineBreaks = StaticContainers.isKeepLineBreaks();
        final boolean isDataLoader = StaticContainers.isDataLoader();
        final var isIgnoreCharsWithoutUnicode = StaticContainers.getIsIgnoreCharactersWithoutUnicode();
        final var textLineSpaceRatio = StaticContainers.getTextLineSpaceRatio();

        // Capture StaticLayoutContainers state (shared mutable — synchronized list for headings)
        final var headings = StaticLayoutContainers.getHeadings();
        final long contentId = StaticLayoutContainers.getCurrentContentId();
        final boolean useStructTree = StaticLayoutContainers.isUseStructTree();
        final var embeddedImageBytesMap = StaticLayoutContainers.getEmbeddedImageBytesMap();

        // A worker starts with none of the caller's ThreadLocal state, so every
        // value one reads has to be set here; values a worker writes do not.
        // Omitting one fails silently — lost content or an NPE, in parallel mode
        // only.
        final Runnable propagateState = () -> {
            StaticResources.setDocument(pdDocument);
            // veraPDF StaticContainers
            StaticContainers.setDocument(document);
            StaticContainers.setTableBordersCollection(tableBordersCollection);
            StaticContainers.setAccumulatedNodeMapper(accumulatedNodeMapper);
            StaticContainers.setObjectKeyMapper(objectKeyMapper);
            StaticContainers.setLinesCollection(linesCollection);
            StaticContainers.setKeepLineBreaks(keepLineBreaks);
            StaticContainers.setIsDataLoader(isDataLoader);
            StaticContainers.setIsIgnoreCharactersWithoutUnicode(isIgnoreCharsWithoutUnicode);
            StaticContainers.setFileName(inputPdfName);
            StaticContainers.setPassword(config.getPassword());
            // Project StaticLayoutContainers — share the same headings list across workers
            StaticLayoutContainers.setHeadings(headings);
            StaticLayoutContainers.setCurrentContentId(contentId);
            StaticLayoutContainers.setIsUseStructTree(useStructTree);
            StaticLayoutContainers.setEmbeddedImageBytesMap(embeddedImageBytesMap);
            if (textLineSpaceRatio != null) {
                StaticContainers.setTextLineSpaceRatio(textLineSpaceRatio);
            }
        };

        // Pre-fetch all page artifacts on main thread (document access is ThreadLocal)
        List<?>[] pageArtifacts = new List<?>[totalPages];
        for (int i = 0; i < totalPages; i++) {
            pageArtifacts[i] = document.getArtifacts(i);
        }

        int parallelism = config.getThreads();
        ForkJoinPool pool = new ForkJoinPool(parallelism);
        int pagesToProcessCount = (pagesToProcess != null) ? pagesToProcess.size() : totalPages;
        LOGGER.log(Level.INFO, "Processing {0} pages with {1} threads", new Object[]{pagesToProcessCount, parallelism});

        try {
            // Loop 1: ContentFilter per-page (largest bottleneck).
            // Drop unused text/images from veraPDF artifacts by identity, to free memory.
            // Reused non-lines stay. LineChunks are dropped after loop 2.
            // Skipped --pages: null live contents drops non-lines, keeps LineChunks.
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    try {
                        propagateState.run();
                        if (shouldProcessPage(pageNumber, pagesToProcess)) {
                            List<IObject> pageContents = ContentFilterProcessor.getFilteredContents(inputPdfName,
                                (List) pageArtifacts[pageNumber], pageNumber, config);
                            contents.set(pageNumber, pageContents);
                            pruneArtifactsToLiveChunks(pageArtifacts[pageNumber], pageContents, pageNumber);
                        } else {
                            contents.set(pageNumber, new ArrayList<>());
                            pruneArtifactsToLiveChunks(pageArtifacts[pageNumber], null, pageNumber);
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                })
            ).get();

            // Hidden text detection: sequential post-processing (requires ContrastRatioConsumer
            // which renders PDF pages — not safe to parallelize due to per-thread PDF file I/O)
            if (config.getFilterConfig().isFilterHiddenText()) {
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        List<IObject> pageContents = HiddenTextProcessor.findHiddenText(contents.get(pageNumber), true);
                        contents.set(pageNumber, pageContents);
                        pruneArtifactsToLiveChunks(pageArtifacts[pageNumber], pageContents, pageNumber);
                    }
                }
            }

            // Structured processing is always enabled — auto-tagging needs headings,
            // lists, tables, and captions regardless of output format flags.
            boolean structured = true;

            // ClusterTableProcessor: whole-document (must be sequential)
            if (structured && config.isClusterTableMethod()) {
                new ClusterTableProcessor().processTables(contents);
            }

            // Loop 2: TableBorder + TextLine per-page
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                        return;
                    }
                    propagateState.run();
                    List<IObject> pageContents = contents.get(pageNumber);
                    if (structured) {
                        TextDecorationProcessor.processStrikethroughAndUnderlinedText(pageContents, pageNumber, config.isDetectStrikethrough());
                        pageContents = TableBorderProcessor.processTableBorders(pageContents, pageNumber);
                        XYCutPlusPlusSorter.keepLinesOfLineArt(pageContents);
                        pageContents = pageContents.stream().filter(x -> !(x instanceof LineChunk)).collect(Collectors.toList());
                        pageContents = SpecialTableProcessor.detectSpecialTables(pageContents);
                    }
                    pageContents = TextLineProcessor.processTextLines(pageContents);
                    pageContents = TextLineProcessor.splitTwoColumnBlocks(pageContents);
                    contents.set(pageNumber, pageContents);
                })
            ).get();

            // Drop the LineChunks from the artifact lists of all pages, also the skipped
            // ones, to free memory. No reader needs them: preprocessing() already filled
            // the LinesCollection of every page (LinesPreprocessingConsumer.findTableBorders),
            // and loop 2 reads only that collection.
            pruneLineChunksFromArtifacts(pageArtifacts, totalPages);

            if (structured) {
                // Cross-page operations (must be sequential)
                HeaderFooterProcessor.processHeadersAndFooters(contents, false);
                // TOC detection is temporarily disabled. It is not yet complete:
                //  - the heuristic has heavy false positives (any line ending in a
                //    bare number is treated as a TOC item), so it can restructure
                //    ordinary body content;
                //  - it never resolves a TOCI target (destination), so the tagged
                //    struct tree cannot emit a valid /Ref and the output is not a
                //    conformant table of contents (PDF/UA-2 clause 8.2.5.8.1).
                // Re-enable once detection precision and target resolution are in
                // place. (Remaining hardening is tracked in the internal tasks tracker.)
                // new TableOfContentsProcessor().processTableOfContents(contents);
                ListProcessor.processLists(contents, false);
            }

            // Loop 3: Paragraph + Heading per-page (always need ParagraphProcessor for text output)
            pool.submit(() ->
                IntStream.range(0, totalPages).parallel().forEach(pageNumber -> {
                    if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                        return;
                    }
                    propagateState.run();
                    List<IObject> pageContents = contents.get(pageNumber);
                    pageContents = ParagraphProcessor.processPageParagraphs(pageContents);
                    if (structured) {
                        pageContents = ListProcessor.processListsFromTextNodes(pageContents);
                        HeadingProcessor.processHeadings(pageContents, false);
                    }
                    contents.set(pageNumber, pageContents);
                })
            ).get();

            // Sequential ID assignment (must be in page order, before CaptionProcessor)
            for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                if (shouldProcessPage(pageNumber, pagesToProcess)) {
                    setIDs(contents.get(pageNumber));
                }
            }

            // Caption detection runs after setIDs so that recognizedStructureId is available
            // for linking captions to figures/tables
            if (structured) {
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        CaptionProcessor.processCaptions(contents.get(pageNumber));
                    }
                }
            }

            if (structured) {
                // Cross-page post-processing (must be sequential)
                ListProcessor.checkNeighborLists(contents);
                // After the links between pages, so that a list that goes on in the next page keeps its link.
                for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
                    if (shouldProcessPage(pageNumber, pagesToProcess)) {
                        contents.set(pageNumber, ListProcessor.nestListsBelowBulletLines(contents.get(pageNumber)));
                    }
                }
                TableBorderProcessor.checkNeighborTables(contents);
                HeadingProcessor.detectHeadingsLevels();
                LevelProcessor.detectLevels(contents);
            }
        } catch (InterruptedException | ExecutionException | RuntimeException e) {
            throw new IOException("Parallel page processing failed", e);
        } finally {
            pool.shutdown();
        }
        return contents;
    }

    /**
     * Checks if a page should be processed based on the filter.
     *
     * @param pageNumber 0-indexed page number
     * @param pagesToProcess set of valid page numbers to process, or null for all pages
     * @return true if the page should be processed
     */
    /**
     * Filters ElementMetadata down to entries whose transformer-assigned ID still
     * matches an IObject in the post-enrichment contents. This is deliberately
     * ID-based (not positional): sorting, filtering, and enrichment can reorder
     * or drop IObjects, so positional matching would attach the wrong
     * confidence/source label to an element. IObjects whose ID was rewritten
     * during enrichment simply lose their metadata — preferable to a wrong one.
     */
    private static Map<Long, ElementMetadata> remapMetadataToContents(
            Map<Long, ElementMetadata> rawMetadata, List<List<IObject>> contents) {
        if (rawMetadata == null || rawMetadata.isEmpty()) return Collections.emptyMap();

        Map<Long, ElementMetadata> remapped = new LinkedHashMap<>();
        for (List<IObject> pageContents : contents) {
            for (IObject obj : pageContents) {
                collectMetadata(obj, rawMetadata, remapped);
            }
        }
        return remapped;
    }

    /**
     * Walks an IObject tree and copies any metadata entry keyed by its
     * recognized structure id into {@code remapped}. Containers like
     * {@code ListItem} hold their own children via {@code getContents()}, so
     * a shallow iteration over the top-level page list would miss nested
     * images / pictures — their metadata (ai_score, source label, caption)
     * would silently disappear from the JSON output. We recurse through the
     * containers we actually emit at this level (lists, tables, headers,
     * footers); leaf nodes terminate naturally.
     */
    private static void collectMetadata(IObject obj,
            Map<Long, ElementMetadata> rawMetadata,
            Map<Long, ElementMetadata> remapped) {
        if (obj == null) return;
        Long id = obj.getRecognizedStructureId();
        if (id != null && id != 0L) {
            ElementMetadata meta = rawMetadata.get(id);
            if (meta != null) {
                remapped.put(id, meta);
            }
        }
        // Recurse into every container the JSON serializers walk. This keeps
        // the metadata visibility surface aligned with the serialized tree —
        // any image / picture / heading that ends up in the JSON output also
        // gets its ElementMetadata copied through. Add new container types
        // here when their serializer descends into child IObjects.
        if (obj instanceof org.verapdf.wcag.algorithms.entities.lists.ListItem) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.lists.ListItem) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.lists.PDFList) {
            for (org.verapdf.wcag.algorithms.entities.lists.ListItem item :
                    ((org.verapdf.wcag.algorithms.entities.lists.PDFList) obj).getListItems()) {
                collectMetadata(item, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder) {
            org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder table =
                (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder) obj;
            if (table.isTextBlock()) {
                // Text-block tables serialize as a single anonymous cell. Recurse
                // through the cell IObject itself so its own structureId metadata
                // is captured alongside the children — going straight to
                // getContents() would skip the cell-level entry.
                org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell cell = table.getCell(0, 0);
                if (cell != null) {
                    collectMetadata(cell, rawMetadata, remapped);
                }
            } else {
                for (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow row : table.getRows()) {
                    for (org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell cell : row.getCells()) {
                        collectMetadata(cell, rawMetadata, remapped);
                    }
                }
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        } else if (obj instanceof org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter) {
            for (IObject child : ((org.verapdf.wcag.algorithms.entities.SemanticHeaderOrFooter) obj).getContents()) {
                collectMetadata(child, rawMetadata, remapped);
            }
        }
    }

    private static boolean shouldProcessPage(int pageNumber, Set<Integer> pagesToProcess) {
        return pagesToProcess == null || pagesToProcess.contains(pageNumber);
    }

    /**
     * After content-filter: drop veraPDF artifact entries that are not still
     * referenced from {@code liveContents}, except {@link LineChunk}s. Identity
     * ({@code ==}), not {@code equals}. Unused text/images leave artifacts;
     * reused non-lines stay. Merged/split {@code TextChunk}s are not copied into
     * veraPDF. {@code LineChunk}s are dropped later, by
     * {@link #pruneLineChunksFromArtifacts} after loop 2. This method is only used
     * from the local {@code processDocument} path.
     *
     * @param liveContents filtered page contents, or {@code null} for a skipped
     *                     {@code --pages} page (drop every non-{@link LineChunk})
     */
    @SuppressWarnings("unchecked")
    static void pruneArtifactsToLiveChunks(List<?> artifacts, List<IObject> liveContents,
                                           int pageNumber) {
        if (artifacts == null) {
            return;
        }
        try {
            if (liveContents == null || liveContents.isEmpty()) {
                ((List<Object>) artifacts).removeIf(chunk -> !(chunk instanceof LineChunk));
                return;
            }
            Set<Object> live = Collections.newSetFromMap(new IdentityHashMap<>());
            for (IObject object : liveContents) {
                if (object != null) {
                    live.add(object);
                }
            }
            ((List<Object>) artifacts).removeIf(chunk ->
                !(chunk instanceof LineChunk) && !live.contains(chunk));
        } catch (UnsupportedOperationException e) {
            LOGGER.log(Level.WARNING,
                "Could not prune veraPDF artifacts on page {0}: unmodifiable list",
                pageNumber + 1);
        }
    }

    /**
     * After loop 2 strikethrough: drop every {@link LineChunk} from per-page
     * artifact lists, including skipped pages. Call on the main thread after the
     * parallel loop finishes. {@code LinesCollection} keeps the line rules: it was
     * filled for all pages in {@code preprocessing()}.
     */
    @SuppressWarnings("unchecked")
    static void pruneLineChunksFromArtifacts(List<?>[] pageArtifacts, int totalPages) {
        if (pageArtifacts == null) {
            return;
        }
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            List<?> artifacts = pageArtifacts[pageNumber];
            if (artifacts == null) {
                continue;
            }
            try {
                ((List<Object>) artifacts).removeIf(chunk -> chunk instanceof LineChunk);
            } catch (UnsupportedOperationException e) {
                LOGGER.log(Level.WARNING,
                    "Could not prune veraPDF line artifacts on page {0}: unmodifiable list",
                    pageNumber + 1);
            }
        }
    }

    /**
     * Writes the configured output files (JSON/MD/HTML/PDF/Text/images/tagged PDF)
     * from already-extracted contents.
     *
     * <p><strong>Internal API. Do not call directly.</strong> This method is
     * {@code public} only so the {@link org.opendataloader.pdf.api.OutputWriter}
     * facade in the {@code api} package can delegate to it. The signature
     * (notably the {@code List<List<IObject>>} and
     * {@code Map<Long, ElementMetadata>} parameters) is an implementation
     * detail and may change in any release. External callers must use
     * {@link org.opendataloader.pdf.api.OutputWriter#writeOutputs}, which is
     * the stable public API.
     */
    public static void generateOutputs(String inputPdfName, List<List<IObject>> contents, Config config,
                                           Map<Long, ElementMetadata> elementMetadata) throws IOException {
        // Before stdout mode: it can write Markdown.
        StaticLayoutContainers.setTextLinks(config.isGenerateMarkdown() || config.isGenerateHtml()
            ? TextLinks.forOutput(config) : null);
        // Stdout mode: write primary format to stdout, skip file I/O
        if (config.isOutputStdout()) {
            java.io.Writer stdoutWriter = new java.io.BufferedWriter(
                new java.io.OutputStreamWriter(System.out, java.nio.charset.StandardCharsets.UTF_8));
            if (config.isGenerateText()) {
                TextGenerator textGenerator = new TextGenerator(stdoutWriter, config);
                textGenerator.writeToText(contents);
                stdoutWriter.flush();
            } else if (config.isGenerateMarkdown()) {
                MarkdownGenerator markdownGenerator = new MarkdownGenerator(stdoutWriter, config);
                markdownGenerator.writeToMarkdown(contents);
                stdoutWriter.flush();
            }
            // JSON and HTML stdout not yet supported
            return;
        }

        File inputPDF = new File(inputPdfName);
        new File(config.getOutputFolder()).mkdirs();
        if (!config.isImageOutputOff() && (config.isGenerateHtml() || config.isGenerateMarkdown() || config.isGenerateJSON())) {
            String imagesDirectory;
            if (config.getImageDir() != null && !config.getImageDir().isEmpty()) {
                imagesDirectory = config.getImageDir();
            } else {
                String fileName = Paths.get(inputPdfName).getFileName().toString();
                imagesDirectory = config.getOutputFolder() + File.separator + FileUtils.getOutputBaseName(fileName) + MarkdownSyntax.IMAGES_DIRECTORY_SUFFIX;
            }
            StaticLayoutContainers.setImagesDirectory(imagesDirectory);
            ImagesUtils imagesUtils = new ImagesUtils(config.getImageResolution());
            imagesUtils.write(contents);
        }
        if (config.isGenerateTaggedPDF()) {
            AutoTaggingProcessor.createTaggedPDF(inputPDF, config.getOutputFolder(),
                StaticResources.getDocument(), contents);
        }
        if (config.isGeneratePDF()) {
            PDFWriter pdfWriter = new PDFWriter();
            pdfWriter.updatePDF(inputPDF, config.getPassword(), config.getOutputFolder(), contents);
        }
        if (config.isGenerateJSON()) {
            JsonWriter.writeToJson(inputPDF, config.getOutputFolder(), contents, elementMetadata,
                    null, config.isIncludeHeaderFooter());
        }
        if (config.isGenerateMarkdown()) {
            try (MarkdownGenerator markdownGenerator = MarkdownGeneratorFactory.getMarkdownGenerator(inputPDF,
                config)) {
                markdownGenerator.writeToMarkdown(contents);
            }
        }
        if (config.isGenerateHtml()) {
            try (HtmlGenerator htmlGenerator = HtmlGeneratorFactory.getHtmlGenerator(inputPDF, config)) {
                htmlGenerator.writeToHtml(contents);
            }
        }
        if (config.isGenerateText()) {
            try (TextGenerator textGenerator = new TextGenerator(inputPDF, config)) {
                textGenerator.writeToText(contents);
            }
        }
    }

    /** Whether the structure tree root of the document has a parent tree. */
    private static boolean hasParentTree(PDDocument pdDocument) {
        PDStructTreeRoot root = pdDocument.getStructTreeRoot();
        return root != null && root.getParentTree() != null;
    }

    /**
     * Performs preprocessing on a PDF document.
     * Initializes static containers and parses the document structure.
     *
     * <p>The input is accepted by its content, whatever its name: a missing
     * {@code %PDF-} header is rejected, a name without {@code .pdf} is not.
     *
     * @param pdfName the path to the PDF file
     * @param config the configuration settings
     * @throws IOException if unable to read the PDF file, or if the JVM
     *         temporary directory is not writable
     */
    public static void preprocessing(String pdfName, Config config) throws IOException {
        LOGGER.log(Level.INFO, () -> "File name: " + pdfName);
        // Validate the path syntax first (cheap, no I/O); existence
        // and content are then checked just-in-time by validatePdfMagicNumber to
        // avoid a time-of-check/time-of-use race.
        validateInputPath(pdfName);
        validateTempDirWritable();
        validatePdfMagicNumber(pdfName);
        updateStaticContainers(config);
        PDDocument pdDocument;
        try {
            pdDocument = new PDDocument(pdfName);
        } catch (InvalidPasswordException pw) {
            // Encrypted PDFs are not a content-validity failure — let the
            // password-handling branch in callers (e.g. CLIMain) take over.
            throw pw;
        } catch (IOException cause) {
            // Magic number was present, so the user expected a real PDF, but
            // veraPDF could not parse the document (truncated download, body
            // corruption, missing xref). Surface a friendly message instead
            // of letting the raw veraPDF IOException leak as a stack trace.
            throw new InvalidPdfFileException(
                "'" + displayName(pdfName) + "' is not a valid PDF file (corrupted or truncated content).",
                cause);
        }
        StaticResources.setDocument(pdDocument);
        GFSAPDFDocument document = new GFSAPDFDocument(pdDocument);
//        org.verapdf.gf.model.impl.containers.StaticContainers.setFlavour(Collections.singletonList(PDFAFlavour.WCAG_2_2));
        StaticResources.setFlavour(Collections.singletonList(Objects.equals(pdDocument.getVersion(), 2.0F) ?
            PDFFlavour.WCAG_2_2_PDF_2_0_HUMAN : PDFFlavour.WCAG_2_2_HUMAN));
        StaticStorages.setIsFilterInvisibleLayers(config.getFilterConfig().isFilterHiddenOCG());
        StaticContainers.setDocument(document);
        if (config.isUseStructTree()) {
            document.parseStructureTreeRoot();
            if (document.getTree() == null) {
                StaticLayoutContainers.setIsUseStructTree(false);
                LOGGER.log(Level.WARNING, "The document has no structure tree. The 'use-struct-tree' option will be ignored.");
            } else if (!hasParentTree(pdDocument)) {
                // Without a parent tree, the tree cannot map the marked content of the pages to its elements
                // (ISO 32000-1, 14.7.4.4), and that content would be left out (#877).
                StaticLayoutContainers.setIsUseStructTree(false);
                LOGGER.log(Level.WARNING, "The structure tree of the document has no parent tree. "
                    + "The 'use-struct-tree' option will be ignored.");
            } else {
                StaticLayoutContainers.setIsUseStructTree(true);
            }
        }
        StaticContainers.setFileName(pdfName);
        StaticContainers.setPassword(config.getPassword());
        StaticContainers.setIsDataLoader(true);
        StaticContainers.setIsIgnoreCharactersWithoutUnicode(false);
        StaticResources.setIsFontProgramsParsing(true);
        StaticStorages.setIsIgnoreMCIDs(!StaticLayoutContainers.isUseStructTree());
        StaticStorages.setIsAddSpacesBetweenTextPieces(true);
        Double textLineSpaceRatio = config.getSpaceRatio();
        if (textLineSpaceRatio != null) {
            StaticContainers.setTextLineSpaceRatio(textLineSpaceRatio);
        }
        document.parseChunks();
        LinesPreprocessingConsumer linesPreprocessingConsumer = new LinesPreprocessingConsumer();
        linesPreprocessingConsumer.findTableBorders();
        StaticContainers.setTableBordersCollection(new TableBordersCollection(linesPreprocessingConsumer.getTableBorders()));
    }

    /**
     * Validates the input path before any file content is read: rejects a
     * {@code null}/blank path and a syntactically invalid path.
     *
     * <p>The file name is not checked. A caller may keep a PDF under any name,
     * such as a generated one without an extension, so whether the input is a
     * PDF is decided by its content in {@link #validatePdfMagicNumber(String)}.
     * Choosing files by extension belongs to whoever chooses them, as the CLI
     * does when it scans a folder.
     *
     * <p>Existence, regular-file and readability are intentionally <em>not</em>
     * checked here — those are surfaced just-in-time by
     * {@link #validatePdfMagicNumber(String)} when the stream is opened, which
     * avoids a time-of-check/time-of-use race (the file could be removed
     * between an {@code exists()} check and the open).
     *
     * <p>All failures are reported as {@link InvalidPdfFileException} (a checked
     * subtype of {@link IOException}) so a batch caller can catch a single
     * exception type to skip the bad input and continue, exactly as the CLI
     * already does for content-validity failures.
     *
     * @param pdfName the path to the input file
     * @throws InvalidPdfFileException if the path is null/blank or syntactically
     *         invalid
     */
    private static void validateInputPath(String pdfName) throws InvalidPdfFileException {
        if (pdfName == null || pdfName.isBlank()) {
            throw new InvalidPdfFileException("Input PDF path is null or blank.");
        }
        try {
            Path.of(pdfName);
        } catch (InvalidPathException cause) {
            throw new InvalidPdfFileException(
                "'" + pdfName + "' is not a valid file path.", cause);
        }
    }

    /**
     * Verifies the input file contains the PDF magic number ({@code %PDF-})
     * within its first 1024 bytes.
     *
     * <p>ISO 32000-1 §7.5.2 allows the {@code %PDF-} header to appear "near
     * the beginning" of the file rather than strictly at byte 0; real-world
     * PDFs sometimes have a leading UTF-8 BOM or whitespace. A 1024-byte
     * search window matches that tolerance while still rejecting any
     * JPG/PNG/HTML/empty file.
     *
     * <p>This is also where a missing file or a directory passed in place of a
     * file is detected: a directory is rejected up front, and a missing path
     * surfaces as {@link NoSuchFileException} when the stream is opened. Both are
     * translated into a friendly {@link InvalidPdfFileException} so callers see
     * one consistent type.
     *
     * @throws InvalidPdfFileException if the file is missing, is a directory, or
     *         the magic number is not present
     * @throws IOException if the file cannot be read for another reason
     */
    private static void validatePdfMagicNumber(String pdfName) throws IOException {
        Path path = Path.of(pdfName);
        if (Files.isDirectory(path)) {
            throw new InvalidPdfFileException(
                "'" + displayName(pdfName) + "' is a directory, not a PDF file.");
        }
        byte[] head;
        try (InputStream in = Files.newInputStream(path)) {
            head = in.readNBytes(1024);
        } catch (NoSuchFileException cause) {
            throw new InvalidPdfFileException(
                "'" + displayName(pdfName) + "' was not found.", cause);
        }
        byte[] marker = "%PDF-".getBytes(StandardCharsets.US_ASCII);
        if (indexOfBytes(head, marker) < 0) {
            throw new InvalidPdfFileException(
                "'" + displayName(pdfName) + "' is not a valid PDF file (missing %PDF- header).");
        }
    }

    /**
     * Verifies the JVM temporary directory is writable.
     *
     * <p>veraPDF streams anything larger than a small in-memory threshold
     * through a temporary file: the Standard 14 font metrics embedded in the
     * jar, embedded font programs, CMaps and decoded content streams all take
     * that path. A PDF stream has no size bound while memory does, so writing
     * to disk is by design and cannot be avoided by buffering.
     *
     * <p>When the temporary directory is not writable those reads fail deep
     * inside veraPDF, where the failure is logged at {@code FINE} and
     * swallowed. Processing then continues on missing data and surfaces as an
     * unrelated {@code NullPointerException}, or — worse — completes with
     * exit code 0 while silently dropping most of the text. Failing up front
     * keeps a broken environment from being reported as a successful run.
     *
     * <p>Runs per file rather than once per JVM. The answer is not stable for
     * the lifetime of the process — {@code java.io.tmpdir} is a mutable system
     * property, and the directory itself can be remounted read-only, filled up
     * or have its permissions revoked. Caching a success would let a
     * long-running embedder latch onto a stale {@code true} and silently return
     * to the very data loss this guards against. One create-and-delete against
     * a working directory is negligible next to parsing a PDF.
     *
     * @throws TempDirectoryNotWritableException if the temporary directory
     *         cannot be written to
     */
    private static void validateTempDirWritable() throws TempDirectoryNotWritableException {
        String tempDir = System.getProperty("java.io.tmpdir");
        try {
            // Resolve java.io.tmpdir explicitly rather than calling the no-arg
            // Files.createTempFile: that one resolves the directory once when the
            // JVM starts, so it would ignore a -Djava.io.tmpdir override applied
            // later and probe a different directory than veraPDF ends up using.
            // RuntimeException covers InvalidPathException from a malformed override.
            Path probe = Files.createTempFile(Path.of(tempDir), "opendataloader-", ".probe");
            // Deleting is part of what is being verified, not just cleanup: veraPDF
            // removes its spill files, so a directory that allows creation but
            // refuses deletion (a sticky bit the process does not own, say) would
            // accumulate one file per stream. Failing here also keeps the probe
            // itself from leaking.
            Files.delete(probe);
        } catch (IOException | RuntimeException e) {
            throw new TempDirectoryNotWritableException(
                "Cannot use the temporary directory '" + tempDir + "'."
                + " PDF processing needs it to read font metrics and decode content streams."
                + " Start Java with -Djava.io.tmpdir=<writable directory>, or grant write"
                + " access to this one. If the Python or Node package starts Java, add that"
                + " option to the JAVA_TOOL_OPTIONS environment variable.", e);
        }
    }

    /**
     * Path.getFileName() returns null for filesystem roots (e.g. {@code C:\}).
     * Fall back to the original input string in that case so the user-facing
     * error message is never empty.
     */
    private static String displayName(String pdfName) {
        Path fileName = Path.of(pdfName).getFileName();
        return fileName != null ? fileName.toString() : pdfName;
    }

    private static int indexOfBytes(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return -1;
        }
        int last = haystack.length - needle.length;
        outer:
        for (int i = 0; i <= last; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static void updateStaticContainers(Config config) {
        StaticResources.clear();
        StaticContainers.updateContainers(null);
        StaticLayoutContainers.clearContainers();
        org.verapdf.gf.model.impl.containers.StaticContainers.clearAllContainers();
        StaticCoreContainers.clearAllContainers();
        StaticXmpCoreContainers.clearAllContainers();
        StaticContainers.setKeepLineBreaks(config.isKeepLineBreaks());
        StaticLayoutContainers.setCurrentContentId(1);
        StaticLayoutContainers.setEmbedImages(config.isEmbedImages());
        StaticLayoutContainers.setImageFormat(config.getImageFormat());
        StaticResources.setPassword(config.getPassword());
    }

    /**
     * Assigns unique IDs to each content object.
     *
     * @param contents the list of content objects
     */
    public static void setIDs(List<IObject> contents) {
        setIDs(contents, false);
    }

    public static void setIDs(List<IObject> contents, boolean isHybridMode) {
        for (IObject object : contents) {
            if (object.getRecognizedStructureId() == null) {
                object.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
            }
            if (!isHybridMode) {
                setIDsInComplexObject(object);
            }
        }
    }

    public static void setIDsInComplexObject(IObject object) {
        if (object instanceof TableBorder) {
            TableBorder tableBorder = (TableBorder) object;
            for (int rowNumber = 0; rowNumber < tableBorder.getNumberOfRows(); rowNumber++) {
                TableBorderRow row = tableBorder.getRow(rowNumber);
                row.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
                for (int colNumber = 0; colNumber < tableBorder.getNumberOfColumns(); colNumber++) {
                    TableBorderCell tableBorderCell = row.getCell(colNumber);
                    if (tableBorderCell.getRowNumber() == rowNumber && tableBorderCell.getColNumber() == colNumber) {
                        tableBorderCell.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
                        setIDs(tableBorderCell.getContents());
                    }
                }
            }
        } else if (object instanceof PDFList) {
            for (ListItem listItem : ((PDFList) object).getListItems()) {
                listItem.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
                setIDs(listItem.getContents());
            }
        } else if (object instanceof SemanticTOC) {
            for (IObject tocItem : ((SemanticTOC) object).getTOCItems()) {
                if (tocItem instanceof SemanticTOCI) {
                    SemanticTOCI toci = (SemanticTOCI) tocItem;
                    toci.setRecognizedStructureId(StaticLayoutContainers.incrementContentId());
                    setIDs(toci.getContents());
                } else {
                    //
                }
            }
        } else if (object instanceof SemanticHeaderOrFooter) {
            setIDs(((SemanticHeaderOrFooter) object).getContents());
        }
    }

    /**
     * Sets index values for all content objects across all pages.
     *
     * @param contents the document contents organized by page
     */
    public static void setIndexesForDocumentContents(List<List<IObject>> contents) {
        for (List<IObject> pageContents : contents) {
            setIndexesForContentsList(pageContents);
        }
    }

    /**
     * Sets index values for content objects in a list.
     *
     * @param contents the list of content objects
     */
    public static void setIndexesForContentsList(List<IObject> contents) {
        for (int index = 0; index < contents.size(); index++) {
            contents.get(index).setIndex(index);
        }
    }

    /**
     * Creates a new list with null objects removed.
     *
     * @param contents the list that may contain null objects
     * @return a new list without null objects
     */
    public static List<IObject> removeNullObjectsFromList(List<IObject> contents) {
        List<IObject> newContents = new ArrayList<>();
        for (IObject content : contents) {
            if (content != null) {
                newContents.add(content);
            }
        }
        return newContents;
    }

    private static void calculateDocumentInfo() {
        PDDocument document = StaticResources.getDocument();
        LOGGER.log(Level.INFO, () -> "Number of pages: " + document.getNumberOfPages());
        COSTrailer trailer = document.getDocument().getTrailer();
        GFCosInfo info = getInfo(trailer);
        LOGGER.log(Level.INFO, () -> "Author: " + (info.getAuthor() != null ? info.getAuthor() : info.getXMPCreator()));
        LOGGER.log(Level.INFO, () -> "Title: " + (info.getTitle() != null ? info.getTitle() : info.getXMPTitle()));
        LOGGER.log(Level.INFO, () -> "Creation date: " + (info.getCreationDate() != null ? info.getCreationDate() : info.getXMPCreateDate()));
        LOGGER.log(Level.INFO, () -> "Modification date: " + (info.getModDate() != null ? info.getModDate() : info.getXMPModifyDate()));
    }

    private static GFCosInfo getInfo(COSTrailer trailer) {
        COSObject object = trailer.getKey(ASAtom.INFO);
        return new GFCosInfo((COSDictionary) (object != null && object.getType() == COSObjType.COS_DICT ? object.getDirectBase() : COSDictionary.construct().get()));
    }

    /**
     * Gets a debug string representation of a text node.
     *
     * @param textNode the text node to describe
     * @return a string with font, size, color, and content information
     */
    public static String getContentsValueForTextNode(SemanticTextNode textNode) {
        return String.format("%s: font %s, text size %.2f, text color %s, text content \"%s\"",
                textNode.getSemanticType().getValue(), textNode.getFontName(),
                textNode.getFontSize(), Arrays.toString(TextNodeUtils.getTextColorOrDefault(textNode)),
                textNode.getValue().length() > 15 ? textNode.getValue().substring(0, 15) + "..." : textNode.getValue());
    }

    /**
     * Gets the bounding box for a page.
     *
     * @param pageNumber the page number (0-indexed)
     * @return the page bounding box, or null if not available
     */
    public static BoundingBox getPageBoundingBox(int pageNumber) {
        PDDocument document = StaticResources.getDocument();
        if (document == null) {
            return null;
        }
        double[] cropBox = document.getPage(pageNumber).getCropBox();
        if (cropBox == null) {
            return null;
        }
        return new BoundingBox(pageNumber, cropBox);
    }

    /**
     * Sorts page contents by their bounding box positions.
     *
     * @param contents the list of content objects to sort
     * @return a new sorted list of content objects
     */
    public static List<IObject> sortPageContents(List<IObject> contents) {
        if (contents == null || contents.isEmpty()) {
            return contents;
        }
        List<IObject> sortedContents = new ArrayList<>(contents);
        sortedContents.sort((o1, o2) -> {
            BoundingBox b1 = o1.getBoundingBox();
            BoundingBox b2 = o2.getBoundingBox();
            if (b1 == null && b2 == null) {
                return 0;
            }
            if (b1 == null) {
                return 1;
            }
            if (b2 == null) {
                return -1;
            }

            int cmp;
            cmp = Integer.compare(b1.getPageNumber(), b2.getPageNumber());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Integer.compare(b1.getLastPageNumber(), b2.getLastPageNumber());
            if (cmp != 0) {
                return cmp;
            }

            cmp = Double.compare(b2.getTopY(), b1.getTopY());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getLeftX(), b2.getLeftX());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getBottomY(), b2.getBottomY());
            if (cmp != 0) {
                return cmp;
            }
            cmp = Double.compare(b1.getRightX(), b2.getRightX());
            {
                return cmp;
            }
        });
        return sortedContents;
    }

    /**
     * Sorts document contents according to the configured reading order. When the structure tree of a tagged PDF is
     * used, the contents keep the order of the tree, unless a reading order was set (#955).
     *
     * @param contents the document contents organized by page
     * @param config the configuration containing reading order settings
     */
    public static void sortContents(List<List<IObject>> contents, Config config) {
        if (Boolean.TRUE.equals(StaticLayoutContainers.isUseStructTree()) && !config.isReadingOrderSet()) {
            // The structure tree gives the reading order (#955): --use-struct-tree uses it, so the content is not
            // sorted again unless --reading-order names a sort.
            return;
        }
        String readingOrder = config.getReadingOrder();

        // xycut: XY-Cut++ sorting (per-page, stateless — safe to parallelize)
        if (Config.READING_ORDER_XYCUT.equals(readingOrder)) {
            int totalPages = StaticContainers.getDocument().getNumberOfPages();
            IntStream pages = IntStream.range(0, totalPages);
            if (config.getThreads() > 1) {
                pages.parallel().forEach(pageNumber ->
                    contents.set(pageNumber, XYCutPlusPlusSorter.sort(contents.get(pageNumber))));
            } else {
                pages.forEach(pageNumber ->
                    contents.set(pageNumber, XYCutPlusPlusSorter.sort(contents.get(pageNumber))));
            }
            return;
        }

        // Log warning for unknown reading order values
        if (!Config.READING_ORDER_OFF.equals(readingOrder)) {
            LOGGER.log(Level.WARNING, "Unknown reading order value ''{0}'', using default ''off''", readingOrder);
        }

        // off: skip sorting (keep PDF COS object order)
    }
}
