package shinhan.server_common.domain.account.controller;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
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
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.domain.account.service.AccountTransferService;
import shinhan.server_common.domain.account.service.AccountTransferService.FamilyRecipient;
import shinhan.server_common.domain.account.service.AccountTransferService.Recipient;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

@RestController
@RequestMapping("/api/v2")
class AccountTransferController {
    private final AccountTransferService transfers;
    private final JwtService jwt;

    AccountTransferController(AccountTransferService transfers, JwtService jwt) {
        this.transfers = transfers;
        this.jwt = jwt;
    }

    @PostMapping("/transfer-recipient-lookups")
    ApiResult<Recipient> recipient(@RequestBody RecipientRequest input) throws AuthException {
        return ApiUtils.success(transfers.recipient(actor(), input.receiverAccountNum()));
    }

    @GetMapping("/family-transfer-recipients")
    ApiResult<List<FamilyRecipient>> familyRecipients(@RequestParam("sendStatus") int status) throws AuthException {
        return ApiUtils.success(transfers.familyRecipients(actor(), status));
    }

    @PostMapping("/transfers")
    ResponseEntity<ApiResult<Receipt>> transfer(
            @RequestBody TransferRequest input,
            @RequestHeader(name = "Idempotency-Key", required = false) String key) throws AuthException {
        long actor = actor();
        if (!isInteger(input.sendStatus()) || !isInteger(input.amountWon())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "출금 계좌와 원 단위 송금 금액을 확인해주세요.");
        }
        boolean manual = input.receiverAccountNum() != null;
        boolean family = input.familyRecipientId() != null && !input.familyRecipientId().isNull();
        if (manual == family || family && !input.familyRecipientId().isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "받는 계좌 또는 가족을 하나만 선택해주세요.");
        }
        int status = input.sendStatus().intValue();
        int amount = input.amountWon().intValue();
        var receipt = family
                ? transfers.transferToFamily(actor, status, input.familyRecipientId().textValue(), amount, key)
                : transfers.transfer(actor, status, input.receiverAccountNum(), amount, key);
        return ResponseEntity.created(URI.create("/api/v2/transfers/" + receipt.id())).body(ApiUtils.success(receipt));
    }

    @GetMapping("/transfers/{id}")
    ApiResult<Receipt> receipt(@PathVariable("id") String id) throws AuthException {
        return ApiUtils.success(transfers.receipt(actor(), id));
    }

    static boolean isInteger(JsonNode value) {
        return value != null && value.isIntegralNumber() && value.canConvertToInt();
    }

    private long actor() throws AuthException {
        var actor = jwt.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }

    @ExceptionHandler(AuthException.class)
    ResponseEntity<ApiResult<String>> handleAuth(AuthException error) {
        return failure(HttpStatus.UNAUTHORIZED, "로그인 세션을 확인해주세요.");
    }

    @ExceptionHandler(CustomException.class)
    ResponseEntity<ApiResult<String>> handleBusiness(CustomException error) {
        return failure(error.getErrorCode().getStatus(), error.getErrorCode().getMessage());
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> handleStatus(ResponseStatusException error) {
        return failure(HttpStatus.valueOf(error.getStatusCode().value()), error.getReason());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiResult<String>> handleInput(HttpMessageNotReadableException error) {
        return failure(HttpStatus.BAD_REQUEST, "송금 요청의 입력 형식을 확인해주세요.");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResult<String>> handleDatabase(DataAccessException error) {
        return failure(HttpStatus.SERVICE_UNAVAILABLE, "송금 처리 결과를 확인할 수 없어요. 잠시 후 다시 시도해주세요.");
    }

    private static ResponseEntity<ApiResult<String>> failure(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(ApiUtils.error(message, status));
    }

    record RecipientRequest(String receiverAccountNum) {}
    record TransferRequest(JsonNode sendStatus, String receiverAccountNum, JsonNode familyRecipientId, JsonNode amountWon) {}
}
