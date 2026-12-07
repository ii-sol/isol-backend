package shinhan.mission;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.apache.coyote.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.mission.dto.MissionAnswerSaveRequest;
import shinhan.server_common.domain.mission.dto.MissionSaveRequest;
import shinhan.server_common.domain.mission.entity.Mission;
import shinhan.server_common.domain.mission.repository.MissionRepository;
import shinhan.server_common.domain.mission.service.MissionOperations.Actor;
import shinhan.server_common.notification.service.NotificationStore;
import shinhan.server_common.notification.service.RequestNotice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(MissionWorkflowTest.TestConfig.class)
class MissionWorkflowTest {
    private static final long CHILD = 120;
    private static final long GUARDIAN = 230;
    private static final Actor CHILD_ACTOR = Actor.child(CHILD);
    private static final Actor GUARDIAN_ACTOR = Actor.guardian(GUARDIAN);

    @Autowired private MissionWorkflow workflow;
    @Autowired private MissionOutbox outbox;
    @Autowired private MissionRepository missions;
    @Autowired private MissionMembership members;
    @Autowired @Qualifier("missionTransactionManager") private PlatformTransactionManager transaction;
    @Autowired @Qualifier("missionDataSource") private DataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void seedMembership() {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.update("DELETE FROM mission_outbox");
        jdbc.update("DELETE FROM mission_reward");
        jdbc.update("DELETE FROM mission");
        when(members.requireLinkedChild(GUARDIAN, CHILD)).thenReturn("테스트 자녀");
        when(members.linkedChildren(GUARDIAN)).thenReturn(List.of(CHILD));
    }

