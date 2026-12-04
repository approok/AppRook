package examples;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

import com.approok.core.tls.JksConfig;

final class StreamExampleFiles {

	private static final Path CERTIFICATES = Path.of("resources", "certs");
	static final File PUBLIC_KEY = CERTIFICATES.resolve("example-stream-public.pem").toFile();
	static final File PRIVATE_KEY = CERTIFICATES.resolve("example-stream-private.pem").toFile();

	private StreamExampleFiles() {
	}

	static JksConfig keyStore() {
		String password = System.getenv("APPROOK_EXAMPLE_TLS_PASSWORD");
		if (password == null) {
			password = System.getenv("WILABS_SECRET");
		}
		return new JksConfig().setKeySotoreFile(CERTIFICATES.resolve("example-tls.jks"))
				.setPassword(Objects.requireNonNull(password, "Set APPROOK_EXAMPLE_TLS_PASSWORD for the example keystore"));
	}

	static Path outputDirectory(int port) throws IOException {
		return Files.createDirectories(Path.of("stream-example-output", Integer.toString(port)));
	}

	static Path receivedFile(Path directory, String transferName) {
		return directory.resolve("received-" + Path.of(transferName).getFileName());
	}
}
