package com.approok.provider.core.sql.types;

/**
 * AppRook connection types.
 * 
 * @author Muharrem Uğurelli
 *
 */
public enum ConnectionType {

	/** In milliseconds SQL. */
	MsSQL("MsSQL"), /** My SQL. */ MySQL("MyDQL"), /** Postgre SQL. */ PostgreSQL("PostgreSQL"),/** Yuga byte db. */ YugaByteDB("YugaByteDB"), /** Oracle. */ Oracle("Oracle"), /** Mongo db. */ MongoDB("MongoDB"),
	/** Couch base. */
	CouchBase("CouchBase"), /** Local file system. */ LocalFileSystem("LocalFileSystem"),
	/** Embedded SQLite. */
	SQLite("SQLite"),
	/** Redis key-value server. */
	Redis("Redis"),
	/** Valkey key-value server. */
	Valkey("Valkey"),
	/** MariaDB through MariaDB Connector/J. */
	MariaDB("MariaDB"),
	/** S3 and S3-compatible object storage. */
	S3("S3"),
	/** Elasticsearch log search. */
	Elasticsearch("Elasticsearch"),
	/** Embedded DuckDB analytics. */
	DuckDB("DuckDB"),
	/** H2 through its JDBC driver. */
	H2("H2"),
	/** ClickHouse analytics through JDBC. */
	ClickHouse("ClickHouse"),
	/** CockroachDB through the PostgreSQL wire protocol. */
	CockroachDB("CockroachDB"),
	/** Apache Cassandra through the native CQL protocol. */
	Cassandra("Cassandra"),
	/** Google BigQuery through the Google JDBC driver. */
	BigQuery("BigQuery"),
	/** Snowflake through its JDBC driver. */
	Snowflake("Snowflake");

	private final String mValue;

	ConnectionType(String string) {
		this.mValue = string;

	}

	/** {@return the value} */
	public String getValue() {
		return mValue;
	}

}
