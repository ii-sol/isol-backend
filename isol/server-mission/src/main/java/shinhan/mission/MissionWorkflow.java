package shinhan.mission;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.apache.coyote.BadRequestException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import shinhan.mission.MissionOutbox.Reward;
import shinhan.mission.MissionOutbox.RewardStatus;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionFindOneResponse;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.domain.mission.entity.Mission;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.domain.mission.service.MissionOperations;
import shinhan.server_common.notification.service.RequestNotice;

@Service
public class MissionWorkflow implements MissionOperations {
    private static final int CHILD_REQUESTED = 1;
    private static final int GUARDIAN_REQUESTED = 2;
    private static final int ACTIVE = 3;
    private static final int COMPLETED = 4;
    private static final int CLOSED = 5;
    private static final int REVIEW = 6;

    private final MissionRepository missions;
    private final MissionMembership members;
    private final MissionOutbox outbox;

    MissionWorkflow(MissionRepository missions, MissionMembership members, MissionOutbox outbox) {
        this.missions = missions;
        this.members = members;
        this.outbox = outbox;
    }

    @Override
    @Transactional(transactionManager = "missionTransactionManager", readOnly = true)
    public MissionFindOneResponse detail(Actor actor, int id) {
        Mission mission = missions.findById(id).filter(row -> participant(actor, row)).orElseThrow(MissionWorkflow::missing);
        if (actor.role() == Role.CHILD) members.requireChild(actor.id());
        else members.requireLinkedChild(actor.id(), mission.getChildSn());
        return view(mission, reward(mission));
    }

