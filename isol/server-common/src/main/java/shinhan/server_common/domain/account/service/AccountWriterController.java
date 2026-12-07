package shinhan.server_common.domain.account.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.DateTimeException;
import java.time.YearMonth;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.global.exception.CustomException;

import static shinhan.server_common.domain.account.service.AccountPosting.*;
import static shinhan.server_common.domain.account.service.AccountServiceCredential.MISSION_REWARD_AUTHORIZED;

@RestController
@Profile("account-writer")
@ConditionalOnProperty(name = "isol.account.writer.enabled", havingValue = "true")
@RequestMapping("/internal/account/v1")
class AccountWriterController {
    private final AccountTransferLedger ledger;

    AccountWriterController(AccountTransferLedger ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/balances")
    AccountReader.Balance balance(@RequestParam("owner") long owner, @RequestParam("status") int status) {
        if (owner < 1) throw invalidRead();
        return ledger.balance(owner, status);
    }

    @GetMapping("/history")
    AccountReader.History history(@RequestParam("owner") long owner, @RequestParam("status") int status,
                                  @RequestParam("year") int year, @RequestParam("month") int month) {
        if (owner < 1) throw invalidRead();
        YearMonth period;
        try {
            period = YearMonth.of(year, month);
        } catch (DateTimeException invalidDate) {
            throw invalidRead();
        }
        return ledger.history(owner, status, period);
    }

    @GetMapping("/transfer-receipts/{id}")
    Receipt transferReceipt(@PathVariable("id") UUID id, @RequestParam("actor") long actor) {
        if (actor < 1) throw invalidRead();
        return ledger.transferReceipt(actor, id.toString());
    }

    @PostMapping("/postings")
    Receipt post(@RequestBody Posting command) {
        if (command.operation() == null || !validKey(command.keyHash()) || !validKey(command.fingerprint())
                || !validIdentity(command.from()) || !validIdentity(command.to()) || command.actor() < 1
                || command.receiverName() == null || command.receiverName().length() > 255
                || (command.dueDate() != null) != (command.operation() == Operation.PAYOUT && command.messageCode() == 4)
                || !matchesOperation(command)) {
            throw badInput();
        }
        return ledger.post(command);
    }

    @PostMapping("/movements")
    Balances move(@RequestBody Movement command) {
        if (!validIdentity(command.from()) || !validIdentity(command.to())
                || command.messageCode() < 1 || command.messageCode() > 4) {
            throw badInput();
        }
        return ledger.move(command);
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void open(@RequestBody NewAccount command) {
        if (command.owner() < 1 || command.status() < 0 || command.status() > 3 || command.accountNumber() == null
                || !command.accountNumber().matches("270-[0-9]{3,4}-[0-9]{4}-0" + command.status())) {
            throw badInput();
        }
        ledger.open(command);
    }

    @PostMapping("/guardian-welcome-credits")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void creditGuardianWelcome(@RequestBody WelcomeCreditCommand command) {
        if (command.guardianId() < 1) throw badInput();
        ledger.creditGuardianWelcome(command.guardianId());
    }

    @PostMapping("/mission-rewards")
    Receipt payMissionReward(
            @RequestAttribute(name = MISSION_REWARD_AUTHORIZED, required = false) Boolean missionAuthorized,
            @RequestBody MissionRewardCommand command) {
        if (!Boolean.TRUE.equals(missionAuthorized)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "미션 보상 호출 권한을 확인해주세요.");
        }
        var amount = command.amountWon();
        if (command.missionId() < 1 || command.parentId() < 1 || command.childId() < 1
                || command.parentId() == command.childId()
                || amount == null || !amount.isIntegralNumber() || !amount.canConvertToInt() || amount.intValue() < 1
                || command.receiverName() == null || command.receiverName().isBlank() || command.receiverName().length() > 255) {
            throw badInput();
        }
        return ledger.payMissionReward(command.missionId(), command.parentId(), command.childId(), amount.intValue(),
                command.receiverName());
    }

    @ExceptionHandler(CustomException.class)
    ResponseEntity<Failure> businessError(CustomException error) {
        var code = error.getErrorCode();
        return ResponseEntity.status(code.getStatus()).body(new Failure(code.name(), code.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Failure> commandError(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(new Failure(null, error.getReason()));
    }

    private static boolean matchesOperation(Posting command) {
        var from = command.from();
        var to = command.to();
        return switch (command.operation()) {
            case TRANSFER -> command.actor() == from.owner() && (from.status() == 1 || from.status() == 3)
                    && (to.status() == 1 || to.status() == 3) && command.messageCode() == 1;
            case PAYOUT -> command.actor() == from.owner() && from.status() == 3 && to.status() == 1
                    && (command.messageCode() == 3 || command.messageCode() == 4);
            case LOAN_FUNDS -> command.actor() == from.owner() && from.status() == 3 && to.status() == 1 && command.messageCode() == 5;
            case LOAN_REPAYMENT -> command.actor() == to.owner() && from.status() == 1 && to.status() == 3 && command.messageCode() == 6;
        };
    }

    private static boolean validKey(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    private static boolean validIdentity(AccountIdentity identity) {
        return identity != null && identity.id() > 0 && identity.owner() > 0 && identity.number() != null
                && !identity.number().isBlank() && identity.number().length() <= 255;
    }

    private static ResponseStatusException badInput() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "원장 명령 형식을 확인해주세요.");
    }

    private static ResponseStatusException invalidRead() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "원장 조회 조건을 확인해주세요.");
    }

    record Failure(String code, String message) {}
    record WelcomeCreditCommand(long guardianId) {}
    record MissionRewardCommand(long missionId, long parentId, long childId, JsonNode amountWon, String receiverName) {}
}
