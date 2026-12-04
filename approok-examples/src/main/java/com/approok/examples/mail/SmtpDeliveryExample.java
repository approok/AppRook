package com.approok.examples.mail;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.mail.Session;
import javax.mail.internet.MimeMessage;

import com.approok.communication.MailTarget;
import com.approok.communication.SMTPConfig;
import com.approok.communication.SMTPProvider;
import com.approok.examples.support.ExampleSupport;

/** Sends UTF-8 text through AppRook and verifies the MIME message captured over local SMTP. */
public final class SmtpDeliveryExample {

    private static final String CONFIG = "/examples/mail/smtp.json";
    private static final String HOST = "127.0.0.1";
    private static final String FROM = "sender@example.invalid";
    private static final String TO = "receiver@example.invalid";
    private static final int SOCKET_TIMEOUT_MILLIS = 5_000;

    private SmtpDeliveryExample() {
    }

    /**
     * Starts a one-message loopback receiver, sends mail through {@link SMTPProvider},
     * and checks the decoded subject, plain-text body and message ID.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if configuration, delivery, decoding or verification fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        String configuredSubject = settings.getString("subject", "");
        String subject = configuredSubject.trim();
        String body = settings.getString("body");
        if (subject.isBlank() || configuredSubject.contains("\r") || configuredSubject.contains("\n")
                || body == null || body.isEmpty()) {
            throw new IllegalArgumentException("Supply a non-blank, single-line subject and a non-empty body");
        }

        try (var worker = Executors.newVirtualThreadPerTaskExecutor();
                var listener = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            listener.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
            int port = listener.getLocalPort();
            var received = worker.submit(() -> receive(listener));
            // Commons Email needs populated authenticator fields even though this receiver offers no AUTH.
            var config = SMTPConfig.create(HOST, port).setSSLOnConnect(false)
                    .setUserName("smtp-fixture").setPassword(UUID.randomUUID().toString());
            var provider = SMTPProvider.create(null, config);
            String sentId = ExampleSupport.<String>await(reply ->
                    provider.sendTextMail(subject, body, FROM, MailTarget.create().addTo(TO), UTF_8, reply));

            var message = new MimeMessage(Session.getInstance(new Properties()),
                    new ByteArrayInputStream(received.get(SOCKET_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)));
            if (sentId == null || !sentId.equals(message.getMessageID())) {
                throw new IllegalStateException("The captured SMTP message ID differs from the send result");
            }
            if (!subject.equals(message.getSubject())) {
                throw new IllegalStateException("The decoded SMTP subject differs from the configured subject");
            }
            if (!message.isMimeType("text/plain") || !(message.getContent() instanceof String text)
                    || !bodyMatches(body, text)) {
                throw new IllegalStateException("The decoded SMTP body differs from the configured plain text");
            }
            System.out.println("SMTP subject verified: " + message.getSubject());
            System.out.println("SMTP body and message ID verified on " + HOST + ":" + port);
        }
    }

    // Implements the single SMTP dialogue used by the example and captures DATA for MIME decoding.
    private static byte[] receive(ServerSocket listener) throws IOException {
        try (listener; var connection = listener.accept()) {
            listener.close();
            connection.setSoTimeout(SOCKET_TIMEOUT_MILLIS);
            // Preserve the raw message octets when rebuilding SMTP lines.
            var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), ISO_8859_1));
            var output = new BufferedWriter(new OutputStreamWriter(connection.getOutputStream(), US_ASCII));
            reply(output, "220 localhost SMTP ready");
            String greeting = readLine(input);
            if (!greeting.startsWith("EHLO ") && !greeting.startsWith("HELO ")) {
                throw new IOException("Expected an SMTP greeting");
            }
            reply(output, "250 localhost");
            expect(input, "MAIL FROM:<" + FROM + ">");
            reply(output, "250 Sender accepted");
            expect(input, "RCPT TO:<" + TO + ">");
            reply(output, "250 Recipient accepted");
            expect(input, "DATA");
            reply(output, "354 End with <CRLF>.<CRLF>");

            var message = new ByteArrayOutputStream();
            for (String line = readLine(input); !".".equals(line); line = readLine(input)) {
                if (line.startsWith("..")) {
                    line = line.substring(1);
                }
                message.writeBytes(line.getBytes(ISO_8859_1));
                message.write('\r');
                message.write('\n');
            }
            reply(output, "250 Message received");
            expect(input, "QUIT");
            reply(output, "221 Closing connection");
            return message.toByteArray();
        }
    }

    private static String readLine(BufferedReader input) throws IOException {
        String line = input.readLine();
        if (line == null) {
            throw new EOFException("SMTP connection closed before the message was received");
        }
        return line;
    }

    private static void expect(BufferedReader input, String command) throws IOException {
        if (!command.equals(readLine(input))) {
            throw new IOException("Expected SMTP command " + command);
        }
    }

    private static void reply(BufferedWriter output, String line) throws IOException {
        output.write(line);
        output.write("\r\n");
        output.flush();
    }

    private static boolean bodyMatches(String expected, String actual) {
        String configured = normalizeNewlines(expected);
        String decoded = normalizeNewlines(actual);
        // SMTP can append a line ending to terminate the final DATA line.
        return configured.equals(decoded) || (!configured.endsWith("\n") && (configured + "\n").equals(decoded));
    }

    private static String normalizeNewlines(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
