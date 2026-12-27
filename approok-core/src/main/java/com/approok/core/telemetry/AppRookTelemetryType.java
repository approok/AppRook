package com.approok.core.telemetry;

/**
 * AppRook view of the existing telemetry domains. Each constant is the original
 * {@link WiTelemetryType} enum value, including its identity, name and ordinal.
 * Use {@link #asEnum()} for a variable declared with this interface when passing
 * it to an enum parameter. Keep {@code WiTelemetryType.class} for enum class tokens.
 */
public sealed interface AppRookTelemetryType permits WiTelemetryType {

	/** Cluster. */
	WiTelemetryType CLUSTER = WiTelemetryType.CLUSTER;
	/** Event bus. */
	WiTelemetryType EVENTBUS = WiTelemetryType.EVENTBUS;
	/** TCP. */
	WiTelemetryType TCP = WiTelemetryType.TCP;
	/** HTTP. */
	WiTelemetryType HTTP = WiTelemetryType.HTTP;
	/** Cache. */
	WiTelemetryType CACHE = WiTelemetryType.CACHE;
	/** Queue worker. */
	WiTelemetryType QUEUE_WORKER = WiTelemetryType.QUEUE_WORKER;
	/** Authentication. */
	WiTelemetryType AUTH = WiTelemetryType.AUTH;

	/** {@return the domain name used by the telemetry JSON format} */
	String name();

	/** {@return the position in the original enum declaration} */
	int ordinal();

	/** {@return this domain as the enum accepted by producer and message APIs} */
	WiTelemetryType asEnum();

	/** {@return all domains in declaration order} */
	static WiTelemetryType[] values() {
		return WiTelemetryType.values();
	}

	/**
	 * Looks up a domain by its exact name.
	 * @param name domain name
	 * @return the corresponding enum constant
	 */
	static WiTelemetryType valueOf(String name) {
		return WiTelemetryType.valueOf(name);
	}
}
