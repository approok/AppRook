package com.approok.provider.core.sql;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.JDBCType;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.RowId;
import java.sql.SQLXML;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;

/**
 * Ordered values bound to SQL placeholders. Build them in placeholder order before
 * submitting work. Use an explicit JDBC type for values that require typed nulls.
 * @author Muharrem U�urelli / Wizadi
 */
public interface QueryParameter {

	/**
	 * Creates a list from the supplied parameter input. Values are appended in placeholder order.
	 *
	 * @param parameter value or ordered values for the SQL placeholders
	 * @return new mutable parameter list
	 */
	static QueryParameter of(Object parameter) {
		QueryParameters parameters = new QueryParameters(1);
		parameters.add(QueryParameterValue.any(parameter));
		return parameters; 
	}

	/**
	 * Creates a list from the supplied parameter input. Values are appended in placeholder order.
	 *
	 * @param parameter value or ordered values for the SQL placeholders
	 * @return new mutable parameter list
	 */
	static QueryParameter of(Object... parameter) {
		QueryParameters parameters = new QueryParameters(1);
		parameters.addAll(Arrays.asList(QueryParameterValue.any(parameter)));
		return parameters;
	}

	/**
	 * Creates a list from the supplied parameter input. Values are appended in placeholder order.
	 *
	 * @param parameter value or ordered values for the SQL placeholders
	 * @return new mutable parameter list
	 */
	static QueryParameter of(QueryParameterValue parameter) {
		QueryParameters parameters = new QueryParameters(1);
		parameters.add(parameter);
		return parameters;
	}

	/**
	 * Creates a list from the supplied parameter input. Values are appended in placeholder order.
	 *
	 * @param parameter value or ordered values for the SQL placeholders
	 * @return new mutable parameter list
	 */
	static QueryParameter of(QueryParameterValue... parameter) {
		QueryParameters parameters = new QueryParameters(parameter.length);
		parameters.addAll(Arrays.asList(parameter));
		return parameters;
	}

	/** {@return a mutable empty parameter list} */
	static QueryParameter create() {
		return new QueryParameters(0);
	}

	/**
	 * Reads a parameter by zero-based position.
	 * @param pos parameter index in the list
	 * @return parameter at that index
	 * @throws IndexOutOfBoundsException if the position is outside the list
	 */
	QueryParameterValue getValue(int pos);

	/** {@return the ordered backing parameter list in the standard implementation} */
	List<QueryParameterValue> getValues();

	/**
	 * Appends a value for the next SQL placeholder.
	 *
	 * @param value value or typed parameter to append
	 * @return this parameter list
	 */
	QueryParameter addValue(QueryParameterValue value);

	/**
	 * Appends a value for the next SQL placeholder.
	 *
	 * @param value value or typed parameter to append
	 * @return this parameter list
	 */
	QueryParameter addValue(Object value);

	/**
	 * Appends a value with a supplied JDBC type.
	 * @param value value to bind, possibly null
	 * @param type JDBC parameter type
	 * @return this parameter list
	 */
	QueryParameter addValue(Object value, JDBCType type);

	/**
	 * Appends a text for the next SQL placeholder.
	 *
	 * @param value text to bind
	 * @return this parameter list
	 */
	QueryParameter addString(String value);

	/**
	 * Appends a binary value marked for encryption when bound for the next SQL placeholder.
	 *
	 * @param value binary value marked for encryption when bound to bind
	 * @return this parameter list
	 */
	QueryParameter addAndEncrypt(byte[] value);

	/**
	 * Appends a boolean for the next SQL placeholder.
	 *
	 * @param value boolean to bind
	 * @return this parameter list
	 */
	QueryParameter addBoolean(boolean value);
	
	/**
	 * Appends a boolean represented as an integer for the next SQL placeholder.
	 *
	 * @param value boolean represented as an integer to bind
	 * @return this parameter list
	 */
	QueryParameter addBooleanAsInt(boolean value);

	/**
	 * Appends a byte for the next SQL placeholder.
	 *
	 * @param value byte to bind
	 * @return this parameter list
	 */
	QueryParameter addByte(byte value);

	/**
	 * Appends a short integer for the next SQL placeholder.
	 *
	 * @param value short integer to bind
	 * @return this parameter list
	 */
	QueryParameter addShort(short value);

	/**
	 * Appends an integer for the next SQL placeholder.
	 *
	 * @param value integer to bind
	 * @return this parameter list
	 */
	QueryParameter addInt(int value);

	/**
	 * Appends an integer value for the next placeholder.
	 * @param value long to bind
	 * @return this parameter list
	 */
	QueryParameter addLong(long value);

	/**
	 * Appends a single-precision number for the next SQL placeholder.
	 *
	 * @param value single-precision number to bind
	 * @return this parameter list
	 */
	QueryParameter addFloat(float value);

	/**
	 * Appends a double-precision number for the next SQL placeholder.
	 *
	 * @param value double-precision number to bind
	 * @return this parameter list
	 */
	QueryParameter addDouble(double value);

	/**
	 * Appends a byte array for the next SQL placeholder.
	 *
	 * @param value byte array to bind
	 * @return this parameter list
	 */
	QueryParameter addBytes(byte[] value);

	/**
	 * Appends a SQL date for the next SQL placeholder.
	 *
	 * @param value SQL date to bind
	 * @return this parameter list
	 */
	QueryParameter addDate(java.sql.Date value);

	/**
	 * Appends a Java date for the next SQL placeholder.
	 *
	 * @param value Java date to bind
	 * @return this parameter list
	 */
	QueryParameter addJDate(java.util.Date value);

	/**
	 * Appends a local date for the next SQL placeholder.
	 *
	 * @param value local date to bind
	 * @return this parameter list
	 */
	QueryParameter addLocalDate(LocalDate value);

