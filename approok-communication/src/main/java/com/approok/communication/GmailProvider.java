package com.approok.communication;

import com.google.api.client.auth.oauth2.Credential;
import com.google.api.client.googleapis.auth.oauth2.GoogleCredential;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.model.Message;
import com.google.common.io.BaseEncoding;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import org.apache.commons.mail.EmailAttachment;

import javax.mail.MessagingException;
import javax.mail.Multipart;
import javax.mail.Session;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Properties;

/**
 * Sends via the Gmail API using an initialized service. Mail submissions run on the
 * calling thread. Attachment sends read the paths supplied by the attachment objects.
 * Keep files available until the callback runs.
 */
public class GmailProvider implements MailProvider {

	/** Creates a Gmail provider before API initialization. */
	public GmailProvider() {
	}

	private Context context;
	private GmailConfig gmailConfig;
	private Gmail service;

	/**
	 * Creates a provider and attempts to initialize the Gmail service. An initialization
	 * failure is logged and can leave the service unset.
	 * @param gmailConfig service-account and application settings
	 * @return the provider
	 */
	public static GmailProvider create(GmailConfig gmailConfig) {
		GmailProvider provider = new GmailProvider();
		provider.setGmailConfig(gmailConfig);
		provider.initService();
		return provider;
	}

	@SuppressWarnings("deprecation")
	private void initService() {
		try {
			final NetHttpTransport HTTP_TRANSPORT = GoogleNetHttpTransport.newTrustedTransport();
			JsonFactory JSON_FACTORY = GsonFactory.getDefaultInstance();

			Credential credential = new GoogleCredential.Builder()
					.setTransport(HTTP_TRANSPORT).setJsonFactory(JSON_FACTORY)
					.setServiceAccountId(getGmailConfig().getServiceAccountId())
					.setServiceAccountPrivateKeyFromP12File(getGmailConfig().getServiceAccountPrivateKeyFromP12File().toFile())
					.setServiceAccountScopes(getGmailConfig().getScopes())
					.setServiceAccountUser(getGmailConfig().getServiceAccountUser())
					.build();

			setService(new Gmail.Builder(HTTP_TRANSPORT, JSON_FACTORY, credential).setApplicationName(getGmailConfig().getApplicationName()).build());

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Serializes a MIME message into the base64url representation used by Gmail.
	 * @param emailContent complete JavaMail message
	 * @return the Gmail request body
	 * @throws MessagingException if JavaMail cannot serialize the message
	 * @throws IOException if writing the message fails
	 */
	public static Message createMessageWithEmail(MimeMessage emailContent) throws MessagingException, IOException {
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		emailContent.writeTo(buffer);
		byte[] bytes = buffer.toByteArray();
		String encodedEmail = BaseEncoding.base64Url().encode(bytes);
		Message message = new Message();
		message.setRaw(encodedEmail);
		return message;
	}

	private MimeMessage createMimeMessage(String subject, String from, MailTarget mailTarget) throws Exception {
		try {
			Properties props = new Properties();
			Session session = Session.getDefaultInstance(props, null);
			MimeMessage email = new MimeMessage(session);
			email.setFrom(from);
			for (String to : mailTarget.getTo()) {
				email.addRecipient(javax.mail.Message.RecipientType.TO, new InternetAddress(to));
			}
			if (mailTarget.getCc() != null) {
				for (String cc : mailTarget.getCc()) {
					email.addRecipient(javax.mail.Message.RecipientType.CC, new InternetAddress(cc));
				}
			}
			if (mailTarget.getBcc() != null) {
				for (String bcc : mailTarget.getBcc()) {
					email.addRecipient(javax.mail.Message.RecipientType.BCC, new InternetAddress(bcc));
				}
			}
			email.setSubject(subject);
			return email;
		} catch (Exception e) {
			throw e;
		}

	}

	@Override
	public void sendTextMail(String subject, String mailBody, String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
		try {
			MimeMessage email = createMimeMessage(subject, from, mailTarget);
			email.setContent(mailBody, "text/plain; charset=" + charset.name());
			Message message = service.users().messages().send(from, createMessageWithEmail(email)).execute();
			handler.handle(Future.succeededFuture(message.getId()));

		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}
	}

	private void sendMailWithAttachments(String subject, String mailBody, List<EmailAttachment> attachments,
			String from, MailTarget mailTarget, String mimeType, Handler<AsyncResult<String>> handler) {
		try {

			MimeMessage email = createMimeMessage(subject, from, mailTarget);
			Multipart multipart = new MimeMultipart();
			MimeBodyPart mimeBodyPart = new MimeBodyPart();
			mimeBodyPart.setContent(mailBody, mimeType);
			multipart.addBodyPart(mimeBodyPart);

			for (EmailAttachment emailAttachment : attachments) {
				mimeBodyPart = new MimeBodyPart();
				mimeBodyPart.attachFile(emailAttachment.getPath());
				multipart.addBodyPart(mimeBodyPart);
			}

			email.setContent(multipart);

			Message message = service.users().messages().send(from, createMessageWithEmail(email)).execute();
			handler.handle(Future.succeededFuture(message.getId()));

		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}

	}

	@Override
	public void sendTextMailWithAttachments(String subject, String mailBody, List<EmailAttachment> attachments, String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
		sendMailWithAttachments(subject, mailBody, attachments, from, mailTarget, "text/plain; charset=" + charset.name(), handler);
	}

	@Override
	public void sendHtmlMail(String subject, String htmlMailBody, String alternativeTextBody, String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
		try {

			MimeMessage email = createMimeMessage(subject, from, mailTarget);
			email.setContent(htmlMailBody, "text/html; charset=" + charset.name());
			Message message = service.users().messages().send(from, createMessageWithEmail(email)).execute();
			handler.handle(Future.succeededFuture(message.getId()));

		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}
	}

	@Override
	public void sendHtmlMailWithAttachments(String subject, String htmlMailBody, String alternativeTextBody, List<EmailAttachment> attachments, String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
		sendMailWithAttachments(subject, htmlMailBody, attachments, from, mailTarget, "text/html; charset=" + charset.name(), handler);
	}

	@Override
	public Context getContext() {
		return context;
	}

	@Override
	public void setContext(Context context) {
		this.context = context;

	}

	/** {@return the stored Gmail configuration} */
	public GmailConfig getGmailConfig() {
		return gmailConfig;
	}

	/**
	 * Stores settings for service initialization. This setter leaves an already built service unchanged.
	 * @param gmailConfig replacement settings
	 */
	public void setGmailConfig(GmailConfig gmailConfig) {
		this.gmailConfig = gmailConfig;
	}

	/** {@return the initialized Gmail service, or null if unavailable} */
	public Gmail getService() {
		return service;
	}

	/**
	 * Supplies the service used for mail submissions.
	 * @param service configured Gmail service
	 */
	public void setService(Gmail service) {
		this.service = service;
	}

}
