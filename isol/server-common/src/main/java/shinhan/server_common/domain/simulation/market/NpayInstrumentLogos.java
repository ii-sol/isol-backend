package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.channel.ChannelOption;
import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.util.ConcurrentLruCache;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;

@Component
class NpayInstrumentLogos implements InstrumentLogoData {
    private static final String DOMESTIC = "https://m.stock.naver.com/api/stock/";
    private static final String OVERSEAS = "https://api.stock.naver.com/stock/";
    private static final Pattern IMAGE_URL = Pattern.compile(
            "https://ssl\\.pstatic\\.net/imgstock/fn/real/logo/png/(?:stock|etf|brand/foreign|brand/domestic)/Stock[A-Za-z0-9.]{1,40}\\.png");
    private static final Duration TIMEOUT = Duration.ofMillis(1700);
    private static final int METADATA_LIMIT = 64 * 1024;

    private final MeritzInstrumentCatalog catalog;
    private final ObjectMapper mapper;
    private final WebClient upstream;
    private final Clock clock;
    private final Semaphore networkSlots = new Semaphore(8);
    private final ConcurrentLruCache<Lookup, Optional<byte[]>> cache = new ConcurrentLruCache<>(256,
            lookup -> resolve(lookup.instrument()));

    @Autowired
    NpayInstrumentLogos(MeritzInstrumentCatalog catalog, ObjectMapper mapper) {
        this(catalog, mapper, webClient(), Clock.systemUTC());
    }

    NpayInstrumentLogos(MeritzInstrumentCatalog catalog, ObjectMapper mapper, WebClient upstream, Clock clock) {
        this.catalog = catalog;
        this.mapper = mapper;
        this.upstream = upstream;
        this.clock = clock;
    }

    private static WebClient webClient() {
        var connector = new ReactorClientHttpConnector(HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 1200)
                .responseTimeout(TIMEOUT)
                .followRedirect(false));
        return WebClient.builder().clientConnector(connector)
                .codecs(config -> config.defaultCodecs().maxInMemorySize(MAX_IMAGE_BYTES))
                .defaultHeader("User-Agent", "iSOL-Issuer-Images/1.0").build();
    }

    @Override
    public Optional<byte[]> logo(String id) {
        Instrument instrument = catalog.instrument(id);
        return cache.get(new Lookup(instrument, clock.instant().getEpochSecond() / 300));
    }

    private Optional<byte[]> resolve(Instrument instrument) {
        if (!networkSlots.tryAcquire()) throw unavailable();
        try {
            String origin = instrument.market().equals("KR") ? DOMESTIC : OVERSEAS;
            for (String code : providerCodes(instrument)) {
                byte[] metadata = read(URI.create(origin + code + "/basic"), MediaType.APPLICATION_JSON);
                if (metadata == null) continue;
                if (metadata.length > METADATA_LIMIT) throw unavailable();
                var image = verifiedImage(mapper.readTree(metadata), code);
                if (image.isEmpty()) continue;
                byte[] body = read(image.get(), MediaType.IMAGE_PNG);
                if (body != null && InstrumentLogoData.isPng(body)) return Optional.of(body);
            }
            return Optional.empty();
        } catch (IOException | RuntimeException error) {
            throw unavailable();
        } finally {
            networkSlots.release();
        }
    }

    private byte[] read(URI uri, MediaType type) {
        return upstream.get().uri(uri).accept(type).exchangeToMono(response -> {
            int code = response.statusCode().value();
            if (code == 400 || code == 404 || code == 409) return Mono.empty();
            if (code != 200) return Mono.error(unavailable());
            if (type.equals(MediaType.IMAGE_PNG) && !response.headers().contentType()
                    .map(MediaType.IMAGE_PNG::isCompatibleWith).orElse(false)) {
                return Mono.empty();
            }
            return response.bodyToMono(byte[].class);
        }).block(TIMEOUT);
    }

    static Optional<URI> verifiedImage(JsonNode metadata, String expectedCode) {
        if (metadata == null || !expectedCode.equals(metadata.path("reutersCode").asText())) {
            return Optional.empty();
        }
        String url = metadata.path("itemLogoPngUrl").asText();
        return IMAGE_URL.matcher(url).matches() ? Optional.of(URI.create(url)) : Optional.empty();
    }

    static List<String> providerCodes(Instrument instrument) {
        String symbol = instrument.symbol();
        if (symbol == null || !symbol.matches("[A-Z0-9]+(?:\\.[A-Z])?")) return List.of();
        if (instrument.market().equals("KR")) return List.of(symbol);
        if (!instrument.market().equals("US")) return List.of();
        if (symbol.indexOf('.') >= 0) {
            symbol = symbol.substring(0, symbol.length() - 2) + symbol.substring(symbol.length() - 1).toLowerCase(Locale.ROOT);
        }
        // Npay's verified PLTR identity keeps its listing suffix after the venue switch.
        if (symbol.equals("PLTR")) return List.of("PLTR.O");
        return switch (instrument.venue()) {
            case "OQ" -> List.of(symbol + ".O");
            case "NY" -> List.of(symbol);
            case "AX" -> List.of(symbol, symbol + ".K");
            default -> List.of();
        };
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "종목 로고를 잠시 불러올 수 없어요.");
    }

    private record Lookup(Instrument instrument, long window) {}
}
