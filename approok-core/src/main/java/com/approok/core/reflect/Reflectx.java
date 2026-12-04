package com.approok.core.reflect;

import java.beans.Introspector;
import java.beans.PropertyDescriptor;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Accesses bean properties, record components and fields by reflection. For mixed paths
 * that include index steps or AppRook JSON containers, use {@link PathAccessor}.
 * Reflective access depends on the target's visibility and Java module access.
 */
public final class Reflectx {

	private Reflectx() {
	}

	// ---------------------------------------------------------------------------
	// Public API — single-property (no index); for dot/index use PathAccessor
	// ---------------------------------------------------------------------------

	/**
	 * Follows dot-separated properties using {@link #getOne(Object, String)} at each step.
	 * @param root starting object
	 * @param dottedName property path, or null or blank to return the root
	 * @return resolved value, or null when a step cannot be read
	 */
	public static Object getProperty(Object root, String dottedName) {
		if (root == null || dottedName == null || dottedName.isBlank())
			return root;
		Object cur = root;
		for (String part : dottedName.split("\\.")) {
			if (cur == null)
				return null;
			cur = getOne(cur, part);
		}
		return cur;
	}

	/**
	 * Updates the last property of an existing object path.
	 * @param root starting object
	 * @param dottedName nonblank dot-separated property path
	 * @param value replacement passed to the setter or field conversion
	 * @return whether a write succeeded
	 */
	public static boolean setProperty(Object root, String dottedName, Object value) {
		if (root == null || dottedName == null || dottedName.isBlank())
			return false;
		int dot = dottedName.lastIndexOf('.');
		Object target = (dot < 0) ? root : getProperty(root, dottedName.substring(0, dot));
		if (target == null)
			return false;
		String leaf = (dot < 0) ? dottedName : dottedName.substring(dot + 1);
		return setOne(target, leaf, value);
	}

	/**
	 * Reads an exact map key, a record accessor, a JavaBean getter or an accessible field.
	 * @param bean object or map to read, possibly null
	 * @param name name of a single property, possibly null
	 * @return property value or null if unresolved
	 */
	public static Object getOne(Object bean, String name) {
		if (bean == null || name == null)
			return null;
		// Map support first
		if (bean instanceof Map<?, ?> m) {
			return m.get(name);
		}
		// Records: direct accessor (component name)
		Object byRecord = tryRecordAccessor(bean, name);
		if (byRecord != null)
			return byRecord;

		// Getter via cache (JavaBeans)
		MethodHandle getter = GETTER_CACHE.computeIfAbsent(bean.getClass(), k -> new ConcurrentHashMap<>())
				.computeIfAbsent(name, n -> findGetterMH(bean.getClass(), n));
		if (getter != null) {
			try {
				return getter.invoke(bean);
			} catch (Throwable ignored) {
			}
		}

		// Field via cache (deep, private ok)
		Field f = FIELD_CACHE.computeIfAbsent(bean.getClass(), k -> new ConcurrentHashMap<>())
				.computeIfAbsent(name, n -> findFieldDeep(bean.getClass(), n));
		if (f != null) {
			try {
				f.setAccessible(true);
				return f.get(bean);
			} catch (IllegalAccessException ignored) {
			}
		}

		// Case-insensitive field fallback (deep)
		Field ci = findFieldIgnoreCaseDeep(bean.getClass(), name);
		if (ci != null) {
			try {
				ci.setAccessible(true);
				return ci.get(bean);
			} catch (IllegalAccessException ignored) {
			}
		}
		return null;
	}

	/**
	 * Tries a bean setter and then an accessible field, converting the value to the target type.
	 * @param bean object to update, possibly null
	 * @param name single property name, possibly null
	 * @param value replacement value
	 * @return whether a setter or field accepted the value
	 */
	public static boolean setOne(Object bean, String name, Object value) {
		if (bean == null || name == null)
			return false;

		// Setter via cache (JavaBeans)
		MethodHandle setter = SETTER_CACHE.computeIfAbsent(bean.getClass(), k -> new ConcurrentHashMap<>())
				.computeIfAbsent(name, n -> findSetterMH(bean.getClass(), n));
		if (setter != null) {
			try {
				Class<?> ptype = setter.type().parameterType(1);
				setter.invoke(bean, convert(value, ptype));
				return true;
			} catch (Throwable ignored) {
			}
		}

		// Field via cache (deep)
		Field f = FIELD_CACHE.computeIfAbsent(bean.getClass(), k -> new ConcurrentHashMap<>())
				.computeIfAbsent(name, n -> findFieldDeep(bean.getClass(), n));
		if (f != null) {
			try {
				f.setAccessible(true);
				Object v = convert(value, f.getType());
				f.set(bean, v);
				return true;
			} catch (Exception ignored) {
			}
		}

		// Case-insensitive field fallback
		Field ci = findFieldIgnoreCaseDeep(bean.getClass(), name);
		if (ci != null) {
			try {
				ci.setAccessible(true);
				Object v = convert(value, ci.getType());
				ci.set(bean, v);
				return true;
			} catch (Exception ignored) {
			}
		}
		return false;
	}