	/**
	 * Appends a local date and time for the next SQL placeholder.
	 *
	 * @param value local date and time to bind
	 * @return this parameter list
	 */
	QueryParameter addLocalDateTime(LocalDateTime value);

	/**
	 * Appends a SQL time for the next SQL placeholder.
	 *
	 * @param value SQL time to bind
	 * @return this parameter list
	 */
	QueryParameter addTime(Time value);

	/**
	 * Appends a local time for the next SQL placeholder.
	 *
	 * @param value local time to bind
	 * @return this parameter list
	 */
	QueryParameter addLocalTime(LocalTime value);

	/**
	 * Appends a SQL timestamp for the next SQL placeholder.
	 *
	 * @param value SQL timestamp to bind
	 * @return this parameter list
	 */
	QueryParameter addTimeStamp(Timestamp value);

	/**
	 * Appends an ASCII input stream for the next SQL placeholder.
	 *
	 * @param value ASCII input stream to bind
	 * @return this parameter list
	 */
	QueryParameter addAsciiStream(InputStream value);

	/**
	 * Appends a binary input stream for the next SQL placeholder.
	 *
	 * @param value binary input stream to bind
	 * @return this parameter list
	 */
	QueryParameter addBinaryStream(InputStream value);

	/**
	 * Appends an arbitrary-precision decimal for the next SQL placeholder.
	 *
	 * @param value arbitrary-precision decimal to bind
	 * @return this parameter list
	 */
	QueryParameter addBigDecimal(BigDecimal value);

	/**
	 * Appends a character reader for the next SQL placeholder.
	 *
	 * @param value character reader to bind
	 * @return this parameter list
	 */
	QueryParameter addCharacterStream(Reader value);

	/**
	 * Appends a JDBC array for the next SQL placeholder.
	 *
	 * @param value JDBC array to bind
	 * @return this parameter list
	 */
	QueryParameter addArray(Array value);

	/**
	 * Appends a JDBC reference for the next SQL placeholder.
	 *
	 * @param value JDBC reference to bind
	 * @return this parameter list
	 */
	QueryParameter addRef(Ref value);

	/**
	 * Appends a JDBC binary large object for the next SQL placeholder.
	 *
	 * @param value JDBC binary large object to bind
	 * @return this parameter list
	 */
	QueryParameter addBlob(Blob value);

	/**
	 * Appends a JDBC character large object for the next SQL placeholder.
	 *
	 * @param value JDBC character large object to bind
	 * @return this parameter list
	 */
	QueryParameter addClob(Clob value);

	/**
	 * Appends an URL for the next SQL placeholder.
	 *
	 * @param value URL to bind
	 * @return this parameter list
	 */
	QueryParameter addUrl(URL value);

	/**
	 * Appends a JDBC row identifier for the next SQL placeholder.
	 *
	 * @param value JDBC row identifier to bind
	 * @return this parameter list
	 */
	QueryParameter addRowId(RowId value);

	/**
	 * Appends a JDBC national character large object for the next SQL placeholder.
	 *
	 * @param value JDBC national character large object to bind
	 * @return this parameter list
	 */
	QueryParameter addNClob(NClob value);

	/**
	 * Appends a JDBC XML value for the next SQL placeholder.
	 *
	 * @param value JDBC XML value to bind
	 * @return this parameter list
	 */
	QueryParameter addSQLXML(SQLXML value);

	/**
	 * Appends a national character reader for the next SQL placeholder.
	 *
	 * @param value national character reader to bind
	 * @return this parameter list
	 */
	QueryParameter addNCharacterStream(Reader value);

	/**
	 * Returns the stored value as the requested reference type, or null for a null entry or value.
	 *
	 * @param <T> type of the value handled by this API
	 * @param type type for this operation
	 * @param pos zero-based position
	 * @throws IllegalArgumentException if the type is null, primitive or incompatible with the value
	 * @throws IndexOutOfBoundsException if the position is outside the list
	 * @return the get result
	 */
	default <T> T get(Class<T> type, int pos) {
		Object value = storedValue(type, pos);
		if (value != null && !type.isInstance(value)) {
			throw new IllegalArgumentException("mismatched type [" + type.getTypeName()
					+ "] for the value of type [" + value.getClass().getTypeName() + "]");
		}
		return type.cast(value);
	}

	/**
	 * Returns the stored array with the exact reference component type, or null for a null entry or value.
	 *
	 * @param <T> type of the value handled by this API
	 * @param type type for this operation
	 * @param pos zero-based position
	 * @throws IllegalArgumentException if the type is null or primitive, or the value is not an array of that component type
	 * @throws IndexOutOfBoundsException if the position is outside the list
	 * @return the values
	 */
	@SuppressWarnings("unchecked")
	default <T> T[] getValues(Class<T> type, int pos) {
		Object value = storedValue(type, pos);
		if (value != null && value.getClass().getComponentType() != type) {
			throw new IllegalArgumentException("mismatched array element type [" + type.getTypeName()
					+ "] for the value of type [" + value.getClass().getTypeName() + "]");
		}
		return (T[]) value;
	}

	private Object storedValue(Class<?> type, int pos) {
		if (type == null) {
			throw new IllegalArgumentException("type can not be null");
		}
		if (type.isPrimitive()) {
			throw new IllegalArgumentException("type must be a reference type, got " + type.getTypeName());
		}
		QueryParameterValue parameter = getValue(pos);
		return parameter == null ? null : parameter.getValue();
	}

	/**
	 * Returns the size result.
	 *
	 * @return the {@link QueryParameter} size
	 */
	int size();

	/** Removes all values from the parameter list. */
	void clear();

}
