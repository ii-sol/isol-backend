package shinhan.server_common.domain.simulation.market;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
final class MeritzReadClient {
    private static final String BASE_URL = "https://openapi.imeritz.com:9443";
    private static final Set<String> SUCCESS_CODES = Set.of("0000", "0001", "5766");
    private static final Set<String> EXPIRED_TOKEN_CODES = Set.of("EGW00121", "EGW00123");
    private final RestClient http;
    private final String key;
    private final String secret;
    private final String macAddress;
    private AccessToken cached;

    enum Endpoint {
        KR_QUOTE("/market/v1/prices"),
        US_QUOTE("/market/v1/overseas/prices"),
        US_AFTER_QUOTE("/market/v1/overseas/prices/after"),
        KR_DAILY("/market/v1/candles/days"),
        KR_MINUTES("/market/v1/candles/minutes"),
        US_DAILY("/market/v1/overseas/candles/days"),
        US_MINUTES("/market/v1/overseas/candles/minutes"),
        KR_BOOK("/market/v1/orderbook"),
        US_BOOK("/market/v1/overseas/orderbook"),
        KR_MARKET_DAY("/reference/v1/market-days"),
        US_MARKET_HOURS("/reference/v1/overseas/market-hours"),
        FX_RATES("/forex/v1/rates");

        private final String path;

        Endpoint(String path) {
            this.path = path;
        }
    }

    @Autowired
    MeritzReadClient(
            @Value("${MERITZ_APP_KEY:}") String key,
            @Value("${MERITZ_APP_SECRET:}") String secret,
            @Value("${MERITZ_MAC_ADDRESS:}") String macAddress) {
        this(builder(), key, secret, macAddress);
    }

    MeritzReadClient(RestClient.Builder builder, String key, String secret, String macAddress) {
        this.http = builder.baseUrl(BASE_URL).build();
        this.key = key;
        this.secret = secret;
        this.macAddress = macAddress;
    }

    private static RestClient.Builder builder() {
        var factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        return RestClient.builder().requestFactory(factory);
    }

    JsonNode read(Endpoint endpoint, Map<String, String> params) {
        return page(endpoint, params).data();
    }

    Page page(Endpoint endpoint, Map<String, String> params) {
        try {
            return get(endpoint, params, token());
        } catch (TokenExpired expired) {
            invalidate(expired.token);
            try {
                return get(endpoint, params, token());
            } catch (TokenExpired repeated) {
                invalidate(repeated.token);
                throw unavailable("메리츠 시세 인증을 갱신하지 못했습니다.");
            }
        }
    }

    private Page get(Endpoint endpoint, Map<String, String> params, String token) {
        try {
            return http.get().uri(uri -> {
                        uri.path(endpoint.path);
                        params.forEach(uri::queryParam);
                        return uri.build();
                    })
                    .headers(headers -> {
                        headers.setBearerAuth(token);
                        if (!macAddress.isBlank()) {
                            headers.set("mac_address", macAddress);
                        }
                    })
                    .exchange((request, response) -> {
                        if (response.getStatusCode().value() == 401) {
                            throw new TokenExpired(token);
                        }
                        if (response.getStatusCode().value() == 429) {
                            throw unavailable("메리츠 조회 요청이 많습니다. 잠시 후 다시 시도해주세요.");
                        }
                        JsonNode body = response.bodyTo(JsonNode.class);
                        if (body == null) {
                            throw unavailable("메리츠 시세 응답이 비어 있습니다.");
                        }
                        String code = body.path("rsp_cd").asText();
                        if (EXPIRED_TOKEN_CODES.contains(code)) {
                            throw new TokenExpired(token);
                        }
                        if ("EGW00200".equals(code)) {
                            throw unavailable("메리츠 조회 요청이 많습니다. 잠시 후 다시 시도해주세요.");
                        }
                        if ("5820".equals(code) || (response.getStatusCode().is2xxSuccessful() && SUCCESS_CODES.contains(code))) {
                            String nextKey = body.path("tr_cont_key").asText("").strip();
                            boolean more = "1".equals(body.path("tr_cont").asText()) && nextKey.length() <= 512;
                            return new Page(body.path("data"), more ? nextKey : "");
                        }
                        throw unavailable("메리츠에서 시세를 제공하지 못했습니다.");
                    });
        } catch (RestClientException exception) {
            throw unavailable("메리츠에 연결하지 못했습니다. 잠시 후 다시 시도해주세요.");
        }
    }

    private synchronized String token() {
        if (key.isBlank() || secret.isBlank()) {
            throw unavailable("메리츠 시세 조회 설정이 필요합니다.");
        }
        if (!macAddress.matches("[0-9A-F]{12}")) {
            throw unavailable("메리츠 시세 서버의 단말 주소 설정이 필요합니다.");
        }
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) {
            return cached.value();
        }
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", key);
        form.add("client_secret", secret);
        form.add("scope", "login");
        try {
            JsonNode response = http.post().uri("/oauth2/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(JsonNode.class);
            if (response == null || response.path("access_token").asText().isBlank()) {
                throw unavailable("메리츠 시세 인증에 실패했습니다.");
            }
            long seconds = response.path("expires_in").asLong(60);
            cached = new AccessToken(response.path("access_token").asText(),
                    Instant.now().plusSeconds(Math.max(1, seconds - 30)));
            return cached.value();
        } catch (RestClientException exception) {
            throw unavailable("메리츠 시세 인증에 실패했습니다.");
        }
    }

    private synchronized void invalidate(String used) {
        if (cached != null && cached.value().equals(used)) {
            cached = null;
        }
    }

    static ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }

    private record AccessToken(String value, Instant expiresAt) {}
    record Page(JsonNode data, String nextKey) {}

    private static final class TokenExpired extends RuntimeException {
        private final String token;

        private TokenExpired(String token) {
            this.token = token;
        }
    }
}
