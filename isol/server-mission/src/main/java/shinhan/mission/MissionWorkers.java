package shinhan.mission;

import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.notification.service.NotificationStore;
import shinhan.server_common.notification.service.RequestNotice;

@Component
class MissionWorkers {
    private static final Logger log = LoggerFactory.getLogger(MissionWorkers.class);
    private static final int BATCH_SIZE = 16;

    private final MissionOutbox outbox;
    private final MissionRepository missions;
    private final MissionMembership members;
    private final MissionWorkflow workflow;
    private final MissionRewardClient ledger;
    private final NotificationStore notifications;

    MissionWorkers(MissionOutbox outbox, MissionRepository missions, MissionMembership members, MissionWorkflow workflow,
                   MissionRewardClient ledger, NotificationStore notifications) {
        this.outbox = outbox;
        this.missions = missions;
        this.members = members;
        this.workflow = workflow;
        this.ledger = ledger;
        this.notifications = notifications;
    }

    @Scheduled(fixedDelayString = "${isol.mission.outbox.poll-ms:1000}")
    void deliverNotices() {
        for (var next : outbox.dueNotices(RequestNotice.now(), BATCH_SIZE)) {
            try {
                notifications.deliverMissionEvent(next.sequence(), next.request(), next.childName());
                outbox.delivered(next.sequence(), RequestNotice.now());
            } catch (RuntimeException unavailable) {
                log.warn("Mission notification event {} deferred ({})", next.sequence(), unavailable.getClass().getSimpleName());
                outbox.deferNotice(next, retryAt(next.attempts()));
            }
        }
    }

    @Scheduled(fixedDelayString = "${isol.mission.reward.poll-ms:1000}")
    void payRewards() {
        for (var reward : outbox.dueRewards(RequestNotice.now(), BATCH_SIZE)) {
            try {
                var paid = ledger.pay(reward);
                workflow.completeReward(reward.missionId(), paid.id());
            } catch (MissionRewardClient.InsufficientBalance insufficient) {
                outbox.rewardFailed(reward);
            } catch (RuntimeException unavailable) {
                log.warn("Mission reward {} deferred ({})", reward.missionId(), unavailable.getClass().getSimpleName());
                outbox.deferReward(reward, retryAt(reward.attempts()));
            }
        }
    }

    @Scheduled(fixedDelayString = "${isol.mission.reward.poll-ms:1000}")
    void awardScores() {
        for (var reward : outbox.dueScores(RequestNotice.now(), BATCH_SIZE)) {
            try {
                members.awardScore(reward.missionId(), reward.childId());
                outbox.scoreApplied(reward.missionId(), RequestNotice.now());
            } catch (RuntimeException unavailable) {
                log.warn("Mission score grant {} deferred ({})", reward.missionId(), unavailable.getClass().getSimpleName());
                outbox.deferScore(reward, retryAt(reward.scoreAttempts()));
            }
        }
    }

    @Scheduled(fixedDelayString = "${isol.mission.expiration.poll-ms:10000}")
    void expireMissions() {
        missions.updateMissionExpiration();
    }

    private static LocalDateTime retryAt(int attempts) {
        return RequestNotice.now().plusSeconds(1L << Math.min(8, attempts));
    }
}
