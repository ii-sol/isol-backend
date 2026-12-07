package shinhan.server_common.domain.loan.service;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "isol.loan.servicing.initialize-schema", havingValue = "true")
class LoanServicingSchema {
    @Bean
    DataSourceInitializer loanServicingInitializer(@Qualifier("loanDataSource") DataSource dataSource) {
        var initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(new ResourceDatabasePopulator(
                new ClassPathResource("db/loan/V1__loan_servicing.sql")));
        return initializer;
    }
}
