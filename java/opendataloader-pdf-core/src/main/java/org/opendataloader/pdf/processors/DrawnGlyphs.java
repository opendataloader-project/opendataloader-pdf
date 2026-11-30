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

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Where a page draws text, read again from the input file: the centre of each glyph that a
 * text-show operator of the page, or of a form it draws, shows (spaces left out). No filter of the extraction
 * applies here, so text that the extraction leaves out still counts as drawn. The points are in
 * the page's user space, as the boxes of the extracted content are.
 *
 * <p>The file is opened at the first request, and each page is read at most once.
 */
final class DrawnGlyphs implements AutoCloseable {

    private static final Logger LOGGER = Logger.getLogger(DrawnGlyphs.class.getCanonicalName());

    private final String path;
    private final String password;
    private final Map<Integer, List<double[]>> byPage = new HashMap<>();
    private PDDocument document;
    private boolean unreadable;

    /**
     * @param path     the input PDF
     * @param password the password of the input PDF, or null
     */
    DrawnGlyphs(String path, String password) {
        this.path = path;
        this.password = password;
    }

    /**
     * @param pageIndex zero-based page index
     * @return the centre {x, y} of each glyph that the page draws, or null if the file cannot be
     *     read again
     */
    List<double[]> centres(int pageIndex) {
        if (unreadable) {
            return null;
        }
        List<double[]> known = byPage.get(pageIndex);
        if (known != null) {
            return known;
        }
        try {
            if (document == null) {
                document = Loader.loadPDF(new File(path), password);
            }
            List<double[]> centres = read(document, pageIndex);
            byPage.put(pageIndex, centres);
            return centres;
        } catch (IOException | RuntimeException e) {
            LOGGER.log(Level.WARNING, "The text that the pages draw could not be read again: {0}", e.getMessage());
            unreadable = true;
            return null;
        }
    }

    /**
     * The glyph centres of one page of an open document.
     *
     * @param document  the document
     * @param pageIndex zero-based page index
     * @return the centre {x, y} of each glyph, in user space
     * @throws IOException if the page cannot be read
     */
    static List<double[]> read(PDDocument document, int pageIndex) throws IOException {
        List<double[]> centres = new ArrayList<>();
        PDFTextStripper stripper = new PDFTextStripper() {
            @Override
            protected void processTextPosition(TextPosition text) {
                String unicode = text.getUnicode();
                if (unicode == null || unicode.isBlank()) {
                    // A space draws nothing, and it lies between the boxes of the words.
                    return;
                }
                Matrix matrix = text.getTextMatrix();
                centres.add(new double[] {
                    matrix.getTranslateX() + text.getWidthDirAdj() / 2,
                    matrix.getTranslateY() + text.getHeightDir() / 2});
            }
        };
        stripper.setStartPage(pageIndex + 1);
        stripper.setEndPage(pageIndex + 1);
        stripper.getText(document);
        return centres;
    }

    @Override
    public void close() {
        if (document != null) {
            try {
                document.close();
            } catch (IOException e) {
                LOGGER.log(Level.FINE, "Closing the input PDF again failed", e);
            }
            document = null;
        }
    }
}
