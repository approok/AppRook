package com.approok.communication;

import org.apache.commons.mail.SimpleEmail;
import org.junit.jupiter.api.Test;

import javax.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class SMTPProviderTest {
    @Test
    void keepsToCcAndBccInSeparateMimeHeaders() throws Exception {
        SMTPProvider provider = SMTPProvider.create(null, SMTPConfig.create("smtp.example.invalid", 465));
        MailTarget target = MailTarget.create()
                .addTo("to@example.invalid")
                .addCc("cc@example.invalid")
                .addBcc("hidden@example.invalid");
        SimpleEmail email = new SimpleEmail();
        provider.initEmail(email, "Subject", "Body", "sender@example.invalid", target, StandardCharsets.UTF_8);

        email.buildMimeMessage();
        MimeMessage message = email.getMimeMessage();
        assertAll(
                () -> assertArrayEquals(new String[]{"to@example.invalid"}, message.getHeader("To"), "To"),
                () -> assertArrayEquals(new String[]{"cc@example.invalid"}, message.getHeader("Cc"), "Cc"),
                () -> assertArrayEquals(new String[]{"hidden@example.invalid"}, message.getHeader("Bcc"), "Bcc"));
    }
}
