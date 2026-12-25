package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob;
import io.github.felixsimbolon.rebut.contracts.notification.NotificationJob.Kind;
import io.github.felixsimbolon.rebut.notification.EmailComposer.Email;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EmailComposerTests {

    private static final UUID ORDER = UUID.fromString("00000000-0000-7000-8000-0000000000aa");
    private static final UUID CATEGORY = UUID.fromString("00000000-0000-7000-8000-000000000001");

    private EmailComposer composer(String name) {
        return new EmailComposer(id -> Optional.ofNullable(name));
    }

    private NotificationJob job(Kind kind, UUID category, Integer quantity) {
        return new NotificationJob(UUID.randomUUID(), ORDER, "you-1", kind, Instant.now(), category, quantity,
                "visitor@example.com");
    }

    @Test
    void aConfirmedMailNamesTheCategoryTheQuantityTheOrderAndTheStatus() {
        Email email = composer("North stand").compose(job(Kind.CONFIRMED, CATEGORY, 2));

        assertThat(email.to()).isEqualTo("visitor@example.com");
        assertThat(email.subject()).isEqualTo("Order confirmed: 2 tickets, North stand");
        assertThat(email.body()).contains("Order: " + ORDER, "Category: North stand", "Tickets: 2", "Status: CONFIRMED",
                "The payment went through and the tickets are yours.");
    }

    @Test
    void oneTicketIsSingular() {
        assertThat(composer("North stand").compose(job(Kind.CONFIRMED, CATEGORY, 1)).subject())
                .isEqualTo("Order confirmed: 1 ticket, North stand");
    }

    @Test
    void everyKindSaysItsOwnStatusAndWhatItMeans() {
        assertThat(composer("North stand").compose(job(Kind.PAYMENT_FAILED, CATEGORY, 2)).body())
                .contains("Status: PAYMENT_FAILED", "went back on sale");
        assertThat(composer("North stand").compose(job(Kind.EXPIRED, CATEGORY, 2)).body())
                .contains("Status: EXPIRED", "the hold ran out", "one more email when it is refunded");
        assertThat(composer("North stand").compose(job(Kind.REFUNDED, CATEGORY, 2)).body())
                .contains("Status: REFUNDED", "the payment was refunded");
    }

    @Test
    void transferAndResaleMailsNameWhatTheyAreAbout() {
        EmailComposer composer = composer("North stand");

        assertThat(composer.compose(job(Kind.TRANSFER_RECEIVED, CATEGORY, 1))).satisfies(email -> {
            assertThat(email.subject()).isEqualTo("A ticket was sent to you: 1 ticket, North stand");
            assertThat(email.body()).contains("Transfer: " + ORDER, "Status: TRANSFER_RECEIVED").doesNotContain("Order:");
        });
        assertThat(composer.compose(job(Kind.RESALE_BOUGHT, CATEGORY, 1)).body())
                .contains("Resale: " + ORDER, "now in your tickets");
        assertThat(composer.compose(job(Kind.RESALE_SOLD, CATEGORY, 1)).body())
                .contains("Resale: " + ORDER, "the bank then paid you the listing price");
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void everyMailSaysItIsADemoThatStayedInMailpit(Kind kind) {
        assertThat(composer("North stand").compose(job(kind, CATEGORY, 2)).body())
                .contains("This is a demo", "no real money moved", "Mailpit");
    }

    @Test
    void withoutANameTheCategoryIdIsShownAndTheSubjectLeavesTheCategoryOut() {
        Email email = composer(null).compose(job(Kind.CONFIRMED, CATEGORY, 2));

        assertThat(email.subject()).isEqualTo("Order confirmed");
        assertThat(email.body()).contains("Category id: " + CATEGORY).doesNotContain("Category: ");
    }

    @Test
    void aJobWithNeitherCategoryNorQuantityStillGivesAMail() {
        Email email = composer(null).compose(job(Kind.REFUNDED, null, null));

        assertThat(email.subject()).isEqualTo("Your payment was refunded");
        assertThat(email.body()).contains("Order: " + ORDER, "Status: REFUNDED")
                .doesNotContain("Category").doesNotContain("Tickets:");
    }

    @Test
    void aLineBreakInTheNameCannotStartAnotherHeader() {
        Email email = composer("North\r\nBcc: x@example.com").compose(job(Kind.CONFIRMED, CATEGORY, 2));

        assertThat(email.subject()).doesNotContain("\r").doesNotContain("\n");
        assertThat(email.subject()).isEqualTo("Order confirmed: 2 tickets, North Bcc: x@example.com");
    }

    @ParameterizedTest
    @EnumSource(Kind.class)
    void noMailUsesADash(Kind kind) {
        Email email = composer("North stand").compose(job(kind, CATEGORY, 2));

        assertThat(email.subject() + email.body()).doesNotContain("\u2014").doesNotContain("\u2013");
    }
}
