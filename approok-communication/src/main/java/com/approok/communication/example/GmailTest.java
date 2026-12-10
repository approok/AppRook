package com.approok.communication.example;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Properties;

import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.Base64;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.GmailScopes;
import com.google.api.services.gmail.model.Message;

/** Demonstrates sending a message through the Gmail API. */
public class GmailTest {

	/** Creates a gmail test with default field values. */
	public GmailTest() {
	}
	/** Application name. */
	private static final String APPLICATION_NAME = "AppRook Gmail API Example";
	/** Global instance of the JSON factory. */
	private static final JsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();
	private static final List<String> SCOPES = List.of(GmailScopes.GMAIL_SEND);

	/**
	 * Runs the standalone example with its application settings.
	 * @param args service account ID, delegated sender, P12 key path, and recipient
	 * @throws IOException reading mail settings or submitting the test message fails
	 * @throws GeneralSecurityException authorization for the Gmail client cannot be initialized
	 */
	public static void main(String... args) throws IOException, GeneralSecurityException {
		if (args.length != 4) {
			throw new IllegalArgumentException("Usage: GmailTest <service-account-id> <sender> <p12-key-path> <recipient>");
		}

		String sender = args[1];
		String recipient = args[3];
		NetHttpTransport transport = GoogleNetHttpTransport.newTrustedTransport();
		Credential credential = new GoogleCredential.Builder()
				.setTransport(transport)
				.setJsonFactory(JSON_FACTORY)
				.setServiceAccountId(args[0])
				.setServiceAccountPrivateKeyFromP12File(new File(args[2]))
				.setServiceAccountScopes(SCOPES)
				.setServiceAccountUser(sender)
				.build();

		Gmail service = new Gmail.Builder(transport, JSON_FACTORY, credential)
				.setApplicationName(APPLICATION_NAME)
				.build();

		try {
			Session session = Session.getDefaultInstance(new Properties(), null);
			MimeMessage email = new MimeMessage(session);
			email.setFrom(new InternetAddress(sender));
			email.addRecipient(javax.mail.Message.RecipientType.TO, new InternetAddress(recipient));
			email.setSubject("AppRook Gmail example");
			email.setText("This is a message from the AppRook Gmail API example.");

			Message result = service.users().messages().send("me", createMessageWithEmail(email)).execute();
			System.out.println("Sent message ID: " + result.getId());
			System.out.println(result.toPrettyString());
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Serializes a JavaMail message for the Gmail API.
	 *
	 * @param emailContent message to serialize
	 * @return Gmail API message containing the serialized mail
	 * @throws MessagingException the operation reports {@code MessagingException}
	 * @throws IOException an I/O operation fails
	 */
	public static Message createMessageWithEmail(MimeMessage emailContent) throws MessagingException, IOException {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		emailContent.writeTo(buffer);
		byte[] bytes = buffer.toByteArray();
		String encodedEmail = Base64.encodeBase64URLSafeString(bytes);
		Message message = new Message();
		message.setRaw(encodedEmail);
		return message;
	}
}