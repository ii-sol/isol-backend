package shinhan.server_common.domain.simulation.market;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.global.config.ObjectMapperConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

class MeritzMarketDataTest {
    private static final String US = "US:AX:SPY";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T15:00:10Z"), ZoneOffset.UTC);
    private MockRestServiceServer server;
    private MeritzMarketData market;

    @BeforeEach
    void setUp() {
        setUpMarket(CLOCK);
    }

    private void setUpMarket(Clock clock) {
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        market = new MeritzMarketData(new MeritzInstrumentCatalog(""),
                new MeritzReadClient(builder, "test-key", "test-secret", "020000000001"), clock);
    }

    @Test
    void authorizesOnceAndReadsOnlyMarketDataForBookAndQuote() {
        token();
        read("/market/v1/overseas/orderbook",
                Map.of("mrkt_cls_code", "AX", "iscd", "SPY", "dely_rltm_cls_code", "0"), """
                {"rsp_cd":"0000","data":{"acpl_hour":"100008","askp1":"601.25","askp2":"601.20",
                "askp_rsqn1":"100","askp_rsqn2":"20","askp3":"0","bidp1":"601.10","bidp_rsqn1":"20"}}
                """);
        read("/market/v1/overseas/prices", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":[{"iscd":"SPY","prpr":"601.15","dely_yn":"Y"}]}
                """);

        var book = market.orderBook(US);
        assertFalse(book.delayed());
        assertEquals("601.20", book.asks().get(0).price());
        assertEquals(20L, book.asks().get(0).quantity());
        assertEquals(2, book.asks().size());
        assertEquals("601.10", book.bids().get(0).price());
        assertEquals(book, market.orderBook(US));
        assertTrue(market.quote(US).delayed());
        assertNull(market.quote(US).previousClose());
        assertNull(market.quote(US).changePercent());
        server.verify();
    }

    @Test
    void derivesPriceChangesFromTheMarketSpecificPreviousClose() {
        token();
        read("/market/v1/prices", Map.of("iscd", "005930"), """
                {"rsp_cd":"0000","data":{"shrn_iscd":"A005930","stck_prpr":"72000","sdpr":"80000"}}
                """);
        read("/market/v1/overseas/prices", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":{"iscd":"SPY","prpr":"601.25","prdy_clpr":"600.00"}}
                """);

        var kr = market.quote("KR:KRX:005930");
        assertEquals("80000", kr.previousClose());
        assertEquals("-8000", kr.changeAmount());
        assertEquals("-10", kr.changePercent());
        var us = market.quote(US);
        assertEquals("600", us.previousClose());
        assertEquals("1.25", us.changeAmount());
        assertEquals("0.2083", us.changePercent());
        server.verify();
    }

