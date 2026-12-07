package shinhan.server_common.domain.loan.controller;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.loan.service.LoanServicingView.Detail;
import shinhan.server_common.domain.loan.service.LoanServicingView.Repayment;
import shinhan.server_common.domain.loan.service.LoanServicingWorkflow;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2/loans/{id}")
class LoanServicingController {
    private final LoanServicingWorkflow loans;
    private final JwtService jwt;

    LoanServicingController(LoanServicingWorkflow loans, JwtService jwt) {
        this.loans = loans;
        this.jwt = jwt;
    }

    @GetMapping
    ApiResult<Detail> detail(@PathVariable("id") int id) throws AuthException {
        return ApiUtils.success(loans.detail(actor(), id));
    }

    @PostMapping("/fund")
    ApiResult<Detail> fund(@PathVariable("id") int id) throws AuthException {
        return ApiUtils.success(loans.fund(actor(), id));
    }

    @PostMapping("/repayments")
    ApiResult<Repayment> repay(@PathVariable("id") int id, @RequestBody RepaymentInput input,
                              @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        return ApiUtils.success(loans.repay(actor(), id, integer(input.installmentId()), integer(input.amountWon()), key));
    }

    @PostMapping("/repayments/{repaymentId}/retry")
    ApiResult<Repayment> retry(@PathVariable("id") int id, @PathVariable("repaymentId") String repaymentId) throws AuthException {
        return ApiUtils.success(loans.retryRepayment(actor(), id, repaymentId));
    }

    @GetMapping("/repayments/{repaymentId}")
    ApiResult<Repayment> receipt(@PathVariable("id") int id, @PathVariable("repaymentId") String repaymentId) throws AuthException {
        return ApiUtils.success(loans.repayment(actor(), id, repaymentId));
    }

    private long actor() throws AuthException {
        var actor = jwt.getUserInfo();
        if (actor.getName() == null) throw new AuthException("Access token required");
        return actor.getSn();
    }

    private static int integer(JsonNode value) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "회차와 원 단위 상환 금액은 정수로 입력해주세요.");
        }
        return value.intValue();
    }

    @ExceptionHandler(AuthException.class)
    ResponseEntity<ApiResult<String>> authError(AuthException ignored) {
        return error(HttpStatus.UNAUTHORIZED, "로그인 세션을 확인해주세요.");
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> statusError(ResponseStatusException reason) {
        return error(HttpStatus.valueOf(reason.getStatusCode().value()), reason.getReason());
    }

    @ExceptionHandler(CustomException.class)
    ResponseEntity<ApiResult<String>> businessError(CustomException reason) {
        return error(reason.getErrorCode().getStatus(), reason.getErrorCode().getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResult<String>> inputError(HttpMessageNotReadableException ignored) {
        return error(HttpStatus.BAD_REQUEST, "대출 요청의 입력 형식을 확인해주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> dataError(DataAccessException ignored) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "대출 처리 결과를 확인할 수 없어요. 잠시 후 같은 요청을 확인해주세요.");
    }

    private static ResponseEntity<ApiResult<String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(ApiUtils.error(message, status));
    }

    record RepaymentInput(JsonNode installmentId, JsonNode amountWon) {}
}
