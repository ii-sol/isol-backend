package shinhan.server_parent.domain.user.controller;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import shinhan.server_common.domain.account.service.AccountService;
import shinhan.server_common.domain.account.service.AccountService.AccountSetup;
import shinhan.server_common.domain.user.dto.JoinInfoSaveRequest;
import shinhan.server_common.domain.user.dto.LoginInfoFindRequest;
import shinhan.server_common.domain.user.dto.ParentsFindOneResponse;
import shinhan.server_common.global.exception.AuthException;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_parent.domain.user.service.UserService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GuardianAccountSetupTest {
    private final UserService users = mock(UserService.class);
    private final AccountService accounts = mock(AccountService.class);
    private final JwtService jwt = mock(JwtService.class);
    private final String phone = "010-1234-5678";
    private final String credentials = """
            {"phoneNum":"010-1234-5678","accountInfo":"618967"}
            """;
    private final ParentsFindOneResponse guardian = ParentsFindOneResponse.builder().sn(12L).phoneNum(phone)
            .name("보호자").profileId(1).build();

    @Test
    void acceptsSavedSignupAndAllowsAuthenticatedLoginWhileAccountSetupIsPending() throws Exception {
        when(users.join(any(JoinInfoSaveRequest.class))).thenReturn(guardian);
        when(users.login(any(LoginInfoFindRequest.class))).thenReturn(guardian);
        when(users.getFamilyInfo(12L)).thenReturn(List.of());
        when(accounts.prepareAccounts(12L, phone, 3)).thenReturn(AccountSetup.PENDING, AccountSetup.PENDING, AccountSetup.READY);
        var mvc = MockMvcBuilders.standaloneSetup(new UserController(users, accounts, jwt)).build();

        mvc.perform(post("/api/auth/join").contentType(MediaType.APPLICATION_JSON).content("""
                        {"name":"보호자","phoneNum":"010-1234-5678","accountInfo":"618967","birthDate":"1995-05-09","profileId":1}
                        """))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.success").value(true));
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.accountSetup").value("PENDING"));
        verify(jwt).sendJwtToken(any());

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.accountSetup").doesNotExist());
    }

    @Test
    void invalidCredentialsNeverPrepareAnAccount() throws Exception {
        when(users.login(any(LoginInfoFindRequest.class))).thenThrow(new AuthException("INVALID_CREDENTIALS"));
        var mvc = MockMvcBuilders.standaloneSetup(new UserController(users, accounts, jwt)).build();
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(accounts, jwt);
    }
}
