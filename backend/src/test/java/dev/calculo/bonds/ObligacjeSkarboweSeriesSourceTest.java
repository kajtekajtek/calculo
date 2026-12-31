package dev.calculo.bonds;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ObligacjeSkarboweSeriesSourceTest {

    private static final String NEWS = "/aktualnosci/";

    private final Map<String, String> pages = new HashMap<>();
    private HttpServer server;
    private String site;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String page = pages.get(exchange.getRequestURI().getPath());
            byte[] body = (page == null ? "404" : page).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(page == null ? 404 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        site = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private static String fixture() throws IOException {
        return Files.readString(Path.of("src/test/resources/bonds/edo-announcement.html"), StandardCharsets.UTF_8);
    }

    private String sitemap(String... slugs) {
        StringBuilder xml = new StringBuilder("<urlset>");
        for (String slug : slugs) {
            xml.append("<url>\n<loc>").append(site).append(NEWS).append(slug).append("</loc>\n</url>");
        }
        return xml.append("</urlset>").toString();
    }

    private Optional<EdoSeries> fetch(String code) {
        return new ObligacjeSkarboweSeriesSource(site + "/sitemap.xml").fetch(code);
    }

    private static void assertTerms(Optional<EdoSeries> series, String code, String first, String margin) {
        assertThat(series).isPresent();
        assertThat(series.get().code()).isEqualTo(code);
        assertThat(series.get().firstYearRate()).isEqualByComparingTo(first);
        assertThat(series.get().margin()).isEqualByComparingTo(margin);
    }

    @Test
    void parsesOnlyTheEdoTermsEvenWhenMarkupSplitsThem() throws IOException {
        assertTerms(ObligacjeSkarboweSeriesSource.parse("EDO0136", fixture()), "EDO0136", "5.35", "2.00");
    }

    @Test
    void anotherSeriesOrOtherContentGivesEmpty() throws IOException {
        assertThat(ObligacjeSkarboweSeriesSource.parse("EDO0236", fixture())).isEmpty();
        assertThat(ObligacjeSkarboweSeriesSource.parse("EDO0136", "<html><body>Strona nie istnieje</body></html>"))
                .isEmpty();
        assertThat(ObligacjeSkarboweSeriesSource.parse("EDO0136", "")).isEmpty();
    }

    @Test
    void neverBorrowsTheMarginOfTheNextSeries() {
        String html = "(EDO0136) Oprocentowanie w pierwszym okresie odsetkowym wynosi 5,35% w skali roku. "
                + "(ROS0132) wskaźnika inflacji i marży 2,50%.";
        assertThat(ObligacjeSkarboweSeriesSource.parse("EDO0136", html)).isEmpty();
    }

    @Test
    void findsTheAnnouncementOfTheSaleMonthInTheSitemap() throws IOException {
        for (String slug : List.of("z-dniem-1-stycznia-2026-r-rozpoczyna-sie-sprzedaz-obligacji",
                "1-stycznia-2026-r-rozpoczyna-sie-sprzedaz-obligacji",
                "z-dniem-1-stycznia-2026-roku-rozpoczyna-sie-sprzedaz-nowych-emisji",
                "z-dniem-1-stycznia-2026r-rozpoczyna-sie-sprzedaz-obligacji")) {
            pages.clear();
            pages.put("/sitemap.xml", sitemap("z-dniem-1-lutego-2026-r-rozpoczyna-sie-sprzedaz-obligacji", slug));
            pages.put(NEWS + slug, fixture());
            assertTerms(fetch("EDO0136"), "EDO0136", "5.35", "2.00");
        }
    }

    @Test
    void skipsAnnouncementsOfTheMonthThatLackTheTerms() throws IOException {
        String missing = "z-dniem-1-stycznia-2026-r-rozpoczyna-sie-sprzedaz-a";
        String wrong = "z-dniem-1-stycznia-2026-r-rozpoczyna-sie-sprzedaz-b";
        String good = "z-dniem-1-stycznia-2026-r-rozpoczyna-sie-sprzedaz-c";
        pages.put("/sitemap.xml", sitemap(missing, wrong, good));
        pages.put(NEWS + wrong, "Zamiana obligacji EDO0126");
        pages.put(NEWS + good, fixture());
        assertTerms(fetch("EDO0136"), "EDO0136", "5.35", "2.00");
    }

    @Test
    void failuresGiveEmpty() {
        assertThat(fetch("EDO0136")).isEmpty(); // no sitemap
        pages.put("/sitemap.xml", sitemap("z-dniem-1-lutego-2026-r-rozpoczyna-sie-sprzedaz-obligacji"));
        assertThat(fetch("EDO0136")).isEmpty(); // no announcement for the month
        assertThat(fetch("nonsense")).isEmpty();
        assertThat(new ObligacjeSkarboweSeriesSource("http://127.0.0.1:1/sitemap.xml").fetch("EDO0136")).isEmpty();
    }
}
