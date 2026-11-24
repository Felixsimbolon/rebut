package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.mail.autoconfigure.MailHealthContributorAutoConfiguration;
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** The mail settings of application.yml turn into a sender, with no database or broker started. */
class MailWiringTests {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NotificationProperties.class)
    static class Beans {

        @Bean
        EmailSender emailSender(JavaMailSender mail, NotificationProperties properties) {
            return new EmailSender(mail, properties);
        }
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration.class,
                    MailHealthContributorAutoConfiguration.class))
            .withUserConfiguration(Beans.class);

    @Test
    void theDefaultsPointAtMailpitOnTheHostAndSetTimeouts() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(EmailSender.class);
            JavaMailSenderImpl sender = (JavaMailSenderImpl) context.getBean(JavaMailSender.class);
            assertThat(sender.getHost()).isEqualTo("localhost");
            assertThat(sender.getPort()).isEqualTo(1025);
            assertThat(sender.getJavaMailProperties()).containsKeys("mail.smtp.connectiontimeout", "mail.smtp.timeout",
                    "mail.smtp.writetimeout");
        });
    }

    @Test
    void composeCanPointItAtTheMailpitContainer() {
        runner.withPropertyValues("spring.mail.host=mailpit").run(context ->
                assertThat(((JavaMailSenderImpl) context.getBean(JavaMailSender.class)).getHost()).isEqualTo("mailpit"));
    }

    @Test
    void aMailServerThatIsDownIsNotReportedAsTheServiceBeingDown() {
        runner.run(context -> assertThat(context).doesNotHaveBean("mailHealthContributor"));
        // Guards the check above: with the setting flipped the same context does have the contributor.
        runner.withPropertyValues("management.health.mail.enabled=true")
                .run(context -> assertThat(context).hasBean("mailHealthContributor"));
    }
}