    @Test
    void aRolledBackMissionDoesNotLeakAnOutboxEvent() {
        new TransactionTemplate(transaction).executeWithoutResult(context -> {
            int id = workflow.create(CHILD_ACTOR, request(3000)).getId();
            assertThat(workflow.detail(GUARDIAN_ACTOR, id).getStatus()).isEqualTo(1);
            assertThat(outbox.dueNotices(RequestNotice.now().plusSeconds(1), 20)).hasSize(1);
            context.setRollbackOnly();
        });

        assertThat(missions.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mission_outbox", Integer.class)).isZero();
    }

    @Test
    void aDeferredNoticeCanBePublishedAfterTheConsumerReturns() {
        int id = workflow.create(CHILD_ACTOR, request(3000)).getId();
        var event = outbox.dueNotices(RequestNotice.now().plusSeconds(1), 1).get(0);
        var notifications = mock(NotificationStore.class);
        doThrow(new IllegalStateException("consumer unavailable")).doNothing()
                .when(notifications).deliverMissionEvent(event.sequence(), event.request(), event.childName());

        var firstWorker = new MissionWorkers(outbox, missions, members, workflow, mock(MissionRewardClient.class), notifications);
        firstWorker.deliverNotices();
        assertThat(jdbc.queryForObject(
                "SELECT attempts FROM mission_outbox WHERE mission_id = ? AND delivered_at IS NULL", Integer.class, id)).isOne();

        jdbc.update("UPDATE mission_outbox SET next_attempt_at = ? WHERE mission_id = ?", RequestNotice.now().minusSeconds(2), id);
        var restartedWorker = new MissionWorkers(outbox, missions, members, workflow, mock(MissionRewardClient.class), notifications);
        restartedWorker.deliverNotices();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mission_outbox WHERE mission_id = ? AND delivered_at IS NOT NULL",
                Integer.class, id)).isOne();
        assertThat(outbox.dueNotices(RequestNotice.now().plusHours(1), 20)).isEmpty();
    }

    @Test
    void onlyLinkedActorsCanApproveAndAPaidRewardSurvivesReplay() throws BadRequestException {
        int id = workflow.create(GUARDIAN_ACTOR, request(3000)).getId();
        assertThat(workflow.answer(CHILD_ACTOR, answer(id, true)).getStatus()).isEqualTo(3);
        var review = workflow.answer(CHILD_ACTOR, answer(id, true));
        assertThat(review.getStatus()).isEqualTo(6);
        assertThat(review.getAutomaticReward()).isTrue();
        assertThatThrownBy(() -> workflow.answer(Actor.guardian(412), answer(id, true)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(404));

        var approved = workflow.answer(GUARDIAN_ACTOR, answer(id, true));
        assertThat(approved.getStatus()).isEqualTo(6);
        assertThat(approved.getRewardStatus()).isEqualTo("PENDING");
        assertThat(workflow.list(GUARDIAN_ACTOR, CHILD, 3, 6)).singleElement()
                .satisfies(item -> assertThat(item.getRewardStatus()).isEqualTo("PENDING"));
        assertThat(workflow.pending(GUARDIAN)).isEmpty();
        var original = outbox.reward(id).orElseThrow();
        outbox.rewardFailed(original);
        assertThat(workflow.pending(GUARDIAN)).hasSize(1);
        assertThat(workflow.detail(GUARDIAN_ACTOR, id).getRewardStatus()).isEqualTo("FAILED");
        assertThat(workflow.list(CHILD_ACTOR, CHILD, 3, 6)).singleElement()
                .satisfies(item -> assertThat(item.getRewardStatus()).isEqualTo("FAILED"));
        workflow.answer(GUARDIAN_ACTOR, answer(id, true));
        var retry = outbox.reward(id).orElseThrow();
        assertThat(retry).usingRecursiveComparison().ignoringFields("attempts").isEqualTo(original);
        assertThat(retry.attempts()).isGreaterThan(original.attempts());
        outbox.rewardFailed(original);
        assertThat(outbox.reward(id)).contains(retry);

        workflow.completeReward(id, "replayed-receipt");
        workflow.completeReward(id, "replayed-receipt");
        var replay = workflow.answer(GUARDIAN_ACTOR, answer(id, true));
        assertThat(replay.getStatus()).isEqualTo(4);
        assertThat(replay.getRewardStatus()).isEqualTo("PAID");
        assertThat(replay.getRewardReceiptId()).isEqualTo("replayed-receipt");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM mission_reward WHERE mission_id = ?", Integer.class, id)).isOne();
        assertThat(outbox.dueScores(RequestNotice.now().plusSeconds(1), 20)).extracting(MissionOutbox.Reward::missionId)
                .containsExactly(id);
    }

    @Test
    void legacyCompletedRowsRemainReadableWithoutCreatingRewards() {
        var legacy = missions.save(Mission.builder().childSn(CHILD).parentsSn(GUARDIAN).price(3000).content("이전 미션")
                .createDate(Timestamp.from(Instant.now())).status(4).build());
        var existing = workflow.detail(GUARDIAN_ACTOR, legacy.getId());
        assertThat(existing.getRewardStatus()).isNull();
        assertThat(existing.getAutomaticReward()).isNull();
        assertThatThrownBy(() -> workflow.answer(GUARDIAN_ACTOR, answer(legacy.getId(), true)))
                .isInstanceOf(BadRequestException.class);
        assertThat(outbox.reward(legacy.getId())).isEmpty();
    }

    @Test
    void aZeroRewardMissionCompletesWithoutCallingTheLedger() throws BadRequestException {
        int id = workflow.create(GUARDIAN_ACTOR, request(0)).getId();
        workflow.answer(CHILD_ACTOR, answer(id, true));
        workflow.answer(CHILD_ACTOR, answer(id, true));
        var response = workflow.answer(GUARDIAN_ACTOR, answer(id, true));
        assertThat(response.getStatus()).isEqualTo(4);
        assertThat(response.getRewardStatus()).isEqualTo("NOT_REQUIRED");
        assertThat(outbox.dueRewards(RequestNotice.now().plusSeconds(2), 20)).isEmpty();
        assertThat(outbox.dueScores(RequestNotice.now().plusSeconds(2), 20)).hasSize(1);
    }

    private static MissionSaveRequest request(int price) {
        return MissionSaveRequest.builder().childSn(CHILD).parentsSn(GUARDIAN).content("책 한 장 읽기").price(price).build();
    }

    private static MissionAnswerSaveRequest answer(int id, boolean yes) {
        return MissionAnswerSaveRequest.builder().id(id).childSn(CHILD).parentsSn(GUARDIAN).answer(yes).build();
    }

    @Configuration
    @EnableTransactionManagement(proxyTargetClass = true)
    @EnableJpaRepositories(basePackageClasses = MissionRepository.class, entityManagerFactoryRef = "missionEntityManagerFactory",
            transactionManagerRef = "missionTransactionManager")
    @Import({MissionWorkflow.class, MissionOutbox.class})
    static class TestConfig {
        @Bean
        DataSource missionDataSource() {
            var dataSource = new DriverManagerDataSource("jdbc:h2:mem:mission_workflow;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
            new JdbcTemplate(dataSource).execute("""
                    CREATE TABLE mission (
                        id INT UNSIGNED PRIMARY KEY AUTO_INCREMENT,
                        child_sn BIGINT UNSIGNED NOT NULL,
                        parents_sn BIGINT UNSIGNED NOT NULL,
                        content VARCHAR(60) NOT NULL,
                        price INT NOT NULL,
                        create_date TIMESTAMP NOT NULL,
                        due_date TIMESTAMP,
                        complete_date TIMESTAMP,
                        status TINYINT NOT NULL
                    )
                    """);
            new ResourceDatabasePopulator(new ClassPathResource("db/mission/V1__mission_outbox.sql")).execute(dataSource);
            return dataSource;
        }

        @Bean
        LocalContainerEntityManagerFactoryBean missionEntityManagerFactory(DataSource source) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(source);
            factory.setPackagesToScan(Mission.class.getPackageName());
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return factory;
        }

        @Bean
        PlatformTransactionManager missionTransactionManager(LocalContainerEntityManagerFactoryBean factory) {
            return new JpaTransactionManager(factory.getObject());
        }

        @Bean
        MissionMembership members() {
            return mock(MissionMembership.class);
        }
    }
}
