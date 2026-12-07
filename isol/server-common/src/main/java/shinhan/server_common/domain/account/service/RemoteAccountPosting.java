package shinhan.server_common.domain.account.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

@Component
@Primary
@Profile("!account-writer")
@ConditionalOnProperty(name = "isol.account.service.url")
class RemoteAccountPosting implements AccountPosting {
    private static final String PATH = "/internal/account/v1";
    private final RestClient client;
    private final RestClient shortTimeoutClient;

    RemoteAccountPosting(@Value("${isol.account.service.url}") String origin,
                         @Value("${isol.account.service.key:}") String key,
                         @Value("${isol.account.service.ssl-bundle:}") String sslBundle,
                         SslBundles sslBundles) {
        URI uri = URI.create(origin);
        if (!secureOrigin(uri)) {
            throw new IllegalArgumentException("The account writer URL must be an HTTPS origin or a loopback HTTP origin");
        }
        if (!AccountServiceCredential.valid(key)) {
            throw new IllegalArgumentException("An account service credential is required");
        }
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2));
        if (!sslBundle.isBlank()) {
            if (!"https".equals(uri.getScheme())) {
                throw new IllegalArgumentException("An account service SSL bundle requires an HTTPS origin");
            }
            http.sslContext(sslBundles.getBundle(sslBundle).createSslContext());
        }
        var transport = http.build();
        client = client(origin, key, transport, Duration.ofSeconds(4));
        shortTimeoutClient = client(origin, key, transport, Duration.ofSeconds(2));
    }

    private static RestClient client(String origin, String key, HttpClient http, Duration timeout) {
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(origin).requestFactory(factory)
                .defaultHeader(AccountServiceCredential.HEADER, key).build();
    }

    @Override
    public Receipt post(Posting posting) {
        return send(client, "/postings", posting, Receipt.class);
    }

    @Override
    public Balances move(Movement movement) {
        return send(client, "/movements", movement, Balances.class);
    }

    @Override
    public void open(NewAccount account) {
        send(shortTimeoutClient, "/accounts", account, Void.class);
    }

    <T> T read(String operation, Class<T> type, Object... parameters) {
        try {
            return shortTimeoutClient.get().uri(PATH + operation, parameters).exchange((request, response) -> {
                var status = HttpStatus.resolve(response.getStatusCode().value());
                if (status == HttpStatus.OK) {
                    T body = response.bodyTo(type);
                    if (body != null) return body;
                }
                if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.NOT_FOUND || status == HttpStatus.CONFLICT) {
                    JsonNode detail = response.bodyTo(JsonNode.class);
                    if (detail != null && detail.hasNonNull("message")) {
                        throw rejected(status, detail);
                    }
                }
                throw readUnavailable();
            });
        } catch (RestClientException unavailable) {
            throw readUnavailable();
        }
    }

    private static <T> T send(RestClient client, String operation, Object command, Class<T> type) {
        try {
            return client.post().uri(PATH + operation).body(command).exchange((request, response) -> {
                var status = HttpStatus.resolve(response.getStatusCode().value());
                if (status == HttpStatus.NO_CONTENT && type == Void.class) return null;
                if (status == HttpStatus.OK && type != Void.class) {
                    T body = response.bodyTo(type);
                    if (body != null) return body;
                }
                if (status == HttpStatus.BAD_REQUEST || status == HttpStatus.NOT_FOUND || status == HttpStatus.CONFLICT) {
                    JsonNode detail = response.bodyTo(JsonNode.class);
                    throw rejected(status, detail);
                }
                throw unavailable();
            });
        } catch (RestClientException unavailable) {
            throw unavailable();
        }
    }

    private static RuntimeException rejected(HttpStatus status, JsonNode detail) {
        if (detail == null) return unavailable();
        return switch (detail.path("code").asText()) {
            case "NOT_FOUND_ACCOUNT" -> new CustomException(ErrorCode.NOT_FOUND_ACCOUNT);
            case "INSUFFICIENT_BALANCE" -> new CustomException(ErrorCode.INSUFFICIENT_BALANCE);
            default -> new ResponseStatusException(status, detail.path("message").asText("원장 명령을 처리할 수 없어요."));
        };
    }

    private static boolean secureOrigin(URI uri) {
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))) return false;
        return "https".equals(uri.getScheme()) || "http".equals(uri.getScheme())
                && List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "원장 이체 결과를 확인하지 못했어요.");
    }

    private static ResponseStatusException readUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "계좌 정보를 불러올 수 없어요. 잠시 후 다시 시도해주세요.");
    }
}
