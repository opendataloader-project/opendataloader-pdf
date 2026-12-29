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

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Factory for creating and managing hybrid client instances.
 *
 * <p>This factory provides a central point for instantiating HybridClient
 * implementations based on the specified backend type. Clients are cached
 * and reused to avoid creating multiple thread pools per document.
 *
 * <p>Supported backends:
 * <ul>
 *   <li>{@code docling-fast} - Optimized docling SDK server</li>
 * </ul>
 *
 *
 * @see HybridClient
 * @see HybridConfig
 */
public class HybridClientFactory {

    /** Backend type constant for Docling Fast Server. */
    public static final String BACKEND_DOCLING_FAST = "docling-fast";

    /** Cache of created clients, keyed by backend type. */
    private static final Map<String, HybridClient> CLIENT_CACHE = new ConcurrentHashMap<>();

    private HybridClientFactory() {
        // Private constructor to prevent instantiation
    }

    /**
     * Gets or creates a hybrid client for the specified backend.
     *
     * <p>Clients are cached and reused across multiple documents to avoid
     * creating new thread pools for each document. Call {@link #shutdown()}
     * when processing is complete to release resources.
     *
     * @param hybrid The backend type (e.g., "docling-fast").
     * @param config The configuration for the hybrid client.
     * @return A HybridClient instance for the specified backend.
     * @throws IllegalArgumentException If the backend type is unknown or not supported.
     */
    public static HybridClient getOrCreate(String hybrid, HybridConfig config) {
        if (hybrid == null || hybrid.isEmpty()) {
            throw new IllegalArgumentException("Hybrid backend type cannot be null or empty");
        }

        String lowerHybrid = hybrid.toLowerCase(Locale.ROOT);

        return CLIENT_CACHE.computeIfAbsent(lowerHybrid, key -> createClient(key, config));
    }

    /**
     * Creates a new hybrid client instance.
     */
    private static HybridClient createClient(String hybrid, HybridConfig config) {
        if (BACKEND_DOCLING_FAST.equals(hybrid)) {
            return new DoclingFastServerClient(config);
        } else {
            throw new IllegalArgumentException("Unknown hybrid backend: " + hybrid +
                ". Supported backends: " + getSupportedBackends());
        }
    }

    /**
     * Creates a hybrid client for the specified backend.
     *
     * @param hybrid The backend type (e.g., "docling-fast").
     * @param config The configuration for the hybrid client.
     * @return A new HybridClient instance for the specified backend.
     * @throws IllegalArgumentException If the backend type is unknown or not supported.
     * @deprecated Use {@link #getOrCreate(String, HybridConfig)} instead to reuse clients.
     */
    @Deprecated
    public static HybridClient create(String hybrid, HybridConfig config) {
        return getOrCreate(hybrid, config);
    }

    /**
     * Creates a hybrid client for the specified backend with default configuration.
     *
     * @param hybrid The backend type (e.g., "docling-fast").
     * @return A new HybridClient instance for the specified backend.
     * @throws IllegalArgumentException If the backend type is unknown or not supported.
     * @deprecated Use {@link #getOrCreate(String, HybridConfig)} instead to reuse clients.
     */
    @Deprecated
    public static HybridClient create(String hybrid) {
        return getOrCreate(hybrid, new HybridConfig());
    }

    /**
     * Shuts down all cached clients and releases resources.
     *
     * <p>This method should be called when all processing is complete,
     * typically at the end of the CLI main method.
     */
    public static void shutdown() {
        for (HybridClient client : CLIENT_CACHE.values()) {
            if (client instanceof DoclingFastServerClient) {
                ((DoclingFastServerClient) client).shutdown();
            }
        }
        CLIENT_CACHE.clear();
    }

    /**
     * Checks if a backend type is supported and implemented.
     *
     * @param hybrid The backend type to check.
     * @return true if the backend is supported and implemented, false otherwise.
     */
    public static boolean isSupported(String hybrid) {
        if (hybrid == null || hybrid.isEmpty()) {
            return false;
        }

        String lowerHybrid = hybrid.toLowerCase(Locale.ROOT);
        return BACKEND_DOCLING_FAST.equals(lowerHybrid);
    }

    /**
     * Gets a comma-separated list of supported backend types.
     *
     * @return A string listing all supported backends.
     */
    public static String getSupportedBackends() {
        return BACKEND_DOCLING_FAST;
    }

}
