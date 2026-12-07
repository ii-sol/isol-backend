package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriBuilder;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.*;

@Component
@Primary
@Profile("!market-service")
@ConditionalOnProperty(name = "isol.market.service.url")
class RemoteMarketData implements MarketData, InstrumentLogoData {
    private static final String INSTRUMENTS = "/api/v2/market/instruments";
    private final RestClient client;
    private final ObjectMapper mapper;

    RemoteMarketData(@Value("${isol.market.service.url}") String origin,
            @Value("${isol.market.service.key:}") String key, ObjectMapper mapper) {
        URI url = URI.create(origin);
        if (url.getHost() == null || url.getUserInfo() != null || url.getQuery() != null || url.getFragment() != null
                || !List.of("http", "https").contains(url.getScheme())
                || !(url.getPath().isEmpty() || url.getPath().equals("/"))) {
            throw new IllegalArgumentException("The market service URL must be an HTTP origin");
        }
        if (!MarketServiceIdentity.valid(key)) {
            throw new IllegalArgumentException("A market service credential is required");
        }
        var requests = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).build());
        requests.setReadTimeout(Duration.ofSeconds(7));
        this.client = RestClient.builder().baseUrl(origin).requestFactory(requests)
                .defaultHeader(MarketServiceIdentity.HEADER, key).build();
        this.mapper = mapper;
    }

    @Override
    public Instrument instrument(String id) {
        return get(uri -> uri.path(INSTRUMENTS).pathSegment("{id}").build(id), Instrument.class);
    }

    @Override
    public Optional<byte[]> logo(String id) {
        try {
            return client.get().uri(uri -> uri.path(INSTRUMENTS).pathSegment("{id}", "logo").build(id))
                    .accept(MediaType.IMAGE_PNG).exchange((request, response) -> {
                        if (response.getStatusCode().value() == 404) return Optional.empty();
                        if (response.getStatusCode().value() != 200
                                || !MediaType.IMAGE_PNG.isCompatibleWith(response.getHeaders().getContentType())) {
                            throw MeritzReadClient.unavailable("종목 로고를 잠시 불러올 수 없어요.");
                        }
                        byte[] image = response.getBody().readNBytes(MAX_IMAGE_BYTES + 1);
                        if (!InstrumentLogoData.isPng(image)) {
                            throw MeritzReadClient.unavailable("종목 로고를 확인할 수 없어요.");
                        }
                        return Optional.of(image);
                    });
        } catch (RestClientException error) {
            throw MeritzReadClient.unavailable("종목 로고를 잠시 불러올 수 없어요.");
        }
    }

    @Override
    public List<Instrument> search(String query, String market, String assetType, int offset, int limit, String sort) {
        return List.of(get(uri -> uri.path(INSTRUMENTS).queryParam("q", "{q}")
                .queryParam("market", market).queryParam("assetType", assetType)
                .queryParam("offset", offset).queryParam("limit", limit).queryParam("sort", "{sort}")
                .build(Map.of("q", query, "sort", sort)), Instrument[].class));
    }

    @Override
    public Quote quote(String id) {
        return get(uri -> uri.path(INSTRUMENTS).pathSegment("{id}", "quote")
                .queryParam("details", true).build(id), Quote.class);
    }

    @Override
    public ExtendedHours extendedQuote(String id) {
        return get(uri -> uri.path(INSTRUMENTS).pathSegment("{id}", "extended-quote").build(id), ExtendedHours.class);
    }

    @Override
    public OrderBook orderBook(String id) {
        return get(uri -> uri.path(INSTRUMENTS).pathSegment("{id}", "order-book").build(id), OrderBook.class);
    }

    @Override
    public Candles candles(String id, String interval) {
        return get(uri -> uri.path(INSTRUMENTS).pathSegment("{id}", "candles")
                .queryParam("interval", "{interval}").build(id, interval), Candles.class);
    }

    @Override
    public FxRate usdRate() {
        return get(uri -> uri.path("/internal/market/v1/usd-rate").build(), FxRate.class);
    }

    @Override
    public void requireRegularSession(String id) {
        if (!get(uri -> uri.path("/internal/market/v1/session").pathSegment("{id}").build(id), Boolean.class)) {
            throw MeritzReadClient.unavailable("정규장 정보를 확인하지 못했습니다.");
        }
    }

    private <T> T get(Function<UriBuilder, URI> path, Class<T> type) {
        try {
            return client.get().uri(path).exchange((request, response) -> {
                JsonNode body = response.bodyTo(JsonNode.class);
                HttpStatus status = HttpStatus.resolve(response.getStatusCode().value());
                String detail = body == null ? "" : body.path("error").path("message").asText();
                if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.NOT_FOUND || status == HttpStatus.CONFLICT) {
                    throw new ResponseStatusException(status,
                            detail.isBlank() ? "시세 조회 조건을 확인해주세요." : detail);
                }
                if (status == HttpStatus.SERVICE_UNAVAILABLE && !detail.isBlank()) {
                    throw MeritzReadClient.unavailable(detail);
                }
                if (status != HttpStatus.OK || body == null || !body.path("success").asBoolean()
                        || !body.hasNonNull("response")) {
                    throw MeritzReadClient.unavailable("시세 서비스에 연결하지 못했습니다.");
                }
                return mapper.convertValue(body.path("response"), type);
            });
        } catch (RestClientException | IllegalArgumentException error) {
            throw MeritzReadClient.unavailable("시세 서비스 응답을 확인하지 못했습니다.");
        }
    }
}
