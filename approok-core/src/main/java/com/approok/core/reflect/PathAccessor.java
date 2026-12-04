package com.approok.core.reflect;



import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

import java.io.Serial;
import java.io.Serializable;
import java.lang.reflect.Array;
import java.util.*;

/**
 * Reads or updates structured data using dot-separated names and zero-based bracket
 * indices. Compile frequently used paths once. Updates require all intermediate
 * containers to exist and require mutable maps, lists and objects at the destination.
 */
public final class PathAccessor {

  private PathAccessor() {}

  // ───────────────── Path model ─────────────────

  /** One compiled step in a path. */
  public sealed interface Step extends Serializable permits Key, Index { }

  /** Object/Map/POJO property step. */
  public static final class Key implements Step {
    @Serial private static final long serialVersionUID = 1L;
    /** Name. */
    public final String name;
    /**
     * Creates a key with the supplied name.
     *
     * @param name name
     */
    public Key(String name) { this.name = name; }
    @Override public String toString() { return "." + name; }
  }

  /** List/Array index step. */
  public static final class Index implements Step {
    @Serial private static final long serialVersionUID = 1L;
    /** Idx. */
    public final int idx;
    /**
     * Creates an index with the supplied idx.
     *
     * @param idx idx for this operation
     */
    public Index(int idx) { this.idx = idx; }
    @Override public String toString() { return "[" + idx + "]"; }
  }

  /**
   * Parses field names and integer bracket indices.
   * @param path textual path, or null or blank for the root
   * @return an unmodifiable list of reusable steps
   * @throws IllegalArgumentException if an index has no closing bracket or is not an integer
   */
  public static List<Step> compile(String path) {
    if (path == null || path.isBlank()) return List.of();
    ArrayList<Step> out = new ArrayList<>();
    int i = 0, n = path.length();
    StringBuilder key = new StringBuilder();
    while (i < n) {
      char ch = path.charAt(i);
      if (ch == '.') {
        if (key.length() > 0) { out.add(new Key(key.toString())); key.setLength(0); }
        i++;
      } else if (ch == '[') {
        if (key.length() > 0) { out.add(new Key(key.toString())); key.setLength(0); }
        int close = path.indexOf(']', i);
        if (close < 0) throw new IllegalArgumentException("Path index not closed: " + path);
        int idx = Integer.parseInt(path.substring(i + 1, close).trim());
        out.add(new Index(idx));
        i = close + 1;
      } else {
        key.append(ch); i++;
      }
    }
    if (key.length() > 0) out.add(new Key(key.toString()));
    return List.copyOf(out);
  }

  // ───────────────── Read ─────────────────

  /**
   * Compiles the path and reads the nested value.
   * @param root starting object
   * @param path textual path
   * @return the resolved value, or null for a missing component
   */
  public static Object get(Object root, String path) {
    return get(root, compile(path));
  }

  /**
   * Traverses reusable steps in order.
   * @param root starting object, possibly null
   * @param steps traversal steps, empty to return the root
   * @return the resolved value, or null for a missing component
   */
  public static Object get(Object root, List<Step> steps) {
    Object cur = root;
    for (Step s : steps) {
      if (cur == null) return null;
      if (s instanceof Key k) {
        cur = readKey(cur, k.name);
      } else if (s instanceof Index ix) {
        cur = readIndex(cur, ix.idx);
      }
    }
    return cur;
  }

  // ───────────────── Write (best-effort) ─────────────────

  /**
   * Writes a leaf into an existing path. A map key can be added and an indexed entry
   * can be replaced in range. Mutation errors from the underlying container can propagate.
   * @param root starting object
   * @param path textual path to the leaf
   * @param value replacement value
   * @return true if the leaf was written
   */
  public static boolean set(Object root, String path, Object value) {
    List<Step> steps = compile(path);
    if (steps.isEmpty()) return false;

    Object parent = root;
    for (int i = 0; i < steps.size() - 1; i++) {
      Step s = steps.get(i);
      if (s instanceof Key k) {
        parent = readKey(parent, k.name);
      } else {
        parent = readIndex(parent, ((Index) s).idx);
      }
      if (parent == null) return false;
    }

    Step leaf = steps.get(steps.size() - 1);
    if (leaf instanceof Key k) {
      return writeKey(parent, k.name, value);
    } else {
      return writeIndex(parent, ((Index) leaf).idx, value);
    }
  }

  // ───────────────── helpers ─────────────────

  private static Object readKey(Object node, String key) {
    if (node instanceof Map<?,?> m) {
      return m.get(key);
    }
    if (node instanceof JsonObject jo) {
      return jo.getValue(key);
    }
    // POJO/Record via Reflectx
    return Reflectx.getOne(node, key);
  }

  private static Object readIndex(Object node, int index) {
    if (index < 0) return null;
    if (node instanceof List<?> list) {
      return (index < list.size()) ? list.get(index) : null;
    }
    if (node instanceof JsonArray ar) {
      return (index < ar.size()) ? ar.getValue(index) : null;
    }
    if (node != null && node.getClass().isArray()) {
      int len = Array.getLength(node);
      return (index < len) ? Array.get(node, index) : null;
    }
    return null;
  }

  @SuppressWarnings({ "unchecked", "rawtypes" })
  private static boolean writeKey(Object node, String key, Object value) {
    if (node instanceof Map<?,?>) {
      ((Map) node).put(key, value);
      return true;
    }
    if (node instanceof JsonObject jo) {
      // WiLabs JsonObject is assumed to support putValue or put; adapt if needed
      try {
        jo.put(key, value);
      } catch (NoSuchMethodError e) {
        // fallback to put if available
        try { jo.getClass().getMethod("put", String.class, Object.class).invoke(jo, key, value); }
        catch (ReflectiveOperationException ignored) { return false; }
      }
      return true;
    }
    // POJO/Record: setter or field
    return Reflectx.setOne(node, key, value);
  }

  private static boolean writeIndex(Object node, int index, Object value) {
    if (index < 0) return false;
    if (node instanceof List<?> l) {
      @SuppressWarnings("unchecked")
      List<Object> list = (List<Object>) l;
      if (index < list.size()) { list.set(index, value); return true; }
      return false;
    }
    if (node instanceof JsonArray ar) {
      if (index < ar.size()) { ar.set(index, value); return true; }
      return false;
    }
    if (node != null && node.getClass().isArray()) {
      int len = Array.getLength(node);
      if (index < len) { Array.set(node, index, value); return true; }
      return false;
    }
    return false;
  }
}
