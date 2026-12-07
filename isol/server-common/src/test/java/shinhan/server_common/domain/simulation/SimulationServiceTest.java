package shinhan.server_common.domain.simulation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import shinhan.server_common.domain.simulation.market.MeritzMarketData;
import shinhan.server_common.global.security.JwtService;
import shinhan.server_common.global.security.dto.UserInfoResponse;
import shinhan.server_common.notification.service.RequestNotificationWriter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static shinhan.server_common.domain.simulation.SimulationModels.*;

class SimulationServiceTest {
    private static final long CHILD = 100L;
    private static final long NOMINATED = 200L;
    private static final long OTHER_PARENT = 300L;
    private static final String SPY = "US:AX:SPY";
    private static final Instant START = Instant.parse("2026-12-07T15:00:00Z");

    private SimulationService service;
    private SimulationAccess access;
    private MeritzMarketData market;
    private MutableClock clock;
    private JdbcTemplate sql;

    @BeforeEach
    void setup() {
        JdbcDataSource db = new JdbcDataSource();
        db.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("db/simulation/V1__paper_investment.sql"),
                new ClassPathResource("db/simulation/V2__order_price_condition.sql")).execute(db);
        sql = new JdbcTemplate(db);
        access = mock(SimulationAccess.class);
        market = mock(MeritzMarketData.class);
        clock = new MutableClock();
        service = new SimulationService(new SimulationLedger(db, new ObjectMapper()), access, market,
                mock(RequestNotificationWriter.class), clock);
        when(market.instrument(SPY)).thenReturn(
                new MeritzMarketData.Instrument(SPY, "US", "AX", "SPY", "SPDR S&P 500 ETF", "USD", "ETF", null));
        when(market.usdRate()).thenReturn(new MeritzMarketData.FxRate(new BigDecimal("1400"), LocalDate.of(2026, 12, 7)));
        when(market.orderBook(SPY)).thenAnswer(invocation -> book("80", "79", 100L, false, clock.instant()));
    }

    @Test
    void exchangesKrwToUsdAndOnlyNominatedParentCanFillFirstPurchase() {
        var snapshot = service.account(CHILD, null);
        assertThat(snapshot.balances()).containsExactly(new Balance(Currency.KRW, "1000000"), new Balance(Currency.USD, "0"));
        var exchange = fundUsd();
        assertThat(exchange.fromAmount()).isEqualTo("140000");
        assertThat(exchange.toAmount()).isEqualTo("100");

        Preview preview = service.previewOrder(CHILD, SPY, Side.BUY, 1L);
        assertThat(preview.approvalRequired()).isTrue();
        assertThatThrownBy(() -> service.createOrder(CHILD, preview.id(), null, "missing-reviewer"))
                .isInstanceOf(ResponseStatusException.class);
        var request = service.createOrder(CHILD, preview.id(), NOMINATED, "order");
        assertThat(request.status()).isEqualTo(Status.AWAITING_APPROVAL);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("100");
        assertThat(service.account(NOMINATED, CHILD).orders().get(0).canDecide()).isTrue();
        assertThat(service.account(OTHER_PARENT, CHILD).orders().get(0).canDecide()).isFalse();
        assertThatThrownBy(() -> service.decide(OTHER_PARENT, request.id(), Decision.APPROVE, "other-parent"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.decide(NOMINATED, request.id(), Decision.APPROVE, "approval").status()).isEqualTo(Status.FILLED);
        clearInvocations(market);
        assertThat(service.decide(NOMINATED, request.id(), Decision.APPROVE, "approval").status()).isEqualTo(Status.FILLED);
        assertThat(service.createOrder(CHILD, preview.id(), NOMINATED, "order").status()).isEqualTo(Status.AWAITING_APPROVAL);
        verifyNoInteractions(market);

        var finalAccount = service.account(CHILD, null);
        assertThat(finalAccount.balances().get(1).available()).isEqualTo("20");
        assertThat(finalAccount.positions()).containsExactly(new Position(SPY, "SPDR S&P 500 ETF", Currency.USD, 1, "80"));
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM simulation_journal_entry WHERE event_type = 'FILL'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void expiresUnansweredApprovalWithoutCallingTheMarketOrDebitingCash() {
        fundUsd();
        var preview = service.previewOrder(CHILD, SPY, Side.BUY, 1L);
        var order = service.createOrder(CHILD, preview.id(), NOMINATED, "pending-order");
        assertThat(order.approvalExpiresAt()).isEqualTo(START.plusSeconds(86_400).toString());
        clock.now = START.plusSeconds(86_400);
        clearInvocations(market);

        var expired = service.account(NOMINATED, CHILD).orders().get(0);
        assertThat(expired.status()).isEqualTo(Status.EXPIRED);
        assertThat(expired.canDecide()).isFalse();
        assertThat(service.orderDetail(CHILD, order.id()).status()).isEqualTo(Status.EXPIRED);
        assertThatThrownBy(() -> service.decide(NOMINATED, order.id(), Decision.APPROVE, "late-approval"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("100");
        verifyNoInteractions(market);
    }

    @Test
    void concurrentExchangeRetriesAreAtomicAndOneQuoteCannotBeSpentTwice() throws Exception {
        FxQuote quote = service.quoteExchange(CHILD, Currency.KRW, Currency.USD, "140000");
        List<Exchange> results = concurrently(
                () -> service.exchange(CHILD, quote.id(), "same-key"),
                () -> service.exchange(CHILD, quote.id(), "same-key"));
        assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThatThrownBy(() -> service.exchange(CHILD, quote.id(), "other-key"))
                .isInstanceOf(ResponseStatusException.class);
        FxQuote anotherQuote = service.quoteExchange(CHILD, Currency.KRW, Currency.USD, "1400");
        assertThatThrownBy(() -> service.exchange(CHILD, anotherQuote.id(), "same-key"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.account(CHILD, null).balances()).containsExactly(
                new Balance(Currency.KRW, "860000"), new Balance(Currency.USD, "100"));
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM simulation_journal_entry WHERE event_type = 'EXCHANGE'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void concurrentWalletCreationSeedsEachCurrencyOnce() throws Exception {
        var accounts = concurrently(() -> service.account(CHILD, null), () -> service.account(CHILD, null));
        assertThat(accounts.get(0)).isEqualTo(accounts.get(1));
        assertThat(accounts.get(0).balances()).containsExactly(new Balance(Currency.KRW, "1000000"), new Balance(Currency.USD, "0"));
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM simulation_journal_entry WHERE event_type = 'ACCOUNT_OPEN'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void higherAskKeepsApprovalPendingWithoutDebitingCashAndRevokeBlocksApproval() {
        fundUsd();
        Preview preview = service.previewOrder(CHILD, SPY, Side.BUY, 1L);
        Order order = service.createOrder(CHILD, preview.id(), NOMINATED, "order");
        when(market.orderBook(SPY)).thenReturn(book("81", "79", 100L, false, clock.instant()));
        assertThatThrownBy(() -> service.decide(NOMINATED, order.id(), Decision.APPROVE, "approval"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.orderDetail(CHILD, order.id()).status()).isEqualTo(Status.AWAITING_APPROVAL);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("100");
        doThrow(forbidden()).when(access).requireLinkedParent(NOMINATED, CHILD);
        assertThatThrownBy(() -> service.decide(NOMINATED, order.id(), Decision.APPROVE, "approval"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void priceConditionMatchesDepthAndDoesNotChargeAboveTheReviewedTotal() {
        var funds = service.quoteExchange(CHILD, Currency.KRW, Currency.USD, "420000");
        service.exchange(CHILD, funds.id(), "fund");
        when(market.orderBook(SPY)).thenReturn(depth("80", "82", "79", "77"));

        assertThatThrownBy(() -> service.previewOrder(CHILD, SPY, Side.BUY, 2L, "81"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("호가 잔량");
        assertThatThrownBy(() -> service.previewOrder(CHILD, SPY, Side.BUY, 2L, "0"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("호가의 가격");

        Preview buy = service.previewOrder(CHILD, SPY, Side.BUY, 2L, "82.0000");
        assertThat(buy.limitPrice()).isEqualTo("82");
        assertThat(buy.price()).isEqualTo("81");
        assertThat(buy.total()).isEqualTo("162");
        Order request = service.createOrder(CHILD, buy.id(), NOMINATED, "buy-condition");
        assertThat(service.orderDetail(NOMINATED, request.id()).limitPrice()).isEqualTo("82");
        when(market.orderBook(SPY)).thenReturn(depth("81", "82", "79", "77"));
        assertThatThrownBy(() -> service.decide(NOMINATED, request.id(), Decision.APPROVE, "approve-condition"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("확인한 주문 조건");
        assertThat(service.orderDetail(CHILD, request.id()).status()).isEqualTo(Status.AWAITING_APPROVAL);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("300");

        when(market.orderBook(SPY)).thenReturn(depth("79", "81", "78", "77"));
        var filled = service.decide(NOMINATED, request.id(), Decision.APPROVE, "approve-condition");
        assertThat(filled.total()).isEqualTo("160");
        assertThat(filled.limitPrice()).isEqualTo("82");
        assertThat(service.decide(NOMINATED, request.id(), Decision.APPROVE, "approve-condition")).isEqualTo(filled);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("140");

        Preview sell = service.previewOrder(CHILD, SPY, Side.SELL, 2L, "77");
        assertThat(sell.price()).isEqualTo("77.5");
        when(market.orderBook(SPY)).thenReturn(depth("79", "81", "78", "76"));
        assertThatThrownBy(() -> service.createOrder(CHILD, sell.id(), null, "sell-condition"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("호가 잔량");
        assertThat(service.account(CHILD, null).positions().get(0).quantity()).isEqualTo(2);
        when(market.orderBook(SPY)).thenReturn(depth("79", "81", "78", "77"));
        var sale = service.createOrder(CHILD, sell.id(), null, "sell-condition");
        assertThat(sale.status()).isEqualTo(Status.FILLED);
        assertThat(sale.limitPrice()).isEqualTo("77");
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("295");
    }

    @Test
    void holdingsCanBeSoldOnceWithConcurrentPreviews() throws Exception {
        fundUsd();
        Preview purchase = service.previewOrder(CHILD, SPY, Side.BUY, 1L);
        Order request = service.createOrder(CHILD, purchase.id(), NOMINATED, "first-buy");
        service.decide(NOMINATED, request.id(), Decision.APPROVE, "approval");
        Preview firstSale = service.previewOrder(CHILD, SPY, Side.SELL, 1L);
        Preview secondSale = service.previewOrder(CHILD, SPY, Side.SELL, 1L);
        List<Boolean> succeeded = concurrently(() -> sell(firstSale, "sale-1"), () -> sell(secondSale, "sale-2"));
        assertThat(succeeded).containsExactlyInAnyOrder(true, false);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("99");
        assertThat(service.account(CHILD, null).positions()).isEmpty();
    }

    @Test
    void blocksStaleDelayedCrossedAndShallowBooksAndExpiredFxQuote() {
        fundUsd();
        for (var book : List.of(
                book("80", "79", 100L, false, START.minusSeconds(16)),
                book("80", "79", 100L, true, START),
                book("78", "79", 100L, false, START),
                book("80", "79", 0L, false, START))) {
            when(market.orderBook(SPY)).thenReturn(book);
            assertThatThrownBy(() -> service.previewOrder(CHILD, SPY, Side.BUY, 1L))
                    .isInstanceOf(ResponseStatusException.class);
        }
        FxQuote expiring = service.quoteExchange(CHILD, Currency.KRW, Currency.USD, "1400");
        clock.now = START.plusSeconds(61);
        assertThatThrownBy(() -> service.exchange(CHILD, expiring.id(), "expired"))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(service.account(CHILD, null).balances().get(1).available()).isEqualTo("100");
    }

    @Test
    void checksChildAccessBeforeReadingTheProvider() {
        doThrow(forbidden()).when(access).requireChild(anyLong());
        assertThatThrownBy(() -> service.previewOrder(OTHER_PARENT, SPY, Side.BUY, 1L))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(market);
    }

    @Test
    void httpContractExchangesAndFillsViaParentApproval() throws Exception {
        var actor = new AtomicLong(CHILD);
        JwtService jwt = mock(JwtService.class);
        when(jwt.getUserInfo()).thenAnswer(call -> UserInfoResponse.builder().sn(actor.get()).name("Test actor").build());
        var mvc = MockMvcBuilders.standaloneSetup(new SimulationController(service, jwt)).build();
        var json = new ObjectMapper();
        String quoteResponse = mvc.perform(post("/api/v2/simulation/fx-quotes").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fromCurrency":"KRW","toCurrency":"USD","amount":"140000"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.response.toAmount").value("100"))
                .andReturn().getResponse().getContentAsString();
        String quoteId = json.readTree(quoteResponse).path("response").path("id").asText();
        mvc.perform(post("/api/v2/simulation/exchanges").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "http-exchange")
                        .content(json.writeValueAsString(new SimulationController.ExchangeRequest(quoteId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.fromCurrency").value("KRW"))
                .andExpect(jsonPath("$.response.toCurrency").value("USD"));

        String previewResponse = mvc.perform(post("/api/v2/simulation/order-previews").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"instrumentId":"US:AX:SPY","side":"BUY","quantity":1}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.approvalRequired").value(true))
                .andReturn().getResponse().getContentAsString();
        String previewId = json.readTree(previewResponse).path("response").path("id").asText();
        String orderResponse = mvc.perform(post("/api/v2/simulation/orders").contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "http-purchase")
                        .content(json.writeValueAsString(new SimulationController.OrderRequest(previewId, NOMINATED))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.status").value("AWAITING_APPROVAL"))
                .andReturn().getResponse().getContentAsString();
        String orderId = json.readTree(orderResponse).path("response").path("id").asText();
        actor.set(NOMINATED);
        mvc.perform(get("/api/v2/simulation/account").param("childId", Long.toString(CHILD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.orders[0].canDecide").value(true));
        mvc.perform(post("/api/v2/simulation/orders/{id}/decisions", orderId).contentType(MediaType.APPLICATION_JSON)
                        .header("Idempotency-Key", "http-decision")
                        .content("""
                                {"decision":"APPROVE"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.status").value("FILLED"))
                .andExpect(jsonPath("$.response.filledAt").value(START.toString()));

        actor.set(CHILD);
        mvc.perform(get("/api/v2/simulation/account"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.balances[1].available").value("20"))
                .andExpect(jsonPath("$.response.positions[0].quantity").value(1))
                .andExpect(jsonPath("$.response.orders[0].id").value(orderId))
                .andExpect(jsonPath("$.response.exchanges[0].toAmount").value("100"));
    }

    private Exchange fundUsd() {
        FxQuote quote = service.quoteExchange(CHILD, Currency.KRW, Currency.USD, "140000");
        return service.exchange(CHILD, quote.id(), "fund");
    }

    private boolean sell(Preview preview, String key) {
        try {
            return service.createOrder(CHILD, preview.id(), null, key).status() == Status.FILLED;
        } catch (ResponseStatusException conflict) {
            assertThat(conflict.getStatusCode().value()).isEqualTo(409);
            return false;
        }
    }

    private static MeritzMarketData.OrderBook book(String ask, String bid, Long quantity, boolean delayed, Instant at) {
        return new MeritzMarketData.OrderBook(SPY, "USD", List.of(new MeritzMarketData.Level(ask, quantity)),
                List.of(new MeritzMarketData.Level(bid, 100L)), "MERITZ", at, delayed);
    }

    private MeritzMarketData.OrderBook depth(String firstAsk, String secondAsk, String firstBid, String secondBid) {
        return new MeritzMarketData.OrderBook(SPY, "USD",
                List.of(new MeritzMarketData.Level(firstAsk, 1L), new MeritzMarketData.Level(secondAsk, 30L)),
                List.of(new MeritzMarketData.Level(firstBid, 1L), new MeritzMarketData.Level(secondBid, 30L)),
                "MERITZ", clock.instant(), false);
    }

    private static <T> List<T> concurrently(Callable<T> first, Callable<T> second) throws Exception {
        var threads = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            var futures = List.of(threads.submit(() -> { start.await(); return first.call(); }),
                    threads.submit(() -> { start.await(); return second.call(); }));
            start.countDown();
            List<T> results = new ArrayList<>();
            for (var result : futures) {
                results.add(result.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            threads.shutdownNow();
        }
    }

    private static final class MutableClock extends Clock {
        private Instant now = START;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
