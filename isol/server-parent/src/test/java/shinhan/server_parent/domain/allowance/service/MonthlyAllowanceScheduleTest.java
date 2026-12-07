package shinhan.server_parent.domain.allowance.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.entity.MonthlyAllowance;
import shinhan.server_common.domain.allowance.repository.MonthlyAllowanceRepository;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.allowance.service.MonthlyPlanLock;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleChangeOneRequest;
import shinhan.server_common.global.scheduler.dto.MonthlyAllowanceScheduleSaveOneRequest;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MonthlyAllowanceScheduleTest {
    private static final String CUTOVER = "2026-01-01T00:00:00";
    private static final Instant FEBRUARY_13_KST = Instant.parse("2026-02-28T04:00:00Z");
    private static final long PARENT = 12L;
    private static final long CHILD = 11L;
    private static final int PLAN_ID = 42;
    private static final int AMOUNT = 300;

    private MonthlyAllowanceRepository plans;
    private TemporalAllowanceRepository requests;
    private MonthlyAllowanceOccurrences occurrences;
    private FamilyAccess access;
    private MonthlyPlanLock planLock;

    @BeforeEach
    void setup() {
        plans = mock(MonthlyAllowanceRepository.class);
        requests = mock(TemporalAllowanceRepository.class);
        occurrences = mock(MonthlyAllowanceOccurrences.class);
        access = mock(FamilyAccess.class);
        planLock = mock(MonthlyPlanLock.class);
    }

    @Test
    void leavesPaymentsDisabledWithoutCutover() {
        var disabled = service("", FEBRUARY_13_KST);
        var request = MonthlyAllowanceScheduleSaveOneRequest.builder()
                .childSerialNumber(CHILD).amount(AMOUNT).period(2).build();

        assertThatThrownBy(() -> disabled.createMonthlyAllowance(PARENT, request))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verifyNoInteractions(plans, occurrences);
    }

    @Test
    void rejectsASecondActivePlanForTheSameFamily() {
        var monthly = service(CUTOVER, FEBRUARY_13_KST);
        var request = MonthlyAllowanceScheduleSaveOneRequest.builder()
                .childSerialNumber(CHILD).amount(AMOUNT).period(2).build();
        when(plans.findByParentsSerialNumberAndChildrenSerialNumberAndStatus(PARENT, CHILD, 3))
                .thenReturn(List.of(plan(LocalDateTime.of(2026, 1, 31, 9, 0), 2)));

        assertThatThrownBy(() -> monthly.createMonthlyAllowance(PARENT, request))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(planLock).acquire(PARENT, CHILD);
    }

    @Test
    void usesSeoulTimeAndTheOriginalMonthEndAnchor() {
        var schedule = new SchedulerUtils(CUTOVER, Clock.fixed(FEBRUARY_13_KST, ZoneOffset.UTC));
        var januaryStart = LocalDate.of(2026, 1, 31);
        var lastPayment = LocalDate.of(2026, 3, 31);
        assertThat(schedule.isPaymentWindow(schedule.now())).isTrue();
        assertThat(schedule.now()).isEqualTo(LocalDateTime.of(2026, 2, 28, 13, 0));
        assertThat(schedule.isScheduledDay(januaryStart, lastPayment, januaryStart)).isFalse();
        assertThat(schedule.isScheduledDay(januaryStart, lastPayment, LocalDate.of(2026, 2, 28))).isTrue();
        assertThat(schedule.isScheduledDay(januaryStart, lastPayment, LocalDate.of(2026, 3, 28))).isFalse();
        assertThat(schedule.isScheduledDay(januaryStart, lastPayment, lastPayment)).isTrue();

        var beforeLunch = new SchedulerUtils(CUTOVER, Clock.fixed(FEBRUARY_13_KST.minusSeconds(1), ZoneOffset.UTC));
        assertThat(beforeLunch.isPaymentWindow(beforeLunch.now())).isFalse();
    }

    @Test
    void comparesStoredOwnershipAndKeepsCancelledHistory() {
        var started = LocalDateTime.of(2026, 1, 31, 9, 0);
        var active = plan(started, 2);
        when(plans.findLockedById(PLAN_ID)).thenReturn(Optional.of(active));
        var snapshotAmounts = new ArrayList<Integer>();
        doAnswer(ignored -> {
            snapshotAmounts.add(active.getPrice());
            return null;
        }).when(occurrences).synchronize(active);
        var update = MonthlyAllowanceScheduleChangeOneRequest.builder().idBeforeChange(PLAN_ID)
                .childSerialNumber(CHILD).amount(500).period(3).dateBeforeChange(started.minusYears(1)).build();
        var worker = service(CUTOVER, FEBRUARY_13_KST);

        assertThatThrownBy(() -> worker.changeMonthlyAllowance(PARENT + 2, update))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> worker.deleteMonthlyAllowance(PARENT, CHILD + 2, PLAN_ID))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        worker.changeMonthlyAllowance(PARENT, update);
        assertThat(active.getCreateDate()).isEqualTo(started);
        assertThat(active.getDueDate()).isEqualTo(LocalDateTime.of(2026, 4, 30, 9, 0));
        assertThat(active.getPrice()).isEqualTo(500);
        service("", FEBRUARY_13_KST).deleteMonthlyAllowance(PARENT, CHILD, PLAN_ID);
        assertThat(active.getStatus()).isEqualTo(5);
        assertThat(snapshotAmounts).containsExactly(AMOUNT, 500, 500);
    }

    private AllowanceService service(String cutover, Instant now) {
        return new AllowanceService(plans, requests, access,
                new SchedulerUtils(cutover, Clock.fixed(now, ZoneOffset.UTC)), planLock, occurrences);
    }

    private MonthlyAllowance plan(LocalDateTime created, int months) {
        return new MonthlyAllowance(PLAN_ID, PARENT, CHILD, AMOUNT, created, created.plusMonths(months), 3);
    }
}
