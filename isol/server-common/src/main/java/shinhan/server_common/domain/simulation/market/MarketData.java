package shinhan.server_common.domain.simulation.market;

import java.util.List;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Candles;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.ExtendedHours;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.FxRate;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.OrderBook;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Quote;

public interface MarketData {
    Instrument instrument(String id);
    default List<Instrument> search(String query, String market, String assetType, int offset, int limit) {
        return search(query, market, assetType, offset, limit, "marketCap");
    }
    List<Instrument> search(String query, String market, String assetType, int offset, int limit, String sort);
    Quote quote(String id);
    ExtendedHours extendedQuote(String id);
    OrderBook orderBook(String id);
    Candles candles(String id, String interval);
    FxRate usdRate();
    void requireRegularSession(String id);
}
