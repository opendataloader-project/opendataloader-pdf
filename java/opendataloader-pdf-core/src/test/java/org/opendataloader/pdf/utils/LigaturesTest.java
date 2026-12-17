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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class LigaturesTest {

    @Test
    void expandsEachLatinLigature() {
        assertEquals("ff fi fl ffi ffl st st", Ligatures.expand("ﬀ ﬁ ﬂ ﬃ ﬄ ﬅ ﬆ"));
        assertEquals("office efficient", Ligatures.expand("oﬃce eﬃcient"));
    }

    @Test
    void leavesOtherTextAsItIs() {
        String text = "No ligature: ﬀ is not here, 한글 and ①";
        String plain = text.replace("ﬀ", "ff");
        assertSame(plain, Ligatures.expand(plain));
        assertNull(Ligatures.expand(null));
        assertNull(Ligatures.expansion('f'));
        assertNull(Ligatures.expansion(0xFB07));
        assertNull(Ligatures.expansion(0xFB13)); // Armenian ligature, left as it is
    }
}