	// ---------------------------------------------------------------------------
	// Public API — Method invocation / new instance
	// ---------------------------------------------------------------------------

	/**
	 * Invokes a method with no parameters.
	 * @param target non-null receiver
	 * @param methodName non-null method name
	 * @return result, or null for a void result or unresolved invocation
	 */
	public static Object invoke(Object target, String methodName) {
		return invoke(target, methodName, new Class<?>[0], new Object[0]);
	}

	/**
	 * Looks up a matching public signature, then falls back to declared methods.
	 * @param target non-null receiver
	 * @param methodName non-null method name
	 * @param argTypes parameter types used for lookup
	 * @param args arguments supplied to the chosen method
	 * @return result, or null for a void result or unresolved invocation
	 */
	public static Object invoke(Object target, String methodName, Class<?>[] argTypes, Object[] args) {
		Objects.requireNonNull(target);
		Objects.requireNonNull(methodName);
		try {
			Method m = target.getClass().getMethod(methodName, argTypes);
			m.setAccessible(true);
			return m.invoke(target, args);
		} catch (ReflectiveOperationException e) {
			// try declared (private) as fallback
			Method m = findDeclaredMethodDeep(target.getClass(), methodName, argTypes);
			if (m != null) {
				try {
					m.setAccessible(true);
					return m.invoke(target, args);
				} catch (ReflectiveOperationException ignored) {
				}
			}
			return null;
		}
	}

	/**
	 * Constructs an object using argument runtime types to select a constructor. A null
	 * or empty argument array selects the no-argument constructor.
	 * @param <T> constructed type
	 * @param type class to instantiate
	 * @param args constructor arguments
	 * @return the new instance
	 * @throws RuntimeException if construction fails
	 */
	public static <T> T newInstance(Class<T> type, Object... args) {
		try {
			if (args == null || args.length == 0) {
				Constructor<T> c = type.getDeclaredConstructor();
				c.setAccessible(true);
				return c.newInstance();
			}

			Class<?>[] sig = new Class<?>[args.length];
			for (int i = 0; i < args.length; i++) {
				sig[i] = (args[i] == null) ? Object.class : args[i].getClass();
			}

			Constructor<T> c = findDeclaredCtor(type, sig);
			if (c == null) {
				// try exact signature (may throw, which is fine)
				@SuppressWarnings("unchecked")
				Constructor<T> exact = (Constructor<T>) type.getDeclaredConstructor(sig);
				c = exact;
			}

			c.setAccessible(true);
			Object[] coerced = coerceArgs(args, c.getParameterTypes());
			return c.newInstance(coerced);
		} catch (Exception e) {
			throw new RuntimeException("Cannot instantiate " + type.getName(), e);
		}
	}

	// ---------------------------------------------------------------------------
	// Internals — caching, discovery, normalize
	// ---------------------------------------------------------------------------

	private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
	private static final Map<Class<?>, Map<String, MethodHandle>> GETTER_CACHE = new ConcurrentHashMap<>();
	private static final Map<Class<?>, Map<String, MethodHandle>> SETTER_CACHE = new ConcurrentHashMap<>();
	private static final Map<Class<?>, Map<String, Field>> FIELD_CACHE = new ConcurrentHashMap<>();

	private static MethodHandle findGetterMH(Class<?> clz, String name) {
		for (String n : nameCandidates(name)) {
			MethodHandle viaPd = findGetterMHByPropertyDescriptor(clz, n);
			if (viaPd != null)
				return viaPd;

			// Manual getX/isX
			String cap = capitalize(n);
			for (String mn : new String[] { "get" + cap, "is" + cap }) {
				try {
					Method m = clz.getMethod(mn);
					m.setAccessible(true);
					return LOOKUP.unreflect(m);
				} catch (NoSuchMethodException | IllegalAccessException ignored) {
				}
			}
			// Record accessor
			Method m = findPublicMethod(clz, n);
			if (m != null) {
				try {
					return LOOKUP.unreflect(m);
				} catch (IllegalAccessException ignored) {
				}
			}
		}
		return null;
	}

