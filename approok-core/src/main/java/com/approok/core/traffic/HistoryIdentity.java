package com.approok.core.traffic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Opaque identities for retained telemetry. Each input is length-delimited. */
public final class HistoryIdentity {
	private HistoryIdentity() {}

	/**
	 * Builds the history key for a listener from its configured identity.
	 *
	 * @param type the transport family
	 * @param kind the role of the listener
	 * @param host the configured bind host
	 * @param port the configured bind port
	 * @param path the configured local socket path
	 * @param tls the TLS settings or flag for the connection
	 * @param rootPath the path under which the listener serves requests
	 * @return the stable history identifier
	 */
	public static String listener(String type, String kind, boolean tls, String rootPath, String host, Integer port, String path) {
		String scope = hash(type, kind, Boolean.toString(tls), rootPath == null ? "" : rootPath);
		if (path != null) return path.isBlank() ? null : hash("listener", scope, path);
		return host == null || host.isBlank() || port == null || port <= 0
				? null : hash("listener", scope, host.toLowerCase(Locale.ROOT), Integer.toString(port));
	}

	/**
	 * Builds a stable key from ordered identity components.
	 *
	 * @param parts the components that distinguish one resource from another
	 * @return the derived key
	 */
	public static String hash(String... parts) {
		try {
			var digest = MessageDigest.getInstance("SHA-256");
			for (String part : parts) {
				byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
				digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));
				digest.update((byte) ':');
				digest.update(bytes);
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}
}
