package shinhan.server_common.domain.allowance.controller;

import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.service.TemporalAllowanceWorkflow;
import shinhan.server_common.domain.allowance.service.TemporalAllowanceWorkflow.Result;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2/allowance/requests")
class TemporalAllowanceController {
    private final TemporalAllowanceWorkflow workflow;
    private final JwtService jwt;

    TemporalAllowanceController(TemporalAllowanceWorkflow workflow, JwtService jwt) {
        this.workflow = workflow;
        this.jwt = jwt;
    }

    @GetMapping
    ApiResult<List<Result>> list(@RequestParam(required = false) Long childId,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) throws AuthException {
        return ApiUtils.success(workflow.activity(actor(), childId, page, size));
    }

    @GetMapping("/{id}")
    ApiResult<Result> detail(@PathVariable int id) throws AuthException {
        return ApiUtils.success(workflow.detail(actor(), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ApiResult<Result> create(@RequestBody Request input,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        return ApiUtils.success(workflow.requestOnce(actor(), input.parentId(), input.message(), input.amountWon(), key));
    }

    @PostMapping("/{id}/decisions")
    ApiResult<Result> decide(@PathVariable int id, @RequestBody Approval input) throws AuthException {
        if (input.approve() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "승인 여부를 확인해주세요.");
        return ApiUtils.success(workflow.decide(actor(), id, input.approve()));
    }

    @PostMapping("/{id}/cancel")
    ApiResult<Result> cancel(@PathVariable int id) throws AuthException {
        return ApiUtils.success(workflow.cancel(actor(), id));
    }

    private long actor() throws AuthException {
        return jwt.getUserInfo().getSn();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> apiError(ResponseStatusException error) {
        return failure(HttpStatus.valueOf(error.getStatusCode().value()), error.getReason());
    }

    @ExceptionHandler(CustomException.class)
    ResponseEntity<ApiResult<String>> paymentError(CustomException error) {
        return failure(error.getErrorCode().getStatus(), error.getMessage());
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> databaseError(DataAccessException error) {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "용돈 처리 결과를 바로 확인하지 못했어요. 내역을 다시 확인해주세요.");
    }

    private static ResponseEntity<ApiResult<String>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(ApiUtils.error(message, status));
    }

    record Request(long parentId, Integer amountWon, String message) {}
    record Approval(Boolean approve) {}
}