    @Test
    void usesDocumentedDirectionCodesForUnsignedProviderChanges() {
        token();
        read("/market/v1/overseas/prices", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":{"iscd":"SPY","prpr":"598.75","prdy_vrss_sign":"5",
                "prdy_vrss":"1.25","prdy_ctrt":"0.21"}}
                """);

        var quote = market.quote(US);
        assertEquals("600", quote.previousClose());
        assertEquals("-1.25", quote.changeAmount());
        assertEquals("-0.21", quote.changePercent());
        server.verify();
    }

    @Test
    void requiresAContemporaryDatedPreMarketBarAndUsesThePreviousTradingDaysClose() {
        setUpMarket(Clock.fixed(Instant.parse("2026-12-07T13:30:10Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/candles/minutes", Map.of("iscd", "SPY", "hour_cls_code", "60"), """
                {"rsp_cd":"0000","data":[
                  {"korea_date":"20261207","korea_hour":"234000","prpr":"700"},
                  {"korea_date":"20261207","korea_hour":"223100","prpr":"680"},
                  {"korea_date":"20261207","korea_hour":"223000","prpr":"620","iscd":"OTHER"},
                  {"korea_date":"20261207","korea_hour":"222900","prpr":"604"},
                  {"korea_date":"20261207","korea_hour":"222000","prpr":"602"},
                  {"korea_date":"20261207","korea_hour":"170000","prpr":"650"},
                  {"korea_date":"20261204","korea_hour":"223000","prpr":"640"},
                  {"korea_hour":"223000","prpr":"630"}
                ]}
                """);
        read("/market/v1/overseas/candles/days", Map.of("iscd", "SPY", "mod_stpr_cls_code", "0"), """
                {"rsp_cd":"0000","data":[{"date":"20261207","prpr":"610"},
                {"date":"20261204","prpr":"600"},{"date":"20261203","prpr":"599"}]}
                """);

        var extended = market.extendedQuote(US);
        assertEquals("PRE", extended.phase());
        assertEquals("604", extended.quote().price());
        assertEquals("600", extended.quote().referencePrice());
        assertEquals("REGULAR_PRICE", extended.quote().reference());
        assertEquals("0.6667", extended.quote().changePercent());
        assertEquals(Instant.parse("2026-12-07T13:29:00Z"), extended.quote().observedAt());
        assertEquals("MERITZ_REST_MINUTE", extended.quote().source());
        assertFalse(extended.quote().delayed());
        server.verify();
    }

    @Test
    void doesNotFillPreMarketFromOlderBarsOrRequireAReadDuringRegularTrading() {
        assertEquals("REGULAR", market.extendedQuote(US).phase());
        assertNull(market.extendedQuote(US).quote());
        assertEquals("UNSUPPORTED", market.extendedQuote("KR:KRX:005930").phase());
        server.verify();

        setUpMarket(Clock.fixed(Instant.parse("2026-12-07T13:30:10Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/candles/minutes", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":[{"korea_date":"20261204","korea_hour":"223000","prpr":"640"},
                {"korea_hour":"223000","prpr":"630"}]}
                """);

        var extended = market.extendedQuote(US);
        assertEquals("PRE", extended.phase());
        assertNull(extended.quote());
        server.verify();
    }

    @Test
    void comparesAfterHoursWithTheSameEasternTradingDayRegularClose() {
        setUpMarket(Clock.fixed(Instant.parse("2026-12-07T22:21:00Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/prices/after", Map.of("mrkt_cls_code", "OQ", "iscd", "NVDA"), """
                {"rsp_cd":"0000","data":{"iscd":"NVDA","mkt_aft_prpr":"130.5681","mkt_aft_prdy_vrss_sign":"5",
                "mkt_aft_prdy_vrss":"8.2419","mkt_aft_prdy_ctrt":"5.94"}}
                """);
        read("/market/v1/overseas/candles/days", Map.of("iscd", "NVDA", "mod_stpr_cls_code", "0"), """
                {"rsp_cd":"0000","data":[{"date":"20261208","prpr":"132","iscd":"NVDA"},
                {"date":"20261204","prpr":"138.81","iscd":"NVDA"},
                {"date":"20261207","prpr":"129","iscd":"OTHER"},
                {"date":"20261207","prpr":"130.8700","iscd":"NVDA"}]}
                """);

        var extended = market.extendedQuote("US:OQ:NVDA");
        assertEquals("AFTER", extended.phase());
        assertEquals("AFTER", extended.quote().session());
        assertEquals("130.5681", extended.quote().price());
        assertEquals("-0.3019", extended.quote().changeAmount());
        assertEquals("-0.2307", extended.quote().changePercent());
        assertEquals("130.87", extended.quote().referencePrice());
        assertEquals("REGULAR_PRICE", extended.quote().reference());
        assertNull(extended.quote().observedAt());
        assertEquals(Instant.parse("2026-12-07T22:21:00Z"), extended.quote().receivedAt());
        assertEquals("MERITZ_REST_AFTER", extended.quote().source());
        server.verify();
    }

    @Test
    void keepsTheAfterHoursPriceWhenTheEarlyCloseDailyBarIsUnavailable() {
        setUpMarket(Clock.fixed(Instant.parse("2026-11-27T18:30:00Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/prices/after", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":{"iscd":"SPY","mkt_aft_prpr":"599.25","mkt_aft_prdy_vrss_sign":"5",
                "mkt_aft_prdy_vrss":"0.75"}}
                """);
        read("/market/v1/overseas/candles/days", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":[{"date":"20261125","prpr":"600"}]}
                """);
        var extended = market.extendedQuote(US);
        assertEquals("AFTER", extended.phase());
        assertEquals("599.25", extended.quote().price());
        assertNull(extended.quote().changeAmount());
        assertNull(extended.quote().changePercent());
        assertNull(extended.quote().referencePrice());
        server.verify();
    }

    @Test
    void matchesTheLatestCompletedSessionAcrossTheWeekendBeforeComparingAnUndatedQuote() {
        setUpMarket(Clock.fixed(Instant.parse("2026-11-29T15:00:00Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/prices/after", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":{"iscd":"SPY","mkt_aft_prpr":"605","mkt_aft_prdy_vrss_sign":"2",
                "mkt_aft_prdy_vrss":"5"}}
                """);
        read("/market/v1/overseas/candles/days", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","data":[{"date":"20261127","prpr":"604"},{"date":"20261125","prpr":"600"}]}
                """);
        var extended = market.extendedQuote(US);
        assertEquals("CLOSED", extended.phase());
        assertEquals("604", extended.quote().referencePrice());
        assertEquals("1", extended.quote().changeAmount());
        server.verify();
    }

    @Test
    void doesNotSubstituteARegularQuoteWhenTheAfterHoursFeedHasNoData() {
        setUpMarket(Clock.fixed(Instant.parse("2026-12-07T22:00:00Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/overseas/prices/after", Map.of("iscd", "SPY"), """
                {"rsp_cd":"5820","data":[]}
                """);

        var extended = market.extendedQuote(US);
        assertEquals("AFTER", extended.phase());
        assertNull(extended.quote());
        server.verify();
    }

    @Test
    void onlyAddsMarketServiceQuoteFieldsForCallersThatRequestThem() {
        var selected = new MeritzMarketData.Quote(US, "USD", "603.10", "MERITZ_REST", CLOCK.instant(),
                false, "600", "3.1", "0.5167");
        MarketData stub = mock(MarketData.class);
        when(stub.quote(US)).thenReturn(selected);
        var standalone = new MeritzMarketController(stub, true);
        var role = new MeritzMarketController(stub, false);
        var mapper = new ObjectMapperConfig().objectMapper();

        var legacy = mapper.valueToTree(standalone.quote(US, false)).path("response");
        assertEquals(6, legacy.size());
        assertFalse(legacy.has("previousClose"));
        assertEquals("603.10", legacy.path("price").asText());
        assertNull(mapper.convertValue(legacy, MeritzMarketData.Quote.class).changePercent());
        assertEquals("0.5167", mapper.valueToTree(standalone.quote(US, true)).path("response")
                .path("changePercent").asText());
        assertEquals("600", mapper.valueToTree(role.quote(US, false)).path("response")
                .path("previousClose").asText());
    }

    @Test
    void refusesToUseUnknownOrStaleBookAsCurrent() {
        token();
        read("/market/v1/orderbook", Map.of("mrkt_div_code", "J", "iscd", "005930"), """
                {"rsp_cd":"0000","data":{"shrn_iscd":"005930","prpr_hour":"152900","askp":"72000",
                "askp_rsqn1":"40","bidp":"71900","bidp_rsqn1":"30"}}
                """);
        assertTrue(market.orderBook("KR:KRX:005930").delayed());
        server.verify();
    }

    @Test
    void parsesOverseasCandlesWithKoreanTimeAndRejectsInvalidOhlc() {
        token();
        read("/market/v1/overseas/candles/minutes", Map.of("hour_cls_code", "60", "iscd", "SPY"), """
                {"rsp_cd":"0000","data":[
                  {"korea_date":"20261208","korea_hour":"000000","oprc":"101","hprc":"104","lprc":"100","prpr":"103","cntg_vol":"80"},
                  {"korea_date":"20261207","korea_hour":"235900","oprc":"100","hprc":"102","lprc":"99","prpr":"101","cntg_vol":"20"},
                  {"korea_date":"20261207","korea_hour":"235800","oprc":"100","hprc":"90","lprc":"89","prpr":"98"}
                ]}
                """);

        var candles = market.candles(US, "1m").items();
        assertEquals(2, candles.size());
        assertEquals(Instant.parse("2026-12-07T14:59:00Z"), candles.get(0).startsAt());
        assertEquals(Instant.parse("2026-12-07T15:00:00Z"), candles.get(1).startsAt());
        assertEquals(LocalDate.parse("2026-12-07"), candles.get(1).tradingDate());
        assertEquals("80", candles.get(1).volume());
        server.verify();
    }

    @Test
    void servesAdjustedDailyCandlesAndAllowsOnlyRegularMarketSessions() {
        token();
        read("/market/v1/candles/days", Map.of("mrkt_div_code", "TJ", "exch_use_yn", "Y"), """
                {"rsp_cd":"0000","data":[{"date":"20261204","oprc":"70000","hprc":"71000",
                "lprc":"69500","stck_clpr":"70700","acml_vol":"10000"}]}
                """);
        read("/reference/v1/overseas/market-hours", Map.of("ovrs_stck_mrkt_tr_cls_code", "01"), """
                {"rsp_cd":"5766","data":[{"ovrs_mkop_cls_code":"004"}]}
                """);
        read("/reference/v1/market-days", Map.of(), """
                {"rsp_cd":"0000","data":[{"tday_bsdy":"20261207","sta_hour":"090000","fin_hour":"153000"}]}
                """);

        assertEquals(LocalDate.parse("2026-12-04"), market.candles("KR:KRX:005930", "1d").items().get(0).tradingDate());
        market.requireRegularSession(US);
        assertEquals(HttpStatus.CONFLICT,
                assertThrows(ResponseStatusException.class, () -> market.requireRegularSession("KR:KRX:005930")).getStatusCode());
        server.verify();
    }

    @Test
    void datesDomesticMinuteCandlesAfterHoursAndStopsAtAnOlderSession() {
        setUpMarket(Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC));
        token();
        read("/market/v1/candles/minutes", Map.of("iscd", "005930", "hour_cls_code", "60"), """
                {"rsp_cd":"0000","data":[
                  {"cntg_hour":"193000","oprc":"70200","hprc":"70500","lprc":"70100","prpr":"70400"},
                  {"cntg_hour":"192900","oprc":"70100","hprc":"70500","lprc":"70000","prpr":"70200"},
                  {"cntg_hour":"200000","oprc":"69900","hprc":"70000","lprc":"69000","prpr":"69200"},
                  {"cntg_hour":"192800","oprc":"69900","hprc":"70000","lprc":"69000","prpr":"69200"}
                ]}
                """);
        read("/market/v1/candles/days", Map.of("mrkt_div_code", "TJ", "iscd", "005930"), """
                {"rsp_cd":"0000","data":[{"date":"20261207"},{"date":"20261204"}]}
                """);

        var candles = market.candles("KR:KRX:005930", "1m");
        assertEquals(2, candles.items().size());
        assertEquals(Instant.parse("2026-12-07T10:30:00Z"), candles.items().get(1).startsAt());
        assertEquals(LocalDate.parse("2026-12-07"), candles.items().get(1).tradingDate());
        assertFalse(candles.delayed());
        server.verify();
    }

    @Test
    void loadsDailyContinuationAndDeduplicatesTheBoundary() {
        token();
        read("/market/v1/overseas/candles/days", Map.of("iscd", "SPY"), """
                {"rsp_cd":"0000","tr_cont":"1","tr_cont_key":"next-page","data":[
                  {"date":"20261207","oprc":"100","hprc":"105","lprc":"99","prpr":"104"}
                ]}
                """);
        read("/market/v1/overseas/candles/days", Map.of("iscd", "SPY", "tr_cont", "1", "tr_cont_key", "next-page"), """
                {"rsp_cd":"0000","tr_cont":"0","data":[
                  {"date":"20261207","oprc":"100","hprc":"105","lprc":"99","prpr":"103"},
                  {"date":"20261204","oprc":"100","hprc":"105","lprc":"99","prpr":"102"}
                ]}
                """);

        var candles = market.candles(US, "1d").items();
        assertEquals(2, candles.size());
        assertEquals(LocalDate.parse("2026-12-04"), candles.get(0).tradingDate());
        assertEquals("104", candles.get(1).close());
        server.verify();
    }

    @Test
    void usesTheLatestDatedUsdReferenceRateOnly() {
        token();
        read("/forex/v1/rates", Map.of("crcd", "USD", "stnd_date", "20261208"), """
                {"rsp_cd":"5820","data":[]}
                """);
        read("/forex/v1/rates", Map.of("crcd", "USD", "stnd_date", "20261207"), """
                {"rsp_cd":"0000","data":[{"crcd":"USD","tr_date":"20261207","stnd_exrt":"1400.1200"}]}
                """);
        var fx = market.usdRate();
        assertEquals(new BigDecimal("1400.1200"), fx.krwPerUsd());
        assertEquals(LocalDate.parse("2026-12-07"), fx.rateDate());
        server.verify();
    }

    @Test
    void loadsVerifiedFixedWidthDomesticAndDelimitedUsUniverse(@TempDir Path directory) throws Exception {
        Charset encoding = Charset.forName("MS949");
        Files.writeString(directory.resolve("mts_kospi_code.mst"),
                domesticRow("005930", "KR7005930003", "삼성전자", "ST", encoding)
                        + domesticRow("069500", "KR7069500007", "KODEX 200", "EF", encoding)
                        + domesticRow("0184E0", "KR70184E0006", "한글 ETF", "EF", encoding), encoding);
        Files.writeString(directory.resolve("mts_kosdaq_code.mst"), "", encoding);
        char delimiter = 96;
        Files.writeString(directory.resolve("mts_exst_code.mst"), String.join("\n",
                row(delimiter, "OQ", "AAPL", "애플", "Apple", "0"),
                row(delimiter, "AX", "SPY", "S&P ETF", "SPDR", "1"),
                row(delimiter, "NY", "BRK.B", "버크셔 해서웨이", "Berkshire", "0"),
                row(delimiter, "HK", "00700", "Tencent", "Tencent", "0")), encoding);

        var catalog = new MeritzInstrumentCatalog(directory.toString());
        assertEquals("ETF", catalog.instrument("KR:KRX:0184E0").assetType());
        assertEquals("USD", catalog.instrument("US:NY:BRK.B").currency());
        assertEquals(1, catalog.search("spdr", "US", "ETF", 0, 50).size());
        assertEquals("US:OQ:AAPL", catalog.search("애플", "", "STOCK", 0, 50).get(0).id());
        assertTrue(catalog.search("Tencent", "", "", 0, 50).isEmpty());
    }

    @Test
    void noCredentialsAndUnsupportedInstrumentFailBeforeNetworkAccess() {
        var builder = RestClient.builder();
        var noRequests = MockRestServiceServer.bindTo(builder).build();
        var missing = new MeritzMarketData(new MeritzInstrumentCatalog(""),
                new MeritzReadClient(builder, "", "", ""), CLOCK);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE,
                assertThrows(ResponseStatusException.class, () -> missing.quote(US)).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> missing.orderBook("US:HK:00700")).getStatusCode());
        noRequests.verify();
    }

    @Test
    void missingMacFailsBeforeIssuingAnAccessToken() {
        var builder = RestClient.builder();
        var noRequests = MockRestServiceServer.bindTo(builder).build();
        var readClient = new MeritzReadClient(builder, "test-key", "test-secret", "");
        var failure = assertThrows(ResponseStatusException.class,
                () -> readClient.read(MeritzReadClient.Endpoint.KR_QUOTE, Map.of()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, failure.getStatusCode());
        assertEquals("메리츠 시세 서버의 단말 주소 설정이 필요합니다.", failure.getReason());
        noRequests.verify();
    }

    @Test
    void refreshesAnExpiredTokenReportedAsHttp500AndAcceptsTheNoRowsCode() {
        token();
        server.expect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"EGW00123\"}"));
        token();
        server.expect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"5820\",\"data\":[]}"));

        assertTrue(market.candles(US, "1d").items().isEmpty());
        server.verify();
    }

    private void token() {
        server.expect(request -> assertEquals("/oauth2/token", request.getURI().getPath()))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"access_token":"test-token","expires_in":600}
                        """, MediaType.APPLICATION_JSON));
    }

    private void read(String path, Map<String, String> query, String json) {
        server.expect(request -> {
                    assertEquals(path, request.getURI().getPath());
                    query.forEach((key, value) -> assertTrue(request.getURI().getQuery().contains(key + "=" + value)));
                })
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer test-token"))
                .andExpect(header("mac_address", "020000000001"))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private static String domesticRow(String symbol, String isin, String name, String type, Charset encoding) {
        return "%-9s%s%s%s%s\n".formatted(symbol, isin, name,
                " ".repeat(59 - name.getBytes(encoding).length), type + "0".repeat(36));
    }

    private static String row(char delimiter, String... fields) {
        return String.join(String.valueOf(delimiter), fields);
    }
}
