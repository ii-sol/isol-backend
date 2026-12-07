package shinhan.server_common.domain.loan.service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import shinhan.server_common.domain.account.service.LoanAccountPayments.Receipt;
import shinhan.server_common.domain.loan.service.LoanServicingView.RepaymentStatus;
import shinhan.server_common.domain.loan.service.LoanServicingView.Status;
import shinhan.server_common.notification.service.RequestNotice;

@Repository
class LoanServicingStore {
    private static final String CONTRACT = """
            SELECT loan_id, parent_id, child_id, principal_won, term_months, annual_rate, status, funded_at
            FROM loan_servicing WHERE loan_id = ?
            """;
    private static final String REPAYMENT = """
            SELECT id, installment_no, amount_won, principal_won, interest_won, status, occurred_at
            FROM loan_repayment WHERE loan_id = ?
            """;
    private static final RowMapper<Contract> CONTRACT_ROW = (row, index) -> new Contract(
            row.getInt("loan_id"), row.getLong("parent_id"), row.getLong("child_id"), row.getInt("principal_won"),
            row.getInt("term_months"), row.getBigDecimal("annual_rate"), Status.valueOf(row.getString("status")),
            instant(row, "funded_at"));
    private static final RowMapper<Repayment> REPAYMENT_ROW = (row, index) -> new Repayment(
            row.getString("id"), row.getInt("installment_no"), row.getInt("amount_won"), row.getInt("principal_won"),
            row.getInt("interest_won"), RepaymentStatus.valueOf(row.getString("status")), instant(row, "occurred_at"));

    private final JdbcTemplate jdbc;

    LoanServicingStore(@Qualifier("loanDataSource") DataSource source) {
        this.jdbc = new JdbcTemplate(source);
    }

    boolean available() {
        try {
            jdbc.queryForList("""
                    SELECT 1 FROM loan_servicing AS loan
                    JOIN loan_installment AS installment ON installment.loan_id = loan.loan_id
                    JOIN loan_repayment AS repayment ON repayment.loan_id = installment.loan_id
                    WHERE 1 = 0
                    """);
            return true;
        } catch (BadSqlGrammarException failure) {
            if (missingTable(failure)) return false;
            throw failure;
        }
    }

    Optional<Contract> find(int loanId, boolean lock) {
        return jdbc.query(lock ? CONTRACT + " FOR UPDATE" : CONTRACT, CONTRACT_ROW, loanId).stream().findFirst();
    }

    List<RequestNotice> pendingFunding(long guardian) {
        return jdbc.query("""
                SELECT servicing.loan_id, servicing.child_id, request.create_date FROM loan_servicing servicing
                JOIN loan request ON request.id = servicing.loan_id
                WHERE servicing.parent_id = ? AND servicing.status IN ('APPROVED', 'FUNDING')
                """, (row, index) -> new RequestNotice(RequestNotice.Type.LOAN_REQUEST, row.getString("loan_id"),
                row.getLong("child_id"), guardian, RequestNotice.seoulTime(row.getTimestamp("create_date").toInstant())),
                guardian);
    }

    int completedCount(long childId) {
        Number count = jdbc.queryForObject("SELECT COUNT(*) FROM loan_servicing WHERE child_id = ? AND status = 'REPAID'",
                Number.class, childId);
        return count.intValue();
    }

    void recordApproval(int loanId, long parent, long child, int amount, int months, BigDecimal annualRate) {
        jdbc.update("""
                INSERT INTO loan_servicing (loan_id, parent_id, child_id, principal_won, term_months, annual_rate, status)
                VALUES (?, ?, ?, ?, ?, ?, 'APPROVED')
                """, loanId, parent, child, amount, months, annualRate);
    }

    void claimFunding(int loanId) {
        jdbc.update("UPDATE loan_servicing SET status = 'FUNDING' WHERE loan_id = ?", loanId);
    }

    void confirmFunding(int loanId, Receipt receipt, List<Installment> installments) {
        jdbc.update("""
                UPDATE loan_servicing SET status = 'ACTIVE', funded_at = ?, funding_receipt_id = ? WHERE loan_id = ?
                """, receipt.occurredAt().toEpochMilli(), receipt.id(), loanId);
        jdbc.batchUpdate("""
                INSERT INTO loan_installment (loan_id, installment_no, due_date, principal_won, interest_won)
                VALUES (?, ?, ?, ?, ?)
                """, installments, installments.size(), (statement, installment) -> {
            statement.setInt(1, loanId);
            statement.setInt(2, installment.id());
            statement.setObject(3, installment.dueDate());
            statement.setInt(4, installment.principalWon());
            statement.setInt(5, installment.interestWon());
        });
    }

