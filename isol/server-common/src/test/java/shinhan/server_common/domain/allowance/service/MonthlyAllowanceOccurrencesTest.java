package shinhan.server_common.domain.allowance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments;
import shinhan.server_common.domain.allowance.repository.MonthlyAllowanceRepository;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Occurrence;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Status;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;
import shinhan.server_common.global.utils.scheduler.SchedulerUtils;

class MonthlyAllowanceOccurrencesTest {
    private static final String CUTOVER = "2026-01-01T00:00:00";
    private static final Instant DUE_TIME = Instant.parse("2026-02-28T04:00:00Z");
    private static final Instant DAY_AFTER = Instant.parse("2026-03-01T00:05:00Z");
    private static final LocalDate DUE_DATE = LocalDate.parse("2026-02-28");
    private static final String PAYOUT_KEY = "allowance:monthly:42:2026-02-28";
    private static final long PARENT = 12L;
    private static final long CHILD = 11L;
    private static final int PLAN = 42;
    private static final int AMOUNT = 300;

    private static AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private MonthlyOccurrenceStore store;
    private Ledger ledger;
    private FamilyAccess access;

    @BeforeAll
    static void open() {
        context = new AnnotationConfigApplicationContext(RepositoryFixture.class);
    }

    @AfterAll
    static void close() {
        context.close();
    }

    @BeforeEach
    void setup() {
        var source = context.getBean(DataSource.class);
        jdbc = new JdbcTemplate(source);
        jdbc.update("DELETE FROM allowance_monthly_occurrence");
        jdbc.update("DELETE FROM monthly_allowance");
        jdbc.update("""
                INSERT INTO monthly_allowance (id, parents_sn, child_sn, price, create_date, due_date, status)
                VALUES (42, 12, 11, 300, '2026-01-31 09:00:00', '2026-02-28 09:00:00', 3)
                """);
        store = new MonthlyOccurrenceStore(source);
        ledger = new Ledger();
        access = mock(FamilyAccess.class);
    }

    @Test
    void persistsOneOccurrenceAcrossWorkersAndShowsProcessingBeforeLedgerFinishes() throws Exception {
        var first = service(DUE_TIME);
        var second = service(DUE_TIME);
        var pool = Executors.newFixedThreadPool(2);
        ledger.entered = new CountDownLatch(1);
        ledger.release = new CountDownLatch(1);
        try {
            assertThat(first.work()).containsExactly(PLAN);
            var original = pool.submit(() -> first.run(PLAN));
            assertThat(ledger.entered.await(5, TimeUnit.SECONDS)).isTrue();
            var competing = pool.submit(() -> second.run(PLAN));
            assertThat(status()).isEqualTo(Status.PROCESSING);
            ledger.release.countDown();
            original.get(5, TimeUnit.SECONDS);
            competing.get(5, TimeUnit.SECONDS);
        } finally {
            ledger.release.countDown();
            pool.shutdownNow();
        }
        assertThat(ledger.calls.get()).isOne();
        assertThat(ledger.confirmed).containsOnlyKeys(PAYOUT_KEY);
        assertThat(store.plan(PLAN)).hasSize(1);
        assertThat(status()).isEqualTo(Status.PAID);
        assertThat(planStatus()).isEqualTo(4);
        assertThat(first.work()).isEmpty();
    }

    @Test
    void exposesExistingReceiptWithoutWritingAndReconcilesAfterRestart() {
        var beforeLunch = service(DUE_TIME.minusSeconds(1));
        beforeLunch.run(PLAN);
        assertThat(status()).isEqualTo(Status.SCHEDULED);
        assertThat(ledger.calls.get()).isZero();
        assertThat(store.plan(PLAN).get(0).dueDate()).isEqualTo(DUE_DATE);

        var receipt = receipt(250);
        ledger.confirmed.put(PAYOUT_KEY, receipt);
        var restarted = service(DAY_AFTER);
        assertThat(restarted.detail(PARENT, PLAN).occurrences())
                .extracting(Occurrence::status, Occurrence::amountWon, Occurrence::receiptId)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(Status.PAID, 250, receipt.id()));
        assertThat(restarted.between(CHILD, CHILD, DUE_DATE, DUE_DATE.plusDays(1))).isEmpty();
        assertThat(status()).isEqualTo(Status.SCHEDULED);

