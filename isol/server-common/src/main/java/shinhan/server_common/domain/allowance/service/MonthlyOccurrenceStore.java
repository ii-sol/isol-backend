package shinhan.server_common.domain.allowance.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Status;

@Repository
class MonthlyOccurrenceStore {
    record Row(int planId, LocalDate dueDate, long parentId, long childId, int amount, Status status,
               boolean attempted, long updatedAt, String receiptId, String paidAt) {}

    private final JdbcTemplate jdbc;

    MonthlyOccurrenceStore(@Qualifier("allowanceDataSource") DataSource source) {
        jdbc = new JdbcTemplate(source);
    }

    List<Integer> uninitialized(LocalDateTime cutoff) {
        return jdbc.queryForList("""
                SELECT p.id FROM monthly_allowance p
                WHERE p.create_date >= ? AND p.status IN (3, 4, 5)
                    AND NOT EXISTS (SELECT 1 FROM allowance_monthly_occurrence o WHERE o.plan_id = p.id)
                ORDER BY p.id LIMIT 100
                """, Integer.class, cutoff);
    }

    List<Integer> work(LocalDate until) {
        return jdbc.queryForList("""
                SELECT DISTINCT plan_id FROM allowance_monthly_occurrence
                WHERE due_date <= ? AND status IN ('SCHEDULED', 'PROCESSING', 'RETRYABLE')
                ORDER BY plan_id
                """, Integer.class, until);
    }

    List<Row> plan(int planId) {
        return jdbc.query("SELECT * FROM allowance_monthly_occurrence WHERE plan_id = ? ORDER BY due_date",
                this::row, planId);
    }

    List<Row> between(long childId, Long parentId, LocalDate start, LocalDate end) {
        if (parentId != null) {
            return jdbc.query("""
                    SELECT * FROM allowance_monthly_occurrence
                    WHERE child_id = ? AND parent_id = ? AND due_date >= ? AND due_date < ?
                    ORDER BY due_date, plan_id
                    """, this::row, childId, parentId, start, end);
        }
        return jdbc.query("""
                SELECT * FROM allowance_monthly_occurrence
                WHERE child_id = ? AND due_date >= ? AND due_date < ?
                ORDER BY due_date, plan_id
                """, this::row, childId, start, end);
    }

    void insert(Row row) {
        jdbc.update("""
                INSERT INTO allowance_monthly_occurrence
                    (plan_id, due_date, parent_id, child_id, amount_won, status, attempted, updated_at, receipt_id, paid_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, row.planId(), row.dueDate(), row.parentId(), row.childId(), row.amount(), row.status().name(),
                row.attempted(), row.updatedAt(), row.receiptId(), row.paidAt());
    }

    void update(Row row) {
        jdbc.update("""
                UPDATE allowance_monthly_occurrence
                SET amount_won = ?, status = ?, attempted = ?, updated_at = ?, receipt_id = ?, paid_at = ?
                WHERE plan_id = ? AND due_date = ?
                """, row.amount(), row.status().name(), row.attempted(), row.updatedAt(), row.receiptId(), row.paidAt(),
                row.planId(), row.dueDate());
    }

    private Row row(ResultSet row, int index) throws SQLException {
        return new Row(row.getInt("plan_id"), row.getObject("due_date", LocalDate.class), row.getLong("parent_id"),
                row.getLong("child_id"), row.getInt("amount_won"), Status.valueOf(row.getString("status")),
                row.getBoolean("attempted"), row.getLong("updated_at"), row.getString("receipt_id"),
                row.getString("paid_at"));
    }
}
