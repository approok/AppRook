/**
 * Descriptors shared by the query builder, evaluator and transport. Use a key path for the
 * entry key and a value path for fields within the stored object. Dotted paths are parsed
 * once and can be reused in predicates or ordering clauses.
 * {@snippet :
 * import com.approok.cache.query.model.OrderBy;
 * import com.approok.cache.query.model.PathRef;
 * import com.approok.cache.query.model.SortDir;
 *
 * PathRef price = PathRef.parseValue("items[0].price");
 * OrderBy highestFirst = new OrderBy(price, SortDir.DESC);
 * }
 */
package com.approok.cache.query.model;
