package com.approok.provider;

import com.approok.core.Context;
import com.approok.provider.core.sql.types.ConnectionType;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Builds a configured provider of a selected backend family.
 * @param <T> built provider type
 */
public interface DataSourceProviderBuilder<T> {

	/** {@return a fresh JDBC provider builder} */
	public static SQLProviderBuilder sqlProvider() {
		return new SQLProviderBuilder();
	}

	/** {@return a fresh non-JDBC provider builder} */
	public static NoSQLProviderBuilder noSqlProvider() {
		return new NoSQLProviderBuilder();
	}

	/** {@return a fresh log search provider builder} */
	public static LogSearchProviderBuilder logSearchProvider() {
		return new LogSearchProviderBuilder();
	}

	/** {@return a fresh key-value provider builder} */
	public static KeyValueProviderBuilder keyValueProvider() {
		return new KeyValueProviderBuilder();
	}

	/** {@return a fresh object storage provider builder} */
	public static ObjectStorageProviderBuilder objectStorageProvider() {
		return new ObjectStorageProviderBuilder();
	}

	/** {@return a fresh filesystem provider builder} */
	public static FileSystemProviderBuilder fileSystemProvider() {
		return new FileSystemProviderBuilder();
	}

	/**
	 * Creates a provider from the currently selected backend settings.
	 * @param handler receives the provider or a reported construction failure
	 */
	public abstract void build(Handler<AsyncResult<T>> handler);

	/** {@return the provider connection type} */
	public ConnectionType getConnectionType();

	/**
	 * Selects the backend the builder should instantiate.
	 * @param connectionType backend supported by the concrete builder
	 * @return this builder
	 */
	public DataSourceProviderBuilder<T> setConnectionType(ConnectionType connectionType);

	/** {@return the hosting AppRook context} */
	public Context getContext();

	/**
	 * Associates the provider with an application context.
	 * @param context owning application context
	 * @return this builder
	 */
	public DataSourceProviderBuilder<T> setContext(Context context);

}
