package shinhan.server_common.domain.simulation;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import shinhan.server_common.notification.service.RequestNotice;

@Component
@RequiredArgsConstructor
public class SimulationApprovalNotices {
    private final SimulationLedger ledger;

    public List<RequestNotice> pending(long guardian, List<Long> children) {
        return children.isEmpty() ? List.of() : ledger.pendingNotices(guardian, children, Instant.now());
    }
}
