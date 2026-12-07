package shinhan.server_common.domain.account.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@Configuration(proxyBeanMethods = false)
@Profile("account-writer")
@ConditionalOnProperty(name = "isol.account.writer.enabled", havingValue = "true")
@Import({AccountTransferLedger.class, AccountSchemaConfiguration.class, AccountWriterController.class})
public class AccountWriterConfiguration {
    @Bean
    DataSource externalDataSource(@Value("${isol.account.writer.db.url}") String url,
            @Value("${isol.account.writer.db.username:}") String username,
            @Value("${isol.account.writer.db.password:}") String password) {
        return new DriverManagerDataSource(url, username, password);
    }
}
