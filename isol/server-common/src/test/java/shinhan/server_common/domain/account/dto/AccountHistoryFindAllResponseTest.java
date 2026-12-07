package shinhan.server_common.domain.account.dto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction.CREDIT;
import static shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction.DEBIT;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import shinhan.server_common.domain.account.entity.AccountHistory;

class AccountHistoryFindAllResponseTest {
    @Test
    void identifiesDebitAndCreditByAccountEvenWhenDisplayNamesMatch() {
        var history = AccountHistory.builder()
                .senderAccountNum("2100000000001")
                .receiverAccountNum("2100000000002")
                .amount(2000)
                .senderBalance(3000)
                .receiverBalance(9000)
                .createDate(LocalDateTime.of(2026, 12, 7, 14, 0))
                .messageCode(1)
                .build();

        var fromSender = AccountHistoryFindAllResponse.of(history, "같은 이름", "같은 이름",
                history.getSenderAccountNum());
        var fromReceiver = AccountHistoryFindAllResponse.of(history, "같은 이름", "같은 이름",
                history.getReceiverAccountNum());

        assertEquals(DEBIT, fromSender.getDirection());
        assertEquals(CREDIT, fromReceiver.getDirection());
        assertEquals(3000, fromSender.getSenderBalance());
        assertEquals(9000, fromReceiver.getReceiverBalance());
    }
}
