/**
 * Encode typed Java values with {@link com.approok.core.json.Json}. Use
 * {@link com.approok.core.json.JsonObject} or {@link com.approok.core.json.JsonArray}
 * when field names or element types are known only at runtime. The container wrappers
 * are mutable and can share their backing collections with callers.
 * {@snippet :
 * import com.approok.core.json.JsonObject;
 *
 * String encoded = new JsonObject().put("name", "Ada").put("attempts", 2).encode();
 * int attempts = new JsonObject(encoded).getInteger("attempts", 0);
 * }
 */
package com.approok.core.json;
