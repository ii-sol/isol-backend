package shinhan.server_common.domain.activity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.activity.CalendarModels.Draft;
import shinhan.server_common.domain.activity.CalendarModels.Item;

final class SpendingRecords {
    private static final RowMapper<Stored> ROW = (rs, index) -> new Stored(rs.getString("id"),
            new Draft(rs.getDate("spending_date").toLocalDate(), rs.getInt("amount_won"), rs.getString("note")),
            rs.getString("fingerprint"), rs.getBoolean("deleted"));
    private final JdbcTemplate jdbc;

    SpendingRecords(DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
    }

    List<Item> between(long subject, LocalDate start, LocalDate end) {
        return jdbc.query("""
                SELECT * FROM activity_spending WHERE subject_id = ? AND deleted = FALSE
                AND spending_date >= ? AND spending_date < ?
                """, ROW, subject, Date.valueOf(start), Date.valueOf(end)).stream().map(Stored::view).toList();
    }

    Item create(long subject, String key, Draft draft) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "올바른 Idempotency-Key가 필요합니다.");
        }
        String id = UUID.randomUUID().toString();
        String fingerprint = fingerprint(draft);
        try {
            jdbc.update("""
                    INSERT INTO activity_spending (id, subject_id, request_key, fingerprint, spending_date, amount_won, note)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, id, subject, key, fingerprint, Date.valueOf(draft.date()), draft.amountWon(), draft.note());
            return draft.view(id);
        } catch (DuplicateKeyException replay) {
            Stored saved = jdbc.queryForObject("SELECT * FROM activity_spending WHERE subject_id = ? AND request_key = ?",
                    ROW, subject, key);
            if (saved == null || saved.deleted() || !fingerprint.equals(saved.fingerprint())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 처리된 지출 기록 요청입니다.");
            }
            return saved.view();
        }
    }

    Item update(long subject, String id, Draft draft) {
        int changed = jdbc.update("""
                UPDATE activity_spending SET spending_date = ?, amount_won = ?, note = ?
                WHERE subject_id = ? AND id = ? AND deleted = FALSE
                """, Date.valueOf(draft.date()), draft.amountWon(), draft.note(), subject, id);
        if (changed == 0 && jdbc.query("SELECT id FROM activity_spending WHERE subject_id = ? AND id = ? AND deleted = FALSE",
                (row, index) -> row.getString(1), subject, id).isEmpty()) {
            throw missing();
        }
        return draft.view(id);
    }

    void delete(long subject, String id) {
        jdbc.update("UPDATE activity_spending SET deleted = TRUE WHERE subject_id = ? AND id = ?", subject, id);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "수정할 지출 기록을 찾을 수 없습니다.");
    }

    private static String fingerprint(Draft draft) {
        String value = draft.date() + ":" + draft.amountWon() + ":" + draft.note();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private record Stored(String id, Draft draft, String fingerprint, boolean deleted) {
        Item view() {
            return draft.view(id);
        }
    }
}
