package shinhan.server_common.domain.account.service;

import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import static shinhan.server_common.domain.account.service.AccountPosting.Operation;
import static shinhan.server_common.domain.account.service.AccountPosting.Posting;
import static shinhan.server_common.domain.account.service.AccountTransferService.*;

@Service
class LoanLedgerPayments implements LoanAccountPayments {
    private static final int LOAN_DISBURSEMENT = 5;
    private static final int LOAN_REPAYMENT = 6;
    private final AccountTransferLedger ledger;
    private final AccountAccess access;
    private final AccountPosting posting;

    LoanLedgerPayments(AccountTransferLedger ledger, AccountAccess access, AccountPosting posting) {
        this.ledger = ledger;
        this.access = access;
        this.posting = posting;
    }

    @Override
    public Receipt transfer(String operationId, long parentId, long childId, int amountWon, Direction direction) {
        String key = requestKey(operationId);
        requireAmount(amountWon);
        Operation operation = operation(direction);
        String fingerprint = hash(childId + ":" + amountWon + ":" + operation.name());
        var prior = ledger.findCommitted(parentId, operation.name(), key);
        if (prior.isPresent()) {
            return receiptFrom(prior.get().requireSameRequest(fingerprint));
        }
        boolean funding = direction == Direction.FUNDS;
        if (funding) {
            access.requireLinkedParent(parentId, childId);
        } else {
            access.requireSpendingAccountOwner(parentId, PARENT_SPENDING);
            access.requireSpendingAccountOwner(childId, CHILD_SPENDING);
        }
        var parent = ledger.account(parentId, PARENT_SPENDING);
        var child = ledger.account(childId, CHILD_SPENDING);
        var from = funding ? parent : child;
        var to = funding ? child : parent;
        var receipt = posting.post(new Posting(parentId, operation, key, fingerprint, from.identity(), to.identity(),
                access.receiverName(to.owner(), to.status()), amountWon, funding ? LOAN_DISBURSEMENT : LOAN_REPAYMENT));
        return receiptFrom(receipt);
    }

    @Override
    public Optional<Receipt> receipt(String operationId, long parentId, Direction direction) {
        return ledger.findCommitted(parentId, operation(direction).name(), requestKey(operationId))
                .map(row -> receiptFrom(row.receipt()));
    }

    private static Receipt receiptFrom(AccountPayments.Receipt receipt) {
        boolean accepted = switch (receipt.status()) {
            case "SUCCEEDED" -> true;
            case "DECLINED" -> false;
            default -> throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "원장에서 대출 이체 결과를 확인하지 못했어요.");
        };
        return new Receipt(receipt.id(), receipt.amountWon(), Instant.parse(receipt.createdAt()), accepted);
    }

    private static Operation operation(Direction direction) {
        if (direction == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "대출 이체 구분을 확인해주세요.");
        }
        return direction == Direction.FUNDS ? Operation.LOAN_FUNDS : Operation.LOAN_REPAYMENT;
    }
}
