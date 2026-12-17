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
import org.opendataloader.pdf.entities.SemanticFormula;
import org.opendataloader.pdf.entities.SemanticPicture;
import org.opendataloader.pdf.entities.TableCellTextChunk;
import org.opendataloader.pdf.hybrid.DoclingSchemaTransformer;
import org.opendataloader.pdf.hybrid.ElementMetadata;
import org.opendataloader.pdf.hybrid.HybridClient;
import org.opendataloader.pdf.hybrid.HybridClientFactory;
import org.opendataloader.pdf.hybrid.HybridClient.HybridRequest;
import org.opendataloader.pdf.hybrid.HybridClient.HybridResponse;
import org.opendataloader.pdf.hybrid.HybridClient.OutputFormat;
import com.fasterxml.jackson.databind.JsonNode;
import org.opendataloader.pdf.hybrid.HybridConfig;
import org.opendataloader.pdf.hybrid.HybridSchemaTransformer;
import org.opendataloader.pdf.hybrid.TriageLogger;
import org.opendataloader.pdf.hybrid.TriageProcessor;
import org.opendataloader.pdf.hybrid.TriageProcessor.TriageDecision;
import org.opendataloader.pdf.hybrid.TriageProcessor.TriageResult;
import org.opendataloader.pdf.utils.FileUtils;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.SemanticTextNode;
import org.verapdf.wcag.algorithms.entities.content.ImageChunk;
import org.verapdf.wcag.algorithms.entities.content.LineChunk;
import org.verapdf.wcag.algorithms.entities.lists.PDFList;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorder;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderCell;
import org.verapdf.wcag.algorithms.entities.tables.tableBorders.TableBorderRow;
import org.verapdf.wcag.algorithms.entities.content.TextChunk;
import org.verapdf.wcag.algorithms.entities.content.TextColumn;
import org.verapdf.wcag.algorithms.entities.content.TextLine;
import org.verapdf.wcag.algorithms.entities.geometry.BoundingBox;
import org.verapdf.wcag.algorithms.semanticalgorithms.utils.StreamInfo;
import org.verapdf.wcag.algorithms.semanticalgorithms.containers.StaticContainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Hybrid document processor that routes pages to Java or external AI backend based on triage.
 *
 * <p>The processing flow:
 * <ol>
 *   <li>Filter all pages using ContentFilterProcessor</li>
 *   <li>Triage all pages to determine JAVA vs BACKEND routing</li>
 *   <li>Process JAVA pages using Java processors (parallel)</li>
 *   <li>Process BACKEND pages via external API (batch async)</li>
 *   <li>Merge results maintaining page order</li>
 * </ol>
 *
 * <p>The Java and Backend paths run concurrently for optimal performance.
 */
public class HybridDocumentProcessor {

    private static final Logger LOGGER = Logger.getLogger(HybridDocumentProcessor.class.getCanonicalName());

    /** The folder of the triage logs in the output folder: {@code triage/<name>.json}. */
    private static final String TRIAGE_LOG_FOLDER = "triage";

    /**
     * Stores the last hybrid server timings collected during {@link #processBackendPath}.
     * Accumulated across all chunks. Reset at the start of each {@code processDocument} call.
     */
    private static volatile JsonNode lastHybridTimings;

    /**
     * Cumulative client-side wall-clock for {@code client.convert(...)} calls during
     * the most recent {@link #processDocument} run. Includes network RTT, JSON
     * (de)serialization, and any queueing — i.e. the time the user actually waited
     * on the backend. May exceed the server-reported {@code total_ms} (which
     * counts only on-GPU work) and is the truer figure for SLA / throughput
     * reasoning. {@code null} when no backend chunks were attempted.
     */
    private static volatile Long lastHybridClientMs;

    /**
     * Stores element metadata from the most recent hybrid backend processing.
     * Reset at the start of each {@code processDocument} call.
     */
    private static volatile Map<Long, ElementMetadata> lastElementMetadata;

    /**
     * Stores the raw merged JSON returned by the hybrid backend's most recent
     * {@code HybridResponse.getJson()}. Downstream tools need the per-module raw
     * output to record alongside their own results.
     *
     * <p>Single-threaded by contract: this static is overwritten on each
     * {@code processDocument} call, so concurrent invocations would race. Callers
     * that need per-document raw JSON must serialize {@code processDocument}
     * invocations (or wrap with their own ThreadLocal).
     *
     * <p>Multi-chunk documents keep only the last chunk's JSON; single-chunk
     * documents capture the full response.
     */
    private static volatile JsonNode lastHybridRawJson;

    /**
     * Snapshot of the hybrid backend's {@code /health} response taken at the
     * start of the most recent {@link #processDocument} call. Downstream
     * tools surface this so server-side timings can be interpreted against
     * the hardware that produced them. {@code null} if hybrid was off or
     * the backend did not provide a health endpoint.
     */
    private static volatile JsonNode lastHybridHealth;

    /** Returns the hybrid server timings from the most recent {@link #processDocument} call. */
    public static JsonNode getLastHybridTimings() {
        return lastHybridTimings;
    }

    /**
     * Returns cumulative client-side wall-clock for hybrid backend calls during
     * the most recent {@link #processDocument} call, or {@code null} if hybrid
     * was off or the backend was never invoked. Always measured client-side, so
     * mock and real backends are directly comparable on the same scale.
     */
    public static Long getLastHybridClientMs() {
        return lastHybridClientMs;
    }

    /**
     * Returns the raw merged hybrid backend JSON from the most recent
     * {@link #processDocument} call, or {@code null} if hybrid was not used.
     */
    public static JsonNode getLastHybridRawJson() {
        return lastHybridRawJson;
    }

    /**
     * Returns the hybrid backend's reported {@code /health} payload
     * (hardware + models + version) from the most recent processing run,
     * or {@code null} if hybrid was off or the backend didn't report one.
     */
    public static JsonNode getLastHybridHealth() {
        return lastHybridHealth;
    }

    /** Returns the element metadata from the most recent {@link #processDocument} call. */
    public static Map<Long, ElementMetadata> getLastElementMetadata() {
        return lastElementMetadata;
    }

    /**
     * Pages per backend call, capped at the page count.
     *
     * <p>The configured chunk size comes from {@code HybridConfig} and defaults
     * to {@link org.opendataloader.pdf.hybrid.HybridConfig#DEFAULT_CHUNK_SIZE}.
     * Clamped to at least 1 so an empty page set still yields a usable loop
     * step rather than 0, which would never advance.
     *
     * @param pageCount           how many pages are going to the backend
     * @param configuredChunkSize the configured pages per backend request
     * @return pages per call, at least 1
     */
    static int effectiveChunkSize(int pageCount, int configuredChunkSize) {
        return Math.min(Math.max(configuredChunkSize, 1), Math.max(pageCount, 1));
    }

    private HybridDocumentProcessor() {
        // Static utility class
    }

    /**
     * Processes a document using hybrid mode with triage-based routing. With
     * {@link org.opendataloader.pdf.hybrid.HybridConfig#isWriteTriageLog()}, the triage decision of each page goes
     * to {@code triage/<name>.json} in the output folder.
     *
     * @param inputPdfName   The path to the input PDF file.
     * @param config         The configuration settings.
     * @param pagesToProcess The set of 0-indexed page numbers to process, or null for all pages.
     * @return List of IObject lists, one per page.
     * @throws IOException If an error occurs during processing.
     */
    public static List<List<IObject>> processDocument(
            String inputPdfName,
            Config config,
            Set<Integer> pagesToProcess) throws IOException {
        Path triageLog = config.getHybridConfig().isWriteTriageLog() ? getTriageLogPath(inputPdfName, config) : null;
        return processDocumentWithTriageLog(inputPdfName, config, pagesToProcess, triageLog);
    }

