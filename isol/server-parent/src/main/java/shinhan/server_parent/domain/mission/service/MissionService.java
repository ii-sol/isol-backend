package shinhan.server_parent.domain.mission.service;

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
import shinhan.server_common.global.utils.user.UserUtils;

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
        return firstStatus == secondStatus ? getMissions(childId, actor.id(), firstStatus)
                : getMissions(childId, actor.id(), firstStatus, secondStatus);
    }

    @Override
    public List<MissionFindOneResponse> history(Actor actor, long childId, int year, int month, Integer status) {
        return getMissionsHistory(childId, actor.id(), year, month, status);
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
    private final UserUtils userUtils;
    private final FamilyAccess access;

    public MissionFindOneResponse getMission(long actor, int id) {
        Mission mission = missionRepository.findById(id)
                .filter(row -> row.getParentsSn() == actor)
                .orElseThrow(MissionService::missing);
        access.requireLinkedParent(actor, mission.getChildSn());
        return mission.convertToMissionFindOneResponse();
    }

    public List<MissionFindOneResponse> getMissions(long childSn, long parentsSn, int s1, int s2) {
        access.requireLinkedParent(parentsSn, childSn);
        List<Mission> missions = missionRepository.findParentsMissions(childSn, parentsSn, s1, s2);
        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public List<MissionFindOneResponse> getMissions(long childSn, long parentsSn, int s) {
        access.requireLinkedParent(parentsSn, childSn);
        List<Mission> missions = missionRepository.findParentsMissions(childSn, parentsSn, s);
        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public List<MissionFindOneResponse> getMissionsHistory(long childSn, long parentsSn, int year, int month, Integer status) {
        access.requireLinkedParent(parentsSn, childSn);
        List<Mission> missions = null;

        if (status == null) {
            missions = missionRepository.findParentsMissionsHistory(childSn, parentsSn, year, month);
        } else {
            missions = missionRepository.findParentsMissionsHistory(childSn, parentsSn, year, month, status);
        }

        return missions.stream()
                .map(Mission::convertToMissionFindOneResponse)
                .collect(Collectors.toList());
    }

    public MissionFindOneResponse createMission(long actor, MissionSaveRequest missionSaveRequest) {
        if (actor != missionSaveRequest.getParentsSn()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "미션을 등록할 권한이 없습니다.");
        }
        access.requireLinkedParent(actor, missionSaveRequest.getChildSn());
        Mission mission = Mission.builder()
                .childSn(missionSaveRequest.getChildSn())
                .parentsSn(missionSaveRequest.getParentsSn())
                .content(missionSaveRequest.getContent())
                .price(missionSaveRequest.getPrice())
                .createDate(Timestamp.valueOf(LocalDateTime.now()))
                .dueDate(missionSaveRequest.getDueDate())
                .status(2)
                .build();

        return missionRepository.save(mission).convertToMissionFindOneResponse();
    }

    public MissionFindOneResponse updateMission(long actor, MissionAnswerSaveRequest missionAnswerSaveRequest)
            throws BadRequestException {
        Mission mission = missionRepository.findLockedById(missionAnswerSaveRequest.getId())
                .filter(row -> row.getParentsSn() == actor)
                .filter(row -> row.getParentsSn() == missionAnswerSaveRequest.getParentsSn()
                        && row.getChildSn() == missionAnswerSaveRequest.getChildSn())
                .orElseThrow(MissionService::missing);
        access.requireLinkedParent(actor, mission.getChildSn());

        if (missionAnswerSaveRequest.isAnswer()) {
            if (mission.getStatus() == 1) {
                mission.setStatus(3);
                return missionRepository.save(mission).convertToMissionFindOneResponse();
            } else if (mission.getStatus() == 6) {
                mission.finish(4);
                userUtils.updateScore(mission.getChildSn(), 1);
                return missionRepository.save(mission).convertToMissionFindOneResponse();
            }
        } else if (mission.getStatus() == 1) {
            mission.finish(5);
            return missionRepository.save(mission).convertToMissionFindOneResponse();
        } else if (mission.getStatus() == 6) {
            mission.setStatus(3);
            return missionRepository.save(mission).convertToMissionFindOneResponse();
        }

        throw new BadRequestException("잘못된 사용자 요청입니다.");
    }

    private static NoSuchElementException missing() {
        return new NoSuchElementException("미션이 존재하지 않습니다.");
    }
}
