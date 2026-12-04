package com.approok.provider.core.sql;

import java.sql.JDBCType;
/**
 * This Class support a value type of {@link Object} and {@link JDBCType}
 * for unknown type values 
 * 
 * @author Muharrem Ugurelli / Wizadi
 *
 */

public class QueryParameterValue {

	private Object value;
	private JDBCType sqlType;
	private boolean plainText;
	private boolean json;
	private boolean jsonb;
	private boolean autoIncrement;
	private long autoIncrementStart;
	private boolean encrypt = false;
	/** Creates an untyped parameter holder with no value assigned. */
	public QueryParameterValue() {

	}

	/**
	 * Creates a typed SQL parameter.
	 *
	 * @param value value to bind, which may be {@code null}
	 * @param type JDBC type to use for binding
	 */
	public QueryParameterValue(Object value,JDBCType type) {
		this.value=value;
		this.sqlType=type;
	}
	
	/**
	 * Wraps a value and assigns the numeric JDBC type for instances of {@link Number}.
	 *
	 * @param value Java value to wrap
	 * @return parameter value to bind
	 */
	public static QueryParameterValue any(Object value) {
		QueryParameterValue parameterValue = new QueryParameterValue();
		if (value instanceof Number) {
			parameterValue.setSqlType(JDBCType.NUMERIC);
		}
		parameterValue.setValue(value);
		return parameterValue;
	}
	
	/**
	 * Creates a numeric parameter flagged for automatic increment.
	 *
	 * @param start initial numeric value
	 * @return parameter carrying the starting value
	 */
	public static QueryParameterValue autoIncrement(long start) {
		QueryParameterValue parameterValue = new QueryParameterValue();
		parameterValue.setSqlType(JDBCType.NUMERIC);
		parameterValue.setAutoIncrementStart(start);
		parameterValue.setAutoIncrement(true);
		return parameterValue;
	}
	
	/**
	 * Wraps a value with a caller-supplied JDBC type.
	 *
	 * @param value value to bind, which may be {@code null}
	 * @param type JDBC type to associate with the value
	 * @return typed parameter
	 */
	public static QueryParameterValue any(Object value,JDBCType type) {
		return new QueryParameterValue(value,type);
	}
	
	/**
	 * Wraps a value flagged as plain text for the SQL operation layer.
	 *
	 * @param value value used by the SQL operation layer
	 * @return parameter flagged as plain text
	 */
	public static QueryParameterValue plainText(Object value) {
		QueryParameterValue parameterValue = new QueryParameterValue();
		parameterValue.setValue(value);
		parameterValue.setPlainText(true);
		return parameterValue;
	}
	

	/**
	 * Wraps each supplied value in the order given.
	 *
	 * @param values ordered Java values to wrap
	 * @return parameters in the original input order
	 */
	public static QueryParameterValue[] any(Object... values) {
		QueryParameterValue[] resultParameterValues = new QueryParameterValue[values.length];
		for (int i = 0; i < values.length; i++) {
			resultParameterValues[i] = QueryParameterValue.any(values[i]);
		}
		return resultParameterValues;
	}


	/**
	 * Flags each supplied value as plain text for the SQL operation layer.
	 *
	 * @param values ordered values to mark as plain text
	 * @return parameters in the original input order
	 */
	public static QueryParameterValue[] plainText(Object... values) {
		QueryParameterValue[] resultParameterValues = new QueryParameterValue[values.length];
		for (int i = 0; i < values.length; i++) {
			resultParameterValues[i] = QueryParameterValue.plainText(values[i]);
		}
		return resultParameterValues;
	}
	

	/**
	 * Returns the value.
	 *
	 * @return the value
	 */
	public Object getValue() {
		return value;
	}

	/**
	 * Sets the value.
	 *
	 * @param value the value to set
	 */
	public void setValue(Object value) {
		this.value = value;
	}


	/**
	 * Tests whether plain text is set.
	 *
	 * @return the plainText
	 */
	public boolean isPlainText() {
		return plainText;
	}
	
	/**
	 * Tests whether jsonb is set.
	 *
	 * @return the jsonb
	 */
	public boolean isJsonb() {
		return jsonb;
	}
	
	/**
	 * Tests whether JSON is set.
	 *
	 * @return the json
	 */
	public boolean isJson() {
		return json;
	}

	/**
	 * Sets the plain text.
	 *
	 * @param plainText the plainText to set
	 */
	public void setPlainText(boolean plainText) {
		this.plainText = plainText;
	}
	
	/**
	 * Sets the jsonb.
	 *
	 * @param jsonb the jsonb to set
	 */
	public void setJsonB(boolean jsonb) {
		this.jsonb = jsonb;
	}
	
	/**
	 * Sets the JSON.
	 *
	 * @param json the json to set
	 */
	public void setJson(boolean json) {
		this.json = json;
	}


	/**
	 * Returns the SQL type.
	 *
	 * @return the sqlType
	 */
	public JDBCType getSqlType() {
		return sqlType;
	}

	/**
	 * Sets the SQL type.
	 *
	 * @param sqlType the sqlType to set
	 */
	public void setSqlType(JDBCType sqlType) {
		this.sqlType = sqlType;
	}

	/** {@return whether auto increment is set} */
	public boolean isAutoIncrement() {
		return autoIncrement;
	}

	/**
	 * Sets the auto increment.
	 *
	 * @param autoIncrement new auto increment
	 */
	public void setAutoIncrement(boolean autoIncrement) {
		this.autoIncrement = autoIncrement;
	}

	/** {@return the auto increment start} */
	public long getAutoIncrementStart() {
		return autoIncrementStart;
	}

	/**
	 * Sets the auto increment start.
	 *
	 * @param autoIncrementStart new auto increment start
	 */
	public void setAutoIncrementStart(long autoIncrementStart) {
		this.autoIncrementStart = autoIncrementStart;
	}

	/** {@return whether encrypt is set} */
	public boolean isEncrypt() {
		return encrypt;
	}

	/**
	 * Controls whether the provider should encrypt this parameter when binding.
	 *
	 * @param encrypt whether encryption is requested
	 * @return this query parameter value
	 */
	public QueryParameterValue setEncrypt(boolean encrypt) {
		this.encrypt = encrypt;
		return this;
	}

}
