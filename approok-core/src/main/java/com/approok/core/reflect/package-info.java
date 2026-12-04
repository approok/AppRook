/**
 * Read nested values from maps, JSON, beans, records and indexed containers with
 * {@link com.approok.core.reflect.PathAccessor}. Compile a path once when applying it
 * repeatedly. Use {@link com.approok.core.reflect.Reflectx} for individual properties,
 * method calls and construction by reflection.
 * {@snippet :
 * import java.util.List;
 * import java.util.Map;
 * import com.approok.core.reflect.PathAccessor;
 *
 * var path = PathAccessor.compile("items[0].price");
 * Object price = PathAccessor.get(Map.of("items", List.of(Map.of("price", 25))), path);
 * }
 */
package com.approok.core.reflect;
