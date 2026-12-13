package com.approok.communication.example;

import com.approok.communication.MailTarget;
import com.approok.communication.SMTPConfig;
import com.approok.communication.SMTPProvider;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;

/** Demonstrates message submission through an SMTP provider. */
public class TestSMTPApp {

	/** Creates a test SMTP app with default field values. */
	public TestSMTPApp() {
	}

	/**
	 * Runs the standalone example with its application settings.
	 * @param args SMTP host, username, sender, and recipient
	 */
	public static void main(String[] args) {
		if (args.length != 4) {
			throw new IllegalArgumentException("Usage: TestSMTPApp <host> <username> <sender> <recipient>");
		}

		SMTPConfig smtpConfig = SMTPConfig.create(args[0], 465).setUserName(args[1])
				.setPassword(java.util.Objects.requireNonNull(System.getenv("WILABS_SECRET"),
						"Set WILABS_SECRET to the SMTP password."));
		EventBusApplication eventBusApplication = new EventBusApplication("approok-smtp-example",
				AppRookConfig.defaultConfig());
		SMTPProvider smtpProvider = SMTPProvider.create(eventBusApplication, smtpConfig);

		smtpProvider.sendTextMail("AppRook SMTP example", "This is a plain-text example message.", args[2],
				MailTarget.create().addTo(args[3]), h -> {
					if (h.succeeded()) {
						System.out.println(h.result());
					} else {
						h.cause().printStackTrace();
					}
				});
	}

}