    @Override
    @Transactional(transactionManager = "missionTransactionManager", readOnly = true)
    public List<MissionFindOneResponse> list(Actor actor, long childId, int first, int second) {
        requireViewer(actor, childId);
        if (first < 1 || first > 6 || second < 1 || second > 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "미션의 status는 1 ~ 6입니다.");
        }
        var rows = actor.role() == Role.CHILD ? missions.findChildMissions(childId, first, second)
                : missions.findParentsMissions(childId, actor.id(), first, second);
        return views(rows);
    }

    @Override
    @Transactional(transactionManager = "missionTransactionManager", readOnly = true)
    public List<MissionFindOneResponse> history(Actor actor, long childId, int year, int month, Integer status) {
        requireViewer(actor, childId);
        if (status != null && status != COMPLETED && status != CLOSED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "미션 내역의 status는 4 또는 5입니다.");
        }
        List<Mission> rows;
        if (actor.role() == Role.CHILD) {
            rows = status == null ? missions.findChildMissionsHistory(childId, year, month)
                    : missions.findChildMissionsHistory(childId, year, month, status);
        } else {
            rows = status == null ? missions.findParentsMissionsHistory(childId, actor.id(), year, month)
                    : missions.findParentsMissionsHistory(childId, actor.id(), year, month, status);
        }
        return views(rows);
    }

    @Override
    @Transactional("missionTransactionManager")
    public MissionFindOneResponse create(Actor actor, MissionSaveRequest request) {
        boolean child = actor.role() == Role.CHILD;
        if (actor.id() != (child ? request.getChildSn() : request.getParentsSn())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "미션을 등록할 권한이 없습니다.");
        }
        if (request.getPrice() < 0 || request.getPrice() > 16_777_215) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "미션 보상 금액을 확인해 주세요.");
        }
        String childName = members.requireLinkedChild(request.getParentsSn(), request.getChildSn());
        var now = RequestNotice.now();
        var mission = missions.save(Mission.builder().childSn(request.getChildSn()).parentsSn(request.getParentsSn())
                .content(request.getContent()).price(request.getPrice()).createDate(Timestamp.from(Instant.now()))
                .dueDate(request.getDueDate()).status(child ? CHILD_REQUESTED : GUARDIAN_REQUESTED).build());
        if (child) outbox.notifyGuardian(mission, RequestNotice.Type.MISSION_REQUEST, childName, now);
        return view(mission, null);
    }

    @Override
    @Transactional("missionTransactionManager")
    public MissionFindOneResponse answer(Actor actor, MissionAnswerSaveRequest request) throws BadRequestException {
        var mission = missions.findLockedById(request.getId()).filter(row -> participant(actor, row))
                .filter(row -> row.getChildSn() == request.getChildSn() && row.getParentsSn() == request.getParentsSn())
                .orElseThrow(MissionWorkflow::missing);
        String childName = members.requireLinkedChild(mission.getParentsSn(), mission.getChildSn());
        return actor.role() == Role.CHILD ? childAnswer(mission, childName, request.isAnswer())
                : guardianAnswer(mission, childName, request.isAnswer());
    }

    private MissionFindOneResponse childAnswer(Mission mission, String childName, boolean yes) throws BadRequestException {
        int status = mission.getStatus();
        if (status == GUARDIAN_REQUESTED || status == ACTIVE) {
            if (!yes) mission.finish(CLOSED);
            else if (status == GUARDIAN_REQUESTED) mission.setStatus(ACTIVE);
            else mission.setStatus(REVIEW);
            Mission saved = missions.save(mission);
            if (saved.getStatus() == REVIEW) {
                outbox.notifyGuardian(saved, RequestNotice.Type.MISSION_COMPLETION, childName, RequestNotice.now());
            }
            return view(saved, null);
        }
        throw invalidAnswer();
    }

    private MissionFindOneResponse guardianAnswer(Mission mission, String childName, boolean yes) throws BadRequestException {
        int status = mission.getStatus();
        if (status == CHILD_REQUESTED) {
            if (yes) mission.setStatus(ACTIVE);
            else mission.finish(CLOSED);
            return view(missions.save(mission), null);
        }
        if (status == REVIEW || status == COMPLETED) {
            Reward previous = reward(mission);
            if (previous != null) {
                if (!yes) throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 승인한 미션이에요.");
                if (previous.status() == RewardStatus.FAILED) {
                    outbox.retryReward(mission.getId(), RequestNotice.now());
                    previous = reward(mission);
                }
                return view(mission, previous);
            }
            if (status == REVIEW) {
                if (!yes) {
                    mission.setStatus(ACTIVE);
                    return view(missions.save(mission), null);
                }
                outbox.approveReward(mission, childName, RequestNotice.now());
                if (mission.getPrice() == 0) {
                    mission.finish(COMPLETED);
                    missions.save(mission);
                }
                return view(mission, reward(mission));
            }
        }
        throw invalidAnswer();
    }

    @Transactional("missionTransactionManager")
    public void completeReward(int missionId, String receiptId) {
        var mission = missions.findLockedById(missionId).orElseThrow(MissionWorkflow::missing);
        Reward reward = outbox.reward(missionId).orElseThrow(MissionWorkflow::missing);
        if (reward.status() == RewardStatus.PAID && receiptId.equals(reward.receiptId())) return;
        if (mission.getStatus() != REVIEW) {
            throw new IllegalStateException("A reviewed mission is required for payment");
        }
        outbox.rewardPaid(missionId, receiptId, RequestNotice.now());
        mission.finish(COMPLETED);
        missions.save(mission);
    }

    @Transactional(transactionManager = "missionTransactionManager", readOnly = true)
    public List<RequestNotice> pending(long guardianId) {
        List<Long> children = members.linkedChildren(guardianId);
        if (children.isEmpty()) return List.of();
        var rows = missions.findByParentsSnAndChildSnInAndStatusIn(guardianId, children, List.of(CHILD_REQUESTED, REVIEW));
        var rewards = outbox.rewards(rows);
        return rows.stream()
                .filter(row -> !rewards.containsKey(row.getId()) || rewards.get(row.getId()).status() == RewardStatus.FAILED)
                .map(row -> new RequestNotice(row.getStatus() == CHILD_REQUESTED ? RequestNotice.Type.MISSION_REQUEST
                        : RequestNotice.Type.MISSION_COMPLETION, Integer.toString(row.getId()), row.getChildSn(),
                        guardianId, RequestNotice.seoulTime(row.getCreateDate().toInstant())))
                .toList();
    }

    private void requireViewer(Actor actor, long childId) {
        if (actor.role() == Role.GUARDIAN) {
            members.requireLinkedChild(actor.id(), childId);
        } else {
            if (actor.id() != childId) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "미션을 볼 권한이 없어요.");
            members.requireChild(childId);
        }
    }

    private static boolean participant(Actor actor, Mission mission) {
        return actor.id() == (actor.role() == Role.CHILD ? mission.getChildSn() : mission.getParentsSn());
    }

    private List<MissionFindOneResponse> views(List<Mission> rows) {
        var rewards = outbox.rewards(rows);
        return rows.stream().map(row -> view(row, rewards.get(row.getId()))).toList();
    }

    private Reward reward(Mission mission) {
        return mission.getStatus() == COMPLETED || mission.getStatus() == REVIEW
                ? outbox.reward(mission.getId()).orElse(null) : null;
    }

    private static MissionFindOneResponse view(Mission mission, Reward reward) {
        var dto = mission.convertToMissionFindOneResponse();
        if (mission.getStatus() == REVIEW) dto = dto.withAutomaticReward(true);
        return reward == null ? dto : dto.withRewardStatus(reward.status().name()).withRewardReceiptId(reward.receiptId());
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "미션이 존재하지 않습니다.");
    }

    private static BadRequestException invalidAnswer() {
        return new BadRequestException("잘못된 사용자 요청입니다.");
    }
}