	private static MethodHandle findSetterMH(Class<?> clz, String name) {
		for (String n : nameCandidates(name)) {
			// via PropertyDescriptor
			try {
				for (PropertyDescriptor pd : Introspector.getBeanInfo(clz).getPropertyDescriptors()) {
					if (pd.getName().equals(n)) {
						Method m = pd.getWriteMethod();
						if (m != null) {
							m.setAccessible(true);
							return LOOKUP.unreflect(m);
						}
					}
				}
			} catch (Exception ignored) {
			}
			// manual setX
			String cap = capitalize(n);
			for (Method m : clz.getMethods()) {
				if (m.getName().equals("set" + cap) && m.getParameterCount() == 1) {
					try {
						m.setAccessible(true);
						return LOOKUP.unreflect(m);
					} catch (IllegalAccessException ignored) {
					}
				}
			}
		}
		return null;
	}

	private static MethodHandle findGetterMHByPropertyDescriptor(Class<?> clz, String n) {
		try {
			for (PropertyDescriptor pd : Introspector.getBeanInfo(clz).getPropertyDescriptors()) {
				if (pd.getName().equals(n)) {
					Method m = pd.getReadMethod();
					if (m != null) {
						m.setAccessible(true);
						return LOOKUP.unreflect(m);
					}
				}
			}
		} catch (Exception ignored) {
		}
		return null;
	}

	private static Field findFieldDeep(Class<?> clz, String name) {
		for (String n : nameCandidates(name)) {
			for (Class<?> c = clz; c != null && c != Object.class; c = c.getSuperclass()) {
				try {
					Field f = c.getDeclaredField(n);
					f.setAccessible(true);
					return f;
				} catch (NoSuchFieldException ignored) {
				}
			}
		}
		return null;
	}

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

	private static Method findPublicMethod(Class<?> clz, String name) {
		try {
			Method m = clz.getMethod(name);
			m.setAccessible(true);
			return m;
		} catch (NoSuchMethodException ignored) {
		}
		return null;
	}

	/** Best-effort constructor finder that tolerates boxing and nulls. */
	private static <T> Constructor<T> findDeclaredCtor(Class<T> clz, Class<?>[] sig) {
		for (Constructor<?> c : clz.getDeclaredConstructors()) {
			Class<?>[] params = c.getParameterTypes();
			if (params.length != sig.length)
				continue;

			boolean ok = true;
			for (int i = 0; i < params.length; i++) {
				Class<?> p = wrap(params[i]);
				Class<?> a = (sig[i] == Object.class) ? Object.class : wrap(sig[i]);
				// null arg (Object.class) kabul; diğerlerinde assignable olmalı
				if (sig[i] != Object.class && !p.isAssignableFrom(a)) {
					ok = false;
					break;
				}
			}
			if (ok) {
				@SuppressWarnings("unchecked")
				Constructor<T> typed = (Constructor<T>) c;
				return typed;
			}
		}
		return null;
	}

	private static Class<?> wrap(Class<?> t) {
		if (!t.isPrimitive())
			return t;
		if (t == int.class)
			return Integer.class;
		if (t == long.class)
			return Long.class;
		if (t == double.class)
			return Double.class;
		if (t == float.class)
			return Float.class;
		if (t == boolean.class)
			return Boolean.class;
		if (t == char.class)
			return Character.class;
		if (t == byte.class)
			return Byte.class;
		if (t == short.class)
			return Short.class;
		return t;
	}

	private static String capitalize(String s) {
		if (s == null || s.isEmpty())
			return s;
		char f = s.charAt(0);
		char up = Character.toUpperCase(f);
		return (up == f) ? s : (up + s.substring(1));
	}

	/** Convert actual args to target param types (numbers/booleans/strings). */
	private static Object[] coerceArgs(Object[] args, Class<?>[] paramTypes) {
		Object[] out = new Object[args.length];
		for (int i = 0; i < args.length; i++) {
			Object v = args[i];
			Class<?> target = paramTypes[i];
			out[i] = convert(v, target); // Reflectx.convert(...) zaten mevcut
		}
		return out;
	}

