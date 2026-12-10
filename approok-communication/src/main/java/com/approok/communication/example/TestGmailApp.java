package com.approok.communication.example;

import java.nio.file.Path;

import com.approok.communication.GmailConfig;
import com.approok.communication.GmailProvider;
import com.approok.communication.MailTarget;

/** Demonstrates message submission through a Gmail provider. */
public class TestGmailApp {

	/** Creates a test gmail app with default field values. */
	public TestGmailApp() {
	}
	/**
	 * Runs the standalone example with its application settings.
	 * @param args service account ID, delegated sender, P12 key path, and recipient
	 */
	public static void main(String[] args) {
		if (args.length != 4) {
			throw new IllegalArgumentException("Usage: TestGmailApp <service-account-id> <sender> <p12-key-path> <recipient>");
		}

		String sender = args[1];
		MailTarget target = MailTarget.create().addTo(args[3]);
		GmailConfig gmailConfig = new GmailConfig();
		gmailConfig.setApplicationName("AppRook Gmail Example");
		gmailConfig.setServiceAccountId(args[0]);
		gmailConfig.setServiceAccountUser(sender);
		gmailConfig.setServiceAccountPrivateKeyFromP12File(Path.of(args[2]));

		GmailProvider gmailProvider = GmailProvider.create(gmailConfig);

		gmailProvider.sendTextMail("AppRook Gmail example", "This is a plain-text example message.", sender, target, h -> {
			if (h.succeeded()) {
				System.out.println(h.result());
			} else {
				h.cause().printStackTrace();
			}
		});

		String html = "<p>This is an HTML example message.</p>";
		gmailProvider.sendHtmlMail("AppRook Gmail HTML example", html, "This is an HTML example message.", sender, target, h -> {
			if (h.succeeded()) {
				System.out.println(h.result());
			} else {
				h.cause().printStackTrace();
			}
		});
	}

}
