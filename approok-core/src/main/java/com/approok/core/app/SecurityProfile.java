package com.approok.core.app;

import java.util.Locale;
import java.util.regex.Pattern;

/** Selects the security profile used at application startup. */
public enum SecurityProfile {
	/** The default profile for deployments. */
	PRODUCTION,
	/** An explicit profile for local development. */
	DEVELOPMENT,
	/** An explicit migration profile. Any supported exceptions require their own settings. */
	LEGACY;

	private static final String ENVIRONMENT_KEY = "APPROOK_SECURITY_PROFILE";
	private static final Pattern ENVIRONMENT_REFERENCE = Pattern.compile("\\$ENV\\(([A-Za-z_][A-Za-z0-9_]*)\\)");

	/**
	 * Returns the profile selected for the application's deployment. Later changes to
	 * the application's runtime settings leave this selection intact.
	 *
	 * @param application the application that owns the deployment
	 * @return the validated deployment profile
	 * @throws IllegalStateException if deployment has not selected a profile
	 */
	public static SecurityProfile forDeployment(WiApplication application) {
		return application.deploymentSecurityProfile();
	}

	static SecurityProfile fromJson(String value) {
		if (value != null && value.startsWith("$ENV")) {
			var reference = ENVIRONMENT_REFERENCE.matcher(value);
			if (!reference.matches()) {
				throw new IllegalArgumentException("Invalid environment reference in securityProfile");
			}
			value = System.getenv(reference.group(1));
			if (value == null) {
				throw new IllegalArgumentException("Unresolved environment reference in securityProfile");
			}
		}
		return parse(value, "securityProfile");
	}

	static SecurityProfile resolve(SecurityProfile configured) {
		String value = System.getenv(ENVIRONMENT_KEY);
		if (value == null) {
			return configured == null ? PRODUCTION : configured;
		}
		SecurityProfile environment = parse(value, ENVIRONMENT_KEY);
		if (configured != null && configured != environment) {
			throw new IllegalArgumentException("Conflicting securityProfile and " + ENVIRONMENT_KEY + " selections");
		}
		return environment;
	}

	private static SecurityProfile parse(String value, String source) {
		if (value != null) {
			switch (value.toLowerCase(Locale.ROOT)) {
				case "production": return PRODUCTION;
				case "development": return DEVELOPMENT;
				case "legacy": return LEGACY;
				default: break;
			}
		}
		throw new IllegalArgumentException(source + " must specify Production, Development or Legacy");
	}
}
