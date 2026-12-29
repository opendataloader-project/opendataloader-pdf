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
package org.opendataloader.pdf.utils;

/**
 * The Latin typographic ligatures of the Alphabetic Presentation Forms block (U+FB00 to U+FB06).
 *
 * <p>TeX, InDesign and other typesetters map their ligature glyphs to these code points in the ToUnicode CMap, so
 * the text of a word such as "office" reads "oﬃce". Search, chunking and embeddings then miss the word. The
 * writers expand them to their letters, as pdftotext, PyMuPDF and the copied text of pdf.js do.
 */
public final class Ligatures {

    private static final String[] EXPANSIONS = {"ff", "fi", "fl", "ffi", "ffl", "st", "st"};

    private Ligatures() {
    }

    /** The letters of a ligature (U+FB00 to U+FB06), or null for any other character. */
    public static String expansion(int ch) {
        return ch >= 0xFB00 && ch <= 0xFB06 ? EXPANSIONS[ch - 0xFB00] : null;
    }

    /** The value with each ligature replaced by its letters. A value without one is returned as it is. */
    public static String expand(String value) {
        if (value == null) {
            return null;
        }
        int first = -1;
        for (int i = 0; i < value.length(); i++) {
            if (expansion(value.charAt(i)) != null) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return value;
        }
        StringBuilder expanded = new StringBuilder(value.length() + 4).append(value, 0, first);
        for (int i = first; i < value.length(); i++) {
            char ch = value.charAt(i);
            String letters = expansion(ch);
            if (letters != null) {
                expanded.append(letters);
            } else {
                expanded.append(ch);
            }
        }
        return expanded.toString();
    }
}
