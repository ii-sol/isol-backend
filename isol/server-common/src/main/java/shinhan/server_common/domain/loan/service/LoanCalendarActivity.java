package shinhan.server_common.domain.loan.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Events supplied to the calendar after the caller authorizes the subject. */
@Service
public class LoanCalendarActivity {
    private final JdbcTemplate jdbc;
    private final LoanServicingStore store;
    private final TransactionTemplate read;

    LoanCalendarActivity(@Qualifier("loanDataSource") DataSource source, LoanServicingStore store,
                         @Qualifier("loanTransactionManager") PlatformTransactionManager manager) {
        this.jdbc = new JdbcTemplate(source);
        this.store = store;
        this.read = new TransactionTemplate(manager);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        read.setReadOnly(true);
    }

    public boolean available() {
        return store.available();
    }

    /** Filters on Seoul dates, inclusive start and exclusive end. */
    public List<Event> between(long childId, LocalDate start, LocalDate end) {
        if (!start.isBefore(end)) throw new IllegalArgumentException("Calendar date range is empty");
        long from = start.atStartOfDay(LoanServicingWorkflow.SEOUL).toInstant().toEpochMilli();
        long until = end.atStartOfDay(LoanServicingWorkflow.SEOUL).toInstant().toEpochMilli();
        return read.execute(transaction -> {
            var events = new ArrayList<Event>();
            events.addAll(jdbc.query("""
                    SELECT loan_id, funded_at, principal_won FROM loan_servicing
                    WHERE child_id = ? AND funded_at >= ? AND funded_at < ?
                    """, (row, index) -> {
                int loan = row.getInt("loan_id");
                return new Event("loan:" + loan + ":disbursement", loan, Kind.DISBURSEMENT,
                        seoulDate(row.getLong("funded_at")), row.getInt("principal_won"));
            }, childId, from, until));
            events.addAll(jdbc.query("""
                    SELECT r.id, r.loan_id, r.occurred_at, r.amount_won FROM loan_repayment AS r
                    JOIN loan_servicing AS l ON l.loan_id = r.loan_id
                    WHERE l.child_id = ? AND r.status = 'CONFIRMED' AND r.occurred_at >= ? AND r.occurred_at < ?
                    """, (row, index) -> new Event("loan:repayment:" + row.getString("id"), row.getInt("loan_id"),
                    Kind.REPAYMENT, seoulDate(row.getLong("occurred_at")), row.getInt("amount_won")), childId, from, until));
            events.addAll(jdbc.query("""
                    SELECT i.loan_id, i.installment_no, i.due_date,
                        i.principal_won + i.interest_won - i.principal_paid_won - i.interest_paid_won AS remaining_won
                    FROM loan_installment AS i JOIN loan_servicing AS l ON l.loan_id = i.loan_id
                    WHERE l.child_id = ? AND i.due_date >= ? AND i.due_date < ?
                        AND (i.principal_won > i.principal_paid_won OR i.interest_won > i.interest_paid_won)
                    """, (row, index) -> {
                int loan = row.getInt("loan_id");
                return new Event("loan:" + loan + ":installment:" + row.getInt("installment_no"), loan, Kind.INSTALLMENT,
                        row.getObject("due_date", LocalDate.class), row.getInt("remaining_won"));
            }, childId, start, end));
            events.sort(Comparator.comparing(Event::date).thenComparing(Event::id));
            return List.copyOf(events);
        });
    }

    private static LocalDate seoulDate(long time) {
        return Instant.ofEpochMilli(time).atZone(LoanServicingWorkflow.SEOUL).toLocalDate();
    }

    public enum Kind { DISBURSEMENT, REPAYMENT, INSTALLMENT }

    public record Event(String id, int loanId, Kind kind, LocalDate date, int amountWon) {}
}
