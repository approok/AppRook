package com.approok.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Driver;
import java.sql.DriverPropertyInfo;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.Map;
import java.util.Properties;

import org.apache.commons.beanutils.PropertyUtilsBean;
import org.apache.commons.validator.routines.EmailValidator;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.appender.OutputStreamAppender;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.Test;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.couchbase.client.core.env.SecurityConfig;
import com.couchbase.client.java.env.ClusterEnvironment;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.async.ByteArrayFeeder;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.approok.core.json.Json;
import com.approok.provider.mssql.MsSQLConnectionOptions;
import com.approok.provider.postgresql.PgSQLConnectionOptions;
import com.approok.provider.postgresql.SslMode;

/** Offline compatibility checks; these tests never open database connections. */
class SecurityDependencyCompatibilityTest {

	@Test
	void jsonRoundTripPreservesDecimalScaleAndLargeIdentifiers() {
		Amount value = new Amount();
		value.amount = new BigDecimal("123456789012345678.123456");
		value.id = 9007199254740993L;
		Amount decoded = Json.decodeValue(Json.encodeToBuffer(value), Amount.class);
		assertEquals(value.amount, decoded.amount);
		assertEquals(value.id, decoded.id);
	}

	@Test
	void asyncJsonRejectsOversizedNumbersBeforeTheNextChunkArrives() throws Exception {
		JsonFactory factory = JsonFactory.builder().streamReadConstraints(
				StreamReadConstraints.builder().maxNumberLength(32).build()).build();
		try (var parser = factory.createNonBlockingByteArrayParser()) {
			ByteArrayFeeder feeder = (ByteArrayFeeder) parser.getNonBlockingInputFeeder();
			byte[] prefix = "{\"value\":".getBytes(StandardCharsets.UTF_8);
			feeder.feedInput(prefix, 0, prefix.length);
			while (parser.nextToken() != JsonToken.NOT_AVAILABLE) {
				// Drain the prefix before feeding the first numeric chunk.
			}
			byte[] chunk = "12345678".getBytes(StandardCharsets.UTF_8);
			assertThrows(StreamConstraintsException.class, () -> {
				for (int i = 0; i < 16; i++) {
					feeder.feedInput(chunk, 0, chunk.length);
					while (parser.nextToken() != JsonToken.NOT_AVAILABLE) {
						// No terminator or endOfInput: enforce the limit while streaming.
					}
				}
			});
		}
	}

	@Test
	void jwtClaimsRoundTripAndIncorrectSigningKeysAreRejected() {
		Algorithm signing = Algorithm.HMAC256("offline-signing-fixture");
		String token = JWT.create().withSubject("dependency-check")
				.withArrayClaim("roles", new String[] { "reader", "writer" }).sign(signing);
		var verified = JWT.require(signing).build().verify(token);
		assertEquals("dependency-check", verified.getSubject());
		assertEquals(Arrays.asList("reader", "writer"), verified.getClaim("roles").asList(String.class));
		assertThrows(JWTVerificationException.class,
				() -> JWT.require(Algorithm.HMAC256("different-fixture")).build().verify(token));
	}

	@Test
	void beanPropertyLookupCannotExposeEnumOrObjectClasses() {
		PropertyUtilsBean properties = new PropertyUtilsBean();
		assertThrows(NoSuchMethodException.class, () -> properties.getProperty(Choice.VALUE, "class"));
		assertThrows(NoSuchMethodException.class, () -> properties.getProperty(Choice.VALUE, "declaringClass"));
	}

	@Test
	void emailValidationKeepsItsPublicInputContract() {
		assertTrue(EmailValidator.getInstance().isValid("reader@example.com"));
		assertFalse(EmailValidator.getInstance().isValid("reader\r\n@example.com"));
	}

	@Test
	void logApiAndCoreWriteThroughTheConfiguredLayout() {
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		OutputStreamAppender appender = OutputStreamAppender.newBuilder().setName("offline-test")
				.setTarget(output).setLayout(PatternLayout.newBuilder().withPattern("%level %msg").build()).build();
		appender.start();
		try {
			appender.append(Log4jLogEvent.newBuilder().setLevel(Level.INFO)
					.setMessage(new SimpleMessage("dependency-check")).build());
			assertEquals("INFO dependency-check", output.toString(StandardCharsets.UTF_8));
		} finally {
			appender.stop();
		}
	}

	@Test
	void sqlServerDriverAcceptsProviderUrlWithoutWeakeningTls() throws Exception {
		MsSQLConnectionOptions options = new MsSQLConnectionOptions();
		options.setHost("db.example.invalid");
		options.setPort(1433);
		options.setDatabase("offline");
		options.buildURL();
		Properties properties = options.getConfigurationProperties();
		properties.setProperty("encrypt", "true");
		properties.setProperty("trustServerCertificate", "false");
		Class.forName("com.microsoft.sqlserver.jdbc.SQLServerDriver");
		Driver driver = DriverManager.getDriver(options.getConnectionURL());
		Map<String, String> settings = Arrays.stream(driver.getPropertyInfo(options.getConnectionURL(), properties))
				.collect(java.util.stream.Collectors.toMap(p -> p.name, p -> p.value == null ? "" : p.value));
		assertTrue("true".equalsIgnoreCase(settings.get("encrypt")));
		assertTrue("false".equalsIgnoreCase(settings.get("trustServerCertificate")));
	}

	@Test
	void postgresDriverAcceptsProviderUrlAndExplicitCertificateVerification() throws Exception {
		PgSQLConnectionOptions options = new PgSQLConnectionOptions();
		options.setHost("db.example.invalid");
		options.setPort(5432);
		options.setDatabase("offline");
		options.setSsl(true);
		options.setSslMode(SslMode.VERIFY_FULL);
		options.buildURL();
		Properties properties = options.getConfigurationProperties();
		Class.forName("org.postgresql.Driver");
		Driver driver = DriverManager.getDriver(options.getConnectionURL());
		assertTrue(driver.acceptsURL(options.getConnectionURL()));
		DriverPropertyInfo ssl = Arrays.stream(driver.getPropertyInfo(options.getConnectionURL(), properties))
				.filter(p -> p.name.equals("sslmode")).findFirst().orElseThrow();
		assertEquals("verify-full", ssl.value);
	}

	@Test
	void couchbaseEnvironmentInitializesItsRelocatedTlsStackWithoutConnecting() {
		ClusterEnvironment environment = ClusterEnvironment.builder()
				.securityConfig(SecurityConfig.enableTls(true)).build();
		try {
			assertTrue(environment.securityConfig().tlsEnabled());
		} finally {
			environment.shutdown();
		}
	}

	public static class Amount {
		public BigDecimal amount;
		public long id;
	}

	public enum Choice {
		VALUE
	}
}