    /**
     * Processes a document using hybrid mode with triage-based routing and optional triage logging.
     *
     * @param inputPdfName   The path to the input PDF file.
     * @param config         The configuration settings.
     * @param pagesToProcess The set of 0-indexed page numbers to process, or null for all pages.
     * @param outputDir      The output directory for triage logging, or null to skip logging.
     * @return List of IObject lists, one per page.
     * @throws IOException If an error occurs during processing.
     */
    public static List<List<IObject>> processDocument(
            String inputPdfName,
            Config config,
            Set<Integer> pagesToProcess,
            Path outputDir) throws IOException {
        return processDocumentWithTriageLog(inputPdfName, config, pagesToProcess,
            outputDir == null ? null : outputDir.resolve(TriageLogger.DEFAULT_FILENAME));
    }

    /**
     * Returns the triage log of the document: {@code triage/<name>.json} in the output folder. Each document has
     * its own log, so the documents of one run do not write over each other's logs (#741). The folder keeps the
     * logs apart from the outputs: {@code <name>_triage.json} is also the JSON output of {@code <name>_triage.pdf}.
     */
    private static Path getTriageLogPath(String inputPdfName, Config config) {
        Path input = Path.of(inputPdfName).toAbsolutePath();
        Path inputName = input.getFileName();
        String fileName = inputName != null ? inputName.toString() : "document";
        String name = FileUtils.getOutputBaseName(fileName);
        Path folder = config.getOutputFolder() != null ? Path.of(config.getOutputFolder()) : input.getParent();
        Path logs = folder != null ? folder.resolve(TRIAGE_LOG_FOLDER) : Path.of(TRIAGE_LOG_FOLDER);
        return logs.resolve(name + ".json");
    }

    private static List<List<IObject>> processDocumentWithTriageLog(
            String inputPdfName,
            Config config,
            Set<Integer> pagesToProcess,
            Path triageLog) throws IOException {

        lastHybridTimings = null; // Reset for this processing run
        lastElementMetadata = null;
        lastHybridRawJson = null;
        lastHybridHealth = null;
        lastHybridClientMs = null;

        int totalPages = StaticContainers.getDocument().getNumberOfPages();
        LOGGER.log(Level.INFO, "Starting hybrid processing for {0} pages", totalPages);

        if (pagesToProcess != null && pagesToProcess.isEmpty()) {
            LOGGER.log(Level.INFO, "Skipping hybrid processing because no valid pages were selected");
            return createEmptyContents(totalPages);
        }

        // Phase 0: Check backend availability before any processing.
        // Runs before triage intentionally — if the user explicitly requested hybrid mode,
        // they expect the server to be available regardless of how pages would be routed.
        // When the health check fails and --hybrid-fallback is enabled, route every page
        // through the Java path instead of aborting the whole run (PDFDLOSP-21).
        try {
            getClient(config).checkAvailability();
        } catch (IOException e) {
            if (config.getHybridConfig().isFallbackToJava()) {
                LOGGER.log(Level.WARNING,
                    "Hybrid backend unavailable; falling back to Java-only processing: {0}",
                    e.getMessage());
                return processAllPagesAsJavaFallback(
                    inputPdfName, config, pagesToProcess, totalPages);
            }
            throw e;
        }

        // Phase 1: Filter all pages and collect filtered contents
        Map<Integer, List<IObject>> filteredContents = filterAllPages(inputPdfName, config, pagesToProcess, totalPages);

        // Phase 2: Triage all pages (or skip if full mode)
        Map<Integer, TriageResult> triageResults;
        if (config.getHybridConfig().isFullMode()) {
            // Full mode: skip triage, route all pages to backend
            LOGGER.log(Level.INFO, "Hybrid mode=full: skipping triage, all pages to backend");
            triageResults = new HashMap<>();
            for (int pageNumber : filteredContents.keySet()) {
                if (shouldProcessPage(pageNumber, pagesToProcess)) {
                    triageResults.put(pageNumber,
                        TriageResult.backend(pageNumber, 1.0, TriageProcessor.TriageSignals.empty()));
                }
            }
        } else {
            // Auto mode: dynamic triage based on page content
            triageResults = TriageProcessor.triageAllPages(
                filteredContents, config.getHybridConfig()
            );
        }

        // Log triage summary
        logTriageSummary(triageResults);

        // Log triage results to JSON file if a triage log is specified
        if (triageLog != null) {
            logTriageToFile(inputPdfName, config.getHybrid(), triageResults, triageLog);
        }

        // Phase 3: Split pages by decision
        Set<Integer> javaPages = filterByDecision(triageResults, TriageDecision.JAVA);
        Set<Integer> backendPages = filterByDecision(triageResults, TriageDecision.BACKEND);

        LOGGER.log(Level.INFO, "Routing: {0} pages to Java, {1} pages to Backend",
            new Object[]{javaPages.size(), backendPages.size()});

        // Phase 4: Process sequentially (Java first, then backend)
        List<List<IObject>> contents = new ArrayList<>();
        for (int i = 0; i < totalPages; i++) {
            contents.add(new ArrayList<>());
        }

        // Process Java path first
        Map<Integer, List<IObject>> javaResults = processJavaPath(
            filteredContents, javaPages, config, totalPages
        );

        // Process backend path (synchronous)
        Map<Integer, List<IObject>> backendResults;
        Set<Integer> backendFailedPages = new HashSet<>();
        // Track SemanticPicture→EnrichedImageChunk swaps so we can rekey
        // ElementMetadata after Phase 6 cross-page processors (HeaderFooter,
        // List, etc.) re-run setIDs and mutate the picture's structure id.
        Map<EnrichedImageChunk, Long> pictureSwapOriginalIds = new IdentityHashMap<>();
        try {
            backendResults = processBackendPath(inputPdfName, backendPages, config, backendFailedPages);
            // Enrich backend results: copy StreamInfos and pictures from the Java-extracted content
            enrichBackendResults(backendResults, filteredContents, config.getHybridConfig(), pictureSwapOriginalIds);
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Backend processing failed: {0}", e.getMessage());
            if (config.getHybridConfig().isFallbackToJava()) {
                LOGGER.log(Level.INFO, "Falling back to Java processing for backend pages");
                backendResults = processJavaPath(filteredContents, backendPages, config, totalPages);
                backendPages = Collections.emptySet();
            } else {
                throw new IOException("Backend processing failed and fallback is disabled", e);
            }
        }

        // Fallback: reprocess backend-failed pages through Java path
        if (!backendFailedPages.isEmpty()) {
            // Log 1-indexed page numbers for human readability
            List<Integer> failedPages1Indexed = backendFailedPages.stream()
                .map(p -> p + 1).sorted().collect(Collectors.toList());
            if (config.getHybridConfig().isFallbackToJava()) {
                LOGGER.log(Level.WARNING, "Backend returned partial_success: {0} page(s) failed (pages {1}), falling back to Java path",
                    new Object[]{backendFailedPages.size(), failedPages1Indexed});
                Map<Integer, List<IObject>> fallbackResults = processJavaPath(
                    filteredContents, backendFailedPages, config, totalPages
                );
                backendResults.putAll(fallbackResults);
            } else {
                LOGGER.log(Level.WARNING, "Backend returned partial_success: {0} page(s) failed (pages {1}), fallback disabled — failing fast",
                    new Object[]{backendFailedPages.size(), failedPages1Indexed});
                failFastIfBackendFailedWithoutFallback(backendFailedPages, config.getHybridConfig());
            }
        }

        // In auto mode a detected grid routes the page to the backend. If it
        // found no table, try the ruled-table parser before accepting flat rows.
        Set<Integer> missedTables = new HashSet<>();
        for (int page : backendPages) {
            TriageProcessor.TriageSignals signals = triageResults.get(page).getSignals();
            List<IObject> result = backendResults.get(page);
            if (signals.hasTableBorder() && signals.getTextChunkCount() > 0
                    && !signals.isLikelyScannedPage() && StaticLayoutContainers.getReplacementCharRatio(page) < 0.3
                    && !backendFailedPages.contains(page) && result != null
                    && result.stream().noneMatch(TableBorder.class::isInstance)) {
                missedTables.add(page);
            }
        }
        if (!missedTables.isEmpty()) {
            javaResults.putAll(processJavaPath(filteredContents, missedTables, config, totalPages, backendResults));
        }

        // Phase 5: Merge results
        mergeResults(contents, javaResults, backendResults, pagesToProcess, totalPages);

        // Phase 6: Post-processing (cross-page operations)
        postProcess(contents, config, pagesToProcess, totalPages);

        // Phase 7: Final metadata rekey. setIDs runs inside HeaderFooterProcessor /
        // ListProcessor / TableBorderProcessor during Phase 6 and may rewrite the
        // structure id of any IObject on the page — including EnrichedImageChunks
        // we just created from SemanticPicture. Without this final pass, an image
        // node downstream of a list (or header/footer container that triggers
        // setIDs) drops ai_score / source label / caption metadata.
        if (!pictureSwapOriginalIds.isEmpty() && lastElementMetadata != null
                && !lastElementMetadata.isEmpty()) {
            Map<Long, Long> oldToFinal = new HashMap<>(pictureSwapOriginalIds.size());
            for (Map.Entry<EnrichedImageChunk, Long> e : pictureSwapOriginalIds.entrySet()) {
                Long oldId = e.getValue();
                Long finalId = e.getKey().getRecognizedStructureId();
                if (oldId != null && finalId != null && !oldId.equals(finalId)) {
                    oldToFinal.put(oldId, finalId);
                }
            }
            if (!oldToFinal.isEmpty()) {
                Map<Long, ElementMetadata> rebuilt = new HashMap<>(lastElementMetadata);
                // Two-phase apply: first detach every (oldId → meta) we plan
                // to move, then re-attach under finalId. This prevents a
                // finalId that coincides with another picture's oldId from
                // clobbering unrelated metadata.
                Map<Long, ElementMetadata> detached = new HashMap<>(oldToFinal.size());
                for (Long oldId : oldToFinal.keySet()) {
                    ElementMetadata meta = rebuilt.remove(oldId);
                    if (meta != null) {
                        detached.put(oldId, meta);
                    }
                }
                for (Map.Entry<Long, Long> e : oldToFinal.entrySet()) {
                    Long oldId = e.getKey();
                    ElementMetadata meta = detached.get(oldId);
                    if (meta == null) continue;
                    Long finalId = e.getValue();
                    if (rebuilt.containsKey(finalId)) {
                        // Another node already owns finalId after setIDs ran.
                        // Re-attaching here would silently overwrite that
                        // node's metadata. Try to restore the detached entry
                        // under its original key — but only if oldId is also
                        // unowned. With HashMap iteration order, an earlier
                        // iteration in this same loop may have migrated some
                        // other picture *into* oldId (its finalId == this
                        // oldId), and rolling back would clobber that
                        // legitimately-migrated entry. Permanent metadata
                        // loss is the lesser evil there: the WARNING flags
                        // it for investigation.
                        if (!rebuilt.containsKey(oldId)) {
                            LOGGER.log(Level.WARNING,
                                "PhaseRekey: finalId {0} already owned in metadata map, keeping picture entry at oldId {1} (alt may not surface in JSON output)",
                                new Object[]{finalId, oldId});
                            rebuilt.put(oldId, meta);
                        } else {
                            LOGGER.log(Level.WARNING,
                                "PhaseRekey: both finalId {0} and oldId {1} already owned in metadata map; dropping picture metadata to preserve migrated entries",
                                new Object[]{finalId, oldId});
                        }
                        continue;
                    }
                    rebuilt.put(finalId, meta);
                }
                lastElementMetadata = Collections.unmodifiableMap(rebuilt);
            }
        }

        return contents;
    }

