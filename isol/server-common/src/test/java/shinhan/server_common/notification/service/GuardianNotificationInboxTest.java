package shinhan.server_common.notification.service;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.entity.TemporalAllowance;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanServicingWorkflow;
import shinhan.server_common.domain.mission.service.MissionPendingNotices;
import shinhan.server_common.domain.simulation.SimulationApprovalNotices;
import shinhan.server_common.domain.user.dto.FamilyInfoInterface;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.notification.dto.NotificationFindAllResponse;
import shinhan.server_common.notification.entity.Notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class GuardianNotificationInboxTest {
    private static final long RECEIVER = 301;
    private static final long CHILD = 103;
    private static final LocalDateTime CREATED = LocalDateTime.parse("2026-12-07T18:12:34");
    private static final RequestNotice REQUEST = new RequestNotice(RequestNotice.Type.ALLOWANCE_REQUEST,
            "47", CHILD, RECEIVER, CREATED);

    private final FamilyRepository families = mock(FamilyRepository.class);
    private final TemporalAllowanceRepository allowances = mock(TemporalAllowanceRepository.class);
    private final NotificationStore store = mock(NotificationStore.class);
    private final MissionPendingNotices missions = mock(MissionPendingNotices.class);
    private final GuardianNotificationInbox inbox = new GuardianNotificationInbox(families, allowances,
            missions, mock(LoanRepository.class), mock(LoanServicingWorkflow.class),
            mock(SimulationApprovalNotices.class), store);

    @BeforeEach
    void linkedChild() {
        FamilyInfoInterface linked = mock(FamilyInfoInterface.class);
        when(linked.getSn()).thenReturn(CHILD);
        when(linked.getName()).thenReturn("검증자녀");
        when(families.findChildInfo(RECEIVER)).thenReturn(List.of(linked));
    }

    @Test
    void backfillsARequestAndRetainsItsReadDateAfterProcessing() {
        pendingAllowance();
        Notification local = allowanceNotice(CHILD, false);
        when(store.ensure(REQUEST, "검증자녀")).thenReturn(local);

        assertThat(inbox.list(RECEIVER)).singleElement().satisfies(notice -> {
            assertThat(notice.getActionRequired()).isTrue();
            assertThat(notice.getTargetId()).isEqualTo("47");
            assertThat(notice.getChildId()).isEqualTo(CHILD);
            assertThat(notice.getReadAt()).isNull();
        });

        inbox.markRead(RECEIVER, REQUEST.id());
        verify(store).markRead(RECEIVER, REQUEST.id());
        when(local.getReadAt()).thenReturn(CREATED.plusMinutes(2));
        when(store.list(RECEIVER)).thenReturn(List.of(local));
        when(allowances.findByParentsSerialNumberAndChildSerialNumberInAndStatusIn(RECEIVER,
                List.of(CHILD), List.of(1, 8))).thenReturn(List.of());

        assertThat(inbox.list(RECEIVER)).singleElement().satisfies(notice -> {
            assertThat(notice.getActionRequired()).isFalse();
            assertThat(notice.getReadAt()).isEqualTo(CREATED.plusMinutes(2));
        });
        verify(store, times(1)).ensure(REQUEST, "검증자녀");
    }

    @Test
    void deletingHistoryDoesNotRemovePendingWorkOrExposeUnlinkedChildren() {
        pendingAllowance();
        Notification pending = allowanceNotice(CHILD, false);
        Notification unlinked = allowanceNotice(999, false);
        when(unlinked.getNotificationSerialNumber()).thenReturn("allowance_request:11");
        Notification removed = mock(Notification.class);
        when(removed.getNotificationSerialNumber()).thenReturn("old");
        when(removed.isDismissed()).thenReturn(true);
        when(store.list(RECEIVER)).thenReturn(List.of(pending, unlinked, removed));

        inbox.dismiss(RECEIVER, REQUEST.id());
        verify(store, never()).dismiss(RECEIVER, REQUEST.id());
        inbox.dismissAll(RECEIVER);
        verify(store).dismissAll(RECEIVER, List.of(REQUEST.id()));
        assertThat(inbox.list(RECEIVER)).extracting(NotificationFindAllResponse::getNotificationSerialNumber)
                .containsExactly(REQUEST.id());

        assertThat(inbox.list(777)).isEmpty();
        verify(allowances, times(3)).findByParentsSerialNumberAndChildSerialNumberInAndStatusIn(RECEIVER,
                List.of(CHILD), List.of(1, 8));
        verifyNoMoreInteractions(allowances);
    }

    @Test
    void missionOutageLeavesAllowanceWorkAvailable() {
        pendingAllowance();
        when(missions.pending(RECEIVER, List.of(CHILD)))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        Notification allowance = allowanceNotice(CHILD, false);
        when(store.ensure(REQUEST, "검증자녀")).thenReturn(allowance);

        assertThat(inbox.list(RECEIVER)).singleElement().satisfies(notice -> {
            assertThat(notice.getNotificationSerialNumber()).isEqualTo(REQUEST.id());
            assertThat(notice.getActionRequired()).isTrue();
        });
    }

    private void pendingAllowance() {
        when(allowances.findByParentsSerialNumberAndChildSerialNumberInAndStatusIn(RECEIVER,
                List.of(CHILD), List.of(1, 8)))
                .thenReturn(List.of(new TemporalAllowance(47, RECEIVER, CHILD, "책", 5000, CREATED, null, 1)));
    }

    private static Notification allowanceNotice(long child, boolean dismissed) {
        Notification row = mock(Notification.class);
        when(row.getNotificationSerialNumber()).thenReturn(REQUEST.id());
        when(row.getChildId()).thenReturn(child);
        when(row.getTargetType()).thenReturn(REQUEST.type().name());
        when(row.getTargetId()).thenReturn(REQUEST.targetId());
        when(row.getCreateDate()).thenReturn(CREATED);
        when(row.isDismissed()).thenReturn(dismissed);
        return row;
    }
}
