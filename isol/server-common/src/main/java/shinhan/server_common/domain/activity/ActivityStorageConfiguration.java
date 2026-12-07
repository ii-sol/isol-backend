package shinhan.server_common.domain.activity;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "isol.activity.db.url")
class ActivityStorageConfiguration {
    @Bean
    ActivityStorage activityStorage(@Value("${isol.activity.db.url}") String url,
            @Value("${isol.activity.db.username:}") String username, @Value("${isol.activity.db.password:}") String password,
            @Value("${isol.activity.initialize-schema:false}") boolean initialize) {
        var source = new DriverManagerDataSource(url, username, password);
        if (initialize) {
            new ResourceDatabasePopulator(new ClassPathResource("db/activity/V1__spending_records.sql"),
                    new ClassPathResource("db/activity/V2__savings_goals.sql")).execute(source);
        }
        return new ActivityStorage(source);
    }

    @Bean
    SpendingRecords spendingRecords(ActivityStorage storage) {
        return new SpendingRecords(storage.source());
    }

    @Bean
    SavingsGoalRecords savingsGoalRecords(ActivityStorage storage) {
        return new SavingsGoalRecords(storage.source());
    }

    record ActivityStorage(DataSource source) {}
}