        restarted.run(PLAN);
        assertThat(status()).isEqualTo(Status.PAID);
        assertThat(store.plan(PLAN).get(0).amount()).isEqualTo(250);
        assertThat(planStatus()).isEqualTo(4);
        assertThat(ledger.calls.get()).isZero();
    }

    @Test
    void recoversCrashAfterPostingWithoutSendingPastDuePayment() {
        ledger.failAfterCommit = true;
        assertThatThrownBy(() -> service(DUE_TIME).run(PLAN))
                .isInstanceOf(TransientDataAccessResourceException.class);
        assertThat(status()).isEqualTo(Status.PROCESSING);
        assertThat(ledger.calls.get()).isOne();

        service(DAY_AFTER).run(PLAN);
        assertThat(status()).isEqualTo(Status.PAID);
        assertThat(planStatus()).isEqualTo(4);
        assertThat(ledger.calls.get()).isOne();
    }

    @Test
    void retriesInsufficientBalanceDuringSameDayThenSettles() {
        ledger.insufficient = true;
        service(DUE_TIME).run(PLAN);
        assertThat(status()).isEqualTo(Status.RETRYABLE);
        assertThat(ledger.calls.get()).isOne();

        ledger.insufficient = false;
        service(DUE_TIME.plusSeconds(300)).run(PLAN);
        assertThat(status()).isEqualTo(Status.PAID);
        assertThat(ledger.calls.get()).isEqualTo(2);
        assertThat(ledger.confirmed).containsOnlyKeys(PAYOUT_KEY);
    }

    @Test
    void marksAttemptedPastDateFailedAndNeverAttemptsItAgain() {
        ledger.insufficient = true;
        service(DUE_TIME).run(PLAN);
        ledger.insufficient = false;
        var restarted = service(DAY_AFTER);
        assertThat(restarted.detail(CHILD, PLAN).occurrences()).extracting(Occurrence::status)
                .containsExactly(Status.FAILED);
        assertThat(status()).isEqualTo(Status.RETRYABLE);

        restarted.run(PLAN);
        restarted.run(PLAN);
        assertThat(status()).isEqualTo(Status.FAILED);
        assertThat(ledger.calls.get()).isOne();
        assertThat(ledger.confirmed).isEmpty();
    }

    @Test
    void recordsAnUnattemptedPastDayAsMissedAndLeavesPreCutoverPlansUntouched() {
        var disabled = service(DUE_TIME, "");
        assertThat(disabled.work()).isEmpty();
        disabled.run(PLAN);
        assertThat(store.plan(PLAN)).isEmpty();

        var excluded = service(DUE_TIME, "2026-02-01T00:00:00");
        assertThat(excluded.work()).isEmpty();
        excluded.run(PLAN);
        assertThat(store.plan(PLAN)).isEmpty();

        var overdue = service(DAY_AFTER);
        overdue.run(PLAN);
        assertThat(status()).isEqualTo(Status.MISSED);
        assertThat(overdue.between(CHILD, CHILD, DUE_DATE, DUE_DATE.plusDays(1)))
                .extracting(Occurrence::status).containsExactly(Status.MISSED);
        assertThat(overdue.list(CHILD, null, 0, 20)).extracting(MonthlyAllowanceOccurrences.Plan::status)
                .containsExactly("COMPLETED");
        assertThat(ledger.calls.get()).isZero();
    }

    @Test
    void scopesPlanDiscoveryAndDetailsToStoredActors() {
        var service = service(DUE_TIME.plusSeconds(1));
        assertThat(service.list(CHILD, null, 0, 20)).extracting(MonthlyAllowanceOccurrences.Plan::planId)
                .containsExactly(PLAN);
        assertThat(service.list(PARENT, CHILD, 0, 20)).hasSize(1);
        assertThat(service.list(PARENT + 1, CHILD, 0, 20)).isEmpty();
        assertThatThrownBy(() -> service.detail(PARENT + 1, PLAN))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    private MonthlyAllowanceOccurrences service(Instant now) {
        return service(now, CUTOVER);
    }

    private MonthlyAllowanceOccurrences service(Instant now, String cutoff) {
        return new MonthlyAllowanceOccurrences(context.getBean(MonthlyAllowanceRepository.class), store, access,
                ledger, new SchedulerUtils(cutoff, Clock.fixed(now, ZoneOffset.UTC)),
                context.getBean(PlatformTransactionManager.class));
    }

    private Status status() {
        return store.plan(PLAN).get(0).status();
    }

    private int planStatus() {
        return jdbc.queryForObject("SELECT status FROM monthly_allowance WHERE id = ?", Integer.class, PLAN);
    }

    private static AccountPayments.Receipt receipt(int amount) {
        return new AccountPayments.Receipt("existing-receipt", "SUCCEEDED", "아이", amount, 2700, DUE_TIME.toString());
    }

    private static class Ledger implements AccountPayments {
        final ConcurrentHashMap<String, Receipt> confirmed = new ConcurrentHashMap<>();
        final AtomicInteger calls = new AtomicInteger();
        boolean insufficient;
        boolean failAfterCommit;
        CountDownLatch entered;
        CountDownLatch release;

        @Override
        public Receipt payout(String key, long parentId, long childId, int amountWon, int code) {
            throw new AssertionError("Monthly payments require a date window");
        }

        @Override
        public Receipt payoutOn(String key, long parentId, long childId, int amountWon, LocalDate date) {
            assertThat(date).isEqualTo(DUE_DATE);
            assertThat(amountWon).isEqualTo(AMOUNT);
            calls.incrementAndGet();
            if (entered != null) entered.countDown();
            if (release != null) {
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Ledger gate timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(error);
                }
            }
            if (insufficient) throw new CustomException(ErrorCode.INSUFFICIENT_BALANCE);
            var receipt = confirmed.computeIfAbsent(key, id -> receipt(amountWon));
            if (failAfterCommit) throw new TransientDataAccessResourceException("The payment response was lost");
            return receipt;
        }

        @Override
        public Optional<Receipt> payoutReceipt(String key, long parentId) {
            return Optional.ofNullable(confirmed.get(key));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableJpaRepositories(basePackageClasses = MonthlyAllowanceRepository.class)
    @EnableTransactionManagement
    static class RepositoryFixture {
        @Bean
        DataSource dataSource() {
            var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                    + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
            var jdbc = new JdbcTemplate(source);
            jdbc.execute("""
                    CREATE TABLE monthly_allowance (
                        id INT PRIMARY KEY, parents_sn BIGINT, child_sn BIGINT, price INT,
                        create_date TIMESTAMP, due_date TIMESTAMP, status INT
                    )
                    """);
            new ResourceDatabasePopulator(new ClassPathResource("db/allowance/V3__monthly_occurrences.sql"))
                    .execute(source);
            return source;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPackagesToScan("shinhan.server_common.domain.allowance.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return factory;
        }

        @Bean
        PlatformTransactionManager transactionManager(jakarta.persistence.EntityManagerFactory entityManagerFactory) {
            return new JpaTransactionManager(entityManagerFactory);
        }
    }
}
