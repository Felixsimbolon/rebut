package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.github.felixsimbolon.rebut.notification.EmailComposer.Email;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

class EmailSenderTests {

    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final EmailSender sender = new EmailSender(mail,
            new NotificationProperties("tickets@rebut.local", "http://inventory", Duration.ofSeconds(2)));
    private final Email email = new Email("visitor@example.com", "Order confirmed", "Your order is confirmed.\n");

    @Test
    void handsTheServerOnePlainTextMessage() {
        sender.send(email);

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        assertThat(sent.getValue().getFrom()).isEqualTo("tickets@rebut.local");
        assertThat(sent.getValue().getTo()).containsExactly("visitor@example.com");
        assertThat(sent.getValue().getSubject()).isEqualTo("Order confirmed");
        assertThat(sent.getValue().getText()).isEqualTo("Your order is confirmed.\n");
    }

    @Test
    void aRefusalBecomesAnErrorThatNeverHoldsTheFullAddress() {
        doThrow(new MailSendException("Failed messages: Invalid Addresses: visitor@example.com",
                new IllegalStateException("550 visitor@example.com rejected")))
                .when(mail).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> sender.send(email))
                .isInstanceOf(EmailNotSent.class)
                .hasMessageContaining("v***@example.com")
                .hasMessageNotContaining("visitor@example.com")
                .hasNoCause();
    }
}
