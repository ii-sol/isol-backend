package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;

@Component
@Profile("market-service")
final class MarketCapitalization {
    private static final Logger log = LoggerFactory.getLogger(MarketCapitalization.class);
    private static final String DOMESTIC = "https://m.stock.naver.com/api/stocks/marketValue/";
    private static final String FX = "https://api.stock.naver.com/marketindex/exchange/FX_USDKRW";
    private static final String US_STOCKS = "https://api.nasdaq.com/api/screener/stocks?tableonly=true&limit=0";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 60;
    private final RestClient quotes;
    private volatile Map<String, BigDecimal> published = Map.of();

    MarketCapitalization() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(6));
        quotes = RestClient.builder().requestFactory(factory)
                .defaultHeader("User-Agent", "Mozilla/5.0")
                .build();
    }

    Map<String, BigDecimal> published() {
        return published;
    }

    @Scheduled(initialDelay = 0, fixedDelayString = "${isol.market.cap-refresh-ms:3600000}")
    void refresh() {
        Map<String, BigDecimal> updated = new HashMap<>(published);
        refreshDomestic(updated);
        refreshUs(updated);
        published = Map.copyOf(updated);
    }

    private void refreshDomestic(Map<String, BigDecimal> updated) {
        var next = new HashMap<String, BigDecimal>();
        try {
            fetchDomestic("KOSPI", next);
            fetchDomestic("KOSDAQ", next);
            replaceMarket(updated, "KR:", next);
        } catch (RuntimeException exception) {
            log.warn("Domestic market capitalizations could not be refreshed.");
        }
    }

    private void refreshUs(Map<String, BigDecimal> updated) {
        try {
            var rate = positive(read(FX).path("exchangeInfo").path("calcPrice").asText());
            var rows = read(US_STOCKS).path("data").path("table").path("rows");
            if (rate == null || !rows.isArray() || rows.isEmpty()) {
                throw new IllegalStateException("Missing US market capitalization inputs");
            }
            var next = new HashMap<String, BigDecimal>();
            for (JsonNode row : rows) {
                String symbol = row.path("symbol").asText();
                var value = positive(row.path("marketCap").asText());
                if (!symbol.isBlank() && value != null) {
                    next.put("US:" + usSymbol(symbol), value.multiply(rate));
                }
            }
            replaceMarket(updated, "US:", next);
        } catch (RuntimeException exception) {
            log.warn("US market capitalizations could not be refreshed.");
        }
    }

    private void fetchDomestic(String exchange, Map<String, BigDecimal> output) {
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode body = read(DOMESTIC + exchange + "?page=" + page + "&pageSize=" + PAGE_SIZE);
            JsonNode rows = body.path("stocks");
            int total = body.path("totalCount").asInt(-1);
            if (!rows.isArray() || total < 1 || (rows.isEmpty() && (page - 1) * PAGE_SIZE < total)) {
                throw new IllegalStateException("Invalid domestic market capitalization page");
            }
            for (JsonNode row : rows) {
                String symbol = row.path("itemCode").asText();
                BigDecimal value = positive(row.path("marketValueRaw").asText());
                if (symbol.matches("[0-9A-Z]{6}") && value != null) {
                    output.put("KR:" + symbol, value);
                }
            }
            if (page * PAGE_SIZE >= total) {
                return;
            }
        }
        throw new IllegalStateException("Domestic market capitalization page limit reached");
    }

    private JsonNode read(String url) {
        var result = quotes.get().uri(url).accept(MediaType.APPLICATION_JSON).retrieve().body(JsonNode.class);
        if (result == null) {
            throw new IllegalStateException("Empty market capitalization response");
        }
        return result;
    }

    private static void replaceMarket(Map<String, BigDecimal> updated, String market, Map<String, BigDecimal> next) {
        if (next.isEmpty()) {
            throw new IllegalStateException("Empty market capitalization snapshot");
        }
        updated.keySet().removeIf(key -> key.startsWith(market));
        updated.putAll(next);
    }

    static BigDecimal rankedValue(Map<String, BigDecimal> snapshot, Instrument instrument) {
        if (!instrument.assetType().equals("STOCK")) {
            return null;
        }
        String symbol = instrument.market().equals("US") ? usSymbol(instrument.symbol()) : instrument.symbol();
        return snapshot.get(instrument.market() + ":" + symbol);
    }

    private static String usSymbol(String symbol) {
        return symbol.replaceAll("(?<=[A-Z])[/-](?=[A-Z]$)", ".");
    }

    private static BigDecimal positive(String value) {
        String clean = value.replace(",", "").strip();
        if (!clean.matches("[0-9]{1,22}(\\.[0-9]{1,8})?")) {
            return null;
        }
        var amount = new BigDecimal(clean);
        return amount.signum() > 0 ? amount : null;
    }
}
