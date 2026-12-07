package shinhan.server_common.domain.simulation.market;

import java.util.List;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Candles;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.FxRate;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Instrument;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.OrderBook;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.Quote;

public interface MarketData {
    Instrument instrument(String id);
    List<Instrument> search(String query, String market, String assetType, int offset, int limit);
    Quote quote(String id);
    OrderBook orderBook(String id);
    Candles candles(String id, String interval);
    FxRate usdRate();
    void requireRegularSession(String id);
}
