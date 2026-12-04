package com.approok.provider.core.sql.types;


/** Identifies a local or FTP-based storage source in provider settings. */
public enum SourceType {

	/** Local. */
	LOCAL(0), /** Ftp. */ FTP(1), /** Sftp. */ SFTP(2);

	/** Cached array of declared constants in declaration order. */
	public static final SourceType[] VALUES = SourceType.values();

	/** Value. */
	public final int value;

	SourceType(int value) {
		this.value = value;
	}

	/**
	 * Looks up the storage source using its numeric code.
	 *
	 * @param value storage source code
	 * @return matching source
	 * @throws IllegalArgumentException if the code is unknown
	 */
	public static SourceType of(int value) {

		for (SourceType sourceType : VALUES) {
			if (sourceType.value == value) {
				return sourceType;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate SourceType for the value [" + value + "].");
	}

}