	private static Method findDeclaredMethodDeep(Class<?> clz, String name, Class<?>[] argTypes) {
		for (Class<?> c = clz; c != null && c != Object.class; c = c.getSuperclass()) {
			for (Method m : c.getDeclaredMethods()) {
				if (!m.getName().equals(name))
					continue;
				Class<?>[] params = m.getParameterTypes();
				if (params.length != argTypes.length)
					continue;

				boolean ok = true;
				for (int i = 0; i < params.length; i++) {
					Class<?> p = wrap(params[i]); // Reflectx.wrap(...) zaten mevcut
					Class<?> a = wrap(argTypes[i] == null ? Object.class : argTypes[i]);
					// arg tipi null ise (bilinmiyorsa) kabul et; aksi halde assignable olmalı
					if (argTypes[i] != null && !p.isAssignableFrom(a)) {
						ok = false;
						break;
					}
				}
				if (ok)
					return m;
			}
		}
		return null;
	}

	// name normalization

	private static List<String> nameCandidates(String original) {
		LinkedHashSet<String> out = new LinkedHashSet<>();
		out.add(original);
		String snake = toLowerCamelFromSeparated(original, '_');
		String kebab = toLowerCamelFromSeparated(original, '-');
		if (!snake.equals(original))
			out.add(snake);
		if (!kebab.equals(original))
			out.add(kebab);
		String stripped = original.replaceAll("[^A-Za-z0-9]+", " ").trim();
		if (!stripped.isEmpty())
			out.add(toLowerCamelFromWords(stripped));
		return new ArrayList<>(out);
	}

	private static String toLowerCamelFromSeparated(String s, char sep) {
		if (s.indexOf(sep) < 0)
			return s;
		String[] parts = s.split("\\Q" + sep + "\\E+");
		return toLowerCamel(parts);
	}

	private static String toLowerCamelFromWords(String s) {
		String[] parts = s.split("\\s+");
		return toLowerCamel(parts);
	}

	private static String toLowerCamel(String[] parts) {
		if (parts.length == 0)
			return "";
		StringBuilder sb = new StringBuilder(parts[0].toLowerCase(Locale.ROOT));
		for (int i = 1; i < parts.length; i++) {
			String p = parts[i];
			if (p.isEmpty())
				continue;
			sb.append(Character.toUpperCase(p.charAt(0)));
			if (p.length() > 1)
				sb.append(p.substring(1).toLowerCase(Locale.ROOT));
		}
		return sb.toString();
	}

	// ---------------------------------------------------------------------------
	// Basic conversions (extend as needed)
	// ---------------------------------------------------------------------------

	/**
	 * Best-effort conversion for primitives/wrappers/String/Number/Boolean.
	 *
	 * @param value value to use
	 * @param targetType target type for this operation
	 * @return the convert result
	 */
	public static Object convert(Object value, Class<?> targetType) {
		if (value == null)
			return null;
		if (targetType.isInstance(value))
			return value;
		if (targetType == String.class)
			return String.valueOf(value);

		if (Number.class.isAssignableFrom(targetType) || targetType.isPrimitive()) {
			String s = value.toString().trim();
			try {
				if (targetType == Integer.class || targetType == int.class)
					return Integer.valueOf(s);
				if (targetType == Long.class || targetType == long.class)
					return Long.valueOf(s);
				if (targetType == Double.class || targetType == double.class)
					return Double.valueOf(s);
				if (targetType == Float.class || targetType == float.class)
					return Float.valueOf(s);
				if (targetType == Short.class || targetType == short.class)
					return Short.valueOf(s);
				if (targetType == Byte.class || targetType == byte.class)
					return Byte.valueOf(s);
			} catch (NumberFormatException ignored) {
			}
		}

		if (targetType == Boolean.class || targetType == boolean.class) {
			String s = value.toString().trim().toLowerCase(Locale.ROOT);
			return s.equals("true") || s.equals("1") || s.equals("yes");
		}
		return value; // as-is fallback
	}

	// Records helper

	private static Object tryRecordAccessor(Object bean, String name) {
		Class<?> clz = bean.getClass();
		if (!clz.isRecord())
			return null;
		for (String candidate : nameCandidates(name)) {
			try {
				Method m = clz.getMethod(candidate);
				m.setAccessible(true);
				return m.invoke(bean);
			} catch (NoSuchMethodException ignored) {
			} catch (ReflectiveOperationException e) {
				return null;
			}
		}
		return null;
	}
}
