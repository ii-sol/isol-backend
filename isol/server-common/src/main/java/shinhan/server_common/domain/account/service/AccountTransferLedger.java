package shinhan.server_common.domain.account.service;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

import static shinhan.server_common.domain.account.service.AccountPosting.*;

@Component
class AccountTransferLedger implements AccountPosting, AccountReader {
    private static final ZoneId ACCOUNT_HISTORY_ZONE = ZoneId.of("Asia/Seoul");
    private static final int GUARDIAN_WELCOME_WON = 5_000_000;
    static final int MISSION_REWARD = 8;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Autowired
    AccountTransferLedger(@Qualifier("externalDataSource") DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    AccountTransferLedger(DataSource dataSource, Clock clock) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.clock = clock;
    }

    AccountRow account(long owner, int status) {
        return findAccount(owner, status).orElseThrow(AccountTransferLedger::missing);
    }

    @Override
    public Balance balance(long owner, int status) {
        var account = account(owner, status);
        return new Balance(account.number(), account.balance());
    }

    @Override
    public History history(long owner, int status, YearMonth month) {
        var account = account(owner, status);
        var start = month.atDay(1).atStartOfDay();
        var end = month.plusMonths(1).atDay(1).atStartOfDay();
        String number = account.number();
        var entries = jdbc.query("""
                SELECT h.id, h.sender_account_num, h.amount, h.message_code, h.sender_balance, h.receiver_balance,
                       h.create_date, sender.user_sn AS sender_id, receiver.user_sn AS receiver_id
                FROM account_history h
                LEFT JOIN account sender ON sender.account_num = h.sender_account_num
                LEFT JOIN account receiver ON receiver.account_num = h.receiver_account_num
                WHERE (h.sender_account_num = ? OR h.receiver_account_num = ?)
                  AND h.create_date >= ? AND h.create_date < ?
                ORDER BY h.id
                """, (row, index) -> readHistory(row, number), number, number, start, end);
        var welcome = status == AccountTransferService.PARENT_SPENDING
                ? guardianWelcomeHistory(owner, account.id(), start, end)
                    .map(credit -> new AccountReader.WelcomeCredit(account.id(), credit.amount(),
                            credit.balanceAfter(), credit.creditedAt()))
                    .orElse(null)
                : null;
        return new History(entries, welcome);
    }

    Optional<AccountRow> findAccount(long owner, int status) {
        return uniqueAccount(jdbc.query("""
                SELECT id, account_num, user_sn, status, balance FROM account WHERE user_sn = ? AND status = ?
                """, this::readAccount, owner, status));
    }

    AccountRow account(String number) {
        return uniqueAccount(jdbc.query("""
                SELECT id, account_num, user_sn, status, balance FROM account WHERE account_num = ?
                """, this::readAccount, number)).orElseThrow(AccountTransferLedger::missing);
    }

