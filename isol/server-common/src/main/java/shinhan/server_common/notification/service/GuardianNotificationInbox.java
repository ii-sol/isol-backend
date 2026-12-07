package shinhan.server_common.notification.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.allowance.service.TemporalAllowanceWorkflow;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanServicingWorkflow;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.domain.simulation.SimulationApprovalNotices;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.notification.dto.NotificationFindAllResponse;
import shinhan.server_common.notification.entity.Notification;

@Service
@RequiredArgsConstructor
public class GuardianNotificationInbox {
    private final FamilyRepository families;
    private final TemporalAllowanceRepository allowances;
    private final MissionRepository missions;
    private final LoanRepository loans;
    private final LoanServicingWorkflow loanServicing;
    private final SimulationApprovalNotices investments;
    private final NotificationStore store;

    public List<NotificationFindAllResponse> list(long receiver) {
        Map<Long, String> children = childrenOf(receiver);
        List<RequestNotice> pending = pending(receiver, List.copyOf(children.keySet()));
        Map<String, Notification> items = new HashMap<>();
        store.list(receiver).forEach(item -> items.put(item.getNotificationSerialNumber(), item));
        for (RequestNotice notice : pending) {
            items.computeIfAbsent(notice.id(), key -> store.ensure(notice, children.get(notice.childId())));
        }
        Set<String> actionable = new HashSet<>();
        pending.forEach(notice -> actionable.add(notice.id()));
        return items.values().stream()
                .filter(item -> !item.isDismissed() || actionable.contains(item.getNotificationSerialNumber()))
                .filter(item -> item.getChildId() == null || children.containsKey(item.getChildId()))
                .sorted(Comparator.comparing(Notification::getCreateDate, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Notification::getNotificationSerialNumber))
                .map(item -> NotificationFindAllResponse.from(item, actionable.contains(item.getNotificationSerialNumber())))
                .toList();
    }

    public void markRead(long receiver, String id) {
        store.markRead(receiver, id);
    }

    public void dismiss(long receiver, String id) {
        if (pending(receiver, List.copyOf(childrenOf(receiver).keySet())).stream().noneMatch(notice -> notice.id().equals(id))) {
            store.dismiss(receiver, id);
        }
    }

    public void dismissAll(long receiver) {
        var actionable = pending(receiver, List.copyOf(childrenOf(receiver).keySet())).stream().map(RequestNotice::id).toList();
        store.dismissAll(receiver, actionable);
    }

    private Map<Long, String> childrenOf(long receiver) {
        Map<Long, String> children = new HashMap<>();
        families.findChildInfo(receiver).forEach(child -> children.put(child.getSn(), child.getName()));
        return children;
    }

    private List<RequestNotice> pending(long receiver, List<Long> children) {
        if (children.isEmpty()) return List.of();
        List<RequestNotice> work = new ArrayList<>();
        allowances.findByParentsSerialNumberAndChildSerialNumberInAndStatusIn(receiver, children,
                List.of(TemporalAllowanceWorkflow.REQUESTED, TemporalAllowanceWorkflow.PAYMENT_FAILED))
                .forEach(row -> work.add(new RequestNotice(RequestNotice.Type.ALLOWANCE_REQUEST, row.getId().toString(),
                        row.getChildSerialNumber(), receiver, row.getCreateDate())));
        missions.findByParentsSnAndChildSnInAndStatusIn(receiver, children, List.of(1, 6))
                .forEach(row -> work.add(new RequestNotice(row.getStatus() == 1 ? RequestNotice.Type.MISSION_REQUEST
                        : RequestNotice.Type.MISSION_COMPLETION, Integer.toString(row.getId()), row.getChildSn(), receiver,
                        RequestNotice.seoulTime(row.getCreateDate().toInstant()))));
        loans.findByParentIdAndChildIdInAndStatus(receiver, children, 1)
                .forEach(row -> work.add(new RequestNotice(RequestNotice.Type.LOAN_REQUEST, Integer.toString(row.getId()),
                        row.getChildId(), receiver, RequestNotice.seoulTime(row.getCreateDate().toInstant()))));
        work.addAll(loanServicing.pendingFundingNotices(receiver, children));
        work.addAll(investments.pending(receiver, children));
        return work;
    }
}
