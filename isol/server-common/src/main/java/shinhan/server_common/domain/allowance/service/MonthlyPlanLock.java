package shinhan.server_common.domain.allowance.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MonthlyPlanLock {
    private final JdbcTemplate jdbc;

    MonthlyPlanLock(@Qualifier("allowanceDataSource") DataSource source) {
        jdbc = new JdbcTemplate(source);
    }

    public void acquire(long parentId, long childId) {
        jdbc.update("""
                INSERT INTO allowance_monthly_plan_lock (parent_id, child_id) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE child_id = child_id
                """, parentId, childId);
    }
}
