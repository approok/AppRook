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
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		EventBusApplication eventBusApplication = new EventBusApplication("test-send-mail",
				AppRookConfig.defaultConfig());

		SMTPConfig smtpConfig = SMTPConfig.create("smtp.gmail.com", 465).setUserName("info@finbind.com")
				.setPassword(java.util.Objects.requireNonNull(System.getenv("WILABS_SECRET")));

		SMTPProvider smtpProvider = SMTPProvider.create(eventBusApplication, smtpConfig);

		smtpProvider.sendTextMail("Test", "hello", "info@finbind.com",
				MailTarget.create().addTo("muharrem.ugurelli@agrafintech.com"), h -> {
					if (h.succeeded()) {
						System.out.println(h.result());
					}else {
						h.cause().printStackTrace();
					}
				});
	}

}
