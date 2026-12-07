package shinhan.server_common.domain.account.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.domain.user.dto.FamilyInfoInterface;
import shinhan.server_common.domain.user.entity.Child;
import shinhan.server_common.domain.user.entity.Family;
import shinhan.server_common.domain.user.entity.Parents;
import shinhan.server_common.domain.user.repository.ChildRepository;
import shinhan.server_common.domain.user.repository.FamilyRepository;
import shinhan.server_common.domain.user.repository.ParentsRepository;
import shinhan.server_common.domain.user.service.FamilyAccess;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AccountTransferServiceTest {
    private static final String CHILD_ACCOUNT = "270-1234-5678-01";
    private static final String PARENT_ACCOUNT = "270-2345-6789-03";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), ZoneOffset.UTC);
    private JdbcTemplate jdbc;
    private DriverManagerDataSource dataSource;
    private AccountAccess access;
    private AccountTransferService service;

    @BeforeEach
    void setup() {
        dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE account (
                    id INT AUTO_INCREMENT PRIMARY KEY, account_num VARCHAR(25) UNIQUE,
                    user_sn BIGINT, status INT, balance INT
                )
                """);
        jdbc.execute("""
                CREATE TABLE account_history (
                    id INT AUTO_INCREMENT PRIMARY KEY, sender_account_num VARCHAR(25), receiver_account_num VARCHAR(25),
                    amount INT, message_code INT, sender_balance INT, receiver_balance INT, create_date TIMESTAMP
                )
                """);
        new ResourceDatabasePopulator(new ClassPathResource("db/account/V1__transfer_receipts.sql")).execute(dataSource);
        jdbc.update("INSERT INTO account (account_num, user_sn, status, balance) VALUES (?, 11, 1, 1000)", CHILD_ACCOUNT);
        jdbc.update("INSERT INTO account (account_num, user_sn, status, balance) VALUES (?, 12, 3, 3000)", PARENT_ACCOUNT);
        access = mock(AccountAccess.class);
        when(access.receiverName(11, 1)).thenReturn("김테스트");
        when(access.receiverName(12, 3)).thenReturn("홍길동");
        service = new AccountTransferService(new AccountTransferLedger(dataSource, CLOCK), access);
    }

    @Test
    void recordsOneTransferAndRestoresItsReceiptAfterRestart() {
        var recipient = service.recipient(11, "2702345678903");
        assertThat(recipient.receiverName()).isEqualTo("홍••");
        assertThat(recipient.maskedAccountNum()).isEqualTo("270-••••-••••-03");

        var result = service.transfer(11, 1, PARENT_ACCOUNT, 250, "send-x");
        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.receiverName()).isEqualTo("홍길동");
        assertThat(result.amountWon()).isEqualTo(250);
        assertThat(result.senderBalanceWon()).isEqualTo(750);
        assertThat(result.createdAt()).isEqualTo("2026-12-07T10:00:00Z");

        var restarted = new AccountTransferService(new AccountTransferLedger(dataSource, CLOCK), access);
        assertThat(restarted.transfer(11, 1, "2702345678903", 250, "send-x")).isEqualTo(result);
        assertThat(restarted.receipt(11, result.id())).isEqualTo(result);
        assertThatThrownBy(() -> restarted.receipt(12, result.id()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> restarted.transfer(11, 1, PARENT_ACCOUNT, 251, "send-x"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(balance(11)).isEqualTo(750);
        assertThat(balance(12)).isEqualTo(3250);
        assertThat(history()).isEqualTo(1);
        assertThat(jdbc.queryForList("""
                SELECT amount_delta_won FROM isol_account_transfer_entry WHERE transfer_id = ? ORDER BY amount_delta_won
                """, Integer.class, result.id())).containsExactly(-250, 250);
    }

    @Test
    void recommendsOnlyFamilyMembersWithTheRightSpendingAccount() {
        var guardians = List.of(member(12, "엄마"), member(15, "아빠"));
        var children = List.of(member(11, "김테스트"));
        when(access.familyRecipients(11, 1)).thenReturn(guardians);
        when(access.familyRecipients(12, 3)).thenReturn(children);

        assertThat(service.familyRecipients(11, 1))
                .containsExactly(new AccountTransferService.FamilyRecipient("12", "엄마", "270-••••-••••-03", 2));
        assertThat(service.familyRecipients(12, 3))
                .containsExactly(new AccountTransferService.FamilyRecipient("11", "김테스트", "270-••••-••••-01", 2));
    }

    @Test
    void rechecksFamilyForNewTransfersAndReplaysACommittedTransferEvenAfterUnlinking() {
        var fromChild = service.transferToFamily(11, 1, "12", 250, "to-guardian");
        var fromParent = service.transferToFamily(12, 3, "11", 400, "to-child");

        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireLinkedParent(12, 11);
        assertThat(service.transferToFamily(12, 3, "11", 400, "to-child")).isEqualTo(fromParent);
        assertThat(service.transferToFamily(11, 1, "12", 250, "to-guardian")).isEqualTo(fromChild);
        assertThatThrownBy(() -> service.transferToFamily(11, 1, "12", 250, "new-after-unlink"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.transfer(12, 3, CHILD_ACCOUNT, 400, "to-child"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(balance(11)).isEqualTo(1_150);
        assertThat(balance(12)).isEqualTo(2_850);
        assertThat(history()).isEqualTo(2);
    }

    private static FamilyInfoInterface member(long id, String name) {
        var member = mock(FamilyInfoInterface.class);
        when(member.getSn()).thenReturn(id);
        when(member.getName()).thenReturn(name);
        when(member.getProfileId()).thenReturn(2);
        return member;
    }

    @Test
    void serializesRepeatKeyAndDistinctCompetingDebits() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            var first = executor.submit(() -> {
                start.await();
                return service.transfer(11, 1, PARENT_ACCOUNT, 700, "same");
            });
            var second = executor.submit(() -> {
                start.await();
                return service.transfer(11, 1, PARENT_ACCOUNT, 700, "same");
            });
            start.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(second.get(5, TimeUnit.SECONDS));

            CountDownLatch distinctStart = new CountDownLatch(1);
            var third = executor.submit(() -> {
                distinctStart.await();
                return competingTransfer("new-a");
            });
            var fourth = executor.submit(() -> {
                distinctStart.await();
                return competingTransfer("new-b");
            });
            distinctStart.countDown();
            assertThat(List.of(third.get(5, TimeUnit.SECONDS), fourth.get(5, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("SUCCEEDED", "INSUFFICIENT_BALANCE");
        } finally {
            executor.shutdownNow();
        }
        assertThat(balance(11)).isEqualTo(50);
        assertThat(balance(12)).isEqualTo(3950);
        assertThat(history()).isEqualTo(2);
    }

    @Test
    void rollsBackHistoryFailureAndPermitsSafeRetry() {
        jdbc.execute("ALTER TABLE account_history ADD CONSTRAINT test_forced_failure CHECK (amount <> 250)");
        assertThatThrownBy(() -> service.transfer(11, 1, PARENT_ACCOUNT, 250, "same"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(balance(11)).isEqualTo(1000);
        assertThat(balance(12)).isEqualTo(3000);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM isol_account_transfer", Integer.class)).isZero();
        assertThat(history()).isZero();

        jdbc.execute("ALTER TABLE account_history DROP CONSTRAINT test_forced_failure");
        assertThat(service.transfer(11, 1, PARENT_ACCOUNT, 250, "same").status()).isEqualTo("SUCCEEDED");
        assertThat(history()).isEqualTo(1);
    }

    @Test
    void rejectsInvalidAmountSelfTransferAndWrongOwnerWithoutWriting() {
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireSpendingAccountOwner(11, 3);

        assertThatThrownBy(() -> service.transfer(11, 3, PARENT_ACCOUNT, 10, "wrong"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.transfer(11, 1, PARENT_ACCOUNT, -1, "negative"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.transfer(11, 1, CHILD_ACCOUNT, 10, "self"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(history()).isZero();
    }

    @Test
    void keepsAllowanceIdempotencyAndPublicTransferKeysIndependent() {
        Receipt payment = service.payout("TEMP:7", 12, 11, 250, 3);
        assertThat(service.payout("TEMP:7", 12, 11, 250, 3)).isEqualTo(payment);
        assertThat(service.payoutReceipt("TEMP:7", 12)).contains(payment);
        assertThat(service.payoutReceipt("TEMP:7", 11)).isEmpty();
        assertThatThrownBy(() -> service.payout("TEMP:7", 12, 11, 251, 3))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.receipt(12, payment.id())).isInstanceOf(ResponseStatusException.class);
        assertThat(service.transfer(12, 3, CHILD_ACCOUNT, 100, "TEMP:7").id()).isNotEqualTo(payment.id());
        assertThat(jdbc.queryForList("SELECT message_code FROM account_history ORDER BY id", Integer.class))
                .containsExactly(3, 1);
        assertThat(balance(11)).isEqualTo(1350);
        assertThat(balance(12)).isEqualTo(2650);
    }

    @Test
    void monthlyDebitCanOnlyBePostedOnItsSeoulDueDateAfterOne() {
        LocalDate date = LocalDate.of(2026, 12, 7);
        var receipt = service.payoutOn("allowance:monthly:42:" + date, 12, 11, 300, date);
        assertThat(receipt.amountWon()).isEqualTo(300);
        LocalDate missed = date.minusDays(1);
        assertThatThrownBy(() -> service.payoutOn("allowance:monthly:43:" + missed, 12, 11, 300, missed))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var morning = new AccountTransferService(new AccountTransferLedger(dataSource,
                Clock.fixed(Instant.parse("2026-12-07T03:59:59Z"), ZoneOffset.UTC)), access);
        assertThatThrownBy(() -> morning.payoutOn("allowance:monthly:43:" + date, 12, 11, 300, date))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(service.payoutReceipt("allowance:monthly:42:" + date, 12)).contains(receipt);
        assertThat(balance(11)).isEqualTo(1300);
        assertThat(balance(12)).isEqualTo(2700);
        assertThat(history()).isEqualTo(1);
    }

    @Test
    void postsLoanFundsAndPartialRepaymentUnderSeparateKeysAfterUnlinking() {
        var ledger = new AccountTransferLedger(dataSource, CLOCK);
        var loans = new LoanLedgerPayments(ledger, access, ledger);
        var funded = loans.transfer("loan:12", 12, 11, 450, LoanAccountPayments.Direction.FUNDS);
        assertThat(funded.amountWon()).isEqualTo(450);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(access).requireLinkedParent(12, 11);
        assertThat(loans.transfer("loan:12", 12, 11, 450, LoanAccountPayments.Direction.FUNDS)).isEqualTo(funded);
        assertThatThrownBy(() -> loans.transfer("loan:13", 12, 11, 450, LoanAccountPayments.Direction.FUNDS))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));

        var paid = loans.transfer("loan:12", 12, 11, 151, LoanAccountPayments.Direction.REPAYMENT);
        assertThat(paid.id()).isNotEqualTo(funded.id());
        assertThat(loans.receipt("loan:12", 12, LoanAccountPayments.Direction.REPAYMENT)).contains(paid);
        assertThat(loans.transfer("loan:12", 12, 11, 151, LoanAccountPayments.Direction.REPAYMENT)).isEqualTo(paid);
        assertThatThrownBy(() -> loans.transfer("loan:12", 12, 11, 150, LoanAccountPayments.Direction.REPAYMENT))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(jdbc.queryForList("SELECT message_code FROM account_history ORDER BY id", Integer.class)).containsExactly(5, 6);
        assertThat(balance(11)).isEqualTo(1299);
        assertThat(balance(12)).isEqualTo(2701);
    }

    @Test
    void usesCurrentBalanceForLegacyPosting() {
        service.legacyMovement(PARENT_ACCOUNT, CHILD_ACCOUNT, 300, 4);
        service.transfer(11, 1, PARENT_ACCOUNT, 1200, "same-account-writer");
        assertThat(balance(11)).isEqualTo(100);
        assertThat(balance(12)).isEqualTo(3900);
        assertThat(history()).isEqualTo(2);
    }

    @Test
    void validatesCurrentRelationshipForEachNewFamilyPayment() {
        var children = mock(ChildRepository.class);
        var parents = mock(ParentsRepository.class);
        var families = mock(FamilyRepository.class);
        var child = mock(Child.class);
        var parent = mock(Parents.class);
        when(children.findBySerialNum(11)).thenReturn(Optional.of(child));
        when(parents.findBySerialNum(12)).thenReturn(Optional.of(parent));
        when(child.getName()).thenReturn("김테스트");
        when(families.findByChildAndParents(child, parent))
                .thenReturn(Optional.of(mock(Family.class)), Optional.empty());
        var guarded = new AccountTransferService(new AccountTransferLedger(dataSource, CLOCK),
                new AccountAccess(children, parents, new FamilyAccess(children, parents, families)));
        var receipt = guarded.payout("TEMP:1", 12, 11, 250, 3);
        assertThatThrownBy(() -> guarded.payout("TEMP:2", 12, 11, 250, 3))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThat(guarded.payoutReceipt("TEMP:1", 12)).contains(receipt);
        assertThat(balance(11)).isEqualTo(1250);
        assertThat(history()).isEqualTo(1);
    }

    private String competingTransfer(String key) {
        try {
            return service.transfer(11, 1, PARENT_ACCOUNT, 250, key).status();
        } catch (CustomException error) {
            assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_BALANCE);
            return error.getErrorCode().name();
        }
    }

    private int balance(long owner) {
        return jdbc.queryForObject("SELECT balance FROM account WHERE user_sn = ?", Integer.class, owner);
    }

    private int history() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM account_history", Integer.class);
    }
}
