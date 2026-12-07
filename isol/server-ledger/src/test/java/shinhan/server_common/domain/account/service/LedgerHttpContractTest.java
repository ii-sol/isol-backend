package shinhan.server_common.domain.account.service;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import shinhan.account_writer.LedgerApplication;
import shinhan.server_common.domain.account.dto.AccountHistoryFindAllResponse.Direction;
import shinhan.server_common.domain.account.service.AccountPayments.Receipt;
import shinhan.server_common.global.exception.CustomException;
import shinhan.server_common.global.exception.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static shinhan.server_common.domain.account.service.AccountPosting.*;
import static shinhan.server_common.domain.account.service.AccountServiceCredential.*;
import static shinhan.server_common.domain.account.service.AccountTransferService.hash;

@SpringBootTest(classes = LedgerApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.profiles.active=account-writer", "isol.account.writer.enabled=true", "server.address=127.0.0.1",
                "isol.account.writer.db.url=jdbc:h2:mem:ledger-http;MODE=MySQL;DB_CLOSE_DELAY=-1",
                "isol.account.writer.db.username=sa", "isol.account.service.key=local_ledger_http_contract_key",
                "isol.account.reward.key=local_mission_reward_contract_key",
                "isol.account.initialize-schema=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerHttpContractTest {
    private final String childNumber = "270-1111-2222-01";
    private final String parentNumber = "270-2222-3333-03";
    @LocalServerPort int port;
    @Autowired DataSource dataSource;
    @Autowired SslBundles sslBundles;
    JdbcTemplate jdbc;

    @BeforeAll
    void schema() {
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS account (id INT AUTO_INCREMENT PRIMARY KEY, account_num VARCHAR(25) UNIQUE,
                user_sn BIGINT NOT NULL, status INT NOT NULL, balance INT NOT NULL)
                """);
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS account_history (id INT AUTO_INCREMENT PRIMARY KEY, sender_account_num VARCHAR(25),
                receiver_account_num VARCHAR(25), amount INT, message_code INT, sender_balance INT,
                receiver_balance INT, create_date TIMESTAMP)
                """);
        new ResourceDatabasePopulator(new ClassPathResource("db/account/V3__one_account_per_user_and_type.sql"))
                .execute(dataSource);
    }

    @BeforeEach
    void resetRecords() {
        jdbc.update("DELETE FROM isol_guardian_welcome_credit");
        jdbc.update("DELETE FROM isol_account_transfer_entry");
        jdbc.update("DELETE FROM isol_account_transfer");
        jdbc.update("DELETE FROM account_history");
        jdbc.update("DELETE FROM account");
        jdbc.execute("ALTER TABLE account ALTER COLUMN id RESTART WITH 1");
    }

    @Test
    void authenticatesInternalCallsAndPostsOnceThroughTheRemoteAdapter() {
        String url = "http://127.0.0.1:" + port;
        int unsigned = RestClient.create(url).post().uri("/internal/account/v1/accounts").body("{}")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(unsigned).isEqualTo(401);
        var remote = new RemoteAccountPosting(url, "local_ledger_http_contract_key", "", sslBundles);
        remote.open(new NewAccount(childNumber, 11, 1));
        remote.open(new NewAccount(parentNumber, 12, 3));
        assertThat(jdbc.queryForList("SELECT balance FROM account ORDER BY user_sn", Integer.class))
                .containsExactly(0, 5_000_000);
        assertThat(jdbc.queryForObject("SELECT amount_won FROM isol_guardian_welcome_credit WHERE guardian_id = 12", Integer.class))
                .isEqualTo(5_000_000);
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

    @Test
    void enforcesTransportForAccountCalls() {
        assertThatThrownBy(() -> new RemoteAccountPosting("http://ledger:8083", "local_ledger_http_contract_key", "", sslBundles))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("HTTPS origin");
        assertThatThrownBy(() -> new RemoteAccountPosting("http://127.0.0.1:" + port, "local_ledger_http_contract_key", "ledger", sslBundles))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("requires an HTTPS origin");
    }

    @Test
    void readsOwnedBalancesHistoryAndTransferReceiptsThroughTheLedger() {
        String url = "http://127.0.0.1:" + port;
        var remote = new RemoteAccountPosting(url, "local_ledger_http_contract_key", "", sslBundles);
        var reader = new RemoteAccountReader(remote);
        int unsigned = RestClient.create(url).get().uri("/internal/account/v1/balances?owner=11&status=1")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(unsigned).isEqualTo(401);
        remote.open(new NewAccount(childNumber, 11, 1));
        remote.open(new NewAccount(parentNumber, 12, 3));
        assertThat(reader.balance(12, 3)).isEqualTo(new AccountReader.Balance(parentNumber, 5_000_000));
        assertThatThrownBy(() -> reader.balance(11, 3))
                .isInstanceOfSatisfying(CustomException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND_ACCOUNT));

        var child = new AccountIdentity(1, childNumber, 11, 1);
        var parent = new AccountIdentity(2, parentNumber, 12, 3);
        var transfer = remote.post(new Posting(12, Operation.TRANSFER, hash("transfer"), hash("transfer-body"),
                parent, child, "테스트", 300, 1));
        assertThat(reader.transferReceipt(12, transfer.id())).isEqualTo(transfer);
        assertThatThrownBy(() -> reader.transferReceipt(11, transfer.id()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));

        LocalDateTime posted = LocalDateTime.ofInstant(Instant.parse(transfer.createdAt()), ZoneId.of("Asia/Seoul"));
        var period = YearMonth.from(posted);
        var history = reader.history(12, 3, period);
        assertThat(history.entries()).singleElement().satisfies(entry -> {
            assertThat(entry.direction()).isEqualTo(Direction.DEBIT);
            assertThat(entry.senderId()).isEqualTo(12);
            assertThat(entry.receiverId()).isEqualTo(11);
            assertThat(entry.amount()).isEqualTo(300);
            assertThat(entry.senderBalance()).isEqualTo(4_999_700);
            assertThat(entry.createDate()).isCloseTo(posted, within(2, ChronoUnit.MILLIS));
        });
        assertThat(history.welcomeCredit()).isNotNull();
        assertThat(history.welcomeCredit().amount()).isEqualTo(5_000_000);
        assertThat(reader.history(11, 1, period).entries()).singleElement()
                .satisfies(entry -> assertThat(entry.direction()).isEqualTo(Direction.CREDIT));

        jdbc.update("""
                INSERT INTO account_history
                    (sender_account_num, receiver_account_num, amount, message_code, sender_balance, receiver_balance, create_date)
                VALUES (?, ?, 50, 1, 4000, 600, ?), (?, ?, 60, 1, 5000, 700, ?)
                """, parentNumber, childNumber, LocalDateTime.parse("2024-02-29T23:59:59.999999"),
                parentNumber, childNumber, LocalDateTime.parse("2024-03-01T00:00:00"));
        var february = reader.history(12, 3, YearMonth.of(2024, 2));
        assertThat(february.entries()).singleElement().satisfies(entry -> assertThat(entry.amount()).isEqualTo(50));
        assertThat(february.welcomeCredit()).isNull();
    }

    @Test
    void missingReadRoutesInAnOlderLedgerReportServiceUnavailability() throws Exception {
        var oldLedger = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        oldLedger.createContext("/", exchange -> {
            byte[] response = "{\"status\":404,\"error\":\"Not Found\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(404, response.length);
            try (var stream = exchange.getResponseBody()) {
                stream.write(response);
            }
        });
        oldLedger.start();
        try {
            var remote = new RemoteAccountPosting("http://127.0.0.1:" + oldLedger.getAddress().getPort(),
                    "local_ledger_http_contract_key", "", sslBundles);
            assertThatThrownBy(() -> new RemoteAccountReader(remote).balance(11, 1))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        } finally {
            oldLedger.stop(0);
        }
    }

    @Test
    void paysMissionRewardOnceWithDedicatedAuthorization() throws Exception {
        String url = "http://127.0.0.1:" + port;
        var remote = new RemoteAccountPosting(url, "local_ledger_http_contract_key", "", sslBundles);
        remote.open(new NewAccount(childNumber, 11, 1));
        remote.open(new NewAccount(parentNumber, 12, 3));
        jdbc.update("UPDATE account SET balance = 150 WHERE user_sn = 12");
        var command = new MissionReward(77, 12, 11, 100, "테스트");

        var accountClient = RestClient.builder().baseUrl(url).defaultHeader(HEADER, "local_ledger_http_contract_key").build();
        var rewardClient = RestClient.builder().baseUrl(url)
                .defaultHeader(MISSION_REWARD_HEADER, "local_mission_reward_contract_key").build();
        int wrongRewardKey = accountClient.post().uri(MISSION_REWARD_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(command).exchange((request, response) -> response.getStatusCode().value());
        int rewardKeyOnWriter = rewardClient.post().uri("/internal/account/v1/accounts")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new NewAccount(childNumber, 11, 1)).exchange((request, response) -> response.getStatusCode().value());
        int rewardKeyOnReader = rewardClient.get().uri("/internal/account/v1/balances?owner=11&status=1")
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(wrongRewardKey).isEqualTo(401);
        assertThat(rewardKeyOnWriter).isEqualTo(401);
        assertThat(rewardKeyOnReader).isEqualTo(401);
        int fraction = rewardClient.post().uri(MISSION_REWARD_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("missionId", 77, "parentId", 12, "childId", 11, "amountWon", 100.5, "receiverName", "테스트"))
                .exchange((request, response) -> response.getStatusCode().value());
        assertThat(fraction).isEqualTo(400);

        var start = new CountDownLatch(1);
        var requests = Executors.newFixedThreadPool(2);
        Receipt paid;
        try {
            var first = requests.submit(() -> {
                start.await();
                return sendReward(rewardClient, command);
            });
            var second = requests.submit(() -> {
                start.await();
                return sendReward(rewardClient, command);
            });
            start.countDown();
            paid = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(paid);
        } finally {
            requests.shutdownNow();
        }
        assertThat(paid.amountWon()).isEqualTo(100);
        assertThat(jdbc.queryForList("SELECT balance FROM account ORDER BY user_sn", Integer.class))
                .containsExactly(100, 50);
        assertThat(jdbc.queryForList("SELECT message_code FROM account_history", Integer.class)).containsExactly(8);
        var changed = new MissionReward(77, 12, 11, 101, "테스트");
        int changedStatus = rewardClient.post().uri(MISSION_REWARD_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(changed).exchange((request, response) -> response.getStatusCode().value());
        assertThat(changedStatus).isEqualTo(409);

        var pending = new MissionReward(78, 12, 11, 100, "테스트");
        var rejected = rewardClient.post().uri(MISSION_REWARD_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(pending).exchange((request, response) -> {
                    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    return response.bodyTo(AccountWriterController.Failure.class);
                });
        assertThat(rejected.code()).isEqualTo("INSUFFICIENT_BALANCE");
        jdbc.update("UPDATE account SET balance = 100 WHERE user_sn = 12");
        var retried = sendReward(rewardClient, pending);
        assertThat(retried.status()).isEqualTo("SUCCEEDED");
        assertThat(retried.id()).isNotEqualTo(paid.id());
        assertThat(jdbc.queryForList("SELECT message_code FROM account_history", Integer.class)).containsExactly(8, 8);
    }

    private static Receipt sendReward(RestClient client, MissionReward command) {
        return client.post().uri(MISSION_REWARD_PATH).contentType(MediaType.APPLICATION_JSON)
                .body(command).retrieve().body(Receipt.class);
    }

    private record MissionReward(long missionId, long parentId, long childId, int amountWon, String receiverName) {}

    @Test
    void createsAnAccountAndSignupCreditOnceWithConcurrentRequests() throws Exception {
        var remote = new RemoteAccountPosting("http://127.0.0.1:" + port, "local_ledger_http_contract_key", "", sslBundles);
        var command = new NewAccount(parentNumber, 12, 3);
        var start = new CountDownLatch(1);
        var requests = Executors.newFixedThreadPool(2);
        try {
            var first = requests.submit(() -> {
                start.await();
                remote.open(command);
                return null;
            });
            var second = requests.submit(() -> {
                start.await();
                remote.open(command);
                return null;
            });
            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            requests.shutdownNow();
        }

        assertThat(jdbc.queryForList("SELECT balance FROM account", Integer.class)).containsExactly(5_000_000);
        assertThat(jdbc.queryForList("SELECT amount_won FROM isol_guardian_welcome_credit", Integer.class))
                .containsExactly(5_000_000);
        assertThatThrownBy(() -> remote.open(new NewAccount(parentNumber, 13, 3)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> remote.open(new NewAccount("270-3333-3333-03", 12, 3)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM account", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM isol_guardian_welcome_credit", Integer.class)).isEqualTo(1);
    }

    @Test
    void existingGuardianKeepsTheirBalanceAndConcurrentCreditsAreAppliedOnce() throws Exception {
        jdbc.update("INSERT INTO account (account_num, user_sn, status, balance) VALUES (?, 11, 1, 500), (?, 12, 3, 1200)",
                childNumber, parentNumber);
        var client = RestClient.create("http://127.0.0.1:" + port);
        assertThat(welcomeCredit(client, 12, "invalid")).isEqualTo(401);
        assertThat(welcomeCredit(client, 11, "local_ledger_http_contract_key")).isEqualTo(404);

        var start = new CountDownLatch(1);
        var requests = Executors.newFixedThreadPool(2);
        try {
            var first = requests.submit(() -> {
                start.await();
                return welcomeCredit(client, 12, "local_ledger_http_contract_key");
            });
            var second = requests.submit(() -> {
                start.await();
                return welcomeCredit(client, 12, "local_ledger_http_contract_key");
            });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        } finally {
            requests.shutdownNow();
        }

        assertThat(jdbc.queryForList("SELECT balance FROM account ORDER BY user_sn", Integer.class))
                .containsExactly(500, 5_001_200);
        assertThat(jdbc.queryForList("SELECT balance_after_won FROM isol_guardian_welcome_credit", Integer.class))
                .containsExactly(5_001_200);
    }

    private int welcomeCredit(RestClient client, long guardianId, String key) {
        return client.post().uri("/internal/account/v1/guardian-welcome-credits")
                .header(AccountServiceCredential.HEADER, key).body(Map.of("guardianId", guardianId))
                .exchange((request, response) -> response.getStatusCode().value());
    }
}
