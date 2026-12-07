package shinhan.server_common.domain.loan.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.LoanAccountPayments;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.domain.loan.entity.Loan;
import shinhan.server_common.domain.loan.repository.LoanRepository;
import shinhan.server_common.domain.loan.service.LoanCalendarActivity.Event;
import shinhan.server_common.domain.loan.service.LoanCalendarActivity.Kind;
import shinhan.server_common.domain.loan.service.LoanServicingView.InstallmentStatus;
import shinhan.server_common.domain.loan.service.LoanServicingView.RepaymentStatus;
import shinhan.server_common.domain.loan.service.LoanServicingView.Status;
import shinhan.server_common.domain.user.entity.Child;
import shinhan.server_common.domain.user.entity.ChildManage;
import shinhan.server_common.domain.user.repository.ChildManageRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;

@SpringJUnitConfig(LoanServicingWorkflowTest.Database.class)
class LoanServicingWorkflowTest {
    private static final long CHILD = 101;
    private static final long PARENT = 201;
    private static final Instant FUNDED_AT = Instant.parse("2026-01-30T15:00:00Z");
    private static final Instant PAID_AT = Instant.parse("2026-03-04T15:00:00Z");

    @Autowired LoanRepository legacy;
    @Autowired LoanServicingWorkflow workflow;
    @Autowired LoanServicingStore store;
    @Autowired FakeAccounts accounts;
    @Autowired FamilyAccess families;
    @Autowired ChildManageRepository policies;
    @Autowired LoanCalendarActivity calendar;
    @Autowired JpaTransactionManager loanTransactionManager;

    @BeforeEach
    void accountAttempts() {
        reset(families, policies);
        accounts.attempts.set(0);
        accounts.reads.set(0);
        accounts.loseAfterCommit = null;
        accounts.maximumRepayment = Integer.MAX_VALUE;
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(families).requireLinkedParent(900L, CHILD);
        var child = Child.builder().serialNum(CHILD).build();
        when(families.requireChild(CHILD)).thenReturn(child);
        when(policies.findByChild(child)).thenReturn(Optional.of(ChildManage.builder().loanLimit(100).build()));
    }

    @Test
    void legacyApprovalDoesNotBecomeEligibleAfterEnablingFeature() {
        int id = approve(application(1000, 1, 0), false);
        assertThat(workflow.detail(PARENT, id).status()).isEqualTo(Status.LEGACY);
        assertThat(workflow.detail(PARENT, id).canFund()).isFalse();
        assertThatThrownBy(() -> workflow.fund(PARENT, id)).isInstanceOf(ResponseStatusException.class);
        assertThat(accounts.attempts.get()).isZero();
    }

    @Test
    void invalidTermsRollBackLegacyApprovalWithTheSnapshot() {
        int id = application(1000, 1, -1);
        assertThatThrownBy(() -> approve(id, true)).isInstanceOf(ResponseStatusException.class);
        assertThat(legacy.findLoanById(id).getStatus()).isEqualTo(1);
        assertThat(store.find(id, false)).isEmpty();
        assertThat(accounts.attempts.get()).isZero();
    }

    @Test
    void approvalHonorsTheConfiguredWonLimitAndRollsBack() {
        int id = application(1_000_001, 1, 1);
        assertThatThrownBy(() -> approve(id, true)).isInstanceOf(ResponseStatusException.class);
        assertThat(legacy.findLoanById(id).getStatus()).isEqualTo(1);
        assertThat(store.find(id, false)).isEmpty();
    }

    @Test
    void onlyDesignatedParentFundsAndLateResponseRecoversWithOriginalDates() {
        int id = approve(application(20_000, 2, 12), true);
        assertThat(workflow.detail(PARENT, id).canFund()).isTrue();
        assertThat(workflow.detail(CHILD, id).canFund()).isFalse();
        assertThatThrownBy(() -> workflow.detail(900L, id)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> workflow.fund(202L, id)).isInstanceOf(ResponseStatusException.class);
        accounts.loseAfterCommit = LoanAccountPayments.Direction.FUNDS;
        assertThatThrownBy(() -> workflow.fund(PARENT, id)).isInstanceOf(ResponseStatusException.class);
        int receiptsRead = accounts.reads.get();
        assertThat(workflow.detail(CHILD, id).status()).isEqualTo(Status.FUNDING);
        assertThat(workflow.detail(CHILD, id).installments()).isEmpty();
        assertThat(accounts.reads.get()).isEqualTo(receiptsRead);

        var funded = workflow.fund(PARENT, id);
        assertThat(funded.status()).isEqualTo(Status.ACTIVE);
        assertThat(funded.fundedAt()).isEqualTo(FUNDED_AT.toString());
        assertThat(funded.installments()).extracting(LoanServicingView.Installment::dueDate)
                .containsExactly("2026-02-28", "2026-03-31");
        assertThat(funded.installments()).extracting(LoanServicingView.Installment::principalWon)
                .containsExactly(9950, 10050);
        assertThat(funded.installments()).extracting(LoanServicingView.Installment::interestWon)
                .containsExactly(200, 101);
        assertThat(funded.installments()).extracting(LoanServicingView.Installment::status)
                .containsExactly(InstallmentStatus.OVERDUE, InstallmentStatus.UPCOMING);
        assertThat(workflow.fund(PARENT, id)).isEqualTo(funded);
        assertThat(accounts.attempts.get()).isEqualTo(1);
    }

