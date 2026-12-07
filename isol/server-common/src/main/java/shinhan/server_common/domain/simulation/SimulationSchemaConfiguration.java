package shinhan.server_common.domain.simulation;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.DataSourceInitializer;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "isol.simulation.initialize-schema", havingValue = "true")
class SimulationSchemaConfiguration {
    @Bean
    DataSourceInitializer simulationSchema(@Qualifier("investDataSource") DataSource dataSource) {
        var initializer = new DataSourceInitializer();
        initializer.setDataSource(dataSource);
        initializer.setDatabasePopulator(new ResourceDatabasePopulator(
                new ClassPathResource("db/simulation/V1__paper_investment.sql"),
                new ClassPathResource("db/simulation/V2__order_price_condition.sql")));
        return initializer;
    }
}
