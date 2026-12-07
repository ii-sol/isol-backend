package shinhan.server_common.domain.allowance.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.IntSupplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
class AllowanceRequestKeys {
    private final JdbcTemplate jdbc;

    AllowanceRequestKeys(@Qualifier("allowanceDataSource") DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
    }

    int once(long childId, String key, String contents, IntSupplier save) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "올바른 Idempotency-Key가 필요합니다.");
        }
        String keyHash = hash(key);
        String fingerprint = hash(contents);
        try {
            jdbc.update("INSERT INTO allowance_request_key (child_id, request_key, fingerprint) VALUES (?, ?, ?)",
                    childId, keyHash, fingerprint);
        } catch (DuplicateKeyException alreadyClaimed) {
            return jdbc.queryForObject("""
                    SELECT fingerprint, request_id FROM allowance_request_key
                    WHERE child_id = ? AND request_key = ? FOR UPDATE
                    """, (row, index) -> {
                        if (!fingerprint.equals(row.getString("fingerprint"))) {
                            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 요청 키는 다른 용돈 신청에 사용되었습니다.");
                        }
                        return row.getObject("request_id", Integer.class);
                    }, childId, keyHash);
        }
        int id = save.getAsInt();
        jdbc.update("UPDATE allowance_request_key SET request_id = ? WHERE child_id = ? AND request_key = ?",
                id, childId, keyHash);
        return id;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }
}
