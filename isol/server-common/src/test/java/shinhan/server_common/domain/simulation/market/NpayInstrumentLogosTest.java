package shinhan.server_common.domain.simulation.market;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;

class NpayInstrumentLogosTest {
    private static final String IMAGE = "https://ssl.pstatic.net/imgstock/fn/real/logo/png/brand/foreign/StockBRANDSPDR.png";
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aBV0AAAAASUVORK5CYII=");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void resolvesVerifiedBytesAndReusesTheSameCanonicalInstrument() {
        var visited = new ArrayList<URI>();
        var upstream = WebClient.builder().exchangeFunction(request -> {
            assertFalse(request.headers().containsKey(HttpHeaders.AUTHORIZATION));
            assertFalse(request.headers().containsKey(HttpHeaders.COOKIE));
            URI uri = request.url();
            visited.add(uri);
            if (uri.getPath().endsWith("/SPY/basic")) return Mono.just(ClientResponse.create(HttpStatus.CONFLICT).build());
            if (uri.getPath().endsWith("/SPY.K/basic")) {
                return Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                        .body("""
                                {"reutersCode":"SPY.K","itemLogoPngUrl":"%s"}
                                """.formatted(IMAGE)).build());
            }
            assertEquals(IMAGE, uri.toString());
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_PNG_VALUE)
                    .body(Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(PNG))).build());
        }).build();
        var logos = logos(upstream);

        assertArrayEquals(PNG, logos.logo("US:AX:SPY").orElseThrow());
        assertArrayEquals(PNG, logos.logo("us:ax:spy").orElseThrow());
        assertEquals(3, visited.size());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> logos.logo("US:NY:UNKNOWN")).getStatusCode());
        assertEquals(3, visited.size());
    }

    @Test
    void ignoresUnmatchedIssuerMetadataAndOnlyAcceptsKnownPngOrigins() throws Exception {
        assertEquals(URI.create(IMAGE), NpayInstrumentLogos.verifiedImage(mapper.readTree("""
                {"reutersCode":"SPY","itemLogoPngUrl":"%s"}
                """.formatted(IMAGE)), "SPY").orElseThrow());
        assertTrue(NpayInstrumentLogos.verifiedImage(mapper.readTree("""
                {"reutersCode":"VOO","itemLogoPngUrl":"%s"}
                """.formatted(IMAGE)), "SPY").isEmpty());
        assertTrue(NpayInstrumentLogos.verifiedImage(mapper.readTree("""
                {"reutersCode":"SPY","itemLogoPngUrl":"https://example.org/logo.png"}
                """), "SPY").isEmpty());
        assertFalse(InstrumentLogoData.isPng("<html>Not an image</html>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    @Test
    void usesMarketSpecificTickerCodesIncludingShareClasses() {
        assertEquals(List.of("034730"), NpayInstrumentLogos.providerCodes(instrument("KR", "KRX", "034730")));
        assertEquals(List.of("COST.O"), NpayInstrumentLogos.providerCodes(instrument("US", "OQ", "COST")));
        assertEquals(List.of("BRKb"), NpayInstrumentLogos.providerCodes(instrument("US", "NY", "BRK.B")));
        assertEquals(List.of("BITO", "BITO.K"), NpayInstrumentLogos.providerCodes(instrument("US", "AX", "BITO")));
        assertEquals(List.of("PLTR.O"), NpayInstrumentLogos.providerCodes(instrument("US", "NY", "PLTR")));
        assertEquals(List.of(), NpayInstrumentLogos.providerCodes(instrument("US", "OQ", "BRK-B")));
    }

    private NpayInstrumentLogos logos(WebClient client) {
        return new NpayInstrumentLogos(new MeritzInstrumentCatalog(""), mapper, client,
                Clock.fixed(Instant.parse("2026-12-07T15:00:00Z"), ZoneOffset.UTC));
    }

    private static Instrument instrument(String market, String venue, String symbol) {
        return new Instrument(market + ":" + venue + ":" + symbol, market, venue, symbol, symbol,
                "USD", "STOCK", null);
    }
}
