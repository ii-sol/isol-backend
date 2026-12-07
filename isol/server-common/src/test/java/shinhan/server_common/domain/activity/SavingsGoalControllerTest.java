package shinhan.server_common.domain.activity;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static shinhan.server_common.domain.activity.SavingsGoalModels.*;

class SavingsGoalControllerTest {
    private static final long CHILD = 11;
    private static final long PARENT = 22;
    private static final long OTHER = 33;
    private static final String PATH = "/api/v2/education/goals";
    private static final Draft PRIVATE = new Draft("운동화", 48_000, 18_000, 6_000, LocalDate.of(2027, 7, 31), false);
    private static final Draft SHARED = new Draft("책", 20_000, 2_000, 1_000, null, true);
    private SavingsGoalRecords records;
    private JwtService jwt;
    private MockMvc api;

    @BeforeEach
    void setup() {
        var data = new JdbcDataSource();
        data.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/activity/V2__savings_goals.sql")).execute(data);
        records = new SavingsGoalRecords(data);
        var beans = new StaticListableBeanFactory();
        beans.addBean("savings", records);
        var family = mock(FamilyAccess.class);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(family).requireLinkedParent(OTHER, CHILD);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(family).requireChild(PARENT);
        jwt = mock(JwtService.class);
        api = MockMvcBuilders.standaloneSetup(new SavingsGoalController(family, jwt, beans.getBeanProvider(SavingsGoalRecords.class))).build();
    }

    @Test
    void onlySharesActiveGoalsAndKeepsTheReasonPrivate() throws Exception {
        var visible = records.create(CHILD, "shared", SHARED);
        var archived = records.create(CHILD, "archived", SHARED);
        records.update(CHILD, archived.id(), SHARED, 1, true);
        records.create(CHILD, "private", PRIVATE);
        records.decide(CHILD, visible.id(), "decision", Choice.WAIT, 6000, "공유하지 않는 이유");

        login(PARENT);
        api.perform(get(PATH).param("childId", Long.toString(CHILD)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.response.length()").value(1))
                .andExpect(jsonPath("$.response[0].id").value(visible.id()))
                .andExpect(jsonPath("$.response[0].reason").doesNotExist());
        api.perform(get(PATH + "/" + visible.id() + "/decisions")).andExpect(status().isForbidden());
        api.perform(get(PATH + "/" + visible.id())).andExpect(status().isForbidden());
        api.perform(put(PATH + "/" + visible.id()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());

        login(OTHER);
        api.perform(get(PATH).param("childId", Long.toString(CHILD))).andExpect(status().isForbidden());
        api.perform(get(PATH + "/" + visible.id() + "/decisions")).andExpect(status().isNotFound());
        login(CHILD);
        api.perform(get(PATH + "/" + visible.id())).andExpect(status().isOk())
                .andExpect(jsonPath("$.response.id").value(visible.id()));
        api.perform(get(PATH).param("archived", "true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.response.length()").value(1)).andExpect(jsonPath("$.response[0].id").value(archived.id()));
        api.perform(get(PATH + "/" + visible.id() + "/decisions"))
                .andExpect(jsonPath("$.response[0].reason").value("공유하지 않는 이유"));
        records.update(CHILD, visible.id(), PRIVATE, 1, false);
        login(PARENT);
        api.perform(get(PATH).param("childId", Long.toString(CHILD)))
                .andExpect(jsonPath("$.response.length()").value(0));
    }

    @Test
    void acceptsOnlyWholeWonAndDefaultsSharingToPrivate() throws Exception {
        login(CHILD);
        String payload = """
                {"title":"책","targetWon":48000,"savedWon":18000,"weeklyWon":6000,"targetDate":"2027-01-31"}
                """;
        var create = api.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", "same-create")
                        .content(payload)).andExpect(status().isCreated()).andExpect(jsonPath("$.response.targetDate").value("2027-01-31"))
                .andExpect(jsonPath("$.response.version").value(1)).andExpect(jsonPath("$.response.shared").value(false))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        api.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", "same-create").content(payload))
                .andExpect(status().isCreated()).andExpect(content().json(create));
        api.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", "same-create")
                        .content(payload.replace("48000", "49000")))
                .andExpect(status().isConflict());
        api.perform(post(PATH).contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", "decimal")
                        .content(payload.replace("48000", "48000.5")))
                .andExpect(status().isBadRequest());
        assertThat(records.list(CHILD, false, null, 0, 30)).hasSize(1);
    }

    @Test
    void concurrentStaleEditDoesNotOverwriteTheSharedSetting() {
        var initial = records.create(CHILD, "origin", PRIVATE);
        var first = CompletableFuture.supplyAsync(() -> edit(initial.id(), SHARED));
        var second = CompletableFuture.supplyAsync(() -> edit(initial.id(), PRIVATE));
        assertThat(List.of(first.join(), second.join())).containsExactlyInAnyOrder(true, false);
        assertThat(records.list(CHILD, false, null, 0, 30)).singleElement().satisfies(goal -> assertThat(goal.version()).isEqualTo(2));
    }

    @Test
    void anArchivedGoalKeepsAnExistingChoiceAndBlocksNewChoices() {
        var goal = records.create(CHILD, "saving", PRIVATE);
        var saved = records.decide(CHILD, goal.id(), "decide-1", Choice.FIND_ALTERNATIVE, 15_000, "빌려서 쓸 수 있어요.");
        records.update(CHILD, goal.id(), PRIVATE, 1, true);
        assertThat(records.decide(CHILD, goal.id(), "decide-1", Choice.FIND_ALTERNATIVE, 15_000, "빌려서 쓸 수 있어요.")).isEqualTo(saved);
        assertThatThrownBy(() -> records.decide(CHILD, goal.id(), "decide-1", Choice.WAIT, 15_000, "바꾼 이유"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> records.decide(CHILD, goal.id(), "decide-2", Choice.WAIT, 12_000, "새 이유"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(records.decisions(CHILD, goal.id(), 0, 30)).containsExactly(saved);
    }

    private boolean edit(String id, Draft draft) {
        try {
            records.update(CHILD, id, draft, 1, false);
            return true;
        } catch (ResponseStatusException rejected) {
            assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            return false;
        }
    }

    private void login(long sn) throws Exception {
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(sn).name("테스트").build());
    }
}