    /**
     * Runs the full document through the Java path when the hybrid backend health check
     * fails and {@code --hybrid-fallback} is enabled. Mirrors the structure of
     * {@link #processDocument} so the caller still gets a per-page result list, but
     * skips triage and the backend chunk loop entirely.
     */
    private static List<List<IObject>> processAllPagesAsJavaFallback(
            String inputPdfName,
            Config config,
            Set<Integer> pagesToProcess,
            int totalPages) throws IOException {

        Map<Integer, List<IObject>> filteredContents =
            filterAllPages(inputPdfName, config, pagesToProcess, totalPages);

        Set<Integer> allPages = new HashSet<>();
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            if (shouldProcessPage(pageNumber, pagesToProcess)) {
                allPages.add(pageNumber);
            }
        }

        Map<Integer, List<IObject>> javaResults =
            processJavaPath(filteredContents, allPages, config, totalPages);

        List<List<IObject>> contents = new ArrayList<>();
        for (int i = 0; i < totalPages; i++) {
            contents.add(new ArrayList<>());
        }
        mergeResults(contents, javaResults, new HashMap<>(), pagesToProcess, totalPages);
        postProcess(contents, config, pagesToProcess, totalPages);
        return contents;
    }

    private static List<List<IObject>> createEmptyContents(int totalPages) {
        List<List<IObject>> contents = new ArrayList<>(totalPages);
        for (int i = 0; i < totalPages; i++) {
            contents.add(new ArrayList<>());
        }
        return contents;
    }

    /**
     * Fails fast when the backend left pages unprocessed and fallback to Java is disabled.
     * Without this, the CLI would exit 0 with a sparse JSON that drops failed pages,
     * making backend failures invisible to automation.
     *
     * @param backendFailedPages 0-indexed pages that the backend failed to process.
     * @param hybridConfig       Hybrid configuration; consulted for the fallback flag.
     * @throws IOException if {@code backendFailedPages} is non-empty and
     *                     {@code hybridConfig.isFallbackToJava()} returns false. The
     *                     exception message lists the 1-indexed failed page numbers.
     */
    static void failFastIfBackendFailedWithoutFallback(
            Set<Integer> backendFailedPages,
            HybridConfig hybridConfig) throws IOException {
        Objects.requireNonNull(backendFailedPages, "backendFailedPages");
        Objects.requireNonNull(hybridConfig, "hybridConfig");
        if (backendFailedPages.isEmpty() || hybridConfig.isFallbackToJava()) {
            return;
        }
        List<Integer> failedPages1Indexed = backendFailedPages.stream()
            .map(p -> p + 1).sorted().collect(Collectors.toList());
        throw new IOException(String.format(
            "Backend processing failed for %d page(s) with fallback disabled: pages %s",
            backendFailedPages.size(), failedPages1Indexed));
    }

    /**
     * Filters all pages using ContentFilterProcessor.
     */
    private static Map<Integer, List<IObject>> filterAllPages(
            String inputPdfName,
            Config config,
            Set<Integer> pagesToProcess,
            int totalPages) throws IOException {

        Map<Integer, List<IObject>> filteredContents = new HashMap<>();

        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                filteredContents.put(pageNumber, new ArrayList<>());
                continue;
            }

            List<IObject> pageContents = ContentFilterProcessor.getFilteredContents(
                inputPdfName,
                StaticContainers.getDocument().getArtifacts(pageNumber),
                pageNumber,
                config
            );
            filteredContents.put(pageNumber, pageContents);
        }

        return filteredContents;
    }

    /**
     * Filters triage results by decision type.
     */
    private static Set<Integer> filterByDecision(
            Map<Integer, TriageResult> triageResults,
            TriageDecision decision) {

        return triageResults.entrySet().stream()
            .filter(e -> e.getValue().getDecision() == decision)
            .map(Map.Entry::getKey)
            .collect(Collectors.toSet());
    }

    /**
     * Processes pages using the Java processing path.
     */
    private static Map<Integer, List<IObject>> processJavaPath(
            Map<Integer, List<IObject>> filteredContents,
            Set<Integer> pageNumbers,
            Config config,
            int totalPages) {
        return processJavaPath(filteredContents, pageNumbers, config, totalPages, null);
    }

    private static Map<Integer, List<IObject>> processJavaPath(
            Map<Integer, List<IObject>> filteredContents,
            Set<Integer> pageNumbers,
            Config config,
            int totalPages,
            Map<Integer, List<IObject>> retrySources) {

        if (pageNumbers.isEmpty()) {
            return new HashMap<>();
        }

        LOGGER.log(Level.FINE, "Processing {0} pages via Java path", pageNumbers.size());

        // Create a working copy of contents for Java processing
        List<List<IObject>> workingContents = new ArrayList<>();
        for (int i = 0; i < totalPages; i++) {
            if (pageNumbers.contains(i)) {
                workingContents.add(new ArrayList<>(filteredContents.get(i)));
            } else {
                workingContents.add(new ArrayList<>());
            }
        }

        // Apply cluster table processing if enabled
        if (config.isClusterTableMethod()) {
            new ClusterTableProcessor().processTables(workingContents);
        }

        // Process each page through the standard Java pipeline
        // Note: Sequential processing is required because StaticContainers uses ThreadLocal
        for (int pageNumber : pageNumbers) {
            try {
                List<IObject> pageContents = workingContents.get(pageNumber);
                TextDecorationProcessor.processStrikethroughAndUnderlinedText(pageContents, pageNumber, config.isDetectStrikethrough());
                pageContents = TableBorderProcessor.processTableBorders(pageContents, pageNumber);
                pageContents = pageContents.stream()
                    .filter(x -> !(x instanceof LineChunk))
                    .collect(Collectors.toList());
                pageContents = TextLineProcessor.processTextLines(pageContents);
                pageContents = SpecialTableProcessor.detectSpecialTables(pageContents);
                workingContents.set(pageNumber, pageContents);
            } catch (Exception e) {
                LOGGER.log(Level.WARNING, "Error processing page {0}: {1}",
                    new Object[]{pageNumber, e.getMessage()});
            }
        }

        // Reject retries before registering headings or consuming document IDs.
        if (retrySources != null) {
            Set<Integer> accepted = new java.util.LinkedHashSet<>();
            for (int page : pageNumbers) {
                List<IObject> original = retrySources.get(page);
                // Preserve the backend layout if any content lies outside the grid.
                boolean covered = workingContents.get(page).stream()
                    .filter(TableBorder.class::isInstance).map(TableBorder.class::cast)
                    .anyMatch(table -> original.stream().allMatch(item ->
                        item != null && item.getBoundingBox() != null
                            && item.getLeftX() >= table.getLeftX() && item.getRightX() <= table.getRightX()
                            && item.getBottomY() >= table.getBottomY() && item.getTopY() <= table.getTopY()));
                if (covered) {
                    accepted.add(page);
                }
            }
            pageNumbers = accepted;
        }

        // Apply cross-page processing for Java pages only
        applyJavaPagePostProcessing(workingContents, pageNumbers);

        // Extract results
        Map<Integer, List<IObject>> results = new HashMap<>();
        for (int pageNumber : pageNumbers) {
            results.put(pageNumber, workingContents.get(pageNumber));
        }

        return results;
    }

    /**
     * Applies post-processing to Java-processed pages.
     */
    private static void applyJavaPagePostProcessing(List<List<IObject>> contents, Set<Integer> pageNumbers) {
        // Process paragraphs, lists, and headings for each page
        for (int pageNumber : pageNumbers) {
            List<IObject> pageContents = contents.get(pageNumber);
            pageContents = ParagraphProcessor.processParagraphs(pageContents);
            pageContents = ListProcessor.processListsFromTextNodes(pageContents);
            HeadingProcessor.processHeadings(pageContents, false);
            DocumentProcessor.setIDs(pageContents);
            CaptionProcessor.processCaptions(pageContents);
            contents.set(pageNumber, pageContents);
        }
    }

    /**
     * Processes pages using the external backend.
     *
     * @param inputPdfName     The path to the input PDF file.
     * @param pageNumbers      Set of 0-indexed page numbers to process.
     * @param config           The configuration settings.
     * @param backendFailedPages Output parameter: populated with 0-indexed page numbers that
     *                           failed during backend processing (e.g., due to Invalid code point).
     *                           These pages can be retried via the Java processing path.
     * @return Map of page number to IObject list for successfully processed pages.
     * @throws IOException If an error occurs during processing.
     */
    private static Map<Integer, List<IObject>> processBackendPath(
            String inputPdfName,
            Set<Integer> pageNumbers,
            Config config,
            Set<Integer> backendFailedPages) throws IOException {

        if (pageNumbers.isEmpty()) {
            return new HashMap<>();
        }

        LOGGER.log(Level.INFO, "Processing {0} pages via {1} backend",
            new Object[]{pageNumbers.size(), config.getHybrid()});

        // Get or create cached client
        HybridClient client = getClient(config);

        // Best-effort: snapshot backend health (hardware, models, version)
        // so downstream tooling can interpret server timings against the
        // environment that produced them. Narrow catch to Exception so
        // JVM-fatal errors (OutOfMemoryError etc.) still propagate.
        try {
            lastHybridHealth = client.fetchHealth();
        } catch (Exception e) {
            lastHybridHealth = null;
            LOGGER.log(Level.FINE, "fetchHealth failed");
        }

        // Read PDF bytes
        byte[] pdfBytes = Files.readAllBytes(Path.of(inputPdfName));

        // Determine required output formats based on config
        Set<OutputFormat> outputFormats = determineOutputFormats(config);

        // Get page heights for coordinate transformation
        Map<Integer, Double> pageHeights = getPageHeights(pageNumbers);

        HybridSchemaTransformer transformer = createTransformer(config);
        Map<Integer, List<IObject>> results = new HashMap<>();

        // Split backend pages into chunks to prevent hang on large documents (#352).
        // Pages are sorted so that page_ranges sent to the server are contiguous.
        List<Integer> sortedPages = new ArrayList<>(new TreeSet<>(pageNumbers));
        int chunkSize = effectiveChunkSize(sortedPages.size(), config.getHybridConfig().getChunkSize());

        for (int chunkStart = 0; chunkStart < sortedPages.size(); chunkStart += chunkSize) {
            int chunkEnd = Math.min(chunkStart + chunkSize, sortedPages.size());
            List<Integer> chunkPages = sortedPages.subList(chunkStart, chunkEnd);

            // Convert 0-indexed page numbers to 1-indexed for the server API
            Set<Integer> chunkPages1Indexed = new HashSet<>();
            for (int page0 : chunkPages) {
                chunkPages1Indexed.add(page0 + 1);
            }

            if (sortedPages.size() > chunkSize) {
                LOGGER.log(Level.INFO, "Sending pages {0}-{1} of {2} backend pages",
                    new Object[]{chunkPages.get(0) + 1, chunkPages.get(chunkPages.size() - 1) + 1,
                                 sortedPages.size()});
            }

            try {
                HybridRequest request = HybridRequest.forPages(pdfBytes, chunkPages1Indexed, outputFormats);
                long convertStartNs = System.nanoTime();
                HybridResponse response;
                try {
                    response = client.convert(request);
                } finally {
                    // Accumulate client wall-clock for this convert call whether
                    // it succeeded, failed with IOException, or otherwise unwound
                    // — the user waited that long regardless of outcome, and
                    // that's what this metric exists to measure (SLA / throughput).
                    // nanoTime() is monotonic; safe against wall-clock jumps
                    // (NTP / DST / manual changes).
                    long convertElapsedMs = TimeUnit.NANOSECONDS.toMillis(
                        System.nanoTime() - convertStartNs);
                    lastHybridClientMs = (lastHybridClientMs == null ? 0L : lastHybridClientMs)
                        + convertElapsedMs;
                }

                // Capture hybrid server pipeline timings (last chunk wins for now;
                // in single-chunk documents this is exact)
                if (response.getTimings() != null) {
                    lastHybridTimings = response.getTimings();
                }
                if (response.getJson() != null) {
                    lastHybridRawJson = response.getJson();
                }

                // Collect failed pages (convert from 1-indexed to 0-indexed)
                if (response.hasFailedPages()) {
                    for (int failedPage1Indexed : response.getFailedPages()) {
                        int failedPage0Indexed = failedPage1Indexed - 1;
                        if (pageNumbers.contains(failedPage0Indexed)) {
                            backendFailedPages.add(failedPage0Indexed);
                        }
                    }
                }

                // Build page heights subset for this chunk (1-indexed keys, matching getPageHeights)
                Map<Integer, Double> chunkPageHeights = new HashMap<>();
                for (int page1 : chunkPages1Indexed) {
                    Double height = pageHeights.get(page1);
                    if (height != null) {
                        chunkPageHeights.put(page1, height);
                    }
                }

                // Transform response to IObjects.
                // Contract: transform() returns a list indexed by absolute page number (pageNo - 1).
                // For chunk pages 51-100, the list has 100 entries with content at indices 50-99.
                // This matches page0 values used below for extraction.
                List<List<IObject>> transformedContents = transformer.transform(response, chunkPageHeights);

                // Extract results for this chunk's pages (excluding failed pages)
                for (int page0 : chunkPages) {
                    if (backendFailedPages.contains(page0)) {
                        continue; // Skip failed pages — they will be retried via Java path
                    }
                    if (page0 < transformedContents.size()) {
                        List<IObject> pageContents = transformedContents.get(page0);
                        TextProcessor.replaceUndefinedCharacters(pageContents, config.getReplaceInvalidChars());
                        // Capture transformer-assigned IDs before setIDs rewrites them
                        // so ElementMetadata keyed by the original ID can be migrated
                        // to the renumbered structure ID.
                        List<Long> oldIds = new ArrayList<>(pageContents.size());
                        for (IObject obj : pageContents) {
                            oldIds.add(obj.getRecognizedStructureId());
                        }
                        DocumentProcessor.setIDs(pageContents, true);
                        rekeyMetadata(transformer, oldIds, pageContents);
                        results.put(page0, pageContents);
                    } else {
                        results.put(page0, new ArrayList<>());
                    }
                }
            } catch (IOException e) {
                // Isolate chunk failures — mark pages as failed so they can be retried
                // via the Java path, and continue processing remaining chunks.
                LOGGER.log(Level.WARNING, "Backend chunk failed (pages {0}-{1}): {2}",
                    new Object[]{chunkPages.get(0) + 1, chunkPages.get(chunkPages.size() - 1) + 1,
                                 e.getMessage()});
                for (int page0 : chunkPages) {
                    backendFailedPages.add(page0);
                }
            }
        }

        // Capture element metadata and OCR words from the transformer
        lastElementMetadata = transformer.getElementMetadata();

        // Note: Client is cached and reused across documents.
        // HybridClientFactory.shutdown() should be called at CLI exit.

        return results;
    }

    /**
     * Gets or creates a hybrid client based on configuration.
     *
     * <p>Uses HybridClientFactory to cache and reuse clients across documents.
     */
    private static HybridClient getClient(Config config) {
        return HybridClientFactory.getOrCreate(config.getHybrid(), config.getHybridConfig());
    }

    /**
     * Migrate ElementMetadata entries from transformer-assigned IDs onto the
     * structure IDs that {@code setIDs} just renumbered each IObject with.
     * Without this, the metadata map keeps pointing at the throwaway IDs the
     * transformer minted and downstream metadata lookups all miss.
     */
    private static void rekeyMetadata(HybridSchemaTransformer transformer,
                                       List<Long> oldIds, List<IObject> pageContents) {
        Map<Long, Long> oldToNew = new java.util.HashMap<>(pageContents.size());
        for (int i = 0; i < pageContents.size(); i++) {
            Long oldId = oldIds.get(i);
            Long newId = pageContents.get(i).getRecognizedStructureId();
            if (oldId == null || newId == null || oldId.equals(newId)) continue;
            oldToNew.put(oldId, newId);
        }
        if (!oldToNew.isEmpty()) {
            transformer.rekeyMetadata(oldToNew);
        }
    }

    /**
     * Creates a schema transformer based on configuration.
     */
    private static HybridSchemaTransformer createTransformer(Config config) {
        String hybrid = config.getHybrid();

        if (Config.HYBRID_DOCLING_FAST.equals(hybrid)) {
            return new DoclingSchemaTransformer();
        }

        throw new IllegalArgumentException("Unsupported hybrid backend: " + hybrid);
    }

    /**
     * Gets page heights for coordinate transformation.
     */
    private static Map<Integer, Double> getPageHeights(Set<Integer> pageNumbers) {
        Map<Integer, Double> pageHeights = new HashMap<>();

        for (int pageNumber : pageNumbers) {
            BoundingBox pageBbox = DocumentProcessor.getPageBoundingBox(pageNumber);
            if (pageBbox != null) {
                pageHeights.put(pageNumber + 1, pageBbox.getHeight()); // 1-indexed for transformer
            }
        }

        return pageHeights;
    }

    /**
     * Merges Java and backend results into the final contents list.
     */
    /**
     * Enriches backend results with StreamInfo data from Java-extracted content.
     *
     * <p>Backend-generated IObjects (from docling) lack StreamInfo, which ties an element to the
     * operators that draw it on the page. This method:
     * <ol>
     *   <li>Replaces SemanticPicture with EnrichedImageChunk (copies StreamInfo + description)</li>
     *   <li>Copies StreamInfo from Java TextChunks to backend TextChunks by bbox overlap</li>
     * </ol>
     *
     * @param backendResults the backend's elements per page; enriched in place
     * @param filteredContents the natively extracted content per page, which carries the StreamInfos
     * @param hybridConfig the hybrid settings
     * @param pictureSwapOriginalIds filled with the original id of each picture that is swapped
     */
    private static void enrichBackendResults(
            Map<Integer, List<IObject>> backendResults,
            Map<Integer, List<IObject>> filteredContents,
            HybridConfig hybridConfig,
            Map<EnrichedImageChunk, Long> pictureSwapOriginalIds) {
        for (Map.Entry<Integer, List<IObject>> entry : backendResults.entrySet()) {
            int pageNumber = entry.getKey();
            List<IObject> backendPage = entry.getValue();

            List<IObject> javaPage = filteredContents.getOrDefault(pageNumber, List.of());

            // Collect Java-extracted ImageChunks and TextChunks for matching
            List<ImageChunk> javaImageChunks = new ArrayList<>();
            List<TextChunk> javaTextChunks = new ArrayList<>();
            collectJavaChunks(javaPage, javaImageChunks, javaTextChunks);

            // Replace SemanticPicture entries with matched EnrichedImageChunk
            if (!javaImageChunks.isEmpty()) {
                List<IObject> enriched = new ArrayList<>(backendPage.size());
                for (IObject obj : backendPage) {
                    if (obj instanceof SemanticPicture) {
                        SemanticPicture picture = (SemanticPicture) obj;
                        ImageChunk matched = findMatchingImageChunk(picture, javaImageChunks);
                        if (matched != null) {
                            // Author-authored /Alt wins over AI caption. If the
                            // matched chunk is already an EnrichedImageChunk with
                            // AltSource.ORIGINAL (TaggedDocumentProcessor extracts
                            // the source PDF's /Alt that way), preserve it; the
                            // backend caption is discarded because a human-authored
                            // /Alt is more trustworthy than any AI description.
                            String alt;
                            EnrichedImageChunk.AltSource altSource;
                            if (matched instanceof EnrichedImageChunk
                                    && ((EnrichedImageChunk) matched).getAltSource()
                                        == EnrichedImageChunk.AltSource.ORIGINAL
                                    && ((EnrichedImageChunk) matched).hasDescription()) {
                                alt = ((EnrichedImageChunk) matched).getDescription();
                                altSource = EnrichedImageChunk.AltSource.ORIGINAL;
                                // Author /Alt wins; AI caption is intentionally
                                // discarded here. Logged so a future regression
                                // (e.g. whitespace-only original /Alt that
                                // passes hasDescription) is visible during
                                // hybrid-pipeline debugging.
                                if (picture.getDescription() != null
                                        && !picture.getDescription().isEmpty()) {
                                    LOGGER.log(Level.FINE,
                                        "Page {0}: kept original /Alt over AI caption (orig len={1}, ai len={2})",
                                        new Object[]{pageNumber, alt.length(), picture.getDescription().length()});
                                }
                            } else {
                                alt = picture.getDescription();
                                altSource = EnrichedImageChunk.AltSource.AI_GENERATED;
                            }
                            EnrichedImageChunk replacement = new EnrichedImageChunk(
                                matched, alt, altSource);
                            // Preserve the SemanticPicture's structure id so that
                            // ElementMetadata keyed by it (ai_score, source label,
                            // caption) survives the SemanticPicture → EnrichedImageChunk
                            // swap. Without this, downstream metadata lookups miss
                            // and the JSON output drops every picture-level metadata
                            // field except `alt`.
                            Long originalId = picture.getRecognizedStructureId();
                            replacement.setRecognizedStructureId(originalId);
                            if (originalId != null) {
                                pictureSwapOriginalIds.put(replacement, originalId);
                            }
                            enriched.add(replacement);
                        } else {
                            // No Java ImageChunk overlapped this backend Figure.
                            // We preserve the SemanticPicture rather than dropping
                            // it: dropping silently discards the backend's caption
                            // and the corresponding ai-raw FIGURE evidence, and
                            // the page would no longer mention a region the
                            // backend definitively classified as a figure.
                            LOGGER.fine(() -> "Page " + pageNumber + ": kept SemanticPicture without StreamInfo (no matching Java ImageChunk) at bbox ["
                                + String.format("%.1f,%.1f,%.1f,%.1f", picture.getLeftX(), picture.getBottomY(), picture.getRightX(), picture.getTopY()) + "]");
                            enriched.add(picture);
                        }
                    } else {
                        enriched.add(obj);
                    }
                }
                backendPage = enriched;
                entry.setValue(enriched);
            }

            // Replace backend TextChunks with Java TextChunks that carry StreamInfo,
            // and copy StreamInfos to SemanticFormula objects
            Set<Integer> usedJavaIndices = enrichTextStreamInfos(backendPage, javaTextChunks);
            if (!javaTextChunks.isEmpty()) {
                enrichFormulaStreamInfos(backendPage, javaTextChunks);
                List<IObject> missed = paragraphsOfTextTheBackendMissed(backendPage, javaTextChunks, usedJavaIndices);
                if (!missed.isEmpty()) {
                    backendPage = new ArrayList<>(backendPage);
                    backendPage.addAll(missed);
                    entry.setValue(backendPage);
                }
            }

            final int pg = pageNumber;
            final int javaTotal = javaTextChunks.size();
            LOGGER.fine(() -> "Page " + pg + ": enrichment complete — "
                + javaTotal + " Java TextChunks available");
        }
    }

    /** How far, in points, a chunk's centre may lie outside a node's box and still count as under it. */
    private static final double TEXT_MATCH_TOLERANCE = 5.0;

    /**
     * Where the page draws a chunk's text. A table cell's chunk keeps the cell's even-split box, so
     * the backend's box for the text itself is used instead.
     *
     * @param chunk a chunk of backend text
     * @return the box the backend gave a table cell's text, else the chunk's own box
     */
    private static BoundingBox drawnBox(IObject chunk) {
        return chunk instanceof TableCellTextChunk
            ? ((TableCellTextChunk) chunk).getTextBox() : chunk.getBoundingBox();
    }

    /**
     * Collects ImageChunks and TextChunks from Java-filtered page contents.
     */
    private static void collectJavaChunks(List<IObject> javaPage,
                                           List<ImageChunk> imageChunks,
                                           List<TextChunk> textChunks) {
        for (IObject obj : javaPage) {
            if (obj instanceof ImageChunk) {
                imageChunks.add((ImageChunk) obj);
            } else if (obj instanceof TextChunk) {
                // Raw TextChunk from ContentFilterProcessor (pre-paragraph processing)
                textChunks.add((TextChunk) obj);
            } else if (obj instanceof SemanticTextNode) {
                // TextChunks wrapped in SemanticTextNode (post-paragraph processing)
                SemanticTextNode textNode = (SemanticTextNode) obj;
                for (TextColumn col : textNode.getColumns()) {
                    for (TextLine line : col.getLines()) {
                        textChunks.addAll(line.getTextChunks());
                    }
                }
            }
        }
    }

    /**
     * Replaces backend TextChunks with Java TextChunks that have StreamInfo.
     *
     * <p>Backend-generated TextChunks lack StreamInfo, the link to the operators that draw them.
     * Each Java TextChunk goes to the one backend text node (or list line) whose box
     * holds it, and each node swaps its backend TextChunk for the Java ones it got.
     * This preserves the backend's structural decisions (heading/paragraph/reading order)
     * while using the Java TextChunks that carry StreamInfo.
     *
     * <p>All chunks are assigned before any node changes. Taking the chunks node by
     * node, each node with a 5pt margin, gave a word to the first node that reached
     * it: a table cell took the number of the cell next to it, and a heading took the
     * first line of the paragraph below (#722).
     */
    private static Set<Integer> enrichTextStreamInfos(List<IObject> backendPage, List<TextChunk> javaTextChunks) {
        List<TextTarget> targets = new ArrayList<>();
        collectTextTargets(backendPage, null, targets);

        Set<Integer> usedJavaIndices = new HashSet<>();
        Map<Object, List<TextChunk>> chunksOfOwner = new IdentityHashMap<>();
        for (int i = 0; i < javaTextChunks.size(); i++) {
            TextChunk javaChunk = javaTextChunks.get(i);
            if (javaChunk.getStreamInfos().isEmpty()) continue;
            TextTarget target = targetOf(javaChunk, targets);
            if (target != null) {
                chunksOfOwner.computeIfAbsent(target.owner, k -> new ArrayList<>()).add(javaChunk);
                usedJavaIndices.add(i);
            }
        }

        enrichTextStreamInfosRecursive(backendPage, javaTextChunks, chunksOfOwner);
        return usedJavaIndices;
    }

    /**
     * A backend text node or list line that takes Java TextChunks, with its box as the
     * backend gave it. The box is a copy: the node's own box changes with its chunks.
     */
    private static final class TextTarget {
        final Object owner;
        final BoundingBox box;
        /** For a text in a table cell, the slot of the cell in the grid of the table; else null. */
        final BoundingBox slot;

        TextTarget(Object owner, BoundingBox box, BoundingBox slot) {
            this.owner = owner;
            this.box = new BoundingBox(box);
            this.slot = slot;
        }
    }

    /**
     * Collects the text nodes and list lines that take Java TextChunks, in reading
     * order. Handles TableBorder cells, PDFList items, and their nested contents.
     */
    private static void collectTextTargets(List<IObject> objects, BoundingBox slot, List<TextTarget> targets) {
        for (IObject obj : objects) {
            if (obj instanceof SemanticFormula) {
                continue;
            }
            if (obj instanceof SemanticTextNode) {
                targets.add(new TextTarget(obj, boxOfBackendText((SemanticTextNode) obj), slot));
            } else if (obj instanceof TableBorder) {
                TableBorder tableBorder = (TableBorder) obj;
                for (int rowNumber = 0; rowNumber < tableBorder.getNumberOfRows(); rowNumber++) {
                    TableBorderRow row = tableBorder.getRow(rowNumber);
                    for (int colNumber = 0; colNumber < tableBorder.getNumberOfColumns(); colNumber++) {
                        TableBorderCell cell = row.getCell(colNumber);
                        if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                            collectTextTargets(cell.getContents(), cell.getBoundingBox(), targets);
                        }
                    }
                }
            } else if (obj instanceof PDFList) {
                for (ListItem item : ((PDFList) obj).getListItems()) {
                    for (TextLine line : item.getLines()) {
                        if (lacksStreamInfo(line)) {
                            targets.add(new TextTarget(line, line.getBoundingBox(), slot));
                        }
                    }
                    collectTextTargets(item.getContents(), slot, targets);
                }
            }
        }
    }

    /**
     * The box a backend text node takes words by. The text of a table cell keeps the
     * slot of the cell in the even grid as its own box, and the slot is not where the
     * cell is when the columns have different widths: the box the backend gave the
     * text ({@link #drawnBox}) is. Any other node takes words by its own box.
     */
    private static BoundingBox boxOfBackendText(SemanticTextNode node) {
        for (TextColumn column : node.getColumns()) {
            for (TextLine line : column.getLines()) {
                for (TextChunk chunk : line.getTextChunks()) {
                    if (chunk instanceof TableCellTextChunk) {
                        return drawnBox(chunk);
                    }
                }
            }
        }
        return node.getBoundingBox();
    }

    /**
     * Finds the node a Java TextChunk belongs to, or null.
     *
     * <ol>
     *   <li>The node whose box holds the centre of the chunk. If several do, the one
     *       that covers most of the chunk, then the first.</li>
     *   <li>Else the nearest node whose box is within 5pt of the centre: a backend box
     *       can be tighter than the glyphs.</li>
     *   <li>Else the text of the table cell whose slot in the even grid is nearest
     *       within 5pt, which is how every word was matched before: the backend put
     *       the word in the box of no cell, and in no node.</li>
     * </ol>
     */
    private static TextTarget targetOf(TextChunk chunk, List<TextTarget> targets) {
        double cx = chunk.getCenterX();
        double cy = chunk.getCenterY();

        TextTarget best = null;
        double bestShare = -1;
        for (TextTarget target : targets) {
            if (holds(target.box, cx, cy, 0)) {
                double share = sharedArea(target.box, chunk.getBoundingBox());
                if (share > bestShare) {
                    best = target;
                    bestShare = share;
                }
            }
        }
        if (best != null) {
            return best;
        }

        double bestDistance = Double.MAX_VALUE;
        for (TextTarget target : targets) {
            if (holds(target.box, cx, cy, TEXT_MATCH_TOLERANCE)) {
                double distance = distance(target.box, cx, cy);
                if (distance < bestDistance) {
                    best = target;
                    bestDistance = distance;
                }
            }
        }
        if (best != null) {
            return best;
        }

        for (TextTarget target : targets) {
            if (target.slot != null && holds(target.slot, cx, cy, TEXT_MATCH_TOLERANCE)) {
                double distance = distance(target.slot, cx, cy);
                if (distance < bestDistance) {
                    best = target;
                    bestDistance = distance;
                }
            }
        }
        return best;
    }

    private static boolean holds(BoundingBox box, double x, double y, double tol) {
        return x >= box.getLeftX() - tol && x <= box.getRightX() + tol
            && y >= box.getBottomY() - tol && y <= box.getTopY() + tol;
    }

    private static double sharedArea(BoundingBox a, BoundingBox b) {
        double width = Math.min(a.getRightX(), b.getRightX()) - Math.max(a.getLeftX(), b.getLeftX());
        double height = Math.min(a.getTopY(), b.getTopY()) - Math.max(a.getBottomY(), b.getBottomY());
        return Math.max(0, width) * Math.max(0, height);
    }

    /** The distance from a point to a box; 0 inside the box. */
    private static double distance(BoundingBox box, double x, double y) {
        double dx = Math.max(Math.max(box.getLeftX() - x, x - box.getRightX()), 0);
        double dy = Math.max(Math.max(box.getBottomY() - y, y - box.getTopY()), 0);
        return Math.hypot(dx, dy);
    }

    /**
     * Builds paragraphs from the stream text the backend returned no element for.
     *
     * <p>A backend can miss text the content stream holds. Docling under --force-ocr, with
     * an OCR engine that cannot read Hangul, returned no item for Korean paragraphs. Their
     * chunks matched nothing and were left out of the page. Text inside an element
     * the backend did return (a picture, a table, a page header) stays as it is: the backend
     * said what that area holds.
     */
    private static List<IObject> paragraphsOfTextTheBackendMissed(
            List<IObject> backendPage, List<TextChunk> javaTextChunks, Set<Integer> usedJavaIndices) {
        List<IObject> missed = new ArrayList<>();
        for (int i = 0; i < javaTextChunks.size(); i++) {
            TextChunk chunk = javaTextChunks.get(i);
            if (!usedJavaIndices.contains(i) && !chunk.getStreamInfos().isEmpty()
                    && !insideAnyElement(chunk, backendPage)) {
                missed.add(chunk);
            }
        }
        if (missed.isEmpty()) {
            return missed;
        }
        return ParagraphProcessor.processParagraphs(TextLineProcessor.processTextLines(missed));
    }

    private static boolean insideAnyElement(TextChunk chunk, List<IObject> backendPage) {
        double tol = 5.0;
        double cx = chunk.getCenterX();
        double cy = chunk.getCenterY();
        for (IObject element : backendPage) {
            if (cx >= element.getLeftX() - tol && cx <= element.getRightX() + tol
                    && cy >= element.getBottomY() - tol && cy <= element.getTopY() + tol) {
                return true;
            }
        }
        return false;
    }

    /**
     * Recursively walks the IObject tree and replaces TextChunks in SemanticTextNodes
     * with the Java TextChunks assigned to them. Handles TableBorder cells, PDFList items,
     * and any other container that holds nested IObjects.
     */
    private static void enrichTextStreamInfosRecursive(
            List<IObject> objects, List<TextChunk> javaTextChunks, Map<Object, List<TextChunk>> chunksOfOwner) {

        for (IObject obj : objects) {
            if (obj instanceof SemanticFormula) {
                // Formula inside table/list — enrich StreamInfos by bbox overlap
                enrichSingleFormula((SemanticFormula) obj, javaTextChunks);
            } else if (obj instanceof SemanticTextNode) {
                enrichSingleTextNode((SemanticTextNode) obj, chunksOfOwner.getOrDefault(obj, List.of()));
            } else if (obj instanceof TableBorder) {
                TableBorder table = (TableBorder) obj;
                for (int rowNumber = 0; rowNumber < table.getNumberOfRows(); rowNumber++) {
                    TableBorderRow row = table.getRow(rowNumber);
                    for (int colNumber = 0; colNumber < table.getNumberOfColumns(); colNumber++) {
                        TableBorderCell cell = row.getCell(colNumber);
                        if (cell.getRowNumber() == rowNumber && cell.getColNumber() == colNumber) {
                            enrichTextStreamInfosRecursive(cell.getContents(), javaTextChunks, chunksOfOwner);
                        }
                    }
                }
            } else if (obj instanceof PDFList) {
                PDFList list = (PDFList) obj;
                for (ListItem item : list.getListItems()) {
                    // Enrich ListItem's own text lines
                    for (TextLine line : item.getLines()) {
                        replaceLineChunksWithJava(line, chunksOfOwner.getOrDefault(line, List.of()));
                    }
                    // Enrich nested contents (images, paragraphs, sub-lists)
                    enrichTextStreamInfosRecursive(item.getContents(), javaTextChunks, chunksOfOwner);
                }
            }
        }
    }

    /**
     * Replaces a single SemanticTextNode's TextChunks with the Java TextChunks
     * assigned to it, and records the text source in
     * ElementMetadata: "stream" when chunks matched, "ocr-fallback" when nothing on the page matched.
     */
    private static void enrichSingleTextNode(SemanticTextNode textNode, List<TextChunk> matched) {

        if (matched.isEmpty()) {
            LOGGER.fine(() -> "enrichSingleTextNode: no Java TextChunk matched for backend node at bbox ["
                + String.format("%.1f,%.1f,%.1f,%.1f", textNode.getLeftX(), textNode.getBottomY(),
                    textNode.getRightX(), textNode.getTopY()) + "]");
            recordTextSource(textNode, "ocr-fallback", null);
            return;
        }

        recordTextSource(textNode, "stream", null);

        // Replace the backend's text with the Java TextChunks that carry StreamInfo
        textNode.getColumns().clear();
        TextColumn newCol = new TextColumn();
        for (TextChunk tc : matched) {
            newCol.add(new TextLine(tc));
        }
        textNode.getColumns().add(newCol);
    }

    /**
     * Records the text source decision in ElementMetadata for a SemanticTextNode.
     *
     * @param textNode   the text node whose metadata to update
     * @param source     "stream" or "ocr-fallback"
     * @param similarity the stream-OCR similarity score, or null if not applicable
     */
    private static void recordTextSource(SemanticTextNode textNode, String source, Double similarity) {
        if (lastElementMetadata == null || textNode.getRecognizedStructureId() == null) return;
        ElementMetadata meta = lastElementMetadata.get(textNode.getRecognizedStructureId());
        if (meta == null) return;
        meta.setTextSource(source);
        if (similarity != null) {
            meta.setStreamOcrSimilarity(similarity);
        }
    }

    /**
     * Swaps a list line's backend chunks for the Java chunks assigned to it.
     *
     * <p>Two things were wrong with matching each backend chunk to one Java chunk
     * by centre proximity. A backend chunk is a whole OCR line while a Java chunk
     * is often a single word, so their centres sit far apart even when the word
     * lies inside the line -- measured 5-12pt on 01030000000115, where the chunk
     * "1. When changing objectives..." had "scanning" as its nearest Java chunk.
     * Every match failed, and the chunk kept no StreamInfo.
     *
     * <p>Copying StreamInfos onto the backend chunk is not enough either: a Java
     * chunk also carries the per-symbol coordinates, which a backend chunk lacks.
     *
     * <p>So replace the line's chunks with the matched Java chunks, exactly as
     * {@link #enrichSingleTextNode} already does for paragraphs. That asymmetry
     * between paragraphs and lists was the defect.
     */
    private static void replaceLineChunksWithJava(TextLine line, List<TextChunk> matched) {
        if (matched.isEmpty()) {
            LOGGER.fine(() -> "replaceLineChunksWithJava: no Java TextChunk inside list line");
            return;
        }
        line.getTextChunks().clear();
        line.getTextChunks().addAll(matched);
    }

    /** Whether a list line has a chunk without stream provenance, so has something to recover. */
    private static boolean lacksStreamInfo(TextLine line) {
        for (TextChunk c : line.getTextChunks()) {
            if (c.getStreamInfos().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Copies StreamInfos from Java TextChunks to SemanticFormula objects by bbox overlap.
     *
     * <p>SemanticFormula (from backend) has no StreamInfo. We find all Java TextChunks
     * whose centers fall within the formula's bbox and copy their StreamInfos directly
     * to the formula's StreamInfo list (inherited from BaseObject).
     */
    private static void enrichFormulaStreamInfos(List<IObject> backendPage, List<TextChunk> javaTextChunks) {
        for (IObject obj : backendPage) {
            if (obj instanceof SemanticFormula) {
                enrichSingleFormula((SemanticFormula) obj, javaTextChunks);
            }
        }
    }

    /**
     * Copies StreamInfos from Java TextChunks to a SemanticFormula by bbox overlap.
     * Allows reuse of Java chunks since formula content often IS the text content.
     */
    private static void enrichSingleFormula(SemanticFormula formula, List<TextChunk> javaTextChunks) {
        if (!formula.getStreamInfos().isEmpty()) return;

        double fLeft = formula.getLeftX();
        double fRight = formula.getRightX();
        double fBottom = formula.getBottomY();
        double fTop = formula.getTopY();
        double tol = 5.0;

        for (TextChunk javaChunk : javaTextChunks) {
            if (javaChunk.getStreamInfos().isEmpty()) continue;
            double jCx = javaChunk.getCenterX();
            double jCy = javaChunk.getCenterY();

            if (jCx >= fLeft - tol && jCx <= fRight + tol && jCy >= fBottom - tol && jCy <= fTop + tol) {
                formula.getStreamInfos().addAll(javaChunk.getStreamInfos());
            }
        }
    }

    /**
     * Finds the ImageChunk whose center point lies within the SemanticPicture's bounding box.
     * Returns null if no candidate's center is contained (with 1pt tolerance).
     */
    private static ImageChunk findMatchingImageChunk(SemanticPicture picture, List<ImageChunk> candidates) {
        double picLeft = picture.getLeftX();
        double picRight = picture.getRightX();
        double picBottom = picture.getBottomY();
        double picTop = picture.getTopY();

        ImageChunk best = null;
        double bestDist = Double.MAX_VALUE;

        for (ImageChunk chunk : candidates) {
            double cx = chunk.getCenterX();
            double cy = chunk.getCenterY();
            // Center-point containment (with 1pt tolerance)
            if (cx >= picLeft - 1 && cx <= picRight + 1 && cy >= picBottom - 1 && cy <= picTop + 1) {
                double dist = Math.hypot(cx - picture.getCenterX(), cy - picture.getCenterY());
                if (dist < bestDist) {
                    bestDist = dist;
                    best = chunk;
                }
            }
        }
        return best;
    }

    private static void mergeResults(
            List<List<IObject>> contents,
            Map<Integer, List<IObject>> javaResults,
            Map<Integer, List<IObject>> backendResults,
            Set<Integer> pagesToProcess,
            int totalPages) {

        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            if (!shouldProcessPage(pageNumber, pagesToProcess)) {
                continue;
            }

            List<IObject> pageContents;
            if (javaResults.containsKey(pageNumber)) {
                pageContents = javaResults.get(pageNumber);
            } else if (backendResults.containsKey(pageNumber)) {
                pageContents = backendResults.get(pageNumber);
            } else {
                pageContents = new ArrayList<>();
            }

            contents.set(pageNumber, pageContents);
        }
    }

    /**
     * Applies post-processing operations that span multiple pages.
     */
    private static void postProcess(
            List<List<IObject>> contents,
            Config config,
            Set<Integer> pagesToProcess,
            int totalPages) {

        // Cross-page operations
        HeaderFooterProcessor.processHeadersAndFooters(contents, false);
        for (int pageNumber = 0; pageNumber < totalPages; pageNumber++) {
            contents.set(pageNumber, ListProcessor.processListsFromTextNodes(contents.get(pageNumber)));
        }
        ListProcessor.checkNeighborLists(contents);
        TableBorderProcessor.checkNeighborTables(contents);
        HeadingProcessor.detectHeadingsLevels();
        LevelProcessor.detectLevels(contents);
    }

    /**
     * Checks if a page should be processed.
     */
    private static boolean shouldProcessPage(int pageNumber, Set<Integer> pagesToProcess) {
        return pagesToProcess == null || pagesToProcess.contains(pageNumber);
    }

    /**
     * Determines the output formats to request from the hybrid backend.
     *
     * <p>Only JSON is requested. Markdown and HTML are generated by Java processors
     * from the IObject structure, which allows consistent application of:
     * <ul>
     *   <li>Reading order algorithms (XYCutPlusPlusSorter)</li>
     *   <li>Page separators and other formatting options</li>
     * </ul>
     *
     * @param config The configuration settings (unused, kept for API compatibility).
     * @return Set containing only JSON format.
     */
    private static Set<OutputFormat> determineOutputFormats(Config config) {
        return EnumSet.of(OutputFormat.JSON);
    }

    /**
     * Logs a summary of triage decisions.
     */
    private static void logTriageSummary(Map<Integer, TriageResult> triageResults) {
        long javaCount = triageResults.values().stream()
            .filter(r -> r.getDecision() == TriageDecision.JAVA)
            .count();
        long backendCount = triageResults.values().stream()
            .filter(r -> r.getDecision() == TriageDecision.BACKEND)
            .count();

        LOGGER.log(Level.INFO, "Triage summary: JAVA={0}, BACKEND={1}", new Object[]{javaCount, backendCount});

        // Log individual decisions at FINE level
        for (Map.Entry<Integer, TriageResult> entry : triageResults.entrySet()) {
            TriageResult result = entry.getValue();
            LOGGER.log(Level.FINE, "Page {0}: {1} (confidence={2})",
                new Object[]{entry.getKey(), result.getDecision(), result.getConfidence()});
        }
    }

    /**
     * Logs triage results to a JSON file for benchmark evaluation.
     *
     * @param inputPdfName   The path to the input PDF file.
     * @param hybridBackend  The hybrid backend used.
     * @param triageResults  Map of page number to triage result.
     * @param triageLog      The path of the triage log.
     */
    private static void logTriageToFile(
            String inputPdfName,
            String hybridBackend,
            Map<Integer, TriageResult> triageResults,
            Path triageLog) {

        try {
            String documentName = Path.of(inputPdfName).getFileName().toString();
            TriageLogger triageLogger = new TriageLogger();
            triageLogger.writeToFile(triageLog, documentName, hybridBackend, triageResults);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Failed to write triage log: {0}", e.getMessage());
        }
    }
}
