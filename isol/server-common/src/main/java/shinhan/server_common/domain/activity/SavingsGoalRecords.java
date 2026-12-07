package shinhan.server_common.domain.activity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import static shinhan.server_common.domain.activity.SavingsGoalModels.*;

final class SavingsGoalRecords {
    private static final RowMapper<SavedGoal> GOAL = (row, index) -> {
        Date targetDate = row.getDate("target_date");
        var value = new Goal(row.getString("id"), row.getString("title"), row.getInt("target_won"),
                row.getInt("saved_won"), row.getInt("weekly_won"), targetDate == null ? null : targetDate.toString(),
                row.getBoolean("shared"), row.getInt("revision"), row.getBoolean("archived"));
        return new SavedGoal(value, row.getString("fingerprint"));
    };

    private static final RowMapper<SavedDecision> DECISION = (row, index) -> new SavedDecision(
            new Decision(row.getString("id"), Choice.valueOf(row.getString("choice")), row.getInt("price_won"),
                    row.getString("reason"), Instant.ofEpochMilli(row.getLong("created_at")).toString()),
            row.getString("fingerprint"));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    SavingsGoalRecords(DataSource source) {
        this.jdbc = new JdbcTemplate(source);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    List<Goal> list(long childId, boolean sharedOnly, Boolean archived, int offset, int limit) {
        return jdbc.query("""
                SELECT * FROM savings_goal WHERE child_id = ? AND (? = FALSE OR (shared = TRUE AND archived = FALSE))
                AND (? = FALSE OR archived = ?)
                ORDER BY archived, created_at DESC, id DESC LIMIT ? OFFSET ?
                """, GOAL, childId, sharedOnly, archived != null, Boolean.TRUE.equals(archived), limit, offset)
                .stream().map(SavedGoal::goal).toList();
    }

    Goal detail(long childId, String id) {
        return goal(childId, id, false);
    }

    Goal create(long childId, String key, Draft draft) {
        String id = UUID.randomUUID().toString();
        String keyHash = keyHash(key);
        String fingerprint = hash(draft.targetWon() + ":" + draft.savedWon() + ":" + draft.weeklyWon()
                + ":" + draft.targetDate() + ":" + draft.shared() + ":" + draft.title());
        try {
            jdbc.update("""
                    INSERT INTO savings_goal (id, child_id, request_key, fingerprint, title, target_won, saved_won,
                        weekly_won, target_date, shared, archived, revision, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, FALSE, 1, ?)
                    """, id, childId, keyHash, fingerprint, draft.title(), draft.targetWon(), draft.savedWon(),
                    draft.weeklyWon(), draft.targetDate(), draft.shared(), Instant.now().toEpochMilli());
        } catch (DuplicateKeyException duplicate) {
            var stored = jdbc.queryForObject("SELECT * FROM savings_goal WHERE child_id = ? AND request_key = ?",
                    GOAL, childId, keyHash);
            if (!fingerprint.equals(stored.fingerprint())) throw conflict("같은 요청 키로 다른 목표를 만들 수 없어요.");
            return stored.goal();
        }
        return goal(childId, id, false);
    }

    Goal update(long childId, String id, Draft draft, int version, boolean archived) {
        return transaction.execute(ignored -> {
            var existing = goal(childId, id, true);
            if (existing.version() != version) {
                throw conflict("다른 화면에서 목표를 수정했어요. 다시 조회해주세요.");
            }
            jdbc.update("""
                    UPDATE savings_goal SET title = ?, target_won = ?, saved_won = ?, weekly_won = ?, target_date = ?,
                        shared = ?, archived = ?, revision = revision + 1 WHERE child_id = ? AND id = ?
                    """, draft.title(), draft.targetWon(), draft.savedWon(), draft.weeklyWon(), draft.targetDate(),
                    draft.shared(), archived, childId, id);
            return goal(childId, id, false);
        });
    }

    List<Decision> decisions(long childId, String id, int offset, int limit) {
        goal(childId, id, false);
        return jdbc.query("""
                SELECT * FROM savings_goal_decision WHERE goal_id = ? ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?
                """, DECISION, id, limit, offset).stream().map(SavedDecision::decision).toList();
    }

    Decision decide(long childId, String goalId, String key, Choice choice, int priceWon, String reason) {
        String keyHash = keyHash(key);
        String fingerprint = hash(choice.name() + ":" + priceWon + ":" + reason);
        return transaction.execute(ignored -> {
            var goal = goal(childId, goalId, true);
            var prior = jdbc.query("SELECT * FROM savings_goal_decision WHERE goal_id = ? AND request_key = ?",
                    DECISION, goalId, keyHash).stream().findFirst();
            if (prior.isPresent()) {
                if (!fingerprint.equals(prior.get().fingerprint())) throw conflict("같은 요청 키로 다른 선택을 저장할 수 없어요.");
                return prior.get().decision();
            }
            if (goal.archived()) throw conflict("보관한 목표에는 새 기록을 추가할 수 없어요.");
            String id = UUID.randomUUID().toString();
            Instant now = Instant.ofEpochMilli(Instant.now().toEpochMilli());
            jdbc.update("""
                    INSERT INTO savings_goal_decision (id, goal_id, request_key, fingerprint, choice, price_won, reason,
                        created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, goalId, keyHash, fingerprint, choice.name(), priceWon, reason, now.toEpochMilli());
            return new Decision(id, choice, priceWon, reason, now.toString());
        });
    }

    private Goal goal(long childId, String id, boolean locked) {
        return jdbc.query("SELECT * FROM savings_goal WHERE child_id = ? AND id = ?" + (locked ? " FOR UPDATE" : ""),
                GOAL, childId, id).stream().findFirst().map(SavedGoal::goal)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "저축 목표를 찾을 수 없어요."));
    }

    private static String keyHash(String key) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "올바른 Idempotency-Key가 필요해요.");
        }
        return hash(key);
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    private record SavedGoal(Goal goal, String fingerprint) {}
    private record SavedDecision(Decision decision, String fingerprint) {}
}
