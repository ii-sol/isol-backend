package shinhan.server_common.domain.account.service;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.controller.AccountController;
import shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccountReadBoundaryTest {
    private final AccountReader reader = mock(AccountReader.class);
    private final AccountAccess access = mock(AccountAccess.class);
    private final AccountService service = new AccountService(null, access, null, null, reader);

    @Test
    void retainsTheLocalReaderUntilRemoteReadsAreExplicitlyEnabled() {
        var context = new ApplicationContextRunner().withUserConfiguration(RemoteAccountReader.class)
                .withPropertyValues("isol.account.service.url=http://127.0.0.1:8083")
                .withBean(AccountReader.class, () -> reader)
                .withBean(RemoteAccountPosting.class, () -> mock(RemoteAccountPosting.class));
        context.run(application -> assertThat(application.getBean(AccountReader.class)).isSameAs(reader));
        context.withPropertyValues("isol.account.service.reads-enabled=true")
                .run(application -> assertThat(application.getBean(AccountReader.class)).isInstanceOf(RemoteAccountReader.class));
    }

    @Test
    void keepsFamilyAuthorizationAtTheViewerBoundary() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireLinkedParent(12, 11);
        assertThatThrownBy(() -> service.findChildAccountForParent(12, 11)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.findChildHistoryForParent(12, 11, 2024, 2, 1))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(reader);
    }

    @Test
    void keepsLegacyNamesDirectionAndWelcomeCreditInPublicHistory() {
        var now = LocalDateTime.parse("2024-02-29T20:28:00");
        var entry = new AccountReader.HistoryEntry(10, Direction.DEBIT, 12, 11, 300, 1, 4700, 9300, now);
        var credit = new AccountReader.WelcomeCredit(7, 5_000_000, 5_000_000, now.minusHours(2));
        when(reader.history(12, 3, YearMonth.of(2024, 2))).thenReturn(new AccountReader.History(List.of(entry), credit));
        when(access.historyName(12)).thenReturn("보호자");
        when(access.historyName(11)).thenReturn("자녀");

        var history = service.findAccountHistory(12L, 2024, 2, 3);
        assertThat(history).hasSize(2);
        assertThat(history.get(0).getDirection()).isEqualTo(Direction.DEBIT);
        assertThat(history.get(0).getSenderName()).isEqualTo("보호자");
        assertThat(history.get(0).getRecieverName()).isEqualTo("자녀");
        assertThat(history.get(0).getCreateDate()).isEqualTo(now);
        assertThat(history.get(1).getId()).isEqualTo(-7);
        assertThat(history.get(1).getSenderName()).isEqualTo("iSOL");
        assertThat(history.get(1).getMessageCode()).isEqualTo(7);
    }

    @Test
    void returnsARegularApiErrorWhenTheReaderIsUnavailable() throws Exception {
        var jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(11L).name("자녀").build());
        when(reader.balance(11, 1))
                .thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "계좌 정보를 불러올 수 없어요."));
        var mvc = MockMvcBuilders.standaloneSetup(new AccountController(service, jwt)).build();
        mvc.perform(get("/api/account/1"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.message").value("계좌 정보를 불러올 수 없어요."));
    }
}
