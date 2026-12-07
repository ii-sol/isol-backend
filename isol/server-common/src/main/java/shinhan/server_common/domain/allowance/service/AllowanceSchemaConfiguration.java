package shinhan.server_common.domain.allowance.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "isol.allowance.initialize-schema", havingValue = "true")
class AllowanceSchemaConfiguration {
    @Bean
    DataSourceInitializer allowanceSchema(@Qualifier("allowanceDataSource") DataSource dataSource) {
        var initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(new ResourceDatabasePopulator(
                new ClassPathResource("db/allowance/V1__request_idempotency.sql"),
                new ClassPathResource("db/allowance/V2__monthly_plan_lock.sql"),
                new ClassPathResource("db/allowance/V3__monthly_occurrences.sql")));
        return initializer;
    }
}
