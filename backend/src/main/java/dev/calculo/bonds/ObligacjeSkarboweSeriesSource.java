package dev.calculo.bonds;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * Reads EDO series terms from the monthly "sale starts" announcement on obligacjeskarbowe.pl, located through
 * the sitemap because announcement addresses vary; any failure yields empty.
 */
@Component
public class ObligacjeSkarboweSeriesSource implements EdoSeriesSource {

    static final String DEFAULT_SITEMAP_URL = "https://www.obligacjeskarbowe.pl/sitemap.xml";
    private static final Logger log = LoggerFactory.getLogger(ObligacjeSkarboweSeriesSource.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final Pattern CODE = Pattern.compile("EDO(0[1-9]|1[0-2])(\\d{2})");
    private static final List<String> MONTHS = List.of("stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca",
            "lipca", "sierpnia", "wrzesnia", "pazdziernika", "listopada", "grudnia");
    /** Inline markup may split a number, so spaces are allowed around the decimal comma. */
    private static final String RATE = "\\s+(\\d+(?:\\s*[.,]\\s*\\d+)?)\\s*%";

    private final String sitemapUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    @Autowired
    public ObligacjeSkarboweSeriesSource(
            @Value("${calculo.edo-sitemap-url:" + DEFAULT_SITEMAP_URL + "}") String sitemapUrl) {
        this.sitemapUrl = sitemapUrl;
    }

    @Override
    public Optional<EdoSeries> fetch(String code) {
        Matcher parts = CODE.matcher(code);
        if (!parts.matches()) {
            return Optional.empty();
        }
        String month = MONTHS.get(Integer.parseInt(parts.group(1)) - 1);
        int year = 2000 + Integer.parseInt(parts.group(2)) - EdoCalculator.TERM_YEARS;
        // e.g. .../z-dniem-1-grudnia-2026-r-rozpoczyna-sie-sprzedaz-obligacji
        Pattern announcement = Pattern.compile(
                "<loc>\\s*([^<\\s]*[/-]1-" + month + "-" + year + "(?!\\d)[^<\\s]*sprzedaz[^<\\s]*)\\s*</loc>");
        try {
            Matcher url = announcement.matcher(get(sitemapUrl).orElse(""));
            while (url.find()) {
                Optional<EdoSeries> series = get(HtmlUtils.htmlUnescape(url.group(1))).flatMap(h -> parse(code, h));
                if (series.isPresent()) {
                    return series;
                }
            }
            log.warn("No terms of series {} found through {}", code, sitemapUrl);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            log.warn("Could not fetch terms of series {}: {}", code, e.toString());
        }
        return Optional.empty();
    }

    private Optional<String> get(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(TIMEOUT).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            log.warn("{} answered with status {}", url, response.statusCode());
            return Optional.empty();
        }
        return Optional.of(response.body());
    }

    static Optional<EdoSeries> parse(String code, String html) {
        String text = HtmlUtils.htmlUnescape(html.replaceAll("(?is)<(script|style)\\b.*?</\\1>", " ")
                .replaceAll("<[^>]*>", " ")).replaceAll("[\\s\\u00a0]+", " ");
        // Each series starts with its code in parentheses, so [^(] keeps the match within this series.
        Matcher m = Pattern.compile("\\(\\s*" + code.substring(0, 3) + "\\s*" + code.substring(3)
                + "\\s*\\)[^(]*?okresie odsetkowym wynosi" + RATE + "[^(]*?marży" + RATE).matcher(text);
        if (!m.find()) {
            return Optional.empty();
        }
        return Optional.of(new EdoSeries(code, rate(m.group(1)), rate(m.group(2))));
    }

    private static BigDecimal rate(String s) {
        return new BigDecimal(s.replace(" ", "").replace(',', '.'));
    }
}
