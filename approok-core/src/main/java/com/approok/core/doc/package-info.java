/**
 * Field-oriented values for cache queries and JSON conversion. Use
 * {@link com.approok.core.doc.CompactDocumentFactory} to convert existing JSON into a
 * compact document. Deep conversion traverses AppRook JSON arrays and objects.
 * {@snippet :
 * import com.approok.core.doc.CompactDocumentFactory;
 * import com.approok.core.json.JsonObject;
 *
 * var source = new JsonObject().put("customer", new JsonObject().put("id", 42));
 * var document = new CompactDocumentFactory().fromJsonObjectDeep(source);
 * int id = document.toJsonObject().getJsonObject("customer").getInteger("id");
 * }
 */
package com.approok.core.doc;
