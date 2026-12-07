package shinhan.server_common.domain.account.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@Configuration
class AccountSchemaConfiguration {
    @Bean
    @ConditionalOnProperty(name = "isol.account.initialize-schema", havingValue = "true")
    DataSourceInitializer accountTransferSchema(@Qualifier("externalDataSource") DataSource dataSource) {
        var initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(new ResourceDatabasePopulator(
                new ClassPathResource("db/account/V1__transfer_receipts.sql"),
                new ClassPathResource("db/account/V2__guardian_welcome_credit.sql")));
        return initializer;
    }
}
