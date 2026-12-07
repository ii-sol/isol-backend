package shinhan.server_common.domain.mission.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class MissionServiceTransport {
    private MissionServiceTransport() {}

    public static RestClient client(String origin, String bundle, SslBundles bundles, String keyHeader, String key) {
        var uri = URI.create(origin);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))) {
            throw new IllegalArgumentException("An internal service URL must be an origin");
        }
        boolean https = "https".equals(uri.getScheme());
        boolean loopback = List.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
        if (!https && !("http".equals(uri.getScheme()) && loopback && bundle.isBlank())) {
            throw new IllegalArgumentException("An internal service URL must use HTTPS outside loopback");
        }
        if (!MissionServiceCredential.valid(key)) {
            throw new IllegalArgumentException("An internal service credential is required");
        }
        var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1));
        if (!bundle.isBlank()) transport.sslContext(bundles.getBundle(bundle).createSslContext());
        var factory = new JdkClientHttpRequestFactory(transport.build());
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().baseUrl(origin).requestFactory(factory).defaultHeader(keyHeader, key).build();
    }
}
