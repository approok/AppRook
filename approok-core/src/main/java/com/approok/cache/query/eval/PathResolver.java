package com.approok.cache.query.eval;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.RootTarget;
import com.approok.core.doc.WiDocument;

/**
 * Reads {@link PathRef} steps against cache keys and values. Traversal supports AppRook
 * JSON, maps, documents, indexed containers and accessible fields or bean getters.
 * Wildcard results follow encounter order.
 */
public final class PathResolver {

	private static final ConcurrentHashMap<Class<?>, Map<String, MethodHandle>> POJO_GETTERS = new ConcurrentHashMap<>();

	private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

	private static Object getField(Object cur, String name) {
		if (cur == null) {
			return null;
		}

		// Map
		if (cur instanceof Map<?, ?> m) {
			return m.get(name);
		}
		// WiDocument
		if (cur instanceof WiDocument doc) {
			return doc.get(name);
		}

		// wilabs JsonObject
		if (cur instanceof com.approok.core.json.JsonObject jo) {
			return jo.getValue(name);
		}

		// POJO
		MethodHandle mh = findPojoGetter(cur.getClass(), name);
		if (mh != null) {
			try {
				// T -> Object (MH türünü Object alıp Object dönecek şekilde ayarladık)
				return mh.invoke(cur);
			} catch (Throwable e) {
				// İstersen burada swallow + null dönebilirsin
				throw new RuntimeException("Failed to read field '" + name
						+ "' from type " + cur.getClass().getName(), e);
			}
		}

		return null;
	}

	private static MethodHandle findPojoGetter(Class<?> type, String name) {

		if (isJdkType(type)) {
			return null;
		}
		Map<String, MethodHandle> getters = POJO_GETTERS.computeIfAbsent(type, PathResolver::scanPojoGetters);
		return getters.get(name);
	}

	private static Map<String, MethodHandle> scanPojoGetters(Class<?> type) {
		Map<String, MethodHandle> map = new HashMap<>();

		Class<?> t = type;
		while (t != null && t != Object.class) {

			for (Field f : t.getDeclaredFields()) {
				if (Modifier.isStatic(f.getModifiers()))
					continue;

				String fieldName = f.getName();
				if (map.containsKey(fieldName))
					continue;

				try {

					f.setAccessible(true);

					MethodHandle h = LOOKUP.unreflectGetter(f);
					h = h.asType(MethodType.methodType(Object.class, Object.class));
					map.put(fieldName, h);
				} catch (IllegalAccessException | RuntimeException ignored) {

				}
			}

			for (Method m : t.getDeclaredMethods()) {
				if (Modifier.isStatic(m.getModifiers()))
					continue;
				if (m.getParameterCount() != 0)
					continue;
				if (m.getReturnType() == Void.TYPE)
					continue;

				String propName = toPropertyName(m.getName());
				if (propName == null || propName.isEmpty())
					continue;
				if (map.containsKey(propName))
					continue;

				try {
					m.setAccessible(true);
					MethodHandle h = LOOKUP.unreflect(m);

					h = h.asType(MethodType.methodType(Object.class, Object.class));
					map.put(propName, h);
				} catch (IllegalAccessException ignored) {

				}
			}

			t = t.getSuperclass();
		}

		return map;
	}

	private static String toPropertyName(String methodName) {
		String n = null;
		if (methodName.startsWith("get") && methodName.length() > 3) {
			n = methodName.substring(3);
		} else if (methodName.startsWith("is") && methodName.length() > 2) {
			n = methodName.substring(2);
		}
		if (n == null)
			return null;
		return Character.toLowerCase(n.charAt(0)) + n.substring(1);
	}

	/**
	 * Returns the first non-null resolved value.
	 * @param key entry key
	 * @param value entry value
	 * @param path path describing the root and steps, possibly null
	 * @return first resolved value, or null if none
	 */
	public static Object resolve(Object key, Object value, PathRef path) {
		List<Object> all = resolveAll(key, value, path);
		if (all.isEmpty())
			return null;
		return all.get(0);

	}

