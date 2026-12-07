package shinhan.server_common.domain.account.service;

import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import shinhan.server_common.domain.account.entity.AccountHistory;
import shinhan.server_common.domain.account.repository.AccountHistoryRepository;
import shinhan.server_common.domain.account.repository.AccountRepository;

@Service
public class AccountAllowanceActivity {
    private static final int CHILD_SPENDING_ACCOUNT = 1;
    private final AccountRepository accounts;
    private final AccountHistoryRepository history;

    public AccountAllowanceActivity(AccountRepository accounts, AccountHistoryRepository history) {
        this.accounts = accounts;
        this.history = history;
    }

    public List<Receipt> confirmed(long childId, LocalDate start, LocalDate end) {
        return accounts.findByUserSerialNumberAndStatus(childId, CHILD_SPENDING_ACCOUNT).map(account ->
                history.findAllowanceReceipts(account.getAccountNum(), start.atStartOfDay(), end.atStartOfDay())
                        .stream().map(AccountAllowanceActivity::receipt).toList()).orElseGet(List::of);
    }

    private static Receipt receipt(AccountHistory row) {
        return new Receipt(row.getId(), row.getCreateDate().toLocalDate(), row.getAmount());
    }

    public record Receipt(int id, LocalDate date, int amountWon) {}
}
