package shinhan.server_common.domain.mission.service;

import java.util.List;
import shinhan.server_common.notification.service.RequestNotice;

public interface MissionPendingNotices {
    List<RequestNotice> pending(long guardianId, List<Long> childIds);
}
