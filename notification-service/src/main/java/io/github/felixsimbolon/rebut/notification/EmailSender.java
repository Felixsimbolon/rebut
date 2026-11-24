package io.github.felixsimbolon.rebut.notification;

import io.github.felixsimbolon.rebut.notification.EmailComposer.Email;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/** Hands one mail to the SMTP server and waits for its answer. */
@Component
class EmailSender {

    private final JavaMailSender mail;
    private final NotificationProperties properties;

    EmailSender(JavaMailSender mail, NotificationProperties properties) {
        this.mail = mail;
        this.properties = properties;
    }

    /** @throws EmailNotSent if the server did not take the mail, so the job is retried */
    void send(Email email) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(properties.from());
        message.setTo(email.to());
        message.setSubject(email.subject());
        message.setText(email.body());
        try {
            mail.send(message);
        } catch (MailException e) {
            throw new EmailNotSent("The mail to " + Mask.email(email.to()) + " was not sent ("
                    + e.getClass().getSimpleName() + ": " + Mask.hideIn(e.getMessage(), email.to()) + ")");
        }
    }
}
