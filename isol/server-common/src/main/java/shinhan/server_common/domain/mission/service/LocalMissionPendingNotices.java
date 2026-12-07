package shinhan.server_common.domain.mission.service;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.notification.service.RequestNotice;

@Component
@ConditionalOnProperty(name = "isol.mission.remote-enabled", havingValue = "false", matchIfMissing = true)
class LocalMissionPendingNotices implements MissionPendingNotices {
    private final MissionRepository missions;

    LocalMissionPendingNotices(MissionRepository missions) {
        this.missions = missions;
    }

    @Override
    public List<RequestNotice> pending(long guardianId, List<Long> childIds) {
        if (childIds.isEmpty()) return List.of();
        return missions.findByParentsSnAndChildSnInAndStatusIn(guardianId, childIds, List.of(1, 6)).stream()
                .map(row -> new RequestNotice(row.getStatus() == 1 ? RequestNotice.Type.MISSION_REQUEST
                        : RequestNotice.Type.MISSION_COMPLETION, Integer.toString(row.getId()), row.getChildSn(),
                        guardianId, RequestNotice.seoulTime(row.getCreateDate().toInstant())))
                .toList();
    }
}
