package shinhan.server_common.domain.simulation.market;

import org.springframework.context.annotation.Profile;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.simulation.market.MeritzMarketData.FxRate;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@Profile("market-service")
@ConditionalOnProperty(name = "isol.market.standalone.enabled", havingValue = "true")
@RestController
@RequestMapping("/internal/market/v1")
class InternalMarketController {
    private final MarketData market;

    InternalMarketController(MarketData market) {
        this.market = market;
    }

    @GetMapping("/usd-rate")
    ApiResult<FxRate> rate() {
        return ApiUtils.success(market.usdRate());
    }

    @GetMapping("/session/{id}")
    ApiResult<Boolean> session(@PathVariable String id) {
        market.requireRegularSession(id);
        return ApiUtils.success(true);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> failure(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).body(ApiUtils.error(error.getReason(), status));
    }
}
