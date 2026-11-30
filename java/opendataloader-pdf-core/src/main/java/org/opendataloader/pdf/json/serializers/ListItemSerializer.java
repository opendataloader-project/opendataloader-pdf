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
package org.opendataloader.pdf.json.serializers;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.opendataloader.pdf.entities.SemanticFormField;
import org.opendataloader.pdf.json.JsonName;
import org.verapdf.wcag.algorithms.entities.IObject;
import org.verapdf.wcag.algorithms.entities.content.LineArtChunk;
import org.verapdf.wcag.algorithms.entities.lists.ListItem;

import java.io.IOException;

public class ListItemSerializer extends StdSerializer<ListItem> {

    public ListItemSerializer(Class<ListItem> t) {
        super(t);
    }

    @Override
    public void serialize(ListItem item, JsonGenerator jsonGenerator, SerializerProvider serializerProvider)
            throws IOException {
        jsonGenerator.writeStartObject();
        SerializerUtil.writeEssentialInfo(jsonGenerator, item, JsonName.LIST_ITEM_TYPE);
        SemanticFormField field = getFieldOfItemWithoutText(item);
        if (field != null) {
            // The item has no text line: its field took the label (#929, #952). The text properties are the
            // ones of that label, and the item has no text of its own, so the label is written once, in the field.
            SerializerUtil.writeTextInfo(jsonGenerator, field, "");
        } else {
            SerializerUtil.writeTextInfo(jsonGenerator, item);
        }
        jsonGenerator.writeArrayFieldStart(JsonName.KIDS);
        for (IObject content : item.getContents()) {
            if (!(content instanceof LineArtChunk)) {
                jsonGenerator.writePOJO(content);
            }
        }
        jsonGenerator.writeEndArray();
        jsonGenerator.writeEndObject();
    }

    /**
     * The first field of a list item that has no text line, or null. Such an item is in the list only because it
     * holds a field (#952); another content, such as an image of the bullet, can come before the field.
     */
    private static SemanticFormField getFieldOfItemWithoutText(ListItem item) {
        if (!item.getLines().isEmpty()) {
            return null;
        }
        for (IObject content : item.getContents()) {
            if (content instanceof SemanticFormField) {
                return (SemanticFormField) content;
            }
        }
        return null;
    }
}
