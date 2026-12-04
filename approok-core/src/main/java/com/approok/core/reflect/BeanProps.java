package com.approok.core.reflect;


import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lightweight, cached accessor for POJO (JavaBean/record) properties and fields.
 *
 * <h2>Features</h2>
 * <ul>
 *   <li>JavaBeans getters via {@link PropertyDescriptor} (supports {@code getX}/{@code isX}).</li>
 *   <li>Java Records: component accessors (method with same name as component).</li>
 *   <li>Fields: first public field, then <b>deep private field</b> search up the class hierarchy
 *       with {@code setAccessible(true)}.</li>
 *   <li>Name resolution:
 *     <ul>
 *       <li>Original name (e.g. {@code "orderId"})</li>
 *       <li>snake_case / kebab-case → lowerCamel (e.g. {@code "order_id"} → {@code "orderId"})</li>
 *       <li>Case-insensitive fallback for fields</li>
 *     </ul>
 *   </li>
 *   <li>All lookups are cached per (Class, normalized-name) for speed.</li>
 * </ul>
 */
final class BeanProps { 

  private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

  // Class -> (propertyName -> Getter MethodHandle)
  private static final Map<Class<?>, Map<String, MethodHandle>> GETTER_CACHE = new ConcurrentHashMap<>();
  // Class -> (propertyName -> Field) (may be non-public, setAccessible(true))
  private static final Map<Class<?>, Map<String, Field>> FIELD_CACHE = new ConcurrentHashMap<>();

  private BeanProps() {}

  /**
   * Returns the property/field value, or {@code null} if not found or inaccessible.
   *
   * @param bean object to read
   * @param name logical property name (may be snake_case / kebab-case / camelCase)
   */
  static Object get(Object bean, String name) {
    if (bean == null || name == null) return null;

    Class<?> clz = bean.getClass();
    // Try candidates in order (original, snake→camel, kebab→camel), then case-insensitive field fallback.
    for (String candidate : nameCandidates(name)) {
      Object v = tryGetter(clz, bean, candidate);
      if (v != null) return v;

      v = tryRecordAccessor(clz, bean, candidate);
      if (v != null) return v;

      v = tryField(clz, bean, candidate);
      if (v != null) return v;
    }

    // last chance: case-insensitive field lookup
    Field f = findFieldIgnoreCaseDeep(clz, name);
    if (f != null) {
      try {
        f.setAccessible(true);
        return f.get(bean);
      } catch (IllegalAccessException ignored) {}
    }

    return null;
  }

  /** Return the element at index from an array (primitive/object), null if not an array or OOB. */
  static Object arrayIndex(Object array, int index) {
    if (array == null || index < 0) return null;
    Class<?> clz = array.getClass();
    if (!clz.isArray()) return null;
    int len = Array.getLength(array);
    return (index < len) ? Array.get(array, index) : null;
  }

  // ─────────────────────────── internals ───────────────────────────

  private static Object tryGetter(Class<?> clz, Object bean, String name) {
    MethodHandle mh = GETTER_CACHE
        .computeIfAbsent(clz, k -> new ConcurrentHashMap<>())
        .computeIfAbsent(name, n -> findGetterMH(clz, n));
    if (mh != null) {
      try { return mh.invoke(bean); }
      catch (Throwable ignored) {}
    }
    return null;
  }

  private static Object tryRecordAccessor(Class<?> clz, Object bean, String name) {
    if (!clz.isRecord()) return null;
    // record component accessors are named exactly as the component (lowerCamel)
    try {
      Method m = clz.getMethod(name);
      m.setAccessible(true);
      return m.invoke(bean);
    } catch (NoSuchMethodException ignored) {
      // try also snake→camel if not already; handled by candidates loop.
    } catch (ReflectiveOperationException ignored) {}
    return null;
  }

