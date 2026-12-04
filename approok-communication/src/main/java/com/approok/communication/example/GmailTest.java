package com.approok.communication.example;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.auth.oauth2.Credential.AccessMethod;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.googleapis.services.CommonGoogleClientRequestInitializer;
import com.google.api.client.http.BasicAuthentication;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpRequestInitializer;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.util.Base64;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.GmailRequestInitializer;
import com.google.api.services.gmail.GmailScopes;
import com.google.api.services.gmail.model.Message;
import com.google.auth.Credentials;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.ServiceAccountCredentials;
import com.google.api.client.auth.oauth2.Credential;
import io.netty.handler.codec.http.HttpHeaderNames;

/* class to demonstrate use of Gmail list labels API */
/** Demonstrates obtaining Gmail labels through a configured API client. */
public class GmailTest {

	/** Creates a gmail test with default field values. */
	public GmailTest() {
	}
	/** Application name. */
	private static final String APPLICATION_NAME = "service.finbind.mail";
	/** Global instance of the JSON factory. */
	private static final JsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();
	/** Directory to store authorization tokens for this application. */
	private static final String TOKENS_DIRECTORY_PATH = "tokens";

	/**
	 * Global instance of the scopes required by this quickstart. If modifying these
	 * scopes, delete your previously saved tokens/ folder.
	 */
	private static final List<String> SCOPES = Arrays.asList(GmailScopes.GMAIL_SEND);
	private static final String CREDENTIALS_FILE_PATH = "resources/finbind-346910-047a7a11cbf0.json";

	/**
	 * Runs the standalone example with its application settings.
	 * @param args command-line arguments
	 * @throws IOException reading mail settings or submitting the test message fails
	 * @throws GeneralSecurityException authorization for the Gmail client cannot be initialized
	 */
	public static void main(String... args) throws IOException, GeneralSecurityException {
		// Build a new authorized API client service.
		final NetHttpTransport HTTP_TRANSPORT = GoogleNetHttpTransport.newTrustedTransport();
		InputStream in = new ByteArrayInputStream(Files.readAllBytes(Paths.get(CREDENTIALS_FILE_PATH)));
		GoogleCredentials c =GoogleCredentials.fromStream(in).createScoped(SCOPES); 
	
		Credential credential = new GoogleCredential.Builder()
                .setTransport(HTTP_TRANSPORT)
                .setJsonFactory(JSON_FACTORY)
                .setServiceAccountId("finbind-info@finbind-346910.iam.gserviceaccount.com")    // requesting the token
                .setServiceAccountPrivateKeyFromP12File(new File("resources/finbind-346910-bbe8858ff15b.p12"))
                .setServiceAccountScopes(SCOPES)    // see https://developers.google.com/gmail/api/auth/scopes
                .setServiceAccountUser("info@finbind.com")
                .build();  
		

		Gmail service = new Gmail.Builder(HTTP_TRANSPORT, JSON_FACTORY, credential)
                .setApplicationName("Application Name")
                .build();

	
		// Print the labels in the user's account.
		String user = "me";

		try {
			Properties props = new Properties();
			Session session = Session.getDefaultInstance(props, null);

			MimeMessage email = new MimeMessage(session);

			email.setFrom(new InternetAddress("info@finbind.com"));
			email.addRecipient(javax.mail.Message.RecipientType.TO,
					new InternetAddress("muharrem.ugurelli@agrafintech.com"));
			email.setSubject("test1");
			email.setText("test1");

			Message a = service.users().messages().send(user, createMessageWithEmail(email)).execute();

			System.out.println("Message id: " + a.getId());
			System.out.println(a.toPrettyString());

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