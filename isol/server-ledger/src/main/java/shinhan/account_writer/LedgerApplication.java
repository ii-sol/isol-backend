package shinhan.account_writer;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoDataAutoConfiguration;
import org.springframework.boot.autoconfigure.data.mongo.MongoRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.quartz.QuartzAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.context.annotation.Import;
import shinhan.server_common.domain.account.service.AccountWriterConfiguration;

@SpringBootApplication(exclude = {HibernateJpaAutoConfiguration.class, JpaRepositoriesAutoConfiguration.class, MongoAutoConfiguration.class,
        MongoDataAutoConfiguration.class, MongoRepositoriesAutoConfiguration.class, RabbitAutoConfiguration.class,
        QuartzAutoConfiguration.class, SecurityAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class})
@Import(AccountWriterConfiguration.class)
public class LedgerApplication {
    public static void main(String[] args) {
        var app = new SpringApplication(LedgerApplication.class);
        app.setAdditionalProfiles("account-writer");
        app.setDefaultProperties(Map.of("server.address", "127.0.0.1", "server.port", "8083",
                "isol.account.writer.enabled", "true"));
        app.run(args);
    }
}
