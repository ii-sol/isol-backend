package shinhan.server_common.domain.allowance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments;
import shinhan.server_common.domain.allowance.entity.TemporalAllowance;
import shinhan.server_common.domain.allowance.repository.TemporalAllowanceRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;
import shinhan.server_common.notification.service.RequestNotice;
import shinhan.server_common.notification.service.RequestNotificationWriter;

@SpringJUnitConfig(TemporalAllowanceWorkflowTest.Database.class)
class TemporalAllowanceWorkflowTest {
    private static final long CHILD = 101;
    private static final long PARENT = 201;

    @Autowired TemporalAllowanceWorkflow workflow;
    @Autowired DataSource dataSource;
    @Autowired MonthlyPlanLock monthlyPlanLock;
    @Autowired JpaTransactionManager allowanceTransactionManager;
    @MockBean FamilyAccess families;
    @MockBean AccountPayments accounts;
    @MockBean RequestNotificationWriter notifications;

    @BeforeEach
    void authorizedFamily() {
        when(accounts.payoutReceipt(anyString(), anyLong())).thenReturn(Optional.empty());
    }

    @Test
    void concurrentRequestReusesTheCommittedIdentityAndRejectsDifferentTerms() {
        var one = CompletableFuture.supplyAsync(() -> workflow.requestOnce(CHILD, PARENT, "책", 1200, "same-key"));
        var two = CompletableFuture.supplyAsync(() -> workflow.requestOnce(CHILD, PARENT, "책", 1200, "same-key"));
        assertThat(one.join().id()).isEqualTo(two.join().id());
        verify(notifications, times(1)).afterCommit(argThat(notice -> notice.type() == RequestNotice.Type.ALLOWANCE_REQUEST
                && notice.childId() == CHILD && notice.guardianId() == PARENT
                && notice.targetId().equals(Integer.toString(one.join().id()))));
        assertThat(new JdbcTemplate(dataSource).queryForObject(
                "SELECT COUNT(*) FROM temporal_allowance WHERE content = '책'", Integer.class)).isEqualTo(1);
        assertThatThrownBy(() -> workflow.requestOnce(CHILD, PARENT, "다른 책", 1200, "same-key"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void usesOneLockRowPerFamilyAcrossConcurrentTransactions() {
        var transaction = new TransactionTemplate(allowanceTransactionManager);
        Runnable claim = () -> transaction.executeWithoutResult(status -> monthlyPlanLock.acquire(PARENT, CHILD));
        CompletableFuture.allOf(CompletableFuture.runAsync(claim), CompletableFuture.runAsync(claim)).join();
        assertThat(new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM allowance_monthly_plan_lock",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void recoveredApprovalUsesStoredReceiptAfterAnAmbiguousPayoutResponse() {
        int id = workflow.request(CHILD, PARENT, "간식", 2000).id();
        String payoutId = "allowance:temporal:" + id;
        var receipt = new AccountPayments.Receipt("receipt", "SUCCEEDED", "자녀", 2000, 500, "2026-12-07T00:01:00Z");
        when(accounts.payout(payoutId, PARENT, CHILD, 2000, 3)).thenAnswer(call -> {
            when(accounts.payoutReceipt(payoutId, PARENT)).thenReturn(Optional.of(receipt));
            throw new TransientDataAccessResourceException("response lost");
        });

        assertThatThrownBy(() -> workflow.decide(PARENT, id, true)).isInstanceOf(TransientDataAccessResourceException.class);
        assertThat(workflow.detail(CHILD, id).status()).isEqualTo(TemporalAllowanceWorkflow.PAYMENT_PENDING);
        assertThatThrownBy(() -> workflow.cancel(CHILD, id)).isInstanceOf(ResponseStatusException.class);
        assertThat(workflow.decide(PARENT, id, true).status()).isEqualTo(TemporalAllowanceWorkflow.PAID);
        verify(accounts, times(1)).payout(payoutId, PARENT, CHILD, 2000, 3);
    }

    @Test
    void preventsOtherGuardiansFromDecidingAndExposesInsufficientBalance() {
        int id = workflow.request(CHILD, PARENT, "준비물", 3000).id();
        assertThatThrownBy(() -> workflow.decide(301, id, true)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> workflow.detail(301, id)).isInstanceOf(ResponseStatusException.class);
        var key = "allowance:temporal:" + id;
        when(accounts.payout(key, PARENT, CHILD, 3000, 3)).thenThrow(new CustomException(ErrorCode.INSUFFICIENT_BALANCE));
        assertThatThrownBy(() -> workflow.decide(PARENT, id, true)).isInstanceOf(CustomException.class);
        assertThat(workflow.detail(CHILD, id).status()).isEqualTo(TemporalAllowanceWorkflow.PAYMENT_FAILED);
        assertThat(workflow.activity(PARENT, CHILD, 0, 50)).anyMatch(row -> row.id() == id);
        assertThat(workflow.activity(301, CHILD, 0, 50)).noneMatch(row -> row.id() == id);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = TemporalAllowanceRepository.class, transactionManagerRef = "allowanceTransactionManager")
    @Import({TemporalAllowanceWorkflow.class, AllowanceRequestKeys.class, MonthlyPlanLock.class})
    static class Database {
        @Bean
        DataSource allowanceDataSource() {
            var dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:allowance-workflow;MODE=MySQL;DB_CLOSE_DELAY=-1");
            new ResourceDatabasePopulator(new ClassPathResource("db/allowance/V1__request_idempotency.sql"),
                    new ClassPathResource("db/allowance/V2__monthly_plan_lock.sql")).execute(dataSource);
            return dataSource;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(TemporalAllowance.class.getPackageName());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }

        @Bean
        JpaTransactionManager allowanceTransactionManager(jakarta.persistence.EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }
    }
}
