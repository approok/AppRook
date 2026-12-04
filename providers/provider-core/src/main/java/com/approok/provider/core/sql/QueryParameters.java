package com.approok.provider.core.sql;

import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.net.URL;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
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
import java.time.ZoneOffset;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Mutable list of SQL parameter values. The convenience methods append positional
 * bindings. Supply a separate list for each queued operation when its values differ.
 * @author Muharrem Ugurelli / Wizadi
 */
public class QueryParameters extends ArrayList<QueryParameterValue> implements QueryParameter {

	/** Date style. */
	FormatStyle dateStyle;
	/** Pattern. */
	String pattern;

	/**
	 * Creates an empty parameter list with room reserved for the expected values.
	 *
	 * @param len initial capacity in entries
	 */
	public QueryParameters(int len) {
		super(len);
	}

	/**
	 * Creates a parameter list containing the supplied values in iteration order.
	 *
	 * @param collection ordered parameter values to copy
	 */
	public QueryParameters(Collection<QueryParameterValue> collection) {
		super(collection);
	}

	/**
	 * Get an object value at {@code pos}
	 *
	 * @param pos position of object in collection
	 * @return the value
	 */
	public QueryParameterValue getValue(int pos) {
		return get(pos);
	}

	@Override
	public List<QueryParameterValue> getValues() {
		return this;
	}

	@Override
	public QueryParameter addValue(Object value) {
		getValues().add(QueryParameterValue.any(value));
		return this;
	}

	@Override
	public QueryParameter addValue(Object value, JDBCType type) {
		getValues().add(QueryParameterValue.any(value, type));
		return this;
	}

	@Override
	public QueryParameter addValue(QueryParameterValue value) {
		getValues().add(value);
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link String}
	 * <p>
	 * SQLType : LONGNVARCHAR
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addString(String value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGVARCHAR));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Boolean}
	 * <p>
	 * SQLType : BOOLEAN
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBoolean(boolean value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.BOOLEAN));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Boolean} as number (0,1)
	 * <p>
	 * SQLType : BOOLEAN
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBooleanAsInt(boolean value) {
		getValues().add(QueryParameterValue.any(value ? 1 : 0, JDBCType.INTEGER));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Byte}
	 * <p>
	 * SQLType : TINYINT
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addByte(byte value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.TINYINT));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Short}
	 * <p>
	 * SQLType : SMALLINT
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addShort(short value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.SMALLINT));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Integer}
	 * <p>
	 * SQLType : INTEGER
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addInt(int value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.INTEGER));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Long}
	 * <p>
	 * SQLType : BIGINT
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addLong(long value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.BIGINT));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Float}
	 * <p>
	 * SQLType : REAL
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addFloat(float value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.REAL));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Double}
	 * <p>
	 * SQLType : DOUBLE
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addDouble(double value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.DOUBLE));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link BigDecimal}
	 * <p>
	 * SQLType : NUMERIC
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBigDecimal(BigDecimal value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.NUMERIC));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Byte[]}
	 * <p>
	 * SQLType : VARBINARY
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBytes(byte[] value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.VARBINARY));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Date}
	 * <p>
	 * SQLType : DATE
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addDate(Date value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.DATE));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link java.util.Date}
	 * <p>
	 * SQLType : DATE
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addJDate(java.util.Date value) {
		getValues().add(QueryParameterValue.any(new Date(value.getTime()), JDBCType.DATE));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link LocalDate}
	 * <p>
	 * SQLType : DATE
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addLocalDate(LocalDate value) {
		getValues().add(QueryParameterValue.any(Date.valueOf(value), JDBCType.DATE));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link LocalDateTime} Time UTC
	 * <p>
	 * SQLType : DATE
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addLocalDateTime(LocalDateTime value) {
		getValues().add(QueryParameterValue.any(Date.from(value.toInstant(ZoneOffset.UTC)), JDBCType.DATE));
		return this;
	}

	/**
	 * Converts the local clock reading to a JDBC time and appends it as {@link JDBCType#TIME}.
	 * @param value local time of day
	 * @return this parameter list
	 */
	@Override
	public QueryParameter addLocalTime(LocalTime value) {
		getValues().add(QueryParameterValue.any(Time.valueOf(value), JDBCType.TIME));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Time}
	 * <p>
	 * SQLType : TIME
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addTime(Time value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.TIME));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Timestamp}
	 * <p>
	 * SQLType : TIMESTAMP
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addTimeStamp(Timestamp value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.TIMESTAMP));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link InputStream}
	 * <p>
	 * SQLType : LONGVARCHAR
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addAsciiStream(InputStream value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGVARCHAR));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link InputStream}
	 * <p>
	 * SQLType : LONGVARBINARY
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBinaryStream(InputStream value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGVARBINARY));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Reader}
	 * <p>
	 * SQLType : LONGVARCHAR
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addCharacterStream(Reader value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGVARCHAR));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Array}
	 * <p>
	 * SQLType : ARRAY
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addArray(Array value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.ARRAY));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link java.sql.Ref}
	 * <p>
	 * SQLType : REF
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addRef(Ref value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.REF));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Blob}
	 * <p>
	 * SQLType : BLOB
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addBlob(Blob value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.BLOB));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link java.sql.Clob}
	 * <p>
	 * SQLType : BLOB
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addClob(Clob value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.CLOB));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link URL}
	 * <p>
	 * SQLType : DATALINK
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addUrl(URL value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.DATALINK));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link RowId}
	 * <p>
	 * SQLType : ROWID
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addRowId(RowId value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.ROWID));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link NClob}
	 * <p>
	 * SQLType : NCLOB
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addNClob(NClob value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.NCLOB));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link SQLXML}
	 * <p>
	 * SQLType : SQLXML
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addSQLXML(SQLXML value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.SQLXML));
		return this;
	}

	/**
	 * Add QueryParameterValue width {@link Reader}
	 * <p>
	 * SQLType : LONGNVARCHAR
	 *
	 * @param value value to use
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addNCharacterStream(Reader value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGNVARCHAR));
		return this;
	}

	/**
	 * Add QueryParameterValue width byte array
	 * <p>
	 * SQLType : LONGNVARCHAR
	 * 
	 * @param value will be encrypted
	 * @return {@link QueryParameterValue}
	 */
	@Override
	public QueryParameter addAndEncrypt(byte[] value) {
		getValues().add(QueryParameterValue.any(value, JDBCType.LONGNVARCHAR).setEncrypt(true));
		return this;
	}

	/**
	 * 
	 */
	private static final long serialVersionUID = 5483047085880317140L;

}
