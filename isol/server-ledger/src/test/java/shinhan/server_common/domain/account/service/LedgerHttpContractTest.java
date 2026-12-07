package shinhan.server_common.domain.account.service;

import java.time.LocalDate;
import java.time.ZoneId;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import shinhan.account_writer.LedgerApplication;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static shinhan.server_common.domain.account.service.AccountPosting.*;
import static shinhan.server_common.domain.account.service.AccountTransferService.hash;

@SpringBootTest(classes = LedgerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.profiles.active=account-writer", "isol.account.writer.enabled=true", "server.address=127.0.0.1",
                "isol.account.writer.db.url=jdbc:h2:mem:ledger-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "isol.account.writer.db.username=sa", "isol.account.service.key=local_ledger_http_contract_key",
                "isol.account.initialize-schema=true"})
class LedgerHttpContractTest {
    private final String childNumber = "270-1111-2222-01";
    private final String parentNumber = "270-2222-3333-03";
    @LocalServerPort int port;
    @Autowired DataSource dataSource;
    JdbcTemplate jdbc;

    @BeforeEach
    void schema() {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE account (id INT AUTO_INCREMENT PRIMARY KEY, account_num VARCHAR(25) UNIQUE,
                user_sn BIGINT NOT NULL, status INT NOT NULL, balance INT NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE account_history (id INT AUTO_INCREMENT PRIMARY KEY, sender_account_num VARCHAR(25),
                receiver_account_num VARCHAR(25), amount INT, message_code INT, sender_balance INT,
                receiver_balance INT, create_date TIMESTAMP)
                """);
    }

    @Test
    void authenticatesInternalCallsAndPostsOnceThroughTheRemoteAdapter() {
        String url = "http://127.0.0.1:" + port;
        int unsigned = RestClient.create(url).post().uri("/internal/account/v1/accounts").body("{}")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(unsigned).isEqualTo(401);
        var remote = new RemoteAccountPosting(url, "local_ledger_http_contract_key");
        remote.open(new NewAccount(childNumber, 11, 1));
        remote.open(new NewAccount(parentNumber, 12, 3));
        jdbc.update("UPDATE account SET balance = 900 WHERE user_sn = 12");
        var child = new AccountIdentity(1, childNumber, 11, 1);
        var parent = new AccountIdentity(2, parentNumber, 12, 3);
        var payout = new Posting(12, Operation.LOAN_FUNDS, hash("fund-1"), hash("body"), parent, child, "테스트", 300, 5);
        var receipt = remote.post(payout);
        assertThat(remote.post(payout)).isEqualTo(receipt);
        assertThat(receipt.amountWon()).isEqualTo(300);
        assertThat(jdbc.queryForList("SELECT balance FROM account ORDER BY user_sn", Integer.class)).containsExactly(300, 600);
        assertThat(jdbc.queryForList("SELECT amount_delta_won FROM isol_account_transfer_entry ORDER BY amount_delta_won", Integer.class))
                .containsExactly(-300, 300);

        var repayAboveBalance = new Posting(12, Operation.LOAN_REPAYMENT, hash("over"), hash("other"), child, parent, "보호자", 301, 6);
        var declined = remote.post(repayAboveBalance);
        assertThat(declined.status()).isEqualTo("DECLINED");
        assertThat(declined.senderBalanceWon()).isNull();
        jdbc.update("UPDATE account SET balance = balance + 100 WHERE user_sn = 11");
        assertThat(remote.post(repayAboveBalance)).isEqualTo(declined);
        var oldDate = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1);
        var lateAllowance = new Posting(12, Operation.PAYOUT, hash("monthly-key"), hash("monthly-body"),
                parent, child, "테스트", 250, 4, oldDate);
        assertThatThrownBy(() -> remote.post(lateAllowance)).isInstanceOfSatisfying(ResponseStatusException.class,
                error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account_history", Integer.class)).isEqualTo(1);
    }
}
