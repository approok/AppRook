package com.approok.communication;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import org.apache.commons.mail.EmailAttachment;

import java.nio.charset.Charset;
import java.util.List;

/**
 * Sends messages through a configured mail transport. Implement this interface to connect another
 * mail service and report the submission outcome to the caller. Built-in providers can finish on
 * the calling thread, so use a worker when calling from an event loop.
 */
public interface MailProvider {

    /**
     * Sends text mail to target with given mail body. Uses {@value SMTPConfig#DEFAULT_CHARSET} charset as default.
     * <p>
     * To specify another charset
     * {@link MailProvider#sendTextMail(String, String, String, MailTarget, Charset, Handler)}
     * can be used.
     *
     * @param subject    mail subject
     * @param mailBody   mail body
     * @param from       from
     * @param mailTarget target
     * @param handler    handler
     */
    default void sendTextMail(String subject, String mailBody, String from, MailTarget mailTarget,
                              Handler<AsyncResult<String>> handler) {
        sendTextMail(subject, mailBody, from, mailTarget, Charset.forName(SMTPConfig.DEFAULT_CHARSET), handler);
    }

    /**
     * Sends text mail to target with given mail body.
     *
     * @param subject    mail Subject
     * @param mailBody   mail Body
     * @param from       from
     * @param mailTarget mail target
     * @param charset    charset
     * @param handler    handler
     */
    void sendTextMail(String subject, String mailBody, String from, MailTarget mailTarget, Charset charset,
                      Handler<AsyncResult<String>> handler);

    /**
     * Sends text mail to target with given mail body and attachments. Uses {@value SMTPConfig#DEFAULT_CHARSET} charset as default.
     * <p>
     * To specify another charset
     * {@link MailProvider#sendTextMailWithAttachments(String, String, List, String, MailTarget, Charset, Handler)}
     * can be used.
     *
     * @param subject     mail subject
     * @param mailBody    mail body
     * @param attachments attachments
     * @param from        from
     * @param mailTarget  mail target
     * @param handler     handler
     */
    default void sendTextMailWithAttachments(String subject, String mailBody, List<EmailAttachment> attachments,
                                             String from, MailTarget mailTarget, Handler<AsyncResult<String>> handler) {
        sendTextMailWithAttachments(subject, mailBody, attachments, from, mailTarget, Charset.forName(SMTPConfig.DEFAULT_CHARSET), handler);
    }

    /**
     * Sends text mail to target with given mail body and attachments.
     *
     * @param subject     mail subject
     * @param mailBody    mail body
     * @param attachments attachments
     * @param from        from
     * @param mailTarget  mail target
     * @param charset     charset
     * @param handler     handler
     */
    void sendTextMailWithAttachments(String subject, String mailBody, List<EmailAttachment> attachments,
                                     String from, MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler);

    /**
     * Sends HTML mail to target with given body. Uses {@value SMTPConfig#DEFAULT_CHARSET} charset as default.
     * <p>
     * To specify another charset
     * {@link MailProvider#sendHtmlMail(String, String, String, String, MailTarget, Charset, Handler)}
     * can be used.
     *
     * @param subject             mail subject
     * @param htmlMailBody        HTML body
     * @param alternativeTextBody text body that will be used if client doesn't support HTML
     * @param from                from
     * @param mailTarget          mail target
     * @param handler             handler
     */
    default void sendHtmlMail(String subject, String htmlMailBody, String alternativeTextBody, String from,
                              MailTarget mailTarget, Handler<AsyncResult<String>> handler) {
        sendHtmlMail(subject, htmlMailBody, alternativeTextBody, from, mailTarget, Charset.forName(SMTPConfig.DEFAULT_CHARSET), handler);
    }

    /**
     * Sends HTML mail to target with given body.
     *
     * @param subject             subject
     * @param htmlMailBody        HTML body
     * @param alternativeTextBody text body that will be used if client doesn't support HTML
     * @param from                from
     * @param mailTarget          mail target
     * @param charset             charset
     * @param handler             handler
     */
    void sendHtmlMail(String subject, String htmlMailBody, String alternativeTextBody, String from,
                      MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler);

    /**
     * Sends HTML mail to target with given body and attachments. Uses {@value SMTPConfig#DEFAULT_CHARSET} charset as default.
     * <p>
     * To specify another charset
     * {@link MailProvider#sendHtmlMailWithAttachments(String, String, String, List, String, MailTarget, Charset, Handler)}
     * can be used.
     *
     * @param subject             subject
     * @param htmlMailBody        HTML body
     * @param alternativeTextBody text body that will be used if client doesn't support HTML
     * @param attachments         attachments
     * @param from                from
     * @param mailTarget          mail target
     * @param handler             handler
     */
    default void sendHtmlMailWithAttachments(String subject, String htmlMailBody, String alternativeTextBody, List<EmailAttachment> attachments, String from,
                                             MailTarget mailTarget, Handler<AsyncResult<String>> handler) {
        sendHtmlMailWithAttachments(subject, htmlMailBody, alternativeTextBody, attachments, from, mailTarget, Charset.forName(SMTPConfig.DEFAULT_CHARSET), handler);
    }

    /**
     * Sends HTML mail to target with given body and attachments.
     *
     * @param subject             subject
     * @param htmlMailBody        HTML body
     * @param alternativeTextBody text body that will be used if client doesn't support HTML
     * @param attachments         attachments
     * @param from                from
     * @param mailTarget          mail target
     * @param charset             charset
     * @param handler             handler
     */
    void sendHtmlMailWithAttachments(String subject, String htmlMailBody, String alternativeTextBody, List<EmailAttachment> attachments, String from,
                                     MailTarget mailTarget, Charset charset, Handler<AsyncResult<String>> handler);


    /** {@return the associated application context, possibly null} */
    Context getContext();

    /**
     * Associates a runtime with the provider.
     * @param context application runtime
     */
    void setContext(Context context);

}
