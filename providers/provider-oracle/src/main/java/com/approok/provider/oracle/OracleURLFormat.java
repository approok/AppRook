package com.approok.provider.oracle;

/** Selects the Oracle connection naming format used by the pool configuration. */
public enum OracleURLFormat {

	/** Ez connect. */
	EZ_Connect("EZConnect"), /** Tns URL. */ TNS_URL("TNS_URL"), /** Tns alias. */ TNS_ALIAS("TNS_ALIAS");

	private final String mValue;

	OracleURLFormat(String string) {
		this.mValue = string;

	}

	/** {@return the value} */
	public String getValue() {
		return mValue;
	}
}