    private Optional<AccountRow> uniqueAccount(List<AccountRow> results) {
        if (results.size() > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "계좌를 하나로 확인할 수 없어요.");
        }
        return results.stream().findFirst();
    }

    Optional<TransferRow> findCommitted(long actor, String operation, String key) {
        return jdbc.query("""
                SELECT id, fingerprint, receiver_name, amount_won, sender_balance_won, created_at
                FROM isol_account_transfer WHERE actor_id = ? AND operation = ? AND request_key = ?
                """, this::readTransfer, actor, operation, key).stream().findFirst();
    }

    Receipt receipt(long actor, String operation, String id) {
        return jdbc.query("""
                SELECT id, fingerprint, receiver_name, amount_won, sender_balance_won, created_at
                FROM isol_account_transfer WHERE actor_id = ? AND operation = ? AND id = ?
                """, this::readTransfer, actor, operation, id).stream().findFirst().map(TransferRow::receipt)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "송금 결과를 찾을 수 없어요."));
    }

    @Override
    public Receipt transferReceipt(long actor, String id) {
        return receipt(actor, Operation.TRANSFER.name(), id);
    }

    Receipt payMissionReward(long missionId, long parentId, long childId, int amountWon, String receiverName) {
        String key = AccountTransferService.requestKey("mission:reward:" + missionId);
        String fingerprint = AccountTransferService.hash(childId + ":" + amountWon + ":" + MISSION_REWARD);
        var previous = findCommitted(parentId, Operation.PAYOUT.name(), key);
        if (previous.isPresent()) return previous.get().requireSameRequest(fingerprint);
        var parent = account(parentId, AccountTransferService.PARENT_SPENDING);
        var child = account(childId, AccountTransferService.CHILD_SPENDING);
        return post(new Posting(parentId, Operation.PAYOUT, key, fingerprint, parent.identity(), child.identity(),
                receiverName, amountWon, MISSION_REWARD));
    }

    @Override
    public Receipt post(Posting posting) {
        String id = UUID.randomUUID().toString();
        try {
            return transaction.execute(ignored -> {
                try {
                    jdbc.update("""
                            INSERT INTO isol_account_transfer (id, actor_id, operation, request_key, fingerprint)
                            VALUES (?, ?, ?, ?, ?)
                            """, id, posting.actor(), posting.operation().name(), posting.keyHash(), posting.fingerprint());
                } catch (DuplicateKeyException duplicate) {
                    throw new KeyClaimed();
                }
                Posted posted;
                try {
                    posted = move(posting.from(), posting.to(), posting.amount(), posting.messageCode(), posting.dueDate());
                } catch (CustomException rejection) {
                    if (posting.operation() != Operation.LOAN_REPAYMENT
                            || rejection.getErrorCode() != ErrorCode.INSUFFICIENT_BALANCE) throw rejection;
                    // Keep this decision under the same key. A late retry cannot debit the account.
                    return complete(id, posting, clock.instant(), null);
                }
                Balances balances = posted.balances();
                jdbc.update("""
                        INSERT INTO isol_account_transfer_entry (transfer_id, account_id, amount_delta_won, balance_after_won)
                        VALUES (?, ?, ?, ?), (?, ?, ?, ?)
                        """, id, posting.from().id(), -posting.amount(), balances.sender(),
                        id, posting.to().id(), posting.amount(), balances.receiver());
                return complete(id, posting, posted.time(), balances.sender());
            });
        } catch (KeyClaimed duplicate) {
            return findCommitted(posting.actor(), posting.operation().name(), posting.keyHash())
                    .orElseThrow().requireSameRequest(posting.fingerprint());
        }
    }

    private Receipt complete(String id, Posting posting, Instant time, Integer senderBalance) {
        jdbc.update("""
                UPDATE isol_account_transfer
                SET receiver_name = ?, amount_won = ?, sender_balance_won = ?, created_at = ?
                WHERE id = ?
                """, posting.receiverName(), posting.amount(), senderBalance, time.toEpochMilli(), id);
        return new Receipt(id, senderBalance == null ? "DECLINED" : "SUCCEEDED", posting.receiverName(),
                posting.amount(), senderBalance, Instant.ofEpochMilli(time.toEpochMilli()).toString());
    }

    @Override
    public Balances move(Movement posting) {
        return transaction.execute(ignored -> move(posting.from(), posting.to(), posting.amount(), posting.messageCode(), null).balances());
    }

    @Override
    public void open(NewAccount account) {
        try {
            transaction.executeWithoutResult(ignored -> {
                var existing = findAccount(account.owner(), account.status());
                if (existing.isPresent()) {
                    requireSameAccount(account, existing);
                    return;
                }
                jdbc.update("INSERT INTO account (account_num, user_sn, status, balance) VALUES (?, ?, ?, 0)",
                        account.accountNumber(), account.owner(), account.status());
                if (account.status() == AccountTransferService.PARENT_SPENDING) {
                    applyGuardianWelcomeCredit(account.owner());
                }
            });
        } catch (DuplicateKeyException duplicate) {
            requireSameAccount(account, findAccount(account.owner(), account.status()));
        }
    }

    private static void requireSameAccount(NewAccount request, Optional<AccountRow> existing) {
        if (existing.filter(row -> row.number().equals(request.accountNumber())).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "계좌 번호와 가입 정보를 확인해 주세요.");
        }
    }

    void creditGuardianWelcome(long guardianId) {
        transaction.executeWithoutResult(ignored -> applyGuardianWelcomeCredit(guardianId));
    }

    private void applyGuardianWelcomeCredit(long guardianId) {
        var account = account(guardianId, AccountTransferService.PARENT_SPENDING);
        var locked = lock(account.id());
        if (!locked.identity().equals(account.identity())) throw missing();
        if (!jdbc.queryForList("SELECT account_id FROM isol_guardian_welcome_credit WHERE guardian_id = ?",
                Integer.class, guardianId).isEmpty()) return;
        if (locked.balance() < 0 || locked.balance() > Integer.MAX_VALUE - GUARDIAN_WELCOME_WON) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "가입 지원금을 지급할 계좌의 잔액을 확인해 주세요.");
        }
        int balance = locked.balance() + GUARDIAN_WELCOME_WON;
        var creditedAt = LocalDateTime.ofInstant(clock.instant(), ACCOUNT_HISTORY_ZONE);
        jdbc.update("""
                INSERT INTO isol_guardian_welcome_credit (guardian_id, account_id, amount_won, balance_after_won, credited_at)
                VALUES (?, ?, ?, ?, ?)
                """, guardianId, locked.id(), GUARDIAN_WELCOME_WON, balance, creditedAt);
        jdbc.update("UPDATE account SET balance = ? WHERE id = ?", balance, locked.id());
    }

    Optional<WelcomeCredit> guardianWelcomeHistory(long guardianId, int accountId, LocalDateTime start, LocalDateTime end) {
        return jdbc.query("""
                SELECT amount_won, balance_after_won, credited_at FROM isol_guardian_welcome_credit
                WHERE guardian_id = ? AND account_id = ? AND credited_at >= ? AND credited_at < ?
                """, (row, index) -> new WelcomeCredit(row.getInt("amount_won"), row.getInt("balance_after_won"),
                row.getObject("credited_at", LocalDateTime.class)), guardianId, accountId, start, end).stream().findFirst();
    }

    private Posted move(AccountIdentity from, AccountIdentity to, int amount, int messageCode, LocalDate dueDate) {
        if (amount <= 0 || from.id() == to.id()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "송금할 계좌와 금액을 확인해주세요.");
        }
        AccountRow first = lock(Math.min(from.id(), to.id()));
        AccountRow second = lock(Math.max(from.id(), to.id()));
        AccountRow sender = first.id() == from.id() ? first : second;
        AccountRow receiver = first.id() == to.id() ? first : second;
        if (!from.equals(sender.identity()) || !to.equals(receiver.identity())) {
            throw missing();
        }
        Instant time = clock.instant();
        if (dueDate != null) {
            var seoul = time.atZone(ACCOUNT_HISTORY_ZONE);
            if (!dueDate.equals(seoul.toLocalDate()) || seoul.toLocalTime().isBefore(LocalTime.of(13, 0))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "정기 용돈은 지급 예정일 오후 1시 이후에만 처리할 수 있어요.");
            }
        }
        if (sender.balance() < amount) {
            throw new CustomException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        if (receiver.balance() < 0 || receiver.balance() > Integer.MAX_VALUE - amount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "받는 계좌의 잔액 한도를 넘어요.");
        }
        Balances balances = new Balances(sender.balance() - amount, receiver.balance() + amount);
        jdbc.update("UPDATE account SET balance = ? WHERE id = ?", balances.sender(), sender.id());
        jdbc.update("UPDATE account SET balance = ? WHERE id = ?", balances.receiver(), receiver.id());
        var historyTime = Timestamp.valueOf(LocalDateTime.ofInstant(time, ACCOUNT_HISTORY_ZONE));
        jdbc.update("""
                INSERT INTO account_history
                    (sender_account_num, receiver_account_num, amount, message_code, sender_balance, receiver_balance, create_date)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, sender.number(), receiver.number(), amount, messageCode, balances.sender(), balances.receiver(), historyTime);
        return new Posted(balances, time);
    }

    private AccountRow lock(int id) {
        return jdbc.query("""
                SELECT id, account_num, user_sn, status, balance FROM account WHERE id = ? FOR UPDATE
                """, this::readAccount, id).stream().findFirst().orElseThrow(AccountTransferLedger::missing);
    }

    private AccountRow readAccount(ResultSet row, int index) throws SQLException {
        int balance = row.getInt("balance");
        if (row.wasNull()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "계좌 잔액을 확인할 수 없어요.");
        }
        return new AccountRow(row.getInt("id"), row.getString("account_num"), row.getLong("user_sn"),
                row.getInt("status"), balance);
    }

    private static HistoryEntry readHistory(ResultSet row, String number) throws SQLException {
        Long senderId = row.getObject("sender_id", Long.class);
        Long receiverId = row.getObject("receiver_id", Long.class);
        if (senderId == null || receiverId == null) throw missing();
        Direction direction = number.equals(row.getString("sender_account_num")) ? Direction.DEBIT : Direction.CREDIT;
        return new HistoryEntry(row.getInt("id"), direction, senderId, receiverId, row.getInt("amount"),
                row.getInt("message_code"), row.getInt("sender_balance"), row.getInt("receiver_balance"),
                row.getObject("create_date", LocalDateTime.class));
    }

    private TransferRow readTransfer(ResultSet row, int index) throws SQLException {
        Integer senderBalance = row.getObject("sender_balance_won", Integer.class);
        Receipt receipt = new Receipt(row.getString("id"), senderBalance == null ? "DECLINED" : "SUCCEEDED",
                row.getString("receiver_name"), row.getInt("amount_won"), senderBalance,
                Instant.ofEpochMilli(row.getLong("created_at")).toString());
        return new TransferRow(row.getString("fingerprint"), receipt);
    }

    private static CustomException missing() {
        return new CustomException(ErrorCode.NOT_FOUND_ACCOUNT);
    }

    record AccountRow(int id, String number, long owner, int status, int balance) {
        AccountIdentity identity() {
            return new AccountIdentity(id, number, owner, status);
        }
    }

    record TransferRow(String fingerprint, Receipt receipt) {
        Receipt requireSameRequest(String input) {
            if (!fingerprint.equals(input)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 요청 번호로 다른 송금을 할 수 없어요.");
            }
            return receipt;
        }
    }

    private static class KeyClaimed extends RuntimeException {}
    private record Posted(Balances balances, Instant time) {}
    record WelcomeCredit(int amount, int balanceAfter, LocalDateTime creditedAt) {}
}