    List<Installment> installments(int loanId) {
        return jdbc.query("""
                SELECT installment_no, due_date, principal_won, interest_won, principal_paid_won, interest_paid_won
                FROM loan_installment WHERE loan_id = ? ORDER BY installment_no
                """, (row, index) -> new Installment(row.getInt("installment_no"), row.getObject("due_date", LocalDate.class),
                row.getInt("principal_won"), row.getInt("interest_won"), row.getInt("principal_paid_won"),
                row.getInt("interest_paid_won")), loanId);
    }

    List<Repayment> repayments(int loanId) {
        return jdbc.query(REPAYMENT + " ORDER BY CASE WHEN occurred_at IS NULL THEN 0 ELSE 1 END, occurred_at DESC, id",
                REPAYMENT_ROW, loanId);
    }

    Optional<Repayment> repaymentById(int loanId, String id) {
        return jdbc.query(REPAYMENT + " AND id = ?", REPAYMENT_ROW, loanId, id).stream().findFirst();
    }

    Optional<Repayment> repaymentByKey(int loanId, String requestKey) {
        return jdbc.query(REPAYMENT + " AND request_key = ?", REPAYMENT_ROW, loanId, requestKey).stream().findFirst();
    }

    boolean hasPendingRepayment(int loanId) {
        return !jdbc.queryForList(REPAYMENT + " AND status = 'PENDING' LIMIT 1", loanId).isEmpty();
    }

    void claimRepayment(int loanId, String requestKey, Repayment repayment) {
        jdbc.update("""
                INSERT INTO loan_repayment (id, loan_id, installment_no, request_key, amount_won, principal_won, interest_won, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING')
                """, repayment.id(), loanId, repayment.installmentId(), requestKey,
                repayment.amountWon(), repayment.principalWon(), repayment.interestWon());
    }

    void confirmRepayment(int loanId, Repayment repayment, Receipt receipt) {
        jdbc.update("""
                UPDATE loan_repayment SET status = ?, occurred_at = ?, account_receipt_id = ?
                WHERE id = ?
                """, receipt.accepted() ? RepaymentStatus.CONFIRMED.name() : RepaymentStatus.DECLINED.name(),
                receipt.occurredAt().toEpochMilli(), receipt.id(), repayment.id());
        if (!receipt.accepted()) return;
        jdbc.update("""
                UPDATE loan_installment SET principal_paid_won = principal_paid_won + ?, interest_paid_won = interest_paid_won + ?
                WHERE loan_id = ? AND installment_no = ?
                """, repayment.principalWon(), repayment.interestWon(), loanId, repayment.installmentId());
        if (installments(loanId).stream().noneMatch(installment -> installment.remaining() > 0)) {
            jdbc.update("UPDATE loan_servicing SET status = 'REPAID' WHERE loan_id = ?", loanId);
        }
    }

    static boolean missingTable(BadSqlGrammarException failure) {
        SQLException cause = failure.getSQLException();
        return cause != null && ("42S02".equals(cause.getSQLState()) || cause.getErrorCode() == 42102 || cause.getErrorCode() == 42104);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        long stamp = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(stamp);
    }

    record Contract(int loanId, long parentId, long childId, int principalWon, int termMonths, BigDecimal annualRate,
                    Status status, Instant fundedAt) {}

    record Installment(int id, LocalDate dueDate, int principalWon, int interestWon,
                       int principalPaidWon, int interestPaidWon) {
        int amount() { return Math.addExact(principalWon, interestWon); }

        int remaining() { return amount() - principalPaidWon - interestPaidWon; }
    }

    record Repayment(String id, int installmentId, int amountWon, int principalWon, int interestWon,
                     RepaymentStatus status, Instant occurredAt) {
        LoanServicingView.Repayment view() {
            int appliedPrincipal = status == RepaymentStatus.DECLINED ? 0 : principalWon;
            int appliedInterest = status == RepaymentStatus.DECLINED ? 0 : interestWon;
            return new LoanServicingView.Repayment(id, installmentId, amountWon, appliedPrincipal, appliedInterest, status,
                    occurredAt == null ? null : occurredAt.toString());
        }
    }
}
