package io.github.felixsimbolon.rebut.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;

/**
 * A settings type the application does not list is no bean, and the context fails to start on whatever asks for it.
 * The test that starts the whole context needs Docker, so this checks the list without one.
 */
class PropertiesRegistrationTests {

    @Test
    void theApplicationListsEverySettingsTypeInItsPackages() {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(ConfigurationProperties.class));
        var declared = scanner.findCandidateComponents(DemoApplication.class.getPackageName()).stream()
                .map(BeanDefinition::getBeanClassName)
                .toList();
        var listed = Arrays.stream(DemoApplication.class.getAnnotation(EnableConfigurationProperties.class).value())
                .map(Class::getName)
                .toList();

        assertThat(declared).isNotEmpty().containsExactlyInAnyOrderElementsOf(listed);
    }
}
