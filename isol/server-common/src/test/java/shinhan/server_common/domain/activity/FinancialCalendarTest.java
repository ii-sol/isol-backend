package shinhan.server_common.domain.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountAllowanceActivity;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.loan.service.LoanCalendarActivity;
import shinhan.server_common.domain.simulation.SimulationCalendarActivity;
import shinhan.server_common.domain.simulation.SimulationModels.*;
import shinhan.server_common.domain.user.service.FamilyAccess;

import static shinhan.server_common.domain.activity.CalendarModels.*;

class FinancialCalendarTest {
    private static final long CHILD = 11;
    private static final LocalDate MONTH_START = LocalDate.of(2026, 11, 1);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 9);
    private AccountAllowanceActivity allowance;
    private SimulationCalendarActivity trading;
    private LoanCalendarActivity borrowing;
    private MonthlyAllowanceOccurrences recurring;
    private FinancialCalendar calendar;

    @BeforeEach
    void fixture() {
        var data = new JdbcDataSource();
        data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/activity/V1__spending_records.sql")).execute(data);
        var beans = new StaticListableBeanFactory();
        beans.addBean("spending", new SpendingRecords(data));
        allowance = mock(AccountAllowanceActivity.class);
        trading = mock(SimulationCalendarActivity.class);
        borrowing = mock(LoanCalendarActivity.class);
        recurring = mock(MonthlyAllowanceOccurrences.class);
        when(trading.confirmed(anyLong(), any(), any())).thenReturn(new SimulationCalendarActivity.Activity(List.of(), List.of()));
        calendar = new FinancialCalendar(mock(FamilyAccess.class), allowance, trading, borrowing, recurring,
                beans.getBeanProvider(SpendingRecords.class));
    }

    @Test
    void groupsLedgerEventsAtSeoulMidnightAndKeepsEachCurrencySeparate() {
        calendar.create(CHILD, "spend", DAY, 1100, "문구점");
        when(allowance.confirmed(CHILD, MONTH_START, MONTH_START.plusMonths(1))).thenReturn(
                List.of(new AccountAllowanceActivity.Receipt(1, DAY, 3000)));
        var fill = new Order("o", "US:AX:SPY", "SPY", Side.BUY, 1, Currency.USD, "12.87", "12.87",
                Status.FILLED, "2026-11-08T14:59:00Z", "2026-11-08T15:00:00Z", null, false);
        var exchange = new Exchange("e", Currency.KRW, Currency.USD, "16000", "12", "1333.3333", "2026-11-08T15:00:00Z");
        when(trading.confirmed(CHILD, Instant.parse("2026-10-31T15:00:00Z"), Instant.parse("2026-11-30T15:00:00Z")))
                .thenReturn(new SimulationCalendarActivity.Activity(List.of(fill), List.of(exchange)));
        var month = calendar.month(CHILD, null, YearMonth.from(MONTH_START));
        assertThat(month.days()).hasSize(1);
        assertThat(month.days().get(0).date()).isEqualTo(DAY.toString());
        assertThat(month.days().get(0).count()).isEqualTo(4);
        assertThat(month.totals()).containsExactlyInAnyOrder(new Total(Kind.SPENDING, "KRW", "1100"),
                new Total(Kind.ALLOWANCE, "KRW", "3000"), new Total(Kind.SIM_BUY, "USD", "12.87"));
        assertThat(month.sources()).contains(new SourceState(Source.LOAN, "UNAVAILABLE"));
    }

    @Test
    void recordsCanBeCorrectedAndReplayCannotCreateAnotherRecord() {
        var row = calendar.create(CHILD, "same", DAY, 100, "간식");
        assertThat(calendar.create(CHILD, "same", DAY, 100, "간식").id()).isEqualTo(row.id());
        assertThatThrownBy(() -> calendar.create(CHILD, "same", DAY, 200, null)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> calendar.update(22, row.id(), DAY, 200, null)).isInstanceOf(ResponseStatusException.class);
        var second = calendar.create(CHILD, "another", DAY, 400, "교통");
        assertThat(calendar.items(CHILD, null, DAY, 0, 1).hasMore()).isTrue();
        assertThat(calendar.items(33, CHILD, DAY, 0, 20).items()).isEmpty();
        calendar.update(CHILD, row.id(), DAY.plusDays(1), 200, null);
        assertThat(calendar.items(CHILD, null, DAY, 0, 20).items()).containsExactly(second);
        calendar.delete(CHILD, second.id());
        assertThat(calendar.items(CHILD, null, DAY, 0, 20).items()).isEmpty();
        assertThatThrownBy(() -> calendar.create(CHILD, "another", DAY, 400, "교통"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void groupsConfirmedLoansAndRemainingInstallmentsWithoutChangingSpending() {
        calendar.create(CHILD, "takeout", DAY, 300, null);
        when(borrowing.available()).thenReturn(true);
        when(borrowing.between(CHILD, MONTH_START, MONTH_START.plusMonths(1))).thenReturn(List.of(
                loan("funding", LoanCalendarActivity.Kind.DISBURSEMENT, 6000),
                loan("repayment", LoanCalendarActivity.Kind.REPAYMENT, 1500),
                loan("installment", LoanCalendarActivity.Kind.INSTALLMENT, 2000)));
        when(borrowing.between(CHILD, DAY, DAY.plusDays(1))).thenReturn(List.of(
                loan("installment", LoanCalendarActivity.Kind.INSTALLMENT, 2000)));
        var month = calendar.month(CHILD, null, YearMonth.from(MONTH_START));
        assertThat(month.totals()).containsExactlyInAnyOrder(new Total(Kind.SPENDING, "KRW", "300"),
                new Total(Kind.LOAN_DISBURSEMENT, "KRW", "6000"), new Total(Kind.LOAN_REPAYMENT, "KRW", "1500"),
                new Total(Kind.LOAN_INSTALLMENT, "KRW", "2000"));
        assertThat(month.sources()).contains(new SourceState(Source.LOAN, "READY"));
        var rows = calendar.items(22, CHILD, DAY, 0, 20).items();
        assertThat(rows).singleElement().satisfies(item -> {
            assertThat(item.relatedLoanId()).isEqualTo(45);
            assertThat(item.state()).isEqualTo("OVERDUE");
            assertThat(item.amount()).isEqualTo("2000");
        });
    }

    @Test
    void scheduledAndMissedAllowanceStayOutOfConfirmedIncome() {
        var paid = new AccountAllowanceActivity.Receipt(1, DAY, 500);
        when(allowance.confirmed(CHILD, MONTH_START, MONTH_START.plusMonths(1))).thenReturn(List.of(paid));
        var planned = occurrence(2, MonthlyAllowanceOccurrences.Status.SCHEDULED, 300);
        var missed = occurrence(3, MonthlyAllowanceOccurrences.Status.MISSED, 200);
        when(recurring.between(CHILD, CHILD, MONTH_START, MONTH_START.plusMonths(1))).thenReturn(List.of(planned, missed));
        when(recurring.between(CHILD, CHILD, DAY, DAY.plusDays(1))).thenReturn(List.of(planned, missed));
        var month = calendar.month(CHILD, null, YearMonth.from(DAY));
        assertThat(month.totals()).containsExactlyInAnyOrder(new Total(Kind.ALLOWANCE, "KRW", "500"),
                new Total(Kind.ALLOWANCE_SCHEDULED, "KRW", "300"));
        var day = calendar.items(CHILD, null, DAY, 0, 20).items();
        assertThat(day).extracting(Item::state).containsExactlyInAnyOrder("SCHEDULED", "MISSED");
        assertThat(day).extracting(Item::relatedAllowancePlanId).containsExactlyInAnyOrder(2, 3);
    }

    @Test
    void marksSourceOutageAndStillReturnsManualEntries() {
        calendar.create(CHILD, "one", DAY, 300, null);
        when(allowance.confirmed(anyLong(), any(), any())).thenThrow(new DataAccessResourceFailureException("offline"));
        when(borrowing.available()).thenThrow(new DataAccessResourceFailureException("loan database unavailable"));
        var month = calendar.month(CHILD, null, YearMonth.from(DAY));
        assertThat(month.sources()).contains(new SourceState(Source.ALLOWANCE, "UNAVAILABLE"), new SourceState(Source.LOAN, "UNAVAILABLE"));
        assertThat(month.totals()).containsExactly(new Total(Kind.SPENDING, "KRW", "300"));
    }

    private static LoanCalendarActivity.Event loan(String id, LoanCalendarActivity.Kind kind, int amount) {
        return new LoanCalendarActivity.Event(id, 45, kind, DAY, amount);
    }

    private static MonthlyAllowanceOccurrences.Occurrence occurrence(int plan, MonthlyAllowanceOccurrences.Status state, int amount) {
        return new MonthlyAllowanceOccurrences.Occurrence(plan, CHILD, 21, DAY, "2026-11-09T04:00:00Z", amount,
                state, "2026-11-09T04:00:00Z", null, null);
    }
}
