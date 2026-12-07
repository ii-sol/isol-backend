package shinhan.server_common.domain.simulation;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

import static shinhan.server_common.domain.simulation.SimulationModels.*;

@RestController
@RequestMapping("/api/v2/simulation")
class SimulationController {
    private final SimulationService simulation;
    private final JwtService jwt;

    SimulationController(SimulationService simulation, JwtService jwt) {
        this.simulation = simulation;
        this.jwt = jwt;
    }

    @GetMapping("/account")
    ApiResult<Account> account(@RequestParam(required = false) Long childId) throws AuthException {
        return ApiUtils.success(simulation.account(actor(), childId));
    }

    @PostMapping("/fx-quotes")
    ApiResult<FxQuote> quote(@RequestBody FxRequest body) throws AuthException {
        return ApiUtils.success(simulation.quoteExchange(actor(), body.fromCurrency(), body.toCurrency(), body.amount()));
    }

    @PostMapping("/exchanges")
    ApiResult<Exchange> exchange(@RequestBody ExchangeRequest body,
                                 @RequestHeader(name = "Idempotency-Key", required = false) String key)
            throws AuthException {
        return ApiUtils.success(simulation.exchange(actor(), body.quoteId(), key));
    }

    @GetMapping("/exchanges/{id}")
    ApiResult<Exchange> exchangeDetail(@PathVariable String id) throws AuthException {
        return ApiUtils.success(simulation.exchangeDetail(actor(), id));
    }

    @PostMapping("/order-previews")
    ApiResult<Preview> preview(@RequestBody PreviewRequest body) throws AuthException {
        return ApiUtils.success(simulation.previewOrder(actor(), body.instrumentId(), body.side(),
                body.quantity(), body.limitPrice()));
    }

    @PostMapping("/orders")
    ApiResult<Order> order(@RequestBody OrderRequest body,
                           @RequestHeader(name = "Idempotency-Key", required = false) String key)
            throws AuthException {
        return ApiUtils.success(simulation.createOrder(actor(), body.previewId(), body.parentId(), key));
    }

    @GetMapping("/orders/{id}")
    ApiResult<Order> orderDetail(@PathVariable String id) throws AuthException {
        return ApiUtils.success(simulation.orderDetail(actor(), id));
    }

    @PostMapping("/orders/{id}/decisions")
    ApiResult<Order> decide(@PathVariable String id, @RequestBody DecisionRequest body,
                            @RequestHeader(name = "Idempotency-Key", required = false) String key)
            throws AuthException {
        return ApiUtils.success(simulation.decide(actor(), id, body.decision(), key));
    }

    private long actor() throws AuthException {
        var user = jwt.getUserInfo();
        // The existing issuer provides these user claims on access tokens only.
        if (user.getName() == null) {
            throw new AuthException("Access token required");
        }
        return user.getSn();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> handleStatus(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return failure(status, error.getReason() == null ? "모의투자 요청을 처리하지 못했어요." : error.getReason());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResult<String>> handleInput(HttpMessageNotReadableException error) {
        return failure(HttpStatus.BAD_REQUEST, "모의투자 요청의 입력 형식을 확인해주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> handleDatabase(DataAccessException error) {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "가상 계좌를 불러오지 못했어요. 잠시 후 다시 시도해주세요.");
    }

    private static ResponseEntity<ApiResult<String>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(ApiUtils.error(message, status));
    }

    record FxRequest(Currency fromCurrency, Currency toCurrency, String amount) {}
    record ExchangeRequest(String quoteId) {}
    record PreviewRequest(String instrumentId, Side side, Long quantity, String limitPrice) {}
    record OrderRequest(String previewId, Long parentId) {}
    record DecisionRequest(Decision decision) {}
}
