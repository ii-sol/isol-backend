package shinhan.mission;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.quartz.QuartzAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import shinhan.server_common.global.config.db.MissionDataSourceConfig;
import shinhan.server_common.global.config.db.NotificationMongoConfig;
import shinhan.server_common.notification.service.NotificationStore;

@SpringBootApplication(exclude = {DataSourceAutoConfiguration.class, HibernateJpaAutoConfiguration.class,
        JpaRepositoriesAutoConfiguration.class, MongoAutoConfiguration.class, MongoDataAutoConfiguration.class,
        MongoRepositoriesAutoConfiguration.class, RabbitAutoConfiguration.class, QuartzAutoConfiguration.class,
        SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
@Import({MissionDataSourceConfig.class, NotificationMongoConfig.class, NotificationStore.class})
@EnableScheduling
@EnableTransactionManagement(proxyTargetClass = true)
public class MissionApplication {
    public static void main(String[] args) {
        var app = new SpringApplication(MissionApplication.class);
        app.setAdditionalProfiles("mission-service");
        app.run(args);
    }

    @Bean
    DataSource missionMembershipDataSource(@Value("${USER_DB_URL}") String url,
                                          @Value("${USER_DB_USERNAME}") String username,
                                          @Value("${USER_DB_PASSWORD}") String password) {
        return new DriverManagerDataSource(url, username, password);
    }

    @Bean
    ThreadPoolTaskScheduler missionTaskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("mission-worker-");
        return scheduler;
    }
}
