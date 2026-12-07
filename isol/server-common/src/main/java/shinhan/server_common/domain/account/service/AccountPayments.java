package shinhan.server_common.domain.account.service;

import java.time.LocalDate;
import java.util.Optional;

/** Account-owned payout contract for allowance and other domain callers. */
public interface AccountPayments {
    Receipt payout(String payoutId, long parentId, long childId, int amountWon, int messageCode);

    Receipt payoutOn(String payoutId, long parentId, long childId, int amountWon, LocalDate dueDate);

    Optional<Receipt> payoutReceipt(String payoutId, long parentId);

    record Receipt(String id, String status, String receiverName, int amountWon, Integer senderBalanceWon,
                   String createdAt) {}
}
