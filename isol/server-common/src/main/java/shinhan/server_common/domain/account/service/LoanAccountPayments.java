package shinhan.server_common.domain.account.service;

import java.time.Instant;
import java.util.Optional;

/** Ledger commands issued by the loan workflow after participant authorization. */
public interface LoanAccountPayments {
    enum Direction { FUNDS, REPAYMENT }

    Receipt transfer(String operationId, long parentId, long childId, int amountWon, Direction direction);

    Optional<Receipt> receipt(String operationId, long parentId, Direction direction);

    record Receipt(String id, int amountWon, Instant occurredAt, boolean accepted) {
        public Receipt(String id, int amountWon, Instant occurredAt) {
            this(id, amountWon, occurredAt, true);
        }
    }
}
