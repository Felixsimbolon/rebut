package io.github.felixsimbolon.rebut.demo.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The three pages are plain files; nothing else would notice a nav link or a script that points at a missing file. */
class StaticPagesTests {

    private static final List<String> PAGES = List.of("index.html", "admin.html", "rush.html");
    private static final List<String> OWN_FILES = List.of("index.html", "admin.html", "rush.html", "store.js", "admin.js",
            "common.js", "nav.js", "fixture-store.js", "app.css", "app.js", "buy.js", "fixture.js", "site.css", "store.css", "poster.js");

    private static String read(String name) throws IOException {
        try (InputStream in = StaticPagesTests.class.getResourceAsStream("/static/" + name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void everyPageHasTheSameFourNavLinksAndMarksItself() throws IOException {
        for (String page : PAGES) {
            String html = read(page);
            assertThat(html).as(page).contains("href=\"./\"").contains("href=\"./#orders\"").contains("href=\"admin.html\"").contains("href=\"rush.html\"");
            assertThat(html).as(page).contains("href=\"site.css\"").contains("class=\"rb-header\"");
            assertThat(html).as(page).contains("src=\"nav.js\"");
            assertThat(html.split("aria-current=\"page\"", -1)).as(page + " marks one current page").hasSize(2);
        }
    }

    @Test
    void theStoreIsTheRootPageAndTheRushPageKeepsItsScript() throws IOException {
        assertThat(read("index.html")).contains("src=\"store.js\"").doesNotContain("app.js");
        assertThat(read("rush.html")).contains("src=\"app.js\"").contains("id=\"rush-form\"");
        assertThat(read("admin.html")).contains("src=\"admin.js\"");
    }

    @Test
    void noPageOrScriptLinksToTheOldRootPathOfTheRushPage() throws IOException {
        for (String name : OWN_FILES) {
            assertThat(read(name)).as(name).doesNotContain("index.html");
        }
    }

    @Test
    void nativeControlsFollowTheTheme() throws IOException {
        assertThat(read("app.css")).contains("color-scheme: light dark");
        assertThat(read("site.css")).contains("color-scheme: light dark");
    }

    @Test
    void focusTargetsTheScriptsMoveToCanTakeFocus() throws IOException {
        assertThat(read("index.html")).contains("id=\"o-status-line\" tabindex=\"-1\"");
        assertThat(read("rush.html")).contains("id=\"controls-h\" tabindex=\"-1\"");
        String admin = read("admin.html");
        for (String id : List.of("events-h", "room-h", "categories-h", "detail-h")) {
            assertThat(admin).as(id).contains("id=\"" + id + "\" tabindex=\"-1\"");
        }
    }

    @Test
    void theRushPageHasOneStatusLineForTheEndAndSaysTheStadiumIsLoading() throws IOException {
        String rush = read("rush.html");
        assertThat(rush).contains("id=\"rush-live\" class=\"sr-only\" role=\"status\"");
        assertThat(rush).contains("id=\"stadium-state\" class=\"muted\">Loading the stadium.");
    }

    @Test
    void theSimulatedStoreCarriesEventDetailsAndSaysItIsSimulated() throws IOException {
        String fixture = read("fixture-store.js");
        assertThat(fixture).contains("venue").contains("city").contains("startsAt").contains("description").contains("Simulated event.");
        assertThat(fixture).contains("event(eventId)");
        assertThat(read("index.html")).contains("id=\"sim-note\"").contains("Simulated data.");
    }

    @Test
    void theStoreFormatsPricesAsRupiahAndKeepsItsStatusRegions() throws IOException {
        assertThat(read("common.js")).contains("currency: \"IDR\"").contains("\"id-ID\"");
        String html = read("index.html");
        for (String id : List.of("events-state", "orders-state", "event-state", "o-limit", "q-limit", "choose-message", "live")) {
            assertThat(html).as(id).containsPattern("id=\"" + id + "\"[^>]*role=\"status\"");
        }
        assertThat(html).contains("role=\"timer\"");
    }

    @Test
    void ownFilesUseNeitherEmDashNorEnDash() throws IOException {
        for (String name : OWN_FILES) {
            assertThat(read(name)).as(name).doesNotContain("—").doesNotContain("–");
        }
    }
}
