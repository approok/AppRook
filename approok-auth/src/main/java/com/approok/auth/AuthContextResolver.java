package com.approok.auth;

import com.approok.core.app.WiApplication;
import com.approok.security.AuthContext;

/**
 * Finds the authentication context exposed by standalone or embedded applications.
 * An application implementing {@link AuthContext} supplies its own context directly.
 */
public final class AuthContextResolver {

	private AuthContextResolver() {
	}

	/**
	 * Reads the application's authentication context or its embedded context attribute.
	 * @param app application to inspect, possibly null
	 * @return the authentication context, or null when unavailable
	 */
	public static AuthContext resolve(WiApplication app) {
		if (app == null) {
			return null;
		}
		if (app instanceof AuthContext ctx) {
			return ctx;
		}
		// Fallback: embedded auth host may expose AuthContext via node attributes.
		Object v = app.getAttributes() != null ? app.getAttributes().get("authContext") : null;
		return v instanceof AuthContext ctx ? ctx : null;
	}

	/**
	 * Stores an embedded context on an application whose attributes are initialized.
	 * @param app embedding application, possibly null
	 * @param ctx context to expose to auth controllers
	 */
	public static void setAuthContext(WiApplication app, AuthContext ctx) {
		if (app == null) {
			return;
		}
		if (app.getAttributes() != null) {
			app.getAttributes().put("authContext", ctx);
		}
	}
}
