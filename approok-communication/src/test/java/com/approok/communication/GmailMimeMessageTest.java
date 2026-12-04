package com.approok.communication;

import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.gmail.Gmail;
import com.google.api.services.gmail.model.Message;
import org.junit.jupiter.api.Test;

import javax.mail.Session;
import javax.mail.internet.ContentType;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GmailMimeMessageTest {
    private final MockHttpTransport transport = new MockHttpTransport.Builder()
            .setLowLevelHttpResponse(new MockLowLevelHttpResponse()
                    .setContentType("application/json").setContent("{\"id\":\"test-id\"}"))
            .build();

    @Test
    void urlSafeRawMessagePreservesMimeHeadersAndUtf8Body() throws Exception {
        Session session = Session.getInstance(new Properties());
        MimeMessage original = new MimeMessage(session);
        original.setFrom(new InternetAddress("sender@example.invalid"));
        original.setSubject("Gönderi", "UTF-8");
        original.setText("İçerik", "UTF-8");

        byte[] raw = Base64.getUrlDecoder().decode(GmailProvider.createMessageWithEmail(original).getRaw());
        MimeMessage decoded = new MimeMessage(session, new ByteArrayInputStream(raw));
        assertEquals("sender@example.invalid", ((InternetAddress) decoded.getFrom()[0]).getAddress());
        assertEquals("Gönderi", decoded.getSubject());
        assertEquals("İçerik", decoded.getContent());
    }

    @Test
    void sendTextMailPreservesLiteralMarkupAndRequestedCharset() throws Exception {
        String body = "<b>café</b>";
        providerWithMockTransport().sendTextMail("Test", body, "sender@example.invalid",
                MailTarget.create().addTo("recipient@example.invalid"), StandardCharsets.ISO_8859_1,
                result -> assertEquals("test-id", result.result()));

        assertSentBody("text/plain", StandardCharsets.ISO_8859_1, body);
    }

    @Test
    void sendHtmlMailPreservesHtmlAndDefaultCharset() throws Exception {
        String body = "<b>İçerik</b>";
        providerWithMockTransport().sendHtmlMail("Test", body, null, "sender@example.invalid",
                MailTarget.create().addTo("recipient@example.invalid"),
                result -> assertEquals("test-id", result.result()));

        assertSentBody("text/html", StandardCharsets.UTF_8, body);
    }

    private GmailProvider providerWithMockTransport() {
        GmailProvider provider = new GmailProvider();
        provider.setService(new Gmail.Builder(transport, GsonFactory.getDefaultInstance(), null)
                .setApplicationName("mime-test").build());
        return provider;
    }

    private void assertSentBody(String mimeType, Charset charset, String body) throws Exception {
        String request = transport.getLowLevelHttpRequest().getContentAsString();
        Message message = GsonFactory.getDefaultInstance().fromString(request, Message.class);
        MimeMessage email = new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(Base64.getUrlDecoder().decode(message.getRaw())));
        ContentType contentType = new ContentType(email.getContentType());
        assertEquals(mimeType, contentType.getBaseType());
        assertEquals(charset, Charset.forName(contentType.getParameter("charset")));
        assertEquals(body, email.getContent());
    }
}