	/**
	 * Resolves fields, numeric indices and array expansions. Null results are omitted.
	 * @param key entry key
	 * @param value entry value
	 * @param path path describing the root and steps, possibly null
	 * @return non-null results in traversal order, empty when unresolved
	 * @throws NumberFormatException if a bracket index cannot be parsed
	 */
	public static List<Object> resolveAll(Object key, Object value, PathRef path) {
		if (path == null)
			return List.of();
		Object root = (path.getRoot() == RootTarget.KEY) ? key : value;
		if (root == null)
			return List.of();

		List<String> segs = path.getSegments();
		if (segs == null || segs.isEmpty())
			return List.of(root);

		// frontier-based traversal to support "[]"
		List<Object> frontier = new ArrayList<>();
		frontier.add(root);

		for (String seg : segs) {
			List<Object> next = new ArrayList<>();
			if (isAnyIndex(seg)) {
				for (Object cur : frontier) {
					expandAllIndices(cur, next); // push all elements if cur is array/list/jsonarray
				}
			} else if (isNumericIndex(seg)) {
				int idx = parseIndex(seg);
				for (Object cur : frontier) {
					Object v = getIndex(cur, idx);
					if (v != null)
						next.add(v);
				}
			} else {
				for (Object cur : frontier) {
					Object v = getField(cur, seg);
					if (v != null)
						next.add(v);
				}
			}
			frontier = next;
			if (frontier.isEmpty())
				break; // early stop
		}

		// Filter out nulls to keep semantics clean for ANY
		if (frontier.isEmpty())
			return List.of();
		ArrayList<Object> out = new ArrayList<>(frontier.size());
		for (Object o : frontier)
			if (o != null)
				out.add(o);
		return out;
	}

	/**
	 * Traverses raw segments from the supplied object.
	 * @param valueRoot object to read
	 * @param segments traversal steps, or null or empty to return the root
	 * @return first value after the final step, or null if unresolved
	 */
	public static Object resolveSegments(Object valueRoot, List<String> segments) {
		if (valueRoot == null)
			return null;
		if (segments == null || segments.isEmpty())
			return valueRoot;

		List<Object> frontier = new ArrayList<>();
		frontier.add(valueRoot);

		for (String seg : segments) {
			List<Object> next = new ArrayList<>();
			if (isAnyIndex(seg)) {
				for (Object cur : frontier)
					expandAllIndices(cur, next);
			} else if (isNumericIndex(seg)) {
				int idx = parseIndex(seg);
				for (Object cur : frontier) {
					Object v = getIndex(cur, idx);
					if (v != null)
						next.add(v);
				}
			} else {
				for (Object cur : frontier) {
					Object v = getField(cur, seg);
					if (v != null)
						next.add(v);
				}
			}
			frontier = next;
			if (frontier.isEmpty())
				break;
		}
		return frontier.isEmpty() ? null : frontier.get(0);
	}

	private static boolean isNumericIndex(String s) {
		return s.length() >= 3 && s.charAt(0) == '[' && s.charAt(s.length() - 1) == ']' && s.length() > 2;
	}

	/** Matches "[]". */
	private static boolean isAnyIndex(String s) {
		return "[]".equals(s);
	}

	private static int parseIndex(String s) {
		// assumes form "[123]"
		return Integer.parseInt(s, 1, s.length() - 1, 10);
	}

	private static Object getIndex(Object cur, int idx) {
		if (cur instanceof List<?> list) {
			if (idx < 0 || idx >= list.size())
				return null;
			return list.get(idx);
		}
		if (cur instanceof com.approok.core.json.JsonArray ja) {
			if (idx < 0 || idx >= ja.size())
				return null;
			return ja.get(idx);
		}
		if (cur != null && cur.getClass().isArray()) {
			int len = java.lang.reflect.Array.getLength(cur);
			if (idx < 0 || idx >= len)
				return null;
			return java.lang.reflect.Array.get(cur, idx);
		}
		return null;
	}

	/** Adds all indexed children of cur (if any) into out. */
	private static void expandAllIndices(Object cur, List<Object> out) {
		if (cur instanceof List<?> list) {
			out.addAll(list);
			return;
		}
		if (cur instanceof com.approok.core.json.JsonArray ja) {
			for (int i = 0; i < ja.size(); i++)
				out.add(ja.get(i));
			return;
		}
		if (cur != null && cur.getClass().isArray()) {
			int len = java.lang.reflect.Array.getLength(cur);
			for (int i = 0; i < len; i++)
				out.add(java.lang.reflect.Array.get(cur, i));
		}
		// else: not indexable -> nothing
	}

	private static boolean isJdkType(Class<?> type) {
		if (type == null)
			return false;
		String name = type.getName();
		return name.startsWith("java.")
				|| name.startsWith("javax.")
				|| name.startsWith("jdk.")
				|| name.startsWith("sun."); // istersen ek
	}

	private PathResolver() {
	}
}
