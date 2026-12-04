package examples;

import java.nio.file.Files;
import java.nio.file.Path;

/** Shared TLS fixture settings for the legacy AppRook command-line examples. */
public final class ExampleTls {

	/** Alias created by the example keystore generator. */
	public static final String ALIAS = "approok-example";
	private static final String PASSWORD_ENV = "APPROOK_EXAMPLE_TLS_PASSWORD";

	private ExampleTls() {
	}

	/** {@return the generated TLS keystore path relative to the example working directory} */
	public static Path keyStore() {
		Path keyStore = Path.of("resources", "certs", "example-tls.jks");
		if (!Files.isRegularFile(keyStore)) {
			throw new IllegalStateException("Generate the local example keystore with resources/KeyStore.cmd.");
		}
		return keyStore;
	}

	/** {@return the operator-provided password for the example TLS fixture} */
	public static String password() {
		String password = System.getenv(PASSWORD_ENV);
		if (password == null || password.isBlank()) {
			password = System.getenv("WILABS_SECRET");
		}
		if (password == null || password.isBlank()) {
			throw new IllegalStateException("Set " + PASSWORD_ENV + " before running a TLS example.");
		}
		return password;
	}
}
