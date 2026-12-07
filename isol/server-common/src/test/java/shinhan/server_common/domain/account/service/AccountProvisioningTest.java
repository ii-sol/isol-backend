package shinhan.server_common.domain.account.service;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPosting.NewAccount;
import shinhan.server_common.domain.account.service.AccountService.AccountSetup;
import shinhan.server_common.domain.account.service.AccountTransferLedger.AccountRow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AccountProvisioningTest {
    private final AccountPosting writer = mock(AccountPosting.class);
    private final AccountTransferLedger ledger = mock(AccountTransferLedger.class);
    private final AccountService accounts = new AccountService(null, null, null, null, writer, ledger);

    @Test
    void keepsBothExistingAccountsWithoutCallingTheWriterAfterAPhoneChange() {
        when(ledger.findAccount(11, 1)).thenReturn(Optional.of(new AccountRow(1, "270-1234-1111-01", 11, 1, 1420)));
        when(ledger.findAccount(11, 2)).thenReturn(Optional.of(new AccountRow(2, "270-1234-1111-02", 11, 2, 57)));

        assertThat(accounts.prepareAccounts(11, "010-5555-6666", 1, 2)).isEqualTo(AccountSetup.READY);
        verifyNoInteractions(writer);
    }

    @Test
    void retriesOnlyTheMissingChildAccount() {
        when(ledger.findAccount(11, 1)).thenReturn(Optional.of(new AccountRow(1, "270-1234-1111-01", 11, 1, 1420)));
        var missing = new NewAccount("270-1234-1111-02", 11, 2);
        doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)).doNothing().when(writer).open(missing);

        assertThat(accounts.prepareAccounts(11, "010-1234-1111", 1, 2)).isEqualTo(AccountSetup.PENDING);
        assertThat(accounts.prepareAccounts(11, "010-1234-1111", 1, 2)).isEqualTo(AccountSetup.READY);
        verify(writer, times(2)).open(missing);
        verifyNoMoreInteractions(writer);
    }

    @Test
    void flagsAConflictingAccountNumberForReview() {
        doThrow(new ResponseStatusException(HttpStatus.CONFLICT)).when(writer)
                .open(new NewAccount("270-1234-1111-03", 12, 3));

        assertThat(accounts.prepareAccounts(12, "010-1234-1111", 3)).isEqualTo(AccountSetup.NEEDS_REVIEW);
    }
}