    @Test
    void partialRepaymentCreatesOneReceiptAndReducesScheduledRemainingAmount() {
        int id = approve(application(20_000, 2, 12), true);
        workflow.fund(PARENT, id);
        assertThatThrownBy(() -> workflow.repay(PARENT, id, 1, 400, "not-child")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> workflow.repay(CHILD, id, 2, 300, "wrong-month")).isInstanceOf(ResponseStatusException.class);
        accounts.loseAfterCommit = LoanAccountPayments.Direction.REPAYMENT;
        assertThatThrownBy(() -> workflow.repay(CHILD, id, 1, 300, "once")).isInstanceOf(ResponseStatusException.class);

        var waiting = workflow.detail(CHILD, id);
        assertThat(waiting.canRepay()).isFalse();
        assertThat(waiting.remainingPrincipalWon()).isEqualTo(20_000);
        String repaymentId = waiting.repayments().get(0).id();
        assertThat(workflow.repayment(CHILD, id, repaymentId).status()).isEqualTo(RepaymentStatus.PENDING);
        assertThatThrownBy(() -> workflow.repay(CHILD, id, 1, 301, "once")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> workflow.repay(CHILD, id, 1, 300, "other")).isInstanceOf(ResponseStatusException.class);

        var confirmed = workflow.retryRepayment(CHILD, id, repaymentId);
        assertThat(confirmed.status()).isEqualTo(RepaymentStatus.CONFIRMED);
        assertThat(confirmed.interestWon()).isEqualTo(200);
        assertThat(confirmed.principalWon()).isEqualTo(100);
        assertThat(confirmed.occurredAt()).isEqualTo(PAID_AT.toString());
        assertThat(workflow.repay(CHILD, id, 1, 300, "once")).isEqualTo(confirmed);
        assertThat(workflow.detail(CHILD, id).remainingPrincipalWon()).isEqualTo(19_900);
        assertThat(accounts.attempts.get()).isEqualTo(2);

        assertThat(calendar.available()).isTrue();
        var events = calendar.between(CHILD, LocalDate.parse("2026-01-31"), LocalDate.parse("2026-04-01"))
                .stream().filter(event -> event.loanId() == id).toList();
        assertThat(events).extracting(Event::kind).containsExactly(Kind.DISBURSEMENT, Kind.INSTALLMENT, Kind.REPAYMENT, Kind.INSTALLMENT);
        assertThat(events).extracting(Event::date).containsExactly(LocalDate.parse("2026-01-31"), LocalDate.parse("2026-02-28"),
                LocalDate.parse("2026-03-05"), LocalDate.parse("2026-03-31"));
        assertThat(events).extracting(Event::amountWon).containsExactly(20_000, 9850, 300, 10_151);
        assertThat(calendar.between(888L, LocalDate.parse("2026-01-31"), LocalDate.parse("2026-04-01"))).isEmpty();
    }

    @Test
    void concurrentFundAndRepayReplaysDoNotApplyTheSameAccountingMovementTwice() {
        int id = approve(application(1001, 2, 0), true);
        int alreadyCompleted = workflow.completedCount(CHILD);
        var firstFund = CompletableFuture.supplyAsync(() -> workflow.fund(PARENT, id));
        var secondFund = CompletableFuture.supplyAsync(() -> workflow.fund(PARENT, id));
        assertThat(firstFund.join().installments()).isEqualTo(secondFund.join().installments());
        assertThat(firstFund.join().installments()).extracting(LoanServicingView.Installment::amountWon).containsExactly(501, 500);

        var first = CompletableFuture.supplyAsync(() -> workflow.repay(CHILD, id, 1, 501, "once"));
        var second = CompletableFuture.supplyAsync(() -> workflow.repay(CHILD, id, 1, 501, "once"));
        assertThat(first.join()).isEqualTo(second.join());
        var last = workflow.repay(CHILD, id, 2, 500, "last");
        var paid = workflow.detail(CHILD, id);
        assertThat(paid.status()).isEqualTo(Status.REPAID);
        assertThat(paid.remainingPrincipalWon()).isZero();
        assertThat(paid.installments()).allMatch(item -> item.status() == InstallmentStatus.PAID);
        assertThat(workflow.repay(CHILD, id, 2, 500, "last")).isEqualTo(last);
        assertThat(paid.repayments()).hasSize(2);
        assertThat(workflow.completedCount(CHILD)).isEqualTo(alreadyCompleted + 1);
    }

