package shinhan.server_common.domain.account.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.global.exception.CustomException;

import static shinhan.server_common.domain.account.service.AccountPosting.*;

@RestController
@Profile("account-writer")
@ConditionalOnProperty(name = "isol.account.writer.enabled", havingValue = "true")
@RequestMapping("/internal/account/v1")
class AccountWriterController {
    private final AccountTransferLedger ledger;

    AccountWriterController(AccountTransferLedger ledger) {
        this.ledger = ledger;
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

    record Failure(String code, String message) {}
    record WelcomeCreditCommand(long guardianId) {}
}
