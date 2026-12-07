package shinhan.server_common.domain.account.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.dto.AccountTransmitOneRequest;
import shinhan.server_common.domain.account.dto.AccountTransmitOneResponse;

import static shinhan.server_common.domain.account.service.AccountPosting.*;

@Service
public class AccountTransferService implements AccountPayments {
    private static final String TRANSFER = "TRANSFER";
    private static final String PAYOUT = "PAYOUT";
    static final int CHILD_SPENDING = 1;
    static final int PARENT_SPENDING = 3;

    private final AccountTransferLedger ledger;
    private final AccountAccess access;
    private final AccountPosting posting;

    AccountTransferService(AccountTransferLedger ledger, AccountAccess access) {
        this(ledger, access, ledger);
    }

    @Autowired
    AccountTransferService(AccountTransferLedger ledger, AccountAccess access, AccountPosting posting) {
        this.ledger = ledger;
        this.access = access;
        this.posting = posting;
    }

    public Receipt transfer(long actor, int status, String receiverAccountNum, int amountWon, String idempotencyKey) {
        String number = accountNumber(receiverAccountNum);
        requireAmount(amountWon);
        String key = requestKey(idempotencyKey);
        access.requireSpendingAccountOwner(actor, status);
        String fingerprint = hash(status + ":" + number + ":" + amountWon);
        var prior = ledger.findCommitted(actor, TRANSFER, key);
        if (prior.isPresent()) {
            return prior.get().requireSameRequest(fingerprint);
        }
        var sender = ledger.account(actor, status);
        var receiver = ledger.account(number);
        String receiverName = access.receiverName(receiver.owner(), receiver.status());
        return posting.post(new Posting(actor, Operation.TRANSFER, key, fingerprint, sender.identity(),
                receiver.identity(), receiverName, amountWon, 1));
    }

    public Receipt receipt(long actor, String id) {
        access.requireCustomer(actor);
        if (id == null || !id.matches("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            throw invalid("송금 결과 번호를 확인해주세요.");
        }
        return ledger.receipt(actor, TRANSFER, UUID.fromString(id).toString());
    }

    public Recipient recipient(long actor, String receiverAccountNum) {
        access.requireCustomer(actor);
        String number = accountNumber(receiverAccountNum);
        var receiver = ledger.account(number);
        String name = access.receiverName(receiver.owner(), receiver.status());
        int first = name.offsetByCodePoints(0, Math.min(1, name.codePointCount(0, name.length())));
        String maskedName = name.substring(0, first) + "•".repeat(Math.max(1, name.codePointCount(0, name.length()) - 1));
        String maskedNumber = number.substring(0, 3) + "-••••-••••-" + number.substring(number.length() - 2);
        return new Recipient(maskedName, maskedNumber);
    }

    AccountTransmitOneResponse legacyTransfer(long actor, AccountTransmitOneRequest request) {
        int status = request.getSendStatus();
        if (status != 0) {
            access.requireSpendingAccountOwner(actor, status);
        }
        requireAmount(request.getAmount());
        var sender = ledger.account(actor, status);
        // Older imported accounts and their callers may use an unformatted account identifier.
        var receiver = ledger.account(request.getReceiverAccountNum());
        String receiverName = receiver.status() == 0
                ? access.customerName(receiver.owner())
                : access.receiverName(receiver.owner(), receiver.status());
        var balances = posting.move(new Movement(sender.identity(), receiver.identity(), request.getAmount(), 1));
        return new AccountTransmitOneResponse(receiverName, request.getAmount(), balances.sender());
    }

    public void legacyMovement(String senderAccountNum, String receiverAccountNum, Integer amount, Integer messageCode) {
        if (amount == null || messageCode == null) {
            throw invalid("이체 금액과 구분을 확인해주세요.");
        }
        posting.move(new Movement(ledger.account(senderAccountNum).identity(), ledger.account(receiverAccountNum).identity(),
                amount, messageCode));
    }

    @Override
    public Receipt payout(String payoutId, long parentId, long childId, int amountWon, int messageCode) {
        if (messageCode != 3) throw invalid("정기 용돈은 지급 예정일이 필요해요.");
        return familyPayout(payoutId, parentId, childId, amountWon, messageCode, null);
    }

    @Override
    public Receipt payoutOn(String payoutId, long parentId, long childId, int amountWon, LocalDate dueDate) {
        if (payoutId == null || dueDate == null || !payoutId.matches("allowance:monthly:[0-9]+:" + dueDate)) {
            throw invalid("정기 용돈의 지급 예정일을 확인해주세요.");
        }
        return familyPayout(payoutId, parentId, childId, amountWon, 4, dueDate);
    }

    private Receipt familyPayout(String payoutId, long parentId, long childId, int amountWon, int messageCode, LocalDate dueDate) {
        String key = requestKey(payoutId);
        requireAmount(amountWon);
        String fingerprint = hash(childId + ":" + amountWon + ":" + messageCode);
        var completed = ledger.findCommitted(parentId, PAYOUT, key);
        if (completed.isPresent()) {
            return completed.get().requireSameRequest(fingerprint);
        }
        access.requireLinkedParent(parentId, childId);
        var sender = ledger.account(parentId, PARENT_SPENDING);
        var receiver = ledger.account(childId, CHILD_SPENDING);
        String receiverName = access.receiverName(childId, CHILD_SPENDING);
        return posting.post(new Posting(parentId, Operation.PAYOUT, key, fingerprint, sender.identity(),
                receiver.identity(), receiverName, amountWon, messageCode, dueDate));
    }

    @Override
    public Optional<Receipt> payoutReceipt(String payoutId, long parentId) {
        return ledger.findCommitted(parentId, PAYOUT, requestKey(payoutId)).map(AccountTransferLedger.TransferRow::receipt);
    }

    private static String accountNumber(String raw) {
        if (raw != null && raw.matches("[0-9]{3}-[0-9]{4}-[0-9]{4}-[0-9]{2}")) {
            return raw;
        }
        if (raw != null && raw.matches("[0-9]{13}")) {
            return raw.substring(0, 3) + "-" + raw.substring(3, 7) + "-" + raw.substring(7, 11)
                    + "-" + raw.substring(11);
        }
        throw invalid("받는 계좌 번호를 확인해주세요.");
    }

    static void requireAmount(int amountWon) {
        if (amountWon <= 0) {
            throw invalid("1원 이상의 송금 금액을 입력해주세요.");
        }
    }

    static String requestKey(String value) {
        if (value == null || !value.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw invalid("올바른 Idempotency-Key가 필요해요.");
        }
        return hash(value);
    }

    static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record Recipient(String receiverName, String maskedAccountNum) {}
}
