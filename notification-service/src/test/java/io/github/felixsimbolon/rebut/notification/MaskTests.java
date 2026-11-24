package io.github.felixsimbolon.rebut.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MaskTests {

    @Test
    void keepsTheFirstCharacterAndTheDomain() {
        assertThat(Mask.email("visitor@example.com")).isEqualTo("v***@example.com");
    }

    @Test
    void aSingleCharacterNameIsStillHidden() {
        assertThat(Mask.email("v@example.com")).isEqualTo("v***@example.com");
    }

    @Test
    void somethingThatIsNotAnAddressShowsNothing() {
        assertThat(Mask.email(null)).isEqualTo("***");
        assertThat(Mask.email("")).isEqualTo("***");
        assertThat(Mask.email("no-at-sign")).isEqualTo("***");
        assertThat(Mask.email("@example.com")).isEqualTo("***");
    }

    @Test
    void hidesEveryCopyInAText() {
        String text = "Invalid Addresses: Visitor@Example.com and visitor@example.com";

        assertThat(Mask.hideIn(text, "visitor@example.com"))
                .isEqualTo("Invalid Addresses: v***@example.com and v***@example.com");
    }

    @Test
    void aTextWithoutTheAddressIsLeftAlone() {
        assertThat(Mask.hideIn("Connection refused", "visitor@example.com")).isEqualTo("Connection refused");
        assertThat(Mask.hideIn(null, "visitor@example.com")).isNull();
    }
}
