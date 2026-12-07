package shinhan.server_child.domain.loan.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import shinhan.server_child.domain.loan.service.LoanService;
import shinhan.server_child.domain.user.service.UserService;
import shinhan.server_common.domain.loan.dto.LoanDto;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;

class ChildLoanControllerTest {
    @Test
    void showsOwnLoanInListAndDetailAfterParentUnlink() throws Exception {
        long childId = 123L;
        long formerParentId = 456L;
        var loans = mock(LoanService.class);
        var users = mock(UserService.class);
        var jwt = mock(JwtService.class);
        var loan = new LoanDto();
        loan.setId(42);
        loan.setChildId(childId);
        loan.setParentId(formerParentId);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(childId).build());
        when(loans.getLoanByChildId(childId)).thenReturn(List.of(loan));
        when(loans.findOne(childId, 42)).thenReturn(loan);
        when(users.getParentsAlias(childId, formerParentId)).thenThrow(new NoSuchElementException("unlinked"));

        var mvc = MockMvcBuilders.standaloneSetup(new LoanController(loans, jwt, users)).build();
        mvc.perform(get("/api/loan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response[0].parentName").value("이전 보호자"));
        mvc.perform(get("/api/loan/detail/42"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.parentName").value("이전 보호자"));
    }
}
