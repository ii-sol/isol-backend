package shinhan.server_common.domain.allowance.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Detail;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Occurrence;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Plan;
import shinhan.server_common.domain.allowance.service.MonthlyAllowanceOccurrences.Status;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;

class MonthlyAllowanceOccurrencesControllerTest {
    @Test
    void readsAnOwnedPlanAndItsOccurrenceWithStableIsoDateFields() throws Exception {
        var occurrences = mock(MonthlyAllowanceOccurrences.class);
        var jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(12).name("보호자").build());
        var day = LocalDate.parse("2026-02-28");
        String scheduledAt = "2026-02-28T04:00:00Z";
        var plan = new Plan(42, 11, 12, 300, "ACTIVE", "2026-01-31T00:00:00Z", day);
        var payment = new Occurrence(42, 11, 12, day, scheduledAt, 300, Status.PAID, scheduledAt,
                "parent-payment-42", scheduledAt);
        when(occurrences.list(12, 11L, 1, 5)).thenReturn(List.of(plan));
        when(occurrences.detail(12, 42)).thenReturn(new Detail(42, 11, 12, List.of(payment)));

        var mvc = MockMvcBuilders.standaloneSetup(new MonthlyAllowanceOccurrencesController(occurrences, jwt)).build();
        mvc.perform(get("/api/v2/allowance-plans").param("childId", "11").param("page", "1").param("size", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response[0].planId").value(42))
                .andExpect(jsonPath("$.response[0].endsOn").value("2026-02-28"));
        mvc.perform(get("/api/v2/allowance-plans/42/occurrences"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.childId").value(11))
                .andExpect(jsonPath("$.response.occurrences[0].dueDate").value("2026-02-28"))
                .andExpect(jsonPath("$.response.occurrences[0].scheduledAt").value(scheduledAt))
                .andExpect(jsonPath("$.response.occurrences[0].amountWon").value(300))
                .andExpect(jsonPath("$.response.occurrences[0].status").value("PAID"))
                .andExpect(jsonPath("$.response.occurrences[0].receiptId").value("parent-payment-42"));
        verify(occurrences).list(12, 11L, 1, 5);
        verify(occurrences).detail(12, 42);
    }

    @Test
    void returnsAReadErrorForAnUnknownOrForeignPlan() throws Exception {
        var occurrences = mock(MonthlyAllowanceOccurrences.class);
        var jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(15).name("다른 보호자").build());
        when(occurrences.detail(15, 42)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "약정이 없어요."));
        var mvc = MockMvcBuilders.standaloneSetup(new MonthlyAllowanceOccurrencesController(occurrences, jwt)).build();
        mvc.perform(get("/api/v2/allowance-plans/42/occurrences"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false));
    }
}
