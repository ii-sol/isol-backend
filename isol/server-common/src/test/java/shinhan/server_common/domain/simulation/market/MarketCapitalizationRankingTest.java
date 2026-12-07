package shinhan.server_common.domain.simulation.market;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarketCapitalizationRankingTest {
    private final MeritzInstrumentCatalog catalog = new MeritzInstrumentCatalog("", () -> Map.of(
            "KR:005930", new BigDecimal("1000000000000"),
            "KR:000660", new BigDecimal("2000000000000"),
            "KR:069500", new BigDecimal("9000000000000"),
            "US:AAPL", new BigDecimal("4000000000000"),
            "US:MSFT", new BigDecimal("3000000000000"),
            "US:BRK.B", new BigDecimal("2500000000000")));

    @Test
    void ranksAcrossMarketsBeforePaginating() {
        var first = catalog.search("", "", "", 0, 2);
        var second = catalog.search("", "", "", 2, 2);

        assertEquals(List.of("AAPL", "MSFT"), first.stream().map(Instrument::symbol).toList());
        assertEquals(List.of("BRK.B", "000660"), second.stream().map(Instrument::symbol).toList());
        assertEquals("4000000000000", first.get(0).marketCapKrw());
    }

    @Test
    void keepsFiltersAndSeparatesUnknownEtfCapitalizations() {
        assertEquals("000660", catalog.search("", "KR", "STOCK", 0, 1).get(0).symbol());
        assertEquals("005930", catalog.search("005930", "KR", "", 0, 1).get(0).symbol());
        assertNull(catalog.search("069500", "KR", "ETF", 0, 1).get(0).marketCapKrw());
    }

    @Test
    void allowsKoreanNameOrderingWithoutLosingSearchPriority() {
        var named = catalog.search("", "US", "STOCK", 0, 100, "name");
        var symbols = named.stream().map(Instrument::symbol).toList();
        assertTrue(symbols.indexOf("MSFT") >= 0 && symbols.indexOf("MSFT") < symbols.indexOf("AAPL"));
        assertEquals("AAPL", catalog.search("AAPL", "US", "", 0, 1, "name").get(0).symbol());
        var unsupported = assertThrows(ResponseStatusException.class, () -> catalog.search("", "US", "", 0, 5, "volume"));
        assertEquals(400, unsupported.getStatusCode().value());
    }
}
