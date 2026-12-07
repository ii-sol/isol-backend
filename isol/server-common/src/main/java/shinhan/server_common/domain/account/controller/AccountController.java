package shinhan.server_common.domain.account.controller;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.dto.*;
import shinhan.server_common.domain.account.service.AccountService;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.utils.ApiUtils;
import shinhan.server_common.global.utils.ApiUtils.ApiResult;

import java.util.List;

import static shinhan.server_common.global.utils.ApiUtils.success;

@RestController
@RequestMapping("/api/account")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService; // 생성자 주입
    private final JwtService jwtService;

    //계좌 개별 조회하기
    @GetMapping("/{status}")
    public ApiUtils.ApiResult findAccount(@PathVariable("status") Integer status) throws AuthException {
        long loginUserSerialNumber = actor();
        AccountFindOneResponse response = accountService.findAccount(loginUserSerialNumber, status);
        return success(response);
    }

    //이체하기 - 공통
    @PostMapping("transmit")
    public ApiUtils.ApiResult transmitMoney(@RequestBody LegacyTransferRequest input,
                                           @RequestHeader(name = "Idempotency-Key", required = false) String key)
            throws AuthException {
        long actor = actor();
        if (!AccountTransferController.isInteger(input.sendStatus()) || !AccountTransferController.isInteger(input.amount())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "출금 계좌와 원 단위 송금 금액을 확인해주세요.");
        }
        var request = new AccountTransmitOneRequest(input.receiverAccountNum(), input.sendStatus().intValue(),
                input.amount().intValue());
        AccountTransmitOneResponse response = accountService.transferMoney(actor, request, key);
        return success(response);
    }

    //계좌 내역 보기 => 공통 : response 형태 이게 맞나 모르겠
    @GetMapping("history")
    public ApiUtils.ApiResult findAccountHistory(@RequestParam("year") Integer year, @RequestParam("month") Integer month, @RequestParam("status") Integer status) throws AuthException {
        long loginUserSerialNumber = actor();
        List<AccountHistoryFindAllResponse> response = accountService.findAccountHistory(loginUserSerialNumber, year, month, status);
        return success(response);

    }

    //부모가 아이 계좌 조회
    @GetMapping("find/{csn}")
    public ApiUtils.ApiResult findChildAccount(@PathVariable("csn") Long csn) throws AuthException {
        ChildAccountFindOneResponse response = accountService.findChildAccountForParent(actor(), csn);
        return success(response);
    }

    //부모가 아이의 계좌 내역 조회
    @GetMapping("find/history")
    public ApiUtils.ApiResult findChildAccountHistory(@RequestParam("csn") Long csn, @RequestParam("year") Integer year, @RequestParam("month") Integer month, @RequestParam("status") Integer status) throws AuthException {
        List<AccountHistoryFindAllResponse> response = accountService.findChildHistoryForParent(actor(), csn,
                year, month, status);
        return success(response);

    }

    private long actor() throws AuthException {
        var actor = jwtService.getUserInfo();
        if (actor.getName() == null) {
            throw new AuthException("Access token required");
        }
        return actor.getSn();
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiResult<String>> handleStatus(ResponseStatusException error) {
        var status = HttpStatus.valueOf(error.getStatusCode().value());
        return ResponseEntity.status(status).body(ApiUtils.error(error.getReason(), status));
    }

    record LegacyTransferRequest(String receiverAccountNum, JsonNode sendStatus, JsonNode amount) {}
}
