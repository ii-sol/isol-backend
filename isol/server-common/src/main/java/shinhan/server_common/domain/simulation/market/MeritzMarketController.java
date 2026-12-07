package shinhan.server_common.domain.simulation.market;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2/market/instruments")
public class MeritzMarketController {
    private final MarketData market;
    private final boolean standaloneMarket;

    MeritzMarketController(MarketData market,
            @Value("${isol.market.standalone.enabled:false}") boolean standaloneMarket) {
        this.market = market;
        this.standaloneMarket = standaloneMarket;
    }

    @GetMapping
    ApiResult<List<MeritzMarketData.Instrument>> instruments(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String market,
            @RequestParam(defaultValue = "") String assetType,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(defaultValue = "marketCap") String sort) {
        return ApiUtils.success(this.market.search(q, market, assetType, offset, limit, sort));
    }

    @GetMapping("/{id}")
    ApiResult<MeritzMarketData.Instrument> instrument(@PathVariable String id) {
        return ApiUtils.success(market.instrument(id));
    }

    @GetMapping("/{id}/capabilities")
    ApiResult<MeritzMarketData.Capabilities> capabilities(@PathVariable String id) {
        return ApiUtils.success(new MeritzMarketData.Capabilities(market.instrument(id), List.of("1d", "1m"), "MERITZ_REST"));
    }

    @GetMapping("/{id}/quote")
    ApiResult<MeritzMarketData.Quote> quote(@PathVariable String id,
            @RequestParam(defaultValue = "false") boolean details) {
        var quote = market.quote(id);
        return ApiUtils.success(standaloneMarket && !details ? quote.withoutDetails() : quote);
    }

    @GetMapping("/{id}/extended-quote")
    ApiResult<MeritzMarketData.ExtendedHours> extendedQuote(@PathVariable String id) {
        return ApiUtils.success(market.extendedQuote(id));
    }

    @GetMapping("/{id}/candles")
    ApiResult<MeritzMarketData.Candles> candles(@PathVariable String id,
                                              @RequestParam(defaultValue = "1d") String interval) {
        return ApiUtils.success(market.candles(id, interval));
    }

    @GetMapping("/{id}/order-book")
    ApiResult<MeritzMarketData.OrderBook> orderBook(@PathVariable String id) {
        return ApiUtils.success(market.orderBook(id));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> marketFailure(ResponseStatusException error) {
        var status = org.springframework.http.HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).body(ApiUtils.error(error.getReason(), status));
    }
}
