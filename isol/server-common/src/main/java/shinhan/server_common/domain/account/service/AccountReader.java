package shinhan.server_common.domain.account.service;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;

interface AccountReader {
    Balance balance(long owner, int status);

    History history(long owner, int status, YearMonth month);

    Receipt transferReceipt(long actor, String id);

    record Balance(String accountNum, int balance) {}

    record History(List<HistoryEntry> entries, WelcomeCredit welcomeCredit) {}

    record HistoryEntry(int id, Direction direction, long senderId, long receiverId, int amount, int messageCode,
                        int senderBalance, int receiverBalance,
                        @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime createDate) {}

    record WelcomeCredit(int accountId, int amount, int balanceAfter,
                         @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDateTime creditedAt) {}
}
