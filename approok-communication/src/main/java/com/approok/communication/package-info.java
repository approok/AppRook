/**
 * Outbound email through SMTP or Gmail. Configure an application-owned provider,
 * construct the recipient list, then submit the message from a thread that can block on IO.
 * Check the callback for transport acceptance or failure.
 * {@snippet :
 * import com.approok.communication.MailProvider;
 * import com.approok.communication.MailTarget;
 *
 * static void sendStatus(MailProvider mail, String sender, String recipient) {
 *     var target = MailTarget.create().addTo(recipient);
 *     mail.sendTextMail("Status", "The report is ready.", sender, target, outcome -> {
 *         if (outcome.succeeded()) System.out.println(outcome.result());
 *         else System.err.println(outcome.cause());
 *     });
 * }
 * }
 */
package com.approok.communication;
