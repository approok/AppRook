package com.approok.core.type;

/** Identifies the proxying mode requested by a network client. */
public enum ProxyType {
	/**
	 * HTTP CONNECT ssl proxy
	 */
	HTTP,
	/**
	 * SOCKS4/4a tcp proxy
	 */
	SOCKS4,
	/**
	 * SOCSK5 tcp proxy
	 */
	SOCKS5
}
