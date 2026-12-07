package shinhan.mission;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import shinhan.server_common.domain.mission.entity.Mission;
import shinhan.server_common.notification.service.RequestNotice;

@Repository
class MissionOutbox {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;

    MissionOutbox(@Qualifier("missionDataSource") DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
        namedJdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    void checkSchema() {
        jdbc.execute("SELECT id FROM mission LIMIT 0");
        jdbc.execute("SELECT id FROM mission_outbox LIMIT 0");
        jdbc.execute("SELECT mission_id FROM mission_reward LIMIT 0");
    }

    void notifyGuardian(Mission mission, RequestNotice.Type type, String childName, LocalDateTime time) {
        jdbc.update("""
                INSERT INTO mission_outbox (mission_id, event_type, child_id, guardian_id, child_name, created_at, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, mission.getId(), type.name(), mission.getChildSn(), mission.getParentsSn(), childName, time, time);
    }

    List<Notice> dueNotices(LocalDateTime now, int limit) {
        return jdbc.query("""
                SELECT id, mission_id, event_type, child_id, guardian_id, child_name, created_at, attempts
                FROM mission_outbox WHERE delivered_at IS NULL AND next_attempt_at <= ?
                ORDER BY next_attempt_at, id LIMIT ?
                """, (row, ignored) -> new Notice(row.getLong("id"),
                new RequestNotice(RequestNotice.Type.valueOf(row.getString("event_type")), row.getString("mission_id"),
                        row.getLong("child_id"), row.getLong("guardian_id"), row.getObject("created_at", LocalDateTime.class)),
                row.getString("child_name"), row.getInt("attempts")), now, limit);
    }

    void delivered(long id, LocalDateTime now) {
        jdbc.update("UPDATE mission_outbox SET delivered_at = ? WHERE id = ? AND delivered_at IS NULL", now, id);
    }

    void deferNotice(Notice notice, LocalDateTime next) {
        jdbc.update("""
                UPDATE mission_outbox SET attempts = attempts + 1, next_attempt_at = ?
                WHERE id = ? AND delivered_at IS NULL AND attempts = ?
                """, next, notice.sequence(), notice.attempts());
    }

    void approveReward(Mission mission, String childName, LocalDateTime now) {
        var status = mission.getPrice() == 0 ? RewardStatus.NOT_REQUIRED : RewardStatus.PENDING;
        jdbc.update("""
                INSERT INTO mission_reward
                (mission_id, parent_id, child_id, child_name, amount_won, status, next_attempt_at, approved_at, score_next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, mission.getId(), mission.getParentsSn(), mission.getChildSn(),
                childName, mission.getPrice(), status.name(), now, now, now);
    }

    Optional<Reward> reward(int missionId) {
        return jdbc.query("SELECT * FROM mission_reward WHERE mission_id = ?",
                (row, index) -> reward(row), missionId).stream().findFirst();
    }

    Map<Integer, Reward> rewards(List<Mission> missions) {
        var ids = missions.stream().filter(mission -> mission.getStatus() == 4 || mission.getStatus() == 6)
                .map(Mission::getId).toList();
        if (ids.isEmpty()) return Map.of();
        return namedJdbc.query("SELECT * FROM mission_reward WHERE mission_id IN (:ids)", Map.of("ids", ids),
                        (row, index) -> reward(row)).stream()
                .collect(Collectors.toMap(Reward::missionId, reward -> reward));
    }

    List<Reward> dueRewards(LocalDateTime now, int limit) {
        return jdbc.query("""
                SELECT * FROM mission_reward WHERE status = 'PENDING' AND next_attempt_at <= ?
                ORDER BY next_attempt_at, mission_id LIMIT ?
                """, (row, index) -> reward(row), now, limit);
    }

    void retryReward(int missionId, LocalDateTime now) {
        jdbc.update("""
                UPDATE mission_reward SET status = 'PENDING', attempts = attempts + 1, next_attempt_at = ?
                WHERE mission_id = ? AND status = 'FAILED'
                """, now, missionId);
    }

    void deferReward(Reward reward, LocalDateTime next) {
        jdbc.update("""
                UPDATE mission_reward SET attempts = attempts + 1, next_attempt_at = ?
                WHERE mission_id = ? AND status = 'PENDING' AND attempts = ?
                """, next, reward.missionId(), reward.attempts());
    }

    void rewardFailed(Reward reward) {
        jdbc.update("""
                UPDATE mission_reward SET status = 'FAILED'
                WHERE mission_id = ? AND status = 'PENDING' AND attempts = ?
                """, reward.missionId(), reward.attempts());
    }

    void rewardPaid(int missionId, String receipt, LocalDateTime now) {
        int updated = jdbc.update("""
                UPDATE mission_reward SET status = 'PAID', receipt_id = ?, score_next_attempt_at = ?
                WHERE mission_id = ? AND status IN ('PENDING', 'FAILED')
                """, receipt, now, missionId);
        if (updated != 1) throw new IllegalStateException("A pending reward is required");
    }

    List<Reward> dueScores(LocalDateTime now, int limit) {
        return jdbc.query("""
                SELECT * FROM mission_reward WHERE status IN ('PAID', 'NOT_REQUIRED')
                AND score_applied_at IS NULL AND score_next_attempt_at <= ?
                ORDER BY score_next_attempt_at, mission_id LIMIT ?
                """, (row, index) -> reward(row), now, limit);
    }

    void scoreApplied(int missionId, LocalDateTime now) {
        jdbc.update("UPDATE mission_reward SET score_applied_at = ? WHERE mission_id = ? AND score_applied_at IS NULL",
                now, missionId);
    }

    void deferScore(Reward reward, LocalDateTime next) {
        jdbc.update("""
                UPDATE mission_reward SET score_attempts = score_attempts + 1, score_next_attempt_at = ?
                WHERE mission_id = ? AND score_applied_at IS NULL AND score_attempts = ?
                """, next, reward.missionId(), reward.scoreAttempts());
    }

    private static Reward reward(ResultSet row) throws SQLException {
        return new Reward(row.getInt("mission_id"), row.getLong("parent_id"), row.getLong("child_id"),
                row.getString("child_name"), row.getInt("amount_won"), RewardStatus.valueOf(row.getString("status")),
                row.getString("receipt_id"), row.getInt("attempts"), row.getInt("score_attempts"));
    }

    enum RewardStatus { PENDING, FAILED, PAID, NOT_REQUIRED }

    record Notice(long sequence, RequestNotice request, String childName, int attempts) {}

    record Reward(int missionId, long parentId, long childId, String childName, int amountWon,
                  RewardStatus status, String receiptId, int attempts, int scoreAttempts) {}
}
