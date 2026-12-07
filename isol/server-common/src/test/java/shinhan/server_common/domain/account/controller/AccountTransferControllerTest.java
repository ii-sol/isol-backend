package shinhan.server_common.domain.account.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.domain.account.service.AccountTransferService;
import shinhan.server_common.domain.account.service.AccountTransferService.Recipient;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccountTransferControllerTest {
    @Test
    void looksUpMaskedRecipientAndReadsThePersistedCreatedResource() throws Exception {
        var transfers = mock(AccountTransferService.class);
        var jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(11L).name("김테스트").build());
        var mvc = MockMvcBuilders.standaloneSetup(new AccountTransferController(transfers, jwt)).build();

        String number = "2702345678903";
        String id = "cae04dc7-4d16-4b33-af0d-ff03fe80f365";
        String receiptUrl = "/api/v2/transfers/" + id;
        var receipt = new Receipt(id, "SUCCEEDED", "홍길동", 250, 750, "2026-12-07T10:00:00Z");
        when(transfers.recipient(11L, number)).thenReturn(new Recipient("홍••", "270-••••-••••-03"));
        when(transfers.transfer(11L, 1, number, 250, "send-key")).thenReturn(receipt);
        when(transfers.receipt(11L, id)).thenReturn(receipt);

        mvc.perform(post("/api/v2/transfer-recipient-lookups").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"receiverAccountNum":"2702345678903"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.receiverName").value("홍••"))
                .andExpect(jsonPath("$.response.maskedAccountNum").value("270-••••-••••-03"));

        mvc.perform(post("/api/v2/transfers").header("Idempotency-Key", "send-key")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"sendStatus":1,"receiverAccountNum":"2702345678903","amountWon":250}
                                """))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", receiptUrl))
                .andExpect(jsonPath("$.response.id").value(id))
                .andExpect(jsonPath("$.response.senderBalanceWon").value(750));

        mvc.perform(get(receiptUrl))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.response.receiverName").value("홍길동"))
                .andExpect(jsonPath("$.response.amountWon").value(250))
                .andExpect(jsonPath("$.response.createdAt").value("2026-12-07T10:00:00Z"));
        verify(transfers).transfer(11L, 1, number, 250, "send-key");
        verify(transfers).receipt(11L, id);
    }

    @Test
    void rejectsFractionalWonAndRefreshOnlyClaimsBeforeTheLedger() throws Exception {
        var transfers = mock(AccountTransferService.class);
        var jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenReturn(UserInfoResponse.builder().sn(11L).name("김테스트").build(),
                UserInfoResponse.builder().sn(11L).build());
        var mvc = MockMvcBuilders.standaloneSetup(new AccountTransferController(transfers, jwt)).build();

        mvc.perform(post("/api/v2/transfers").header("Idempotency-Key", "send-key")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"sendStatus":1,"receiverAccountNum":"2702345678903","amountWon":250.25}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        mvc.perform(post("/api/v2/transfers").header("Idempotency-Key", "send-key")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"sendStatus":1,"receiverAccountNum":"2702345678903","amountWon":250}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false));
        verify(transfers, never()).transfer(anyLong(), anyInt(), anyString(), anyInt(), anyString());
    }
}
