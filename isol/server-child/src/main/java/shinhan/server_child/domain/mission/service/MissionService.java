package shinhan.server_child.domain.mission.service;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.coyote.BadRequestException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.domain.mission.entity.Mission;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.domain.mission.service.MissionOperations;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.notification.service.RequestNotice;
import shinhan.server_common.notification.service.RequestNotificationWriter;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;

@Slf4j
@Service
@AllArgsConstructor
@ConditionalOnProperty(name = "isol.mission.remote-enabled", havingValue = "false", matchIfMissing = true)
@Transactional("missionTransactionManager")
public class MissionService implements MissionOperations {

    @Override
    public MissionFindOneResponse detail(Actor actor, int id) {
        return getMission(actor.id(), id);
    }

    @Override
    public List<MissionFindOneResponse> list(Actor actor, long childId, int firstStatus, int secondStatus) {
        return firstStatus == secondStatus ? getMissions(actor.id(), firstStatus)
                : getMissions(actor.id(), firstStatus, secondStatus);
    }

    @Override
    public List<MissionFindOneResponse> history(Actor actor, long childId, int year, int month, Integer status) {
        return getMissionsHistory(actor.id(), year, month, status);
    }

    @Override
    public MissionFindOneResponse create(Actor actor, MissionSaveRequest request) {
        return createMission(actor.id(), request);
    }

    @Override
    public MissionFindOneResponse answer(Actor actor, MissionAnswerSaveRequest request) throws BadRequestException {
        return updateMission(actor.id(), request);
    }

    private final MissionRepository missionRepository;
    private final FamilyAccess access;
    private final RequestNotificationWriter notifications;

    public MissionFindOneResponse getMission(long actor, int id) {
        access.requireChild(actor);
        Mission mission = missionRepository.findById(id)
                .filter(row -> row.getChildSn() == actor)
                .orElseThrow(MissionService::missing);

        return mission.convertToMissionFindOneResponse();
    }

    public List<MissionFindOneResponse> getMissions(long childSn, int s1, int s2) {
        access.requireChild(childSn);
        List<Mission> missions = missionRepository.findChildMissions(childSn, s1, s2);
        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public List<MissionFindOneResponse> getMissions(long childSn, int s) {
        access.requireChild(childSn);
        List<Mission> missions = missionRepository.findChildMissions(childSn, s);
        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public List<MissionFindOneResponse> getMissionsHistory(long childSn, int year, int month, Integer status) {
        access.requireChild(childSn);
        List<Mission> missions = null;

        if (status == null) {
            missions = missionRepository.findChildMissionsHistory(childSn, year, month);
        } else {
            missions = missionRepository.findChildMissionsHistory(childSn, year, month, status);
        }

        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public MissionFindOneResponse createMission(long actor, MissionSaveRequest missionSaveRequest) {
        if (actor != missionSaveRequest.getChildSn()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "미션을 등록할 권한이 없습니다.");
        }
        access.requireLinkedParent(missionSaveRequest.getParentsSn(), actor);
        Mission mission = Mission.builder()
                .childSn(missionSaveRequest.getChildSn())
                .parentsSn(missionSaveRequest.getParentsSn())
                .content(missionSaveRequest.getContent())
                .price(missionSaveRequest.getPrice())
                .createDate(Timestamp.valueOf(LocalDateTime.now()))
                .dueDate(missionSaveRequest.getDueDate())
                .status(1)
                .build();

        Mission saved = missionRepository.save(mission);
        notifyGuardian(saved, RequestNotice.Type.MISSION_REQUEST);
        return saved.convertToMissionFindOneResponse();
    }

    public MissionFindOneResponse updateMission(long actor, MissionAnswerSaveRequest missionAnswerSaveRequest)
            throws BadRequestException {
        Mission mission = missionRepository.findLockedById(missionAnswerSaveRequest.getId())
                .filter(row -> row.getChildSn() == actor)
                .filter(row -> row.getChildSn() == missionAnswerSaveRequest.getChildSn()
                        && row.getParentsSn() == missionAnswerSaveRequest.getParentsSn())
                .orElseThrow(MissionService::missing);
        access.requireLinkedParent(mission.getParentsSn(), actor);

        if (missionAnswerSaveRequest.isAnswer()) {
            if (mission.getStatus() == 2) {
                mission.setStatus(3);
                return missionRepository.save(mission).convertToMissionFindOneResponse();
            } else if (mission.getStatus() == 3) {
                mission.setStatus(6);
                Mission saved = missionRepository.save(mission);
                notifyGuardian(saved, RequestNotice.Type.MISSION_COMPLETION);
                return saved.convertToMissionFindOneResponse();
            }
        } else if (mission.getStatus() == 2 || mission.getStatus() == 3) {
            mission.finish(5);
            return missionRepository.save(mission).convertToMissionFindOneResponse();
        }

        throw new BadRequestException("잘못된 사용자 요청입니다.");
    }

    private void notifyGuardian(Mission mission, RequestNotice.Type type) {
        notifications.afterCommit(new RequestNotice(type, Integer.toString(mission.getId()),
                mission.getChildSn(), mission.getParentsSn(), RequestNotice.now()));
    }

    private static NoSuchElementException missing() {
        return new NoSuchElementException("미션이 존재하지 않습니다.");
    }
}