    @Test
    void childCanViewAndRepayAConfirmedLoanAfterUnlinkingTheOriginalParent() {
        int id = approve(application(500, 1, 0), true);
        workflow.fund(PARENT, id);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(families).requireLinkedParent(PARENT, CHILD);

        assertThatThrownBy(() -> workflow.detail(PARENT, id)).isInstanceOf(ResponseStatusException.class);
        assertThat(workflow.detail(CHILD, id).canRepay()).isTrue();
        assertThat(workflow.repay(CHILD, id, 1, 500, "unlinked").status()).isEqualTo(RepaymentStatus.CONFIRMED);
        assertThat(workflow.detail(CHILD, id).status()).isEqualTo(Status.REPAID);
    }

    @Test
    void declinedReceiptReplaysAndAllowsASmallerRepayment() {
        int id = approve(application(500, 1, 0), true);
        workflow.fund(PARENT, id);
        accounts.maximumRepayment = 100;
        var declined = workflow.repay(CHILD, id, 1, 500, "too-much");
        assertThat(declined.status()).isEqualTo(RepaymentStatus.DECLINED);
        assertThat(declined.principalWon()).isZero();
        assertThat(declined.interestWon()).isZero();
        assertThat(workflow.repay(CHILD, id, 1, 500, "too-much")).isEqualTo(declined);
        assertThat(workflow.detail(CHILD, id).remainingPrincipalWon()).isEqualTo(500);
        assertThat(workflow.detail(CHILD, id).canRepay()).isTrue();
        assertThat(workflow.repay(CHILD, id, 1, 100, "smaller").status()).isEqualTo(RepaymentStatus.CONFIRMED);
        assertThat(workflow.detail(CHILD, id).remainingPrincipalWon()).isEqualTo(400);
        assertThat(calendar.between(CHILD, LocalDate.parse("2026-03-05"), LocalDate.parse("2026-03-06"))
                .stream().filter(event -> event.loanId() == id).map(Event::amountWon)).containsExactly(100);
    }

    private int application(int amount, int months, double annualRate) {
        var dto = new LoanDto();
        dto.setChildId(CHILD);
        dto.setParentId(PARENT);
        dto.setAmount(amount);
        dto.setPeriod(months);
        dto.setInterestRate(annualRate);
        return legacy.save(new Loan(dto)).getId();
    }

    private int approve(int id, boolean capture) {
        new TransactionTemplate(loanTransactionManager).executeWithoutResult(transaction -> {
            var target = legacy.findDecisionTarget(id).orElseThrow();
            assertThat(legacy.decidePendingLoan(id, PARENT, 3)).isEqualTo(1);
            if (capture) workflow.captureApproval(target);
        });
        return id;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = LoanRepository.class, transactionManagerRef = "loanTransactionManager")
    @Import({LoanServicingStore.class, LoanCalendarActivity.class})
    static class Database {
        @Bean
        DataSource loanDataSource() {
            var dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:loan-servicing;MODE=MySQL;DB_CLOSE_DELAY=-1");
            new ResourceDatabasePopulator(new ClassPathResource("db/loan/V1__loan_servicing.sql")).execute(dataSource);
            return dataSource;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setDataSource(dataSource);
            factory.setPackagesToScan(Loan.class.getPackageName());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }

        @Bean
        JpaTransactionManager loanTransactionManager(jakarta.persistence.EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean
        FakeAccounts accounts() { return new FakeAccounts(); }

        @Bean
        FamilyAccess families() { return mock(FamilyAccess.class); }

        @Bean
        ChildManageRepository policies() { return mock(ChildManageRepository.class); }

        @Bean
        LoanServicingWorkflow workflow(LoanRepository repository, LoanServicingStore store, FamilyAccess family,
                                       FakeAccounts accounts, ChildManageRepository policies, JpaTransactionManager transactionManager) {
            return new LoanServicingWorkflow(repository, store, family, accounts, policies, transactionManager, true,
                    Clock.fixed(PAID_AT, ZoneOffset.UTC));
        }
    }

    static class FakeAccounts implements LoanAccountPayments {
        private final ConcurrentHashMap<String, Receipt> committed = new ConcurrentHashMap<>();
        private final AtomicInteger attempts = new AtomicInteger();
        private final AtomicInteger reads = new AtomicInteger();
        private volatile Direction loseAfterCommit;
        private volatile int maximumRepayment = Integer.MAX_VALUE;

        @Override
        public Receipt transfer(String operationId, long parentId, long childId, int amountWon, Direction direction) {
            attempts.incrementAndGet();
            Receipt receipt = committed.computeIfAbsent(operationId, key -> new Receipt(key, amountWon,
                    direction == Direction.FUNDS ? FUNDED_AT : PAID_AT,
                    direction == Direction.FUNDS || amountWon <= maximumRepayment));
            if (loseAfterCommit == direction) {
                loseAfterCommit = null;
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
            }
            return receipt;
        }

        @Override
        public Optional<Receipt> receipt(String operationId, long parentId, Direction direction) {
            reads.incrementAndGet();
            return Optional.ofNullable(committed.get(operationId));
        }
    }
}
