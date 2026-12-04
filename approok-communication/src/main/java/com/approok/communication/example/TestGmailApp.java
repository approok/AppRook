package com.approok.communication.example;

import java.nio.file.Paths;

import com.approok.communication.GmailConfig;
import com.approok.communication.GmailProvider;
import com.approok.communication.MailTarget;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;

/** Demonstrates message submission through a Gmail provider. */
public class TestGmailApp {

	/** Creates a test gmail app with default field values. */
	public TestGmailApp() {
	}
	/**
	 * Runs the standalone example with its application settings.
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		EventBusApplication eventBusApplication = new EventBusApplication("test-send-mail",
				AppRookConfig.defaultConfig());

		GmailConfig gmailConfig = new GmailConfig();
		gmailConfig.setApplicationName("FinBind");
		gmailConfig.setServiceAccountId("finbind-info@finbind-346910.iam.gserviceaccount.com");
		gmailConfig.setServiceAccountUser("info@finbind.com");
		gmailConfig.setServiceAccountPrivateKeyFromP12File(Paths.get("resources/finbind-346910-bbe8858ff15b.p12"));
		
		GmailProvider gmailProvider = GmailProvider.create( gmailConfig);

		gmailProvider.sendTextMail("Test", "hello", "info@finbind.com",
				MailTarget.create().addTo("engin.yilmazturk@agrafintech.com"), h -> {
					if (h.succeeded()) {
						System.out.println(h.result());
					} else {
						h.cause().printStackTrace();
					}
				});
		
		String html ="<h1 >Sending Email</h1>";
		gmailProvider.sendHtmlMail("TestHtml", html, "hello 2", "info@finbind.com",
				MailTarget.create().addTo("muharrem.ugurelli@agrafintech.com"), h -> {
					if (h.succeeded()) {
						System.out.println(h.result());
					} else {
						h.cause().printStackTrace();
					}
				});
	}

}
