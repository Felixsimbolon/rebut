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
            "common.js", "nav.js", "fixture-store.js", "app.css");

    private static String read(String name) throws IOException {
        try (InputStream in = StaticPagesTests.class.getResourceAsStream("/static/" + name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void everyPageHasTheSameThreeNavLinksAndMarksItself() throws IOException {
        for (String page : PAGES) {
            String html = read(page);
            assertThat(html).as(page).contains("href=\"./\"").contains("href=\"admin.html\"").contains("href=\"rush.html\"");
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
    void ownFilesUseNeitherEmDashNorEnDash() throws IOException {
        for (String name : OWN_FILES) {
            assertThat(read(name)).as(name).doesNotContain("—").doesNotContain("–");
        }
    }
}
