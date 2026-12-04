package com.approok.communication;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import org.apache.commons.mail.*;

import java.nio.charset.Charset;
import java.util.List;

/**
 * Sends through the configured SMTP relay. Each call creates a Commons Email message,
 * submits it synchronously and invokes the callback on the calling thread.
 * Use the SMTP-configured sender accepted by your relay.
 * @author Muharrem Ugurelli
 */
public class SMTPProvider implements MailProvider {

    /** Creates an SMTP provider before server settings are assigned. */
    public SMTPProvider() {
    }

    private Context context;
    private SMTPConfig smtpConfig;

    /**
     * Creates an SMTP provider with the supplied configuration by reference.
     * @param context application context to associate with the provider
     * @param smtpConfig mail relay settings
     * @return the provider, ready to construct messages
     */
    public static SMTPProvider create(Context context, SMTPConfig smtpConfig) {
        SMTPProvider provider = new SMTPProvider();
        provider.context = context;
        provider.setSmtpConfig(smtpConfig);
        return provider;

    }

    /**
     * Copies connection settings and message headers into the supplied message.
     * @param email message to initialize
     * @param subject mail subject
     * @param mailBody message body
     * @param from sender address
     * @param mailTarget recipient addresses with an initialized To list
     * @param charset body encoding
     * @return the supplied email object
     * @throws EmailException if message initialization fails
     */
    Email initEmail(Email email, String subject, String mailBody, String from, MailTarget mailTarget, Charset charset) throws EmailException {

        email.setCharset(charset.name());
        email.setHostName(getSmtpConfig().getHost());
        email.setSmtpPort(getSmtpConfig().getPort());
        email.setSslSmtpPort(String.valueOf(getSmtpConfig().getPort()));
        email.setAuthenticator(
                new DefaultAuthenticator(getSmtpConfig().getUserName(), getSmtpConfig().getPassword()));
        email.setSSLOnConnect(smtpConfig.isSSLOnConnect());
        email.setStartTLSEnabled(smtpConfig.isStartTLS());
        email.setStartTLSRequired(smtpConfig.isStartTLS());
        email.setFrom(from);
        email.setSubject(subject);
        email.setMsg(mailBody);
        email.addTo(mailTarget.getTo().toArray(new String[0]));

        if (mailTarget.getCc() != null) {
            email.addCc(mailTarget.getCc().toArray(new String[0]));
        }

        if (mailTarget.getBcc() != null) {
            email.addBcc(mailTarget.getBcc().toArray(new String[0]));
        }
        return email;
    }

    @Override
    public void sendTextMail(String subject, String mailBody, String from, MailTarget mailTarget,
                             Charset charset, Handler<AsyncResult<String>> handler) {
        try {
            SimpleEmail email = new SimpleEmail();
            initEmail(email, subject, mailBody, from, mailTarget, charset);

            String id = email.send();
            handler.handle(Future.succeededFuture(id));

        } catch (Exception e) {
            handler.handle(Future.failedFuture(e));
        }
    }

    @Override
    public void sendTextMailWithAttachments(String subject, String mailBody, List<EmailAttachment> attachments,
                                            String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
        try {
            MultiPartEmail email = new MultiPartEmail();
            initEmail(email, subject, mailBody, from, mailTarget, charset);

            for (EmailAttachment attachment : attachments) {
                email.attach(attachment);
            }

            String id = email.send();
            handler.handle(Future.succeededFuture(id));

        } catch (Exception e) {
            handler.handle(Future.failedFuture(e));
        }
    }

    @Override
    public void sendHtmlMail(String subject, String htmlMailBody, String alternativeTextBody, String from,
                             MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
        try {
            HtmlEmail email = new HtmlEmail();
            initEmail(email, subject, htmlMailBody, from, mailTarget, charset);

            email.setHtmlMsg(htmlMailBody);
            email.setTextMsg(alternativeTextBody);

            String id = email.send();
            handler.handle(Future.succeededFuture(id));

        } catch (Exception e) {
            handler.handle(Future.failedFuture(e));
        }
    }

    @Override
    public void sendHtmlMailWithAttachments(String subject, String htmlMailBody, String alternativeTextBody, List<EmailAttachment> attachments,
                                            String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler) {
        try {
            HtmlEmail email = new HtmlEmail();
            initEmail(email, subject, htmlMailBody, from, mailTarget, charset);

            email.setHtmlMsg(htmlMailBody);
            email.setTextMsg(alternativeTextBody);

            for (EmailAttachment attachment : attachments) {
                email.attach(attachment);
            }

            String id = email.send();
            handler.handle(Future.succeededFuture(id));

        } catch (Exception e) {
            handler.handle(Future.failedFuture(e));
        }
    }

    /** {@return the active relay settings by reference} */
    public SMTPConfig getSmtpConfig() {
        return smtpConfig;
    }

    /**
     * Replaces the settings used for subsequent sends.
     * @param smtpConfig relay settings
     */
    public void setSmtpConfig(SMTPConfig smtpConfig) {
        this.smtpConfig = smtpConfig;
    }

    @Override
    public Context getContext() {
        return context;
    }

    @Override
    public void setContext(Context context) {
        this.context = context;

    }

}