  private static Object tryField(Class<?> clz, Object bean, String name) {
    Field f = FIELD_CACHE
        .computeIfAbsent(clz, k -> new ConcurrentHashMap<>())
        .computeIfAbsent(name, n -> findFieldDeep(clz, n));
    if (f != null) {
      try {
        f.setAccessible(true);
        return f.get(bean);
      } catch (IllegalAccessException ignored) {}
    }
    return null;
  }

  private static MethodHandle findGetterMH(Class<?> clz, String name) {
    // 1) JavaBeans descriptors (handles getX/isX properly)
    try {
      for (PropertyDescriptor pd : Introspector.getBeanInfo(clz).getPropertyDescriptors()) {
        if (pd.getName().equals(name)) {
          Method m = pd.getReadMethod();
          if (m != null) {
            m.setAccessible(true);
            return LOOKUP.unreflect(m);
          }
        }
      }
    } catch (Exception ignored) {
      // continue with manual naming
    }
    // 2) Manual naming: getX / isX
    String cap = capitalize(name);
    String[] candidates = { "get" + cap, "is" + cap };
    for (String mname : candidates) {
      try {
        Method m = clz.getMethod(mname);
        m.setAccessible(true);
        return LOOKUP.unreflect(m);
      } catch (NoSuchMethodException | IllegalAccessException ignored) {}
    }
    return null;
  }

  /** Deep declared field search up the hierarchy (exact name match). */
  private static Field findFieldDeep(Class<?> clz, String name) {
    for (Class<?> c = clz; c != null && c != Object.class; c = c.getSuperclass()) {
      try {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
      } catch (NoSuchFieldException ignored) {}
    }
    return null;
  }

  /** Deep declared field, case-insensitive name match (last-resort fallback). */
  private static Field findFieldIgnoreCaseDeep(Class<?> clz, String name) {
    String lower = name.toLowerCase(Locale.ROOT);
    for (Class<?> c = clz; c != null && c != Object.class; c = c.getSuperclass()) {
      for (Field f : c.getDeclaredFields()) {
        if (f.getName().toLowerCase(Locale.ROOT).equals(lower)) {
          return f;
        }
      }
    }
    return null;
  }

  private static String capitalize(String s) {
    if (s == null || s.isEmpty()) return s;
    char first = s.charAt(0);
    char up = Character.toUpperCase(first);
    if (up == first) return s;
    return up + s.substring(1);
    }

  /** Generate name candidates: original, snake→camel, kebab→camel, and de-underscored. */
  private static List<String> nameCandidates(String original) {
    Set<String> set = new LinkedHashSet<>();
    set.add(original);
    String snake = toLowerCamelFromSeparated(original, '_');
    String kebab = toLowerCamelFromSeparated(original, '-');
    if (!snake.equals(original)) set.add(snake);
    if (!kebab.equals(original)) set.add(kebab);
    // remove non-alphanumerics and camelize
    String stripped = original.replaceAll("[^A-Za-z0-9]+", " ");
    String merged = toLowerCamelFromWords(stripped);
    if (!merged.equals(original)) set.add(merged);
    return new ArrayList<>(set);
  }

  private static String toLowerCamelFromSeparated(String s, char sep) {
    if (s.indexOf(sep) < 0) return s;
    String[] parts = s.split("\\Q" + sep + "\\E+");
    return toLowerCamel(parts);
  }

  private static String toLowerCamelFromWords(String s) {
    String[] parts = s.trim().split("\\s+");
    return toLowerCamel(parts);
  }

  private static String toLowerCamel(String[] parts) {
    if (parts.length == 0) return "";
    StringBuilder sb = new StringBuilder(parts[0].toLowerCase(Locale.ROOT));
    for (int i = 1; i < parts.length; i++) {
      String p = parts[i];
      if (p.isEmpty()) continue;
      sb.append(Character.toUpperCase(p.charAt(0)));
      if (p.length() > 1) sb.append(p.substring(1).toLowerCase(Locale.ROOT));
    }
    return sb.toString();
  }
}
