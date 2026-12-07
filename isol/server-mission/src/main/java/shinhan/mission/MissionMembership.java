package shinhan.mission;

import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Component
class MissionMembership {
    private final JdbcTemplate users;
    private final TransactionTemplate transaction;

    MissionMembership(@Qualifier("missionMembershipDataSource") DataSource dataSource) {
        users = new JdbcTemplate(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    void requireChild(long childId) {
        if (users.query("SELECT serial_num FROM child WHERE serial_num = ?", (row, index) -> row.getLong(1), childId).isEmpty()) {
            throw denied();
        }
    }

    String requireLinkedChild(long guardianId, long childId) {
        return users.query("""
                SELECT c.name FROM family f JOIN child c ON c.serial_num = f.child_sn
                JOIN parents p ON p.serial_num = f.parents_sn
                WHERE f.parents_sn = ? AND f.child_sn = ?
                """, (row, index) -> row.getString(1), guardianId, childId).stream().findFirst()
                .orElseThrow(MissionMembership::denied);
    }

    List<Long> linkedChildren(long guardianId) {
        return users.query("""
                SELECT f.child_sn FROM family f JOIN child c ON c.serial_num = f.child_sn
                JOIN parents p ON p.serial_num = f.parents_sn WHERE f.parents_sn = ?
                """, (row, index) -> row.getLong(1), guardianId);
    }

    void awardScore(int missionId, long childId) {
        transaction.executeWithoutResult(ignored ->
                users.update("CALL apply_mission_score_grant(?, ?)", missionId, childId));
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "현재 가족 관계로 요청에 접근할 수 없습니다.");
    }
}
