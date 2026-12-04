
/**
 * WiLbas
 */
package com.approok.core;

/**
 * Helper class to check arguments of method
 * {@link java.util.Objects#requireNonNull(Object, String)}.
 */
public class Arguments {

	/** Creates a helper for argument validation. */
	public Arguments() {
	}

	/**
	 * Checks the argument is null
	 *
	 * @param arg argument to check
	 * @param message detail message
	 * @throws IllegalArgumentException if condition is null
	 */
	public static void checkIfNull(Object arg, String message) {
		if (arg == null) {
			throw new IllegalArgumentException(message);
		}
	}

	/**
	 * Checks the argument is not null and instance of the given class
	 * @param <T> Java type tested by the supplied class
	 *
	 *
	 * @param arg argument to check
	 * @param clazz   is the checked class for the given object class
	 * @param message detail message
	 * @throws IllegalArgumentException if condition is null
	 */
	public static <T> void checkInstance(Object arg, Class<T> clazz, String message) {

		if (arg == null || !(clazz.isInstance(arg)) ) {
			throw new IllegalArgumentException(message);
		}
	}

	/**
	 * Checks the argument via custom condition
	 * <p>
	 * if condition is null, throw {@link IllegalArgumentException} with the given
	 * message
	 * 
	 * @param condition condition which must be fulfilled
	 * @param message   detail message
	 * @throws IllegalArgumentException if condition is false
	 */
	public static void check(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}

	/**
	 * Checks the argument is within the given range
	 * <p>
	 * if number is not within to the given range, throw
	 * {@link IllegalArgumentException} with the given <code>
	 * A value outside the inclusive range causes an {@link IllegalArgumentException}.
	 * </code>
	 * 
	 * @param number  value to check
	 * @param min     minimum allowed value
	 * @param max     maximum allowed value
	 * @param message detail message
	 * @throws IllegalArgumentException if number is not within to the given range
	 */
	public static void range(long number, long min, long max, String message) {
		if (number < min || number > max) {
			throw new IllegalArgumentException(message);
		}
	}

	/**
	 * * Checks the argument is equals given object
	 * <p>
	 * if argument is not equals to the checkObj, throw
	 * {@link IllegalArgumentException} with the given message <code>
	 * 	!argument.equals(checkObj)  ? throw  {@link IllegalArgumentException}
	 * </code>
	 *
	 * @param argument argument to check
	 * @param checkObj expected value to compare against the argument
	 * @param message message used when the values differ
	 *
	 * @throws IllegalArgumentException if argument is not equals to the checkObj
	 */
	public static void equals(Object argument, Object checkObj, String message) {
		if (!argument.equals(checkObj)) {
			throw new IllegalArgumentException(message);
		}
	}

}
